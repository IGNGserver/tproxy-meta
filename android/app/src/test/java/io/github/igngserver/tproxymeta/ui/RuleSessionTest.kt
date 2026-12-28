package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.DaemonStatus
import io.github.igngserver.tproxymeta.core.ProfileMeta
import io.github.igngserver.tproxymeta.core.ConnectionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class RuleSessionTest {
    private val profile = ProfileMeta("local", "Test", "local")
    private val online = DaemonStatus(
        activeProfile = profile.id, enabled = true, runtimeState = "active", mihomoRunning = true,
        rulesIntact = true, daemonRunning = true
    )
    private var disk = "rules:\n  - MATCH,DIRECT\n"
    private var status = online
    private var writes = 0
    private var reloads = 0

    private suspend fun CoroutineScope.edit(save: (String) -> Unit): RuleSession {
        val session = RuleSession(this, { disk }, { status }, { _, output, _, expected ->
            assertEquals(disk, expected)
            writes++
            save(output)
            status
        }, { reloads++; status })
        session.load(profile.id)
        val loaded = withTimeout(5000) { session.state.first { !it.loading } }
        session.edit(loaded.draft!!.edit(null, listOf("DOMAIN,example.org,REJECT"), 0))
        return session
    }

    @Test fun timeoutAfterWritingReconcilesAndRetriesOnlyReload() = runBlocking {
        val session = edit { output -> disk = output; error("timeout") }
        val result = runCatching { session.apply(profile) }
        assertTrue(result.isFailure)
        val failed = session.state.value
        assertEquals(disk, failed.draft?.committed)
        assertTrue(failed.draft!!.dirty)
        assertNotNull(failed.error)
        assertNull(failed.receipt)
        assertEquals(online, session.apply(profile))
        assertEquals(1, writes)
        assertEquals(1, reloads)
        assertFalse(session.state.value.draft!!.dirty)
        assertEquals(2, RuleDocument.parse(disk).original.size)
    }

    @Test fun validationFailureKeepsDraftAndOriginal() = runBlocking {
        val original = disk
        val session = edit { error("validation failed") }
        val before = session.state.value.draft
        assertTrue(runCatching { session.apply(profile) }.isFailure)
        assertEquals(original, disk)
        assertEquals(before, session.state.value.draft)
        assertTrue(session.state.value.error.orEmpty().contains("validation failed"))
        assertThrows(IllegalStateException::class.java) { session.protectDraft(profile.id) }
        session.protectDraft("other")
    }

    @Test fun externalChangeOrProfileSwitchAbortsBeforeWrite() = runBlocking {
        val session = edit { disk = it }
        status = online.copy(activeProfile = "other")
        assertTrue(runCatching { session.apply(profile) }.isFailure)
        status = online
        disk = "rules: []"
        assertTrue(runCatching { session.apply(profile) }.isFailure)
        assertEquals(0, writes)
        assertEquals(0, reloads)
        assertTrue(session.state.value.draft!!.dirty)
    }

    @Test fun disabledSleepOrModeMismatchDoesNotClaimEffective() {
        assertTrue(online.copy(enabled = false).saveReceipt().contains("启动服务后"))
        assertTrue(online.copy(runtimeState = "sleep_wifi").saveReceipt().contains("休眠后"))
        assertTrue(online.copy(proxyMode = "global").saveReceipt().contains("切回规则模式"))
        assertThrows(IllegalStateException::class.java) { online.copy(rulesIntact = false).saveReceipt() }
        assertThrows(IllegalStateException::class.java) { online.copy(runtimeState = "error").saveReceipt() }
    }

    @Test fun batchMoveAndCompilerKeepAllOriginalRulesInOrder() {
        val rows = List(1000) { "DOMAIN,node-$it.example.org,DIRECT" } + "MATCH,REJECT"
        val source = "rules:\n" + rows.joinToString("\n") { "  - $it" }
        val doc = RuleDocument.parse(source)
        val draft = RuleDraft("test", doc).move(setOf(899, 77, 550), 0)
        val expected = listOf(rows[77], rows[550], rows[899])
        assertEquals(expected, draft.rows.take(3).map { it.raw })
        val order = draft.executionOrder()
        val runtime = order.rows.map { it.raw }
        assertTrue(simulate(order.rows, "192.168.10.2").index in 0 until order.protectedCount)
        assertEquals(order.protectedCount, simulate(order.rows, "node-77.example.org").index)
        assertEquals(draft.rows.map { it.raw }, runtime.takeLast(rows.size))
        assertEquals(doc.original, draft.undo().rows)
        assertTrue(runtime.first().startsWith("IP-CIDR,127."))
    }

    @Test fun monitoringReconcilesCountersWithoutReorderingSurvivors() {
        fun item(id: String) = ConnectionInfo(id, "", "", "", "", "", emptyList(), "", "", 0, 0)
        val old = listOf(item("a"), item("b"), item("c"))
        val updated = listOf(item("d"), item("c"), item("a").copy(upload = 20))
        val fresh = stableConnections(old, updated)
        assertEquals(listOf("a", "c", "d"), fresh.map { it.id })
        assertEquals(20L, fresh.first().upload)
    }

    @Test fun logCopyRedactsLinksAddressesAndAuthorization() {
        val clean = redactLogs("warn https://example.org/a 10.1.2.3 [2001:db8::1] Authorization: Bearer sample")
        assertFalse(clean.contains("example.org"))
        assertFalse(clean.contains("10.1.2.3"))
        assertFalse(clean.contains("db8"))
        assertFalse(clean.contains("sample"))
        assertTrue(clean.contains("warn"))
    }
}
