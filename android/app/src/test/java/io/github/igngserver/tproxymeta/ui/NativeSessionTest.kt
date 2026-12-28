package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.AppIdentity
import io.github.igngserver.tproxymeta.core.DaemonStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class NativeSessionTest {
    private val chat = "com.tencent.mm"
    private val push = "com.google.android.gms"
    private val owner = AppIdentity(0, 10123, setOf(chat))
    private val clone = AppIdentity(10, 1010123, setOf(chat, "example.peer"))
    private var disk = emptySet<String>()
    private var readFails = false
    private var writeFails = false
    private var writes = 0
    private val queries = mutableListOf<String>()
    private var found = true

    private fun CoroutineScope.session() = NativeSession(
        this,
        read = { check(!readFails); disk },
        write = { writes++; check(!writeFails); disk = it; DaemonStatus() },
        suggestions = { mapOf(chat to listOf(clone, owner), push to listOf(AppIdentity(0, 10124, setOf(push)))) },
        lookup = {
            queries.add(it)
            if (found) listOf(AppIdentity(10, 1010125, setOf(it))) else emptyList()
        }
    )

    private suspend fun NativeSession.ready() = withTimeout(5000) {
        state.first { it != null && !it.loading && !it.finding }!!
    }

    @Test fun suggestionsKeepSharedUidDetailsWithoutPreselectingAnyProfile() = runBlocking {
        val session = session()
        session.open()
        val state = session.ready()
        assertEquals(mapOf(chat to owner, "$chat@10" to clone, push to AppIdentity(0, 10124, setOf(push))), state.candidates)
        assertEquals(emptySet<String>(), state.draft?.selected)
        session.toggle("$chat@10")
        assertNotNull(session.save())
        assertEquals(setOf("$chat@10"), disk)
    }

    @Test fun saveAppliesOnlyUserChangesToLatestListIncludingOwnerAliases() = runBlocking {
        disk = setOf("$chat@0", "example.removed", "example.keep@0")
        val session = session()
        session.open()
        assertTrue(chat in session.ready().draft!!.selected)
        session.toggle(chat)
        session.toggle("$chat@10")
        session.toggle(push)
        disk = setOf(chat, "$chat@0", "example.keep@0", "example.added@12", "$push@0")
        assertNotNull(session.save())
        assertEquals(setOf("example.keep@0", "example.added@12", "$push@0", "$chat@10"), disk)
    }

    @Test fun failedReadsAndWritesAllowRetryWithoutLosingChanges() = runBlocking {
        val session = session()
        readFails = true
        session.open()
        assertNull(session.ready().draft)
        readFails = false
        session.open()
        session.ready()
        session.toggle(chat)
        val draft = session.ready().draft
        readFails = true
        assertNull(session.save())
        assertTrue(session.ready().saveFailed)
        assertEquals(0, writes)
        readFails = false
        writeFails = true
        assertNull(session.save())
        assertEquals(draft, session.ready().draft)
        assertTrue(session.ready().saveFailed)
        writeFails = false
        disk = setOf("example.late")
        assertNotNull(session.save())
        assertEquals(setOf("example.late", chat), disk)
        assertNull(session.state.value)
    }

    @Test fun onlyValidPackageQueriesCanAddCustomProfiles() = runBlocking {
        val session = session()
        session.open()
        session.ready()
        for (invalid in listOf("", "a..b", "a.b@10", "a b", "a;b", "a.1bad", "a".repeat(256))) {
            session.search(invalid)
            session.ready()
        }
        assertTrue(queries.isEmpty())
        session.search("org.example.my_app2")
        val result = session.ready()
        assertEquals(listOf("org.example.my_app2"), queries)
        assertEquals("org.example.my_app2", result.groups.first().key)
        assertFalse(result.draft!!.dirty)
        session.toggle("org.example.my_app2@10")
        assertNotNull(session.save())
        assertEquals(setOf("org.example.my_app2@10"), disk)
    }

    @Test fun savedProfilesShareOneLookupAndUninstalledEntriesRemainRemovable() = runBlocking {
        val pkg = "example.saved"
        disk = setOf(pkg, "$pkg@10")
        val session = session()
        session.open()
        session.ready()
        session.resolveSaved(pkg)
        session.resolveSaved(pkg)
        assertEquals(listOf(pkg), queries)
        val state = session.ready()
        assertNull(state.candidates[pkg])
        assertEquals(1010125, state.candidates["$pkg@10"]?.uid)
        assertEquals(listOf(pkg, "$pkg@10"), state.groups.first().value)
        session.toggle(pkg)
        assertNotNull(session.save())
        assertEquals(setOf("$pkg@10"), disk)
    }

    @Test fun requeryDropsStaleIdentitiesWithoutSilentlyDiscardingDraft() = runBlocking {
        val pkg = "example.app"
        val session = session()
        session.open()
        session.ready()
        session.search(pkg)
        session.ready()
        session.toggle("$pkg@10")
        found = false
        session.search(pkg)
        val state = session.ready()
        assertNull(state.searched)
        assertTrue(state.missingAdditions)
        assertFalse("$pkg@10" in state.candidates)
        assertTrue(state.groups.any { it.key == pkg })
        assertNull(session.save())
        assertEquals(0, writes)
        session.toggle("$pkg@10")
        assertFalse(session.ready().draft!!.dirty)
    }
}
