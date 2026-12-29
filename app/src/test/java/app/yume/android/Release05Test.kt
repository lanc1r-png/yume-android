package app.yume.android

import app.yume.android.data.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Release05Test {
    private fun title(id: Int) = Title.fromJson(JSONObject().put("id", id))!!

    @Test fun tailChangePartialFailureResumeAndRetry() = runBlocking {
        val list = (1..157).map(::title) + title(157)
        val records = mutableMapOf<Int, ReleaseState>()
        val calls = mutableListOf<Int>()
        var clock = 1000L
        var fail = false
        suspend fun scan() {
            calls.clear()
            ReleaseScan.run(list.filter { (records[it.id] ?: ReleaseState()).due(clock) }, { t ->
                calls.add(t.id)
                if (fail && t.id == 53) error("offline")
                PartSnapshot(if (clock > 1000 && t.id == 157) setOf(11, 23) else setOf(11, 12))
            }) { batch ->
                assertTrue(batch.size <= 4)
                for ((id, value) in batch) {
                    val next = (records[id] ?: ReleaseState()).accept(value, clock)
                    records[id] = ReleaseState.parse(next.json())
                }
            }
        }
        scan()
        assertEquals(157, calls.size)
        assertTrue(records.values.all { it.unread.isEmpty() })
        clock += 1_800_000
        fail = true
        scan()
        assertEquals(157, calls.size)
        assertEquals(setOf(23), records.getValue(157).unread)
        assertEquals(setOf(11, 23), records.getValue(157).current)
        assertEquals(1000L, records.getValue(53).checked)
        assertEquals(setOf(11, 12), records.getValue(53).current)
        scan()
        assertTrue(calls.isEmpty())
        fail = false
        clock += 300_000
        scan()
        assertEquals(listOf(53), calls)
        assertNull(records.getValue(53).failed)
        assertEquals(setOf(23), records.getValue(157).unread)
        // Restart after only the first two batches have been saved.
        records.keys.removeAll { it > 8 }
        scan()
        assertEquals((9..157).toList(), calls)
    }

    @Test fun removedDuplicateAndRestoredIds() {
        val first = ReleaseState().accept(PartSnapshot(setOf(2,3)), 1)
        val second = first.accept(PartSnapshot(setOf(2,4)), 2)
        assertEquals(setOf(4), second.unread)
        assertEquals(setOf(4), second.accept(PartSnapshot(setOf(4,2)), 3).unread)
        val removed = second.accept(PartSnapshot(setOf(2)), 4)
        assertTrue(removed.unread.isEmpty())
        assertTrue(removed.accept(PartSnapshot(setOf(2,3,4)), 5).unread.isEmpty())
        assertEquals(setOf(5), second.copy(unread = emptySet()).accept(PartSnapshot(setOf(2,4,5)), 6).unread)
    }

    @Test fun completePagesAndStrictOwnership() = runBlocking {
        val result = ReleaseScan.collect(Site.ANIME, 8) { page ->
            if (page == 1) JSONObject("""{"data":[{"id":7,"anime_id":8},{"id":7}],"meta":{"has_next_page":true}}""")
            else JSONObject("""{"data":[{"id":7},{"id":"10"}]}""")
        }
        assertEquals(setOf(7,10), result.ids)
        for (bad in listOf("{}", """{"data":[{}]}""", """{"data":[{"id":42,"site_ids":[4]}]}""",
            """{"data":[{"id":42,"manga_id":5}]}""", """{"data":[{"id":42}],"meta":{"has_next_page":true}}""")) {
            assertTrue(runCatching { ReleaseScan.collect(Site.MANGA, 8) { JSONObject(bad) } }.isFailure)
        }
        var committed = false
        val cancelled = runCatching {
            ReleaseScan.run(listOf(title(1)), { throw CancellationException("session") }) { committed = true }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertFalse(committed)
    }
}
