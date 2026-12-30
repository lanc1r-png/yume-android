package app.yume.android

import android.app.Application
import coil3.asImage
import coil3.memory.MemoryCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class Reader06Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()

    private val book = Title.fromJson(JSONObject("""{"id":12,"name":"Манга","slug_url":"12-book"}"""))!!
    private val ch = Chapter(9, "1", "2", "")
    private val pages = (0..2).map { MangaPage(it, listOf("https://example.invalid/$it"), 100f, 150f, "p$it") }

    private fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
    }

    @Test fun holesStableIdsAndWidth() {
        val raw = JSONArray("""[{"page":1,"url":"//manga/a"},null,{"page":3},{"page":5,"id":"large-id","url":"//manga/c"}]""")
        val parsed = Api.parsePages(raw, listOf("https://example.invalid"))
        assertEquals((0..4).toList(), parsed.map { it.id })
        assertTrue(parsed.slice(1..3).all { it.urls.isEmpty() })
        val saved = PageAnchor.at(parsed.last(), 3750, 10000)
        assertEquals(7500, saved.pixels(20000))
        assertEquals(0, saved.locate(parsed.reversed()))
        assertNull(saved.locate(parsed.dropLast(1)))
        assertEquals(saved, PageAnchor.parse(JSONObject(saved.json().toString())))
        assertEquals(1, PageAnchor(1, null, 0f).locate(parsed))
        val bookmark = Bookmark(titleKey = -12, chapterID = 9, chapterLabel = "2", position = 4, isText = false,
            snippet = "", pageId = saved.stable, fraction = saved.fraction)
        assertEquals(bookmark, Bookmark.from(bookmark.toJson()))
        assertEquals(listOf(listOf(0,1), listOf(2)), ReaderEngine.spreads(pages, true))
    }

    @Test fun progressNeedsDisplayedPixelsAndCompletion() {
        init()
        val s = Sessions.current
        val v = ReaderVisit(s, book, ch, pages, null)
        ReadStore.mark(book.readKey, 8)
        v.ready[1] = "prefetched"
        v.display(0, 0f, false)
        assertEquals(8, Parts.saved(s.site, book))
        v.ready[0] = "ok"
        v.display(0, .625f, false)
        assertEquals(9, Parts.saved(s.site, book))
        assertFalse(ReadStore.isRead(book.readKey, 9))
        assertTrue(ActivityStore.days().isEmpty())
        v.failed[1] = true
        v.ready.remove(1)
        v.display(1, 0f, true)
        v.flush()
        assertEquals(.625f, ReaderEngine.load(s, 12, 9)!!.fraction)
        v.ready[2] = "ok"
        v.display(2, 0f, true)
        assertFalse(ReadStore.isRead(book.readKey, 9))
        assertTrue(ActivityStore.days().isEmpty())
        v.failed.clear()
        v.ready[1] = "ok"
        v.display(1, 0f, false)
        v.display(2, 0f, true)
        assertTrue(ReadStore.isRead(book.readKey, 9))
        assertEquals(1, ActivityStore.days().values.single().manga)
        KV.putString("updates.ids.v1.manga.12", ReleaseState(current = setOf(9,10), checked = 100L).json())
        FavUpdater.reset()
        assertEquals(1, ReadStore.completedCount(book))
        val plan = BackupFormat.inspect(BackupFormat.encode(s.owner, KV.all()) { error("file") }, s.owner)
        assertTrue(ReaderEngine.key(s.site, 12, 9) in plan.values)
        Prefs.selectPlatform("hentai")
        assertNull(ReaderEngine.load(Sessions.current, 12, 9))
        Sessions.switch("user-2", null)
        Prefs.selectPlatform("manga")
        v.display(2, .2f, true)
        v.flush()
        assertNull(ReaderEngine.load(Sessions.current, 12, 9))
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
        assertEquals(2, ReaderEngine.load(Sessions.current,12,9)!!.slot)
    }

    @Test fun reopenAfterStopRetainsCoverageAndDoesNotHideNewPages() {
        init()
        val s = Sessions.current
        val first = ReaderVisit(s, book, ch, pages, null)
        first.ready[0] = "ok"
        first.display(0, .48f, false)
        first.ready[1] = "ok"
        first.display(1, .72f, false)
        first.flush()
        Sessions.switch("user-1", null)
        val current = Sessions.current
        val anchor = ReaderEngine.load(current, book.id, ch.id)!!
        val expanded = listOf(MangaPage(0, listOf("new"), 100f, 120f, "new")) +
            pages.map { it.copy(id = it.id + 1) }
        val resumed = ReaderVisit(current, book, ch, expanded, anchor)
        assertEquals(2, resumed.start)
        assertEquals(7200, anchor.pixels(10000))
        assertEquals(setOf(1,2), resumed.viewed.keys.toSet())
        resumed.ready[3] = "ok"
        resumed.display(3, 0f, true)
        assertFalse(ReadStore.isRead(book.readKey, ch.id))
        assertFalse(resumed.complete)
    }

    @Test fun displayedDrawableThroughReader() {
        init()
        val url = "android.resource://android/" + android.R.drawable.ic_menu_gallery
        val cache = requireNotNull(coil3.SingletonImageLoader.get(KV.context).memoryCache)
        val bitmap = android.graphics.Bitmap.createBitmap(300, 450, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        cache[MemoryCache.Key("reader/user-1/manga/" + url)] = MemoryCache.Value(bitmap.asImage())
        val route = Parts.route(Site.MANGA, book, listOf(ch), emptyList(), ch.id) as Route.Reader
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    ReaderScreen(route, {}) { _, _, _ ->
                        listOf(MangaPage(0, listOf(url),
                            100f, 150f, "real"))
                    }
                }
            }
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            compose.waitUntil(12000) {
                compose.mainClock.advanceTimeBy(100)
                compose.waitForIdle()
                ReadStore.isRead(book.readKey, ch.id)
            }
            compose.onNodeWithContentDescription("Страница 1").assertExists()
            compose.onNodeWithContentDescription("Режим чтения").performClick()
            compose.mainClock.advanceTimeBy(700)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(700)
            compose.onNodeWithText("Добавить закладку").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Снять").assertExists()
            compose.runOnIdle {
                BookmarkStore.load()
                assertEquals("real", BookmarkStore.forTitle(book.readKey).single().pageId)
                assertEquals("real", ReaderEngine.load(Sessions.current, book.id, ch.id)!!.stable)
                assertEquals(ch.id, HistoryStore.items.first().chapterId)
            }
        } finally { host.pause().stop().destroy() }
    }

    @Test fun turnContinuityAt60And120Hz() {
        for (hz in listOf(60,120)) {
            val frames = hz / 2
            for (frame in 1..frames) {
                val t = frame.toFloat() / frames
                val xs = (0..18).map { leafX(it / 18f, t) }
                assertTrue(xs.zipWithNext().all { (a,b) -> b >= a })
                for (i in xs.indices) assertTrue(kotlin.math.abs(xs[i] - leafX(i/18f, (frame-1f)/frames)) < .05f)
            }
        }
        assertNotEquals(.25f, leafX(.5f, .5f))
    }

    @Test fun reader404RetryDoesNotReplacePreviousChapter() {
        init()
        ReadStore.mark(book.readKey, 8)
        HistoryStore.recordChapter(book, 8, "Глава 1")
        val route = Parts.route(Site.MANGA, book, listOf(ch), emptyList(), 9) as Route.Reader
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var calls = 0
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    ReaderScreen(route, {}) { _, _, _ ->
                        calls++
                        if (calls == 1) throw ApiException(404, "missing")
                        listOf(MangaPage(0, emptyList(), 0f, 0f))
                    }
                }
            }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("Повторить").performClick()
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("Страница 1 отсутствует на сайте").assertExists()
            compose.runOnIdle {
                assertEquals(2, calls)
                assertEquals(8, Parts.saved(Site.MANGA, book))
                assertEquals(8, HistoryStore.items.first().chapterId)
                assertFalse(ReadStore.isRead(book.readKey, 9))
            }
        } finally { host.pause().stop().destroy() }
    }
}
