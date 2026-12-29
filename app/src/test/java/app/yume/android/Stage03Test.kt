package app.yume.android.data

import java.util.Base64
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class Stage03Test {
    private fun resource(name: String) = javaClass.getResourceAsStream("/$name")!!.use { it.readBytes() }
    private fun xml() = resource("mac.plist").decodeToString()

    @Test fun xmlAndBinaryWithProfile() {
        for (bytes in listOf(resource("mac.plist"), Base64.getMimeDecoder().decode(resource("iphone.b64")))) {
            val plan = BackupFormat.inspect(bytes, "guest")
            assertNull(plan.owner)
            assertEquals(16f, plan.values["reader.font"])
            assertEquals("[\"Тест\"]", plan.values["search.history"])
            assertEquals(listOf("set.unknown"), plan.skipped)
            assertTrue(plan.files.containsKey("avatar.gif"))
            val encoded = BackupFormat.encode("user-1", plan.values) { plan.files.getValue(it) }
            val next = BackupFormat.inspect(encoded, "user-1")
            assertEquals(plan.values, next.values)
            assertArrayEquals(plan.files["avatar.gif"], next.files["avatar.gif"])
            assertThrows(IllegalArgumentException::class.java) { BackupFormat.inspect(encoded, "user-2") }
        }
    }

    @Test fun legacyMissingMediaIsListed() {
        val plan = BackupFormat.inspect(resource("android.plist"), "guest")
        assertTrue("profile.avatar" in plan.skipped)
        assertFalse("profile.avatar.on" in plan.values)
    }

    @Test fun malformedNeverReachesWrite() {
        for (bad in listOf(xml().dropLast(16), xml().replace("<integer>1", "<integer>2"),
            xml().replace("<true/>", "<string>true</string>"), xml().replace("avatar.gif", "../file"),
            xml().replace("<data>", "<data>!"),
            xml().replace("W3siaWQiOjQyfV0=", Base64.getEncoder().encodeToString("[]garbage".toByteArray())),
            xml().replace("R0lGODlh", "AAAAAAAA"),
            xml().replace("<key>version</key>", "<key>app</key>"))) {
            assertTrue(runCatching { BackupFormat.inspect(bad.toByteArray(), "guest") }.isFailure)
        }
        assertThrows(IllegalArgumentException::class.java) { Plist.read(ByteArray(Plist.LIMIT + 1).inputStream()) }
        val truncated = Base64.getMimeDecoder().decode(resource("iphone.b64")).dropLast(2).toByteArray()
        assertTrue(runCatching { BackupFormat.inspect(truncated, "guest") }.isFailure)
    }

    @Test fun failedCommitRestoresCheckpoint() = runBlocking {
        var value = "original"
        val checkpoint = value
        val result = runCatching {
            applyWithRollback({ value = "partial"; error("write failed") }) { value = checkpoint }
        }
        assertTrue(result.isFailure)
        assertEquals("original", value)
    }

    @Test fun sameTitleSeparateOwnersSourcesAndOldSession() {
        val keys = listOf("user-1","user-2","guest").flatMap { owner ->
            listOf(Site.MANGA, Site.HENTAI).map {
                Session.storageName(owner) to Session(owner, it, null).titleKey(42)
            }
        }
        assertEquals(6, keys.distinct().size)
        val old = Session("guest", Site.ANIME, null)
        assertThrows(CancellationException::class.java) { old.checkCurrent() }
    }

    @Test fun retryAfter() {
        assertEquals(9000L, retryMillis("9", 0, 1))
        assertEquals(8000L, retryMillis("Thu, 1 Jan 1970 00:00:09 GMT", 1000, 1))
        assertEquals(1234L, retryMillis("bad", 0, 1234))
    }

    @Test fun foregroundCanRunAlongsideSaturatedBackground() = runBlocking {
        val requests = Requests()
        val release = CompletableDeferred<Unit>()
        var running = 0
        val checks = List(4) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                requests.attempt(true) { running++; release.await(); "done" }
            }
        }
        try {
            assertEquals(2, running)
            assertEquals("reader", withTimeout(1000) { requests.attempt(false) { "reader" } })
        } finally {
            release.complete(Unit)
            checks.joinAll()
        }
    }

    @Test fun oneFlightAndCancellation() = runBlocking {
        val requests = Requests()
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val jobs = List(2) { async(start = CoroutineStart.UNDISPATCHED) {
            requests.run(this@runBlocking, "same") { calls++; gate.await(); "ok" }
        } }
        yield()
        jobs.first().cancelAndJoin()
        gate.complete(Unit)
        assertEquals("ok", jobs.last().await())
        assertEquals(1, calls)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val last = launch {
            requests.run(this@runBlocking, "obsolete") {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        started.await()
        last.cancelAndJoin()
        withTimeout(1000) { stopped.await() }
    }
}
