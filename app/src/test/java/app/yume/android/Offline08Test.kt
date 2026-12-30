package app.yume.android

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Offline08Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val book = Title.fromJson(JSONObject("""{"id":12,"name":"Манга","slug_url":"12-book"}"""))!!
    private val ch = Chapter(9, "1", "2", "")
    private val pages = (0..2).map { MangaPage(it, listOf("https://example.invalid/page?id=$it"), 100f, 150f, "p$it") }
    private val png by lazy {
        val data = ByteArrayOutputStream()
        Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, data)
        data.toByteArray()
    }
    private fun files(site: Site = Site.MANGA) = OfflineFiles(KV.context, DownloadKey("user-1", site, 12, 9))
    private fun job() = requireNotNull(DownloadManager.find(12, 9))
    private fun queue() = DownloadManager.enqueue(book, listOf(ch), listOf(ch, ch))
    private suspend fun supply(f: OfflineFiles, name: String, budget: Long) =
        f.receive(name, png.inputStream(), png.size.toLong(), budget) {}

    @Before fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        DownloadManager.workScheduler = {}
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
    }

    @Test fun interruptedQueueRestartsAndHonorsOwnerSourceAndProtection() {
        queue()
        assertEquals(1, DownloadManager.visible.size)
        KV.putString("offline08." + job().key.id, job().copy(phase = Phase.RUNNING).json())
        DownloadManager.init(KV.context)
        assertEquals(Phase.QUEUED, job().phase)
        DownloadManager.pause(job())
        DownloadManager.init(KV.context)
        assertEquals(Phase.PAUSED, job().phase)
        DownloadManager.pin(job())
        DownloadManager.clearVisible()
        assertTrue(job().pinned)
        DownloadManager.pin(job())
        DownloadManager.protect(job().key, true)
        DownloadManager.clearVisible()
        DownloadManager.protect(job().key, false)
        DownloadManager.resume(job())
        assertEquals(Phase.QUEUED, job().phase)
        Prefs.selectPlatform("ranobe")
        assertNull(DownloadManager.find(12, 9))
        queue()
        assertEquals(2, DownloadManager.visible.size)
        Sessions.switch("user-2", null)
        assertTrue(DownloadManager.visible.isEmpty())
        Sessions.switch("user-1", null)
        assertEquals(2, DownloadManager.visible.size)
        assertTrue(runCatching { files(Site.ANIME) }.isFailure)
    }

    @Test fun repairOnlyMissingOrDamagedOriginal() = runBlocking {
        val f = files()
        val attempts = mutableListOf<String>()
        suspend fun save(fail: Boolean) = f.save(null, pages, Long.MAX_VALUE, {}) { url, name, budget ->
            attempts.add(url)
            if (fail && url.endsWith("=1")) error("disconnected")
            supply(f, name, budget)
        }
        assertTrue(runCatching { save(true) }.exceptionOrNull() is PartialDownload)
        assertTrue(runCatching { f.read() }.isFailure)
        attempts.clear()
        val data = save(false)
        assertEquals(pages[1].urls, attempts)
        assertEquals(pages.map { it.postPage }, data.pages.map { it.postPage })
        val first = File(Uri.parse(data.pages.first().urls.single()).path!!)
        assertArrayEquals(png, first.readBytes())
        first.writeBytes(ByteArray(png.size))
        assertTrue(runCatching { f.read() }.isFailure)
        attempts.clear()
        save(false)
        assertEquals(pages.first().urls, attempts)
        assertArrayEquals(png, first.readBytes())
    }

    @Test fun absentSourcePageAndQuotaCannotComplete() = runBlocking {
        val f = files()
        assertTrue(runCatching {
            f.save(null, listOf(pages.first().copy(urls = emptyList())), Long.MAX_VALUE, {}) { _, _, _ -> error("hole") }
        }.exceptionOrNull() is PartialDownload)
        assertTrue(runCatching {
            f.save(null, pages, 1, {}) { _, name, budget -> supply(f, name, budget) }
        }.exceptionOrNull() is SpaceLimit)
        assertTrue(runCatching { f.read() }.isFailure)
        assertEquals(0L, f.bytes())
    }

    @Test fun novelNeedsEveryIllustration() = runBlocking {
        val f = files(Site.RANOBE)
        val raw = """{"data":{"id":9,"content":"<p>Hello</p><img src='https://example.invalid/a'>"}}"""
        assertTrue(runCatching { f.save(raw, emptyList(), Long.MAX_VALUE, {}) { _, _, _ -> error("404") } }
            .exceptionOrNull() is PartialDownload)
        assertTrue(runCatching { f.read() }.isFailure)
        f.save(raw, emptyList(), Long.MAX_VALUE, {}) { _, name, budget -> supply(f, name, budget) }
        assertTrue(f.read().blocks.filterIsInstance<Block.Image>().single().url.startsWith("file:"))
    }

    @Test fun coldLibraryOpensReaderWithoutRemotePages() {
        queue()
        val f = files()
        runBlocking {
            f.save(null, pages.take(1), Long.MAX_VALUE, {}) { _, name, budget -> supply(f, name, budget) }
        }
        KV.putString("offline08." + job().key.id, job().copy(phase = Phase.READY).json())
        DownloadManager.init(KV.context)
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var remote = 0
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    val r = Nav.stack.lastOrNull() as? Route.Reader
                    if (r == null) OfflineLibraryScreen {}
                    else ReaderScreen(r, {}) { _, _, _ -> remote++; error("offline") }
                }
            }
            compose.waitUntil(12000) {
                compose.mainClock.advanceTimeBy(100)
                compose.waitForIdle()
                job().phase == Phase.READY
            }
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Открыть").performClick()
            compose.waitUntil(12000) {
                compose.mainClock.advanceTimeBy(100)
                compose.waitForIdle()
                compose.onAllNodesWithText("1 / 1").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue((Nav.stack.last() as Route.Reader).localOnly)
            assertEquals(0, remote)
            assertFalse(DownloadManager.canRemove(job()))
        } finally { host.pause().stop().destroy() }
    }
}
