package io.github.igngserver.tproxymeta.ui

import org.junit.Assert.*
import org.junit.Test

class RuleDocumentTest {
    private val classic = "mode: rule\n# 🧭\nrules:\n  - DOMAIN,例子.cn,DIRECT # keep\n" +
        "  # extended\n  - 'AND,((NETWORK,TCP),(DST-PORT,80)),Fast'\n  - MATCH,Fast\n" +
        "proxy-groups: [{name: Fast, type: select}]\nrule-providers: {ads: {type: file}}\n"

    @Test fun reorderAndEditKeepYamlAndAdvancedSyntax() {
        val doc = RuleDocument.parse(classic)
        assertEquals(listOf("Fast"), doc.groups)
        assertEquals(listOf("ads"), doc.providers)
        assertNull(doc.original[1].fields)
        val draft = RuleDraft("A", doc).move(setOf(1), 0)
        assertEquals(doc.original, draft.undo().rows)
        val result = draft.edit(0, listOf("DOMAIN,例子.cn,Fast"), 1)
        val rendered = doc.render(result.rows)
        assertTrue(rendered.contains("  # extended\n  - 'AND,((NETWORK,TCP),(DST-PORT,80)),Fast'\n  - 'DOMAIN,例子.cn,Fast' # keep"))
        assertTrue(rendered.endsWith(classic.substringAfter("MATCH,Fast\n")))
        assertEquals(result.rows.map { it.raw }, RuleDocument.parse(rendered).original.map { it.raw })
    }

    @Test fun preservesCrLfIndentlessAndInlineSequencesAndUnicode() {
        listOf("rules:\r\n- MATCH,DIRECT\r\ndns: {}\r\n", "rules: ['DOMAIN,🎯.cn,A', 'MATCH,DIRECT'] # end\r\ndns: {}\r\n",
            "rules: []\r\ndns: {}\r\n", "dns: {}\r\n").forEach { source ->
            val doc = RuleDocument.parse(source)
            val added = RuleDraft("x", doc).edit(null, listOf("DOMAIN,x.org,📦's", "MATCH,DIRECT"), 0)
            val text = doc.render(added.rows)
            assertTrue(text.endsWith("\r\ndns: {}\r\n"))
            assertTrue(text.contains("📦''s"))
            assertEquals(source, doc.render(doc.original))
            assertTrue(RuleDocument.parse(doc.render(emptyList())).original.isEmpty())
        }
    }

    @Test fun refuseAmbiguousOrSharedSequences() {
        listOf("rules: []\nrules: []", "rules: abc", "rules: &r [one]\nother: *r",
            "base: &r [one]\nrules: *r", "rules:\n  - {x: 2}", "rules:\n  - &a MATCH,A\n  - *a").forEach {
            assertThrows(IllegalArgumentException::class.java) { RuleDocument.parse(it) }
        }
    }

    @Test fun duplicateRowsHaveStableIdsAndConflictsCannotOverwrite() {
        val doc = RuleDocument.parse("rules: ['MATCH,DIRECT', 'MATCH,DIRECT']")
        val draft = RuleDraft("test", doc).edit(1, listOf("MATCH,REJECT"), 1)
        val expected = "rules: ['MATCH,DIRECT', 'MATCH,REJECT']"
        assertEquals(expected, doc.render(draft.rows))
        assertTrue(draft.needsWrite(doc.source, expected))
        assertFalse(draft.needsWrite(expected, expected))
        assertThrows(IllegalStateException::class.java) { draft.needsWrite("rules: []", expected) }
        assertTrue(draft.copy(committed = expected).needsWrite(expected, doc.source))
    }

    @Test fun inlineRawSyntaxAndQuotedNamesKeepTheirSpelling() {
        val source = "rules: [\"AND,((NETWORK,TCP),(DST-PORT,80)),Fast\", 'MATCH,DIRECT'] # end"
        val doc = RuleDocument.parse(source)
        val draft = RuleDraft("test", doc).edit(1, listOf("MATCH,REJECT"), 1)
        assertEquals(source.replace("MATCH,DIRECT", "MATCH,REJECT"), doc.render(draft.rows))
    }

    @Test fun noRulesAndEmptyAfterDeletionRemainEditable() {
        val before = "---\nmode: rule\nproxies: []\n...\n"
        val doc = RuleDocument.parse(before)
        val added = RuleDraft("test", doc).edit(null, listOf("DOMAIN,one.example,DIRECT"), 0)
        val output = doc.render(added.rows)
        assertTrue(output.endsWith("proxies: []\n...\n"))
        val empty = RuleDocument.parse(output).render(emptyList())
        val next = RuleDocument.parse(empty)
        assertEquals("MATCH,REJECT", RuleDocument.parse(next.render(listOf(RuleRow(-1, "MATCH,REJECT")))).original.single().raw)
    }

    @Test fun visualInputAndValidation() {
        assertEquals("DOMAIN-SUFFIX,example.org,A", detectTarget("https://Example.org:8443/path?q=1", "A").raw())
        assertEquals("example.org", detectTarget("*.example.org").value)
        assertEquals("IP-CIDR,10.0.0.2/32,A", detectTarget("10.0.0.2", "A").raw())
        assertEquals("IP-CIDR6,2001:db8::/32,A", detectTarget("2001:db8::/32", "A").raw())
        listOf("DOMAIN,999.0.0.1,A", "IP-CIDR,999.0.0.1/32,A", "IP-CIDR6,::/129,A", "DST-PORT,70000,A", "DOMAIN,bad host,A",
            "DOMAIN,example.org,A,extra", "DOMAIN,foo,A,no-resolve", "MATCH,DIRECT,extra",
            "RULE-SET,ad,A,extended").forEach { assertNull(it, RuleFields.parse(it)) }
        val raw = "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"
        assertEquals(raw, RuleFields.parse(raw)?.raw())
    }

    @Test fun simulationRespectsSuffixBoundaryOrderAndUnknownConditions() {
        val rows = listOf("RULE-SET,ads,REJECT", "DOMAIN-SUFFIX,example.org,A", "DOMAIN,api.example.org,B",
            "IP-CIDR,10.0.0.0/9,DIRECT,no-resolve", "IP-CIDR6,2001:db8::/32,B,no-resolve", "MATCH,C")
            .mapIndexed(::RuleRow)
        assertEquals(1, shadowedBy(rows[2].fields!!, rows.take(2)))
        assertEquals(Simulation(1, 1), simulate(rows, "api.example.org"))
        assertEquals(Simulation(5, 1), simulate(rows, "notexample.org"))
        assertEquals(3, simulate(rows, "10.127.0.1").index)
        assertEquals(5, simulate(rows, "10.128.0.1").index)
        assertEquals(4, simulate(rows, "2001:db8::1").index)
    }
}
