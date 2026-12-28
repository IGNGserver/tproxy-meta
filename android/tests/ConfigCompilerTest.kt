package io.github.igngserver.tproxymeta.core

import org.yaml.snakeyaml.Yaml

/** Standalone JVM test. Requires only ConfigCompiler and SnakeYAML 2.3. */
fun main() {
    val raw = """
        dns:
          enhanced-mode: fake-ip
          nameserver: ['https://example.invalid/#group']
        tun:
          enable: true
        routing-mark: 999
        listeners:
          - name: external
        rules:
          - MATCH,DIRECT
    """.trimIndent()
    for (dual in listOf(false, true)) {
        val text = ConfigCompiler.compileForTproxy(raw, "fixture", dualStack = dual)
        val data = Yaml().load<Map<String, Any>>(text)
        val dns = data["dns"] as Map<*, *>
        check(dns["enhanced-mode"] == "redir-host" && "\n  enhanced-mode: redir-host\n" in text)
        check(dns["nameserver"] == listOf("https://example.invalid/#group"))
        check("routing-mark" !in data && "5228" !in text)
        check((data["rules"] as List<*>).last() == "MATCH,DIRECT")
        check((data["tun"] as Map<*, *>)["enable"] == false)
        check(dns["ipv6"] == dual && data["ipv6"] == dual)
        check(text.startsWith("# tproxy-meta dual\n") == dual)
        if (dual) {
            val listeners = data["listeners"] as List<*>
            check(listeners.map { (it as Map<*, *>)["port"] } == listOf(7894, 7895))
            check(listeners.all { (it as Map<*, *>)["listen"] == "::1" })
            check((listeners.last() as Map<*, *>)["proxy"] == "tproxy-meta-dns6")
        } else {
            check("listeners" !in data)
        }
    }
    println("ConfigCompiler compatibility and dual-stack tests passed")
}
