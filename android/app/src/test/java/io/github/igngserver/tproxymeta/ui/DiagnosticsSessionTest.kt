package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.CorePaths
import io.github.igngserver.tproxymeta.core.NetworkDiagnostics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class DiagnosticsSessionTest {
    private val snapshot = NetworkDiagnostics(
        phase = "bypass", coreAlive = true, listenersReady = true, rulesIntact = true,
        takeoverActive = false, guardAttached = false, flowTracking = true,
        transport = "unknown", validated = null, vpnObserved = null, dnsMode = "auto",
        ipv6Mode = "fallback", ipv4Route = "installed", ipv6Route = "absent",
        iptablesBackend = "unknown", fwmark = "0x200000/0x200000", priority = 14500, table = 19860,
        coreAt = 1, reloadAt = 0, networkAt = 2, rulesAt = 3,
        ipv4ReturnHits = null, natReturnHits = null, ipv6ReturnHits = null
    )

    private suspend fun DiagnosticsSession.query(input: String): DiagnosticsState {
        edit(input)
        refresh()
        return withTimeout(5000) { state.first { !it.loading } }
    }

    @Test fun invalidUidNeverFallsBackToGlobalOrCallsRoot() = runBlocking {
        val session = DiagnosticsSession(this, { fail("unexpected read"); snapshot }, { null })
        for (input in listOf("-1", "+1", "12 3", "3.5", "abc", "2147483648")) {
            assertTrue(session.query(input).invalid)
        }
    }

    @Test fun uidZeroIsValidAndClearingInputDropsItsPaths() = runBlocking {
        val reads = mutableListOf<Int?>()
        val observed = mutableListOf<Int>()
        val session = DiagnosticsSession(this, { reads.add(it); snapshot }, {
            observed.add(it)
            CorePaths(2, 3, 1)
        })
        val result = session.query(" 0 ")
        assertEquals(0, result.uid)
        assertEquals("DIRECT 2 · 转发 3 · 未知 1", pathSummary(result.paths))
        val global = session.query("  ")
        assertNull(global.uid)
        assertEquals("未知", pathSummary(global.paths))
        assertEquals(listOf(0, null), reads)
        assertEquals(listOf(0), observed)
    }

    @Test fun unavailablePathsDoNotHideDiagnosticsOrImplyNativeBypass() = runBlocking {
        val session = DiagnosticsSession(this, { snapshot }, { if (it == 123) null else error("offline") })
        for (uid in listOf("123", "456")) {
            val result = session.query(uid)
            assertFalse(result.failed)
            assertEquals(snapshot, result.snapshot)
            assertEquals("未知", pathSummary(result.paths))
        }
        assertEquals("未知", pathSummary(CorePaths(0, 0, 0)))
    }

    @Test fun refreshKeepsOnlyTheSameUidSnapshotAndIgnoresDoubleTaps() = runBlocking {
        var reads = 0
        val session = DiagnosticsSession(this, { reads++; snapshot }, { CorePaths(1, 0, 0) })
        session.query("42")
        session.refresh()
        session.refresh()
        assertTrue(session.state.value.loading)
        assertEquals(snapshot, session.state.value.snapshot)
        withTimeout(5000) { session.state.first { !it.loading } }
        assertEquals(2, reads)
        session.edit("43")
        session.refresh()
        assertNull(session.state.value.snapshot)
        assertNull(session.state.value.paths)
    }

    @Test fun diagnosticFailureAllowsRetryWithoutObservingStoppedCore() = runBlocking {
        var attempts = 0
        val stopped = snapshot.copy(phase = "suspended", coreAlive = false, listenersReady = false)
        val session = DiagnosticsSession(this, {
            assertEquals(1001234, it)
            if (++attempts == 1) error("unsupported")
            stopped
        }, { fail("unexpected observation"); null })
        val failed = session.query("1001234")
        assertTrue(failed.failed)
        assertNull(failed.snapshot)
        val retried = session.query(failed.input)
        assertFalse(retried.failed)
        assertEquals(stopped, retried.snapshot)
        assertEquals(2, attempts)
    }

    @Test fun phasesRoutesAndUnixSecondsKeepDistinctMeanings() {
        assertEquals("快速旁路", phaseLabel("bypass"))
        assertEquals("休眠 · 已停核", phaseLabel("suspended"))
        assertEquals("未知", phaseLabel("future"))
        assertEquals("已安装", routeLabel("installed"))
        assertEquals("未安装", routeLabel("absent"))
        assertEquals("不完整", routeLabel("incomplete"))
        assertEquals("冲突", routeLabel("conflict"))
        assertEquals("未知", routeLabel("unknown"))
        assertEquals("未知", eventTime(0))
        assertEquals("未知", eventTime(Long.MAX_VALUE))
        assertEquals("2024-01-01 08:00:00", eventTime(1704067200L, ZoneOffset.ofHours(8)))
    }
}
