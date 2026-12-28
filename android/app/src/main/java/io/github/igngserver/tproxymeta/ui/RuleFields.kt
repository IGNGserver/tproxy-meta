package io.github.igngserver.tproxymeta.ui

import java.net.IDN
import java.net.InetAddress
import java.net.URI

val ruleTypes = linkedMapOf(
    "DOMAIN-SUFFIX" to "域名及子域名", "DOMAIN" to "完整域名", "DOMAIN-KEYWORD" to "域名关键词",
    "IP-CIDR" to "IPv4 网段", "IP-CIDR6" to "IPv6 网段", "SRC-IP-CIDR" to "来源 IP",
    "RULE-SET" to "规则集", "GEOIP" to "IP 地区", "GEOSITE" to "域名分类",
    "DST-PORT" to "目标端口", "SRC-PORT" to "来源端口", "NETWORK" to "网络协议", "MATCH" to "其余所有流量"
)
private val cidrs = setOf("IP-CIDR", "IP-CIDR6", "SRC-IP-CIDR")
private val domains = setOf("DOMAIN", "DOMAIN-SUFFIX")

fun policyLabel(name: String): String = when (name) {
    "DIRECT" -> "直连"
    "REJECT" -> "拦截"
    else -> name
}

data class RuleFields(
    val type: String = "DOMAIN-SUFFIX",
    val value: String = "",
    val policy: String = "",
    val noResolve: Boolean = false
) {
    val supportsNoResolve get() = type == "GEOIP" || type == "RULE-SET" || type == "IP-CIDR" || type == "IP-CIDR6"
    val title get() = ruleTypes.getValue(type)

    fun raw(): String = buildList {
        add(type)
        if (type != "MATCH") add(value)
        add(policy)
        if (supportsNoResolve && noResolve) add("no-resolve")
    }.joinToString(",")

    fun error(): String? = when {
        type != "MATCH" && value.isBlank() -> "请输入匹配条件"
        listOf(value, policy).any { it.any { char -> char == ',' || char.isISOControl() } } ->
            "条件或策略含有分隔符，请使用原始规则"
        type in domains && (!validDomain(value) || value.all { it.isDigit() || it == '.' }) -> "请输入有效域名"
        type in cidrs && !validCidr(type, value) -> "请检查 IP 地址和前缀长度"
        type.endsWith("-PORT") && value.toIntOrNull() !in 1..65535 -> "端口范围为 1–65535，组合端口请使用原文"
        type == "NETWORK" && value.lowercase() !in listOf("tcp", "udp") -> "协议应为 TCP 或 UDP"
        policy.isBlank() -> "请选择访问策略"
        else -> null
    }

    companion object {
        // A visual round-trip must be byte-for-byte reversible. Leave extensions entirely raw.
        fun parse(raw: String): RuleFields? {
            val tokens = raw.split(',')
            val kind = tokens.first()
            if (kind !in ruleTypes || tokens.size < 2 || tokens.any { it != it.trim() }) return null
            val result = if (kind == "MATCH") RuleFields(kind, "", tokens[1])
            else if (tokens.size in 3..4) RuleFields(kind, tokens[1], tokens[2], tokens.size == 4)
            else return null
            return result.takeIf { it.raw() == raw && it.error() == null }
        }
    }
}

private fun validDomain(input: String): Boolean = runCatching {
    IDN.toASCII(input, IDN.USE_STD3_ASCII_RULES).let {
        it.length in 1..253 && it.split('.').all { label -> label.length in 1..63 }
    }
}.getOrDefault(false)

// Pass only IPv6 literals to InetAddress. No DNS lookups while typing or simulating.
private fun literal(input: String): ByteArray? {
    if (':' in input && input.all { it in "0123456789abcdefABCDEF:." }) {
        return runCatching { InetAddress.getByName(input).address }.getOrNull()?.takeIf { it.size == 16 }
    }
    val parts = input.split('.')
    if (parts.size != 4 || parts.any { it.length !in 1..3 || it.any { c -> c !in '0'..'9' } ||
            it.toInt() > 255 || it.length > 1 && it.startsWith('0') }) return null
    return ByteArray(4) { parts[it].toInt().toByte() }
}

private fun validCidr(type: String, text: String): Boolean {
    val bytes = literal(text.substringBefore('/')) ?: return false
    val bits = text.substringAfter('/', "").toIntOrNull() ?: return false
    if (type == "IP-CIDR" && bytes.size != 4 || type == "IP-CIDR6" && bytes.size != 16) return false
    return bits in 0..bytes.size * 8
}

fun detectTarget(text: String, policy: String = ""): RuleFields {
    val input = text.trim()
    val host = when {
        literal(input.substringBefore('/')) != null -> input
        else -> runCatching {
            URI(if ("://" in input) input else "https://$input").host
                ?.removeSurrounding("[", "]")
        }.getOrNull() ?: input
    }
    val ip = literal(host.substringBefore('/'))
    if (ip != null) {
        val value = if ('/' in host) host else "$host/${ip.size * 8}"
        return RuleFields(if (ip.size == 4) "IP-CIDR" else "IP-CIDR6", value, policy)
    }
    return RuleFields(value = host.removePrefix("*.").trimEnd('.').lowercase(), policy = policy)
}

fun shadowedBy(rule: RuleFields, previous: List<RuleRow>): Int = previous.indexOfFirst { row ->
    val prior = row.fields
    prior != null && (prior.type == "MATCH" ||
        prior.type == rule.type && prior.value == rule.value ||
        prior.type == "DOMAIN-SUFFIX" && rule.type in domains &&
            (rule.value.equals(prior.value, true) || rule.value.endsWith("." + prior.value, true)))
}

private fun containsIp(cidr: String, address: ByteArray): Boolean {
    val network = literal(cidr.substringBefore('/')) ?: return false
    val prefix = cidr.substringAfter('/').toInt()
    return network.size == address.size && (0 until prefix).all {
        val byte = it / 8
        (network[byte].toInt() xor address[byte].toInt()) and (128 shr (it % 8)) == 0
    }
}

data class Simulation(val index: Int, val skipped: Int)

fun simulate(rows: List<RuleRow>, target: String): Simulation {
    val value = detectTarget(target).value.substringBefore('/')
    val ip = literal(value)
    var skipped = 0
    val index = rows.indexOfFirst { row ->
        val rule = row.fields
        when (rule?.type) {
            "MATCH" -> true
            "DOMAIN" -> value.equals(rule.value, true)
            "DOMAIN-SUFFIX" -> ip == null && (value.equals(rule.value, true) || value.endsWith("." + rule.value, true))
            "DOMAIN-KEYWORD" -> ip == null && value.contains(rule.value, true)
            "IP-CIDR", "IP-CIDR6" -> when {
                ip != null -> containsIp(rule.value, ip)
                rule.noResolve -> false
                else -> { skipped++; false }
            }
            else -> { skipped++; false }
        }
    }
    return Simulation(index, skipped)
}
