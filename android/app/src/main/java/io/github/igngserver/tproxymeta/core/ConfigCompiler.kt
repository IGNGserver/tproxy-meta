package io.github.igngserver.tproxymeta.core

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer

object ConfigCompiler {

    private val ESSENTIAL_DIRECT_RULES = listOf(
        "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve",
        "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
        "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
        "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
        "IP-CIDR,100.64.0.0/10,DIRECT,no-resolve",
        "DOMAIN-SUFFIX,local,DIRECT",
        "DOMAIN-SUFFIX,lan,DIRECT"
    )

    @Suppress("UNCHECKED_CAST")
    fun compileForTproxy(
        rawYaml: String,
        secret: String,
        proxyMode: String = "rule",
        tproxyPort: Int = 7893,
        mixedPort: Int = 7890,
        dnsPort: Int = 1053,
        apiPort: Int = 19093,
        dualStack: Boolean = false
    ): String {
        val loaderOptions = LoaderOptions().apply {
            codePointLimit = 32 * 1024 * 1024 // 32 MB for huge airport configs
            maxAliasesForCollections = 1000
            isAllowDuplicateKeys = true
        }
        val dumperOptions = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isAllowUnicode = true
            indent = 2
            width = 4096
        }
        val yaml = Yaml(SafeConstructor(loaderOptions), Representer(dumperOptions), dumperOptions, loaderOptions)

        val loaded = yaml.load<Any>(rawYaml)
            ?: throw IllegalArgumentException("配置文件为空或无法解析")
        val rawMap = (loaded as? Map<*, *>)
            ?: throw IllegalArgumentException("配置顶层必须为 YAML 键值结构")

        val out = LinkedHashMap<String, Any?>()

        // Put core TPROXY settings first so sed/inspection always finds them cleanly at the top
        out["mode"] = proxyMode
        out["tproxy-port"] = tproxyPort
        out["mixed-port"] = mixedPort
        out["allow-lan"] = false
        out["bind-address"] = "127.0.0.1"
        out["ipv6"] = dualStack
        out["log-level"] = "warning"
        out["external-controller"] = "127.0.0.1:$apiPort"
        out["secret"] = secret
        out["unified-delay"] = true
        out["tcp-concurrent"] = true
        out["find-process-mode"] = "off"
        out["keep-alive-interval"] = 15
        out["keep-alive-idle"] = 15
        out["geodata-mode"] = false

        out["tun"] = linkedMapOf("enable" to false)
        out["profile"] = linkedMapOf(
            "store-selected" to true,
            "store-fake-ip" to false
        )

        out["sniffer"] = linkedMapOf(
            "enable" to true,
            "force-dns-mapping" to true,
            "parse-pure-ip" to true,
            "override-destination" to true,
            "sniff" to linkedMapOf(
                "HTTP" to linkedMapOf(
                    "ports" to listOf(80, "8080-8880"),
                    "override-destination" to true
                ),
                "TLS" to linkedMapOf(
                    "ports" to listOf(443, 8443)
                ),
                "QUIC" to linkedMapOf(
                    "ports" to listOf(443, 8443)
                )
            )
        )

        // Only intercepted DNS is resolved here. Shared Android resolvers remain native.
        val origDns = rawMap["dns"] as? Map<*, *>
        out["dns"] = buildSafeDns(origDns, dnsPort, dualStack)

        val skipKeys = setOf(
            "mode", "port", "socks-port", "redir-port", "tproxy-port", "mixed-port",
            "allow-lan", "bind-address", "ipv6", "log-level", "external-controller",
            "listeners", "external-controller-tls", "external-controller-unix",
            "external-controller-pipe", "external-controller-cors", "external-ui", "external-ui-url", "secret", "unified-delay", "tcp-concurrent",
            "find-process-mode", "keep-alive-interval", "keep-alive-idle", "geodata-mode",
            "routing-mark", "interface-name", "tun", "profile", "sniffer", "dns", "rules"
        )

        for ((k, v) in rawMap) {
            val key = k?.toString() ?: continue
            if (key in skipKeys) continue
            out[key] = v
        }

        // Preserve original rules while ensuring LAN & Tailscale CIDRs stay DIRECT
        val origRules = (rawMap["rules"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        val existingSet = origRules.map { it.trim().lowercase() }.toSet()
        val mergedRules = ArrayList<String>(origRules.size + ESSENTIAL_DIRECT_RULES.size)
        for (rule in ESSENTIAL_DIRECT_RULES) {
            if (rule.lowercase() !in existingSet) {
                mergedRules.add(rule)
            }
        }
        mergedRules.addAll(origRules)
        if (mergedRules.isNotEmpty()) {
            out["rules"] = mergedRules
        }

        if (!dualStack) return yaml.dump(out)

        // Separate loopback listeners avoid exposing DNS or the mixed proxy on LAN.
        // The root service tests both TCP and UDP sockets before enabling IPv6 rules.
        val dnsOutbound = "tproxy-meta-dns6"
        val proxies = (out["proxies"] as? List<*>).orEmpty()
        require(proxies.none { (it as? Map<*, *>)?.get("name") == dnsOutbound }) {
            "双栈 DNS 出站名称冲突"
        }
        out["proxies"] = proxies + listOf(mapOf("name" to dnsOutbound, "type" to "dns"))
        out["listeners"] = listOf(
            mapOf("name" to "tproxy6", "type" to "tproxy", "listen" to "::1", "port" to 7894, "udp" to true),
            mapOf(
                "name" to "tproxy6-dns", "type" to "tproxy", "listen" to "::1",
                "port" to 7895, "udp" to true, "proxy" to dnsOutbound
            )
        )
        return "# tproxy-meta dual\n" + yaml.dump(out)
    }

    private fun buildSafeDns(origDns: Map<*, *>?, dnsPort: Int, dualStack: Boolean): LinkedHashMap<String, Any?> {
        // Preserve group-pinned DoH if explicitly configured by the profile
        val origNs = (origDns?.get("nameserver") as? List<*>)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("https:///") }
            ?: emptyList()
        val hasGroupPinnedNs = origNs.any { it.contains("#") }

        val dns = LinkedHashMap<String, Any?>()
        dns["enable"] = true
        dns["listen"] = "127.0.0.1:$dnsPort"
        dns["ipv6"] = dualStack
        dns["enhanced-mode"] = "redir-host"
        dns["use-hosts"] = true
        dns["default-nameserver"] = listOf("223.5.5.5", "119.29.29.29")
        dns["proxy-server-nameserver"] = listOf("223.5.5.5", "119.29.29.29")
        dns["direct-nameserver"] = listOf("223.5.5.5", "119.29.29.29")
        dns["nameserver-policy"] = linkedMapOf(
            "geosite:cn,private" to listOf("223.5.5.5", "119.29.29.29")
        )

        if (hasGroupPinnedNs) {
            dns["nameserver"] = origNs
        } else {
            dns["respect-rules"] = true
            dns["nameserver"] = listOf(
                "https://1.1.1.1/dns-query",
                "https://8.8.8.8/dns-query"
            )
        }
        return dns
    }
}
