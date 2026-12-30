package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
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
class Novel09Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val title = Title.fromJson(JSONObject("""{"id":14,"name":"Книга"}"""))!!
    private val ch = Chapter(19, "1", "2", "")
    private val prefix = "Путь через лес. ".repeat(100)
    private val body = prefix + "Маяк " + "Вдали виден берег. ".repeat(100)
    private val at = NovelPosition(1, prefix.length)

    @Before fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        DownloadManager.workScheduler = {}
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("ranobe")
    }

    @Test fun sameFragmentAfterFontMarginsRotationAndIllustration() {
        val blocks = listOf(Block.Heading("Глава"), Block.Para(listOf(Run(prefix), Run(body.drop(prefix.length), true))),
            Block.Image("file:///example"), Block.Quote("Конец"))
        for ((w,h,font) in listOf(Triple(340,600,23f), Triple(600,340,32f), Triple(260,420,18f))) {
            val pages = paginate(blocks, "Вступление", w,h,font,true,0.4f,0,true,true,true)
            val page = pages[pages.pageFor(at)] as NovelPage.Text
            val part = page.parts.single { it.position.block == at.block }
            val offset = part.start + at.offset - part.position.offset
            assertTrue(offset in part.start until part.end)
            assertEquals('М', page.text[offset])
            assertEquals(2, (pages[pages.pageFor(NovelPosition(2, fraction = 0.65f))] as NovelPage.Img).block)
            assertTrue((pages[pages.pageFor(NovelPosition(3))] as NovelPage.Text).text.contains("Конец"))
            for ((i,p) in pages.withIndex()) p.first?.let { assertEquals(i, pages.pageFor(it)) }
        }
    }

    @Test fun perOwnerChapterAndStaleSession() {
        val s = Sessions.current
        at.save(s,14,19)
        NovelPosition(2, fraction = 0.55f).save(s,14,20)
        assertNull(NovelPosition.load(s,15,19))
        Sessions.switch("user-2", null)
        Prefs.selectPlatform("ranobe")
        assertNull(NovelPosition.load(Sessions.current,14,19))
        assertTrue(runCatching { at.save(s,14,19) }.isFailure)
        Sessions.switch("user-1", null)
        assertEquals(at, NovelPosition.load(Sessions.current,14,19))
        assertEquals(NovelPosition(2, fraction = 0.55f), NovelPosition.load(Sessions.current,14,20))
        assertNull(NovelPosition(5).validFor(listOf(Block.Rule)))
        assertEquals(1, NovelPosition(0,2).validFor(listOf(Block.Heading("а😀б")))!!.offset)
    }

    @Test fun preciseBookmarksLegacyAndNotes() {
        val b = Bookmark(titleKey = 14, chapterID = 19, chapterLabel = ch.title, position = 1, isText = true,
            snippet = "Маяк", textOffset = at.offset)
        val old = b.toJson().apply { remove("textOffset") }
        assertEquals(0, Bookmark.from(old)!!.textOffset)
        BookmarkStore.add(b)
        BookmarkStore.setNote(b.id, "Встреча")
        HighlightStore.set(14,19,ch.title,1,body,2,"Свет")
        BookmarkStore.load()
        HighlightStore.load()
        val restored = BookmarkStore.items.single()
        assertEquals("Встреча", restored.note)
        assertEquals(at, NovelPosition(restored.position, restored.textOffset))
        assertEquals("Свет", HighlightStore.block(14,19,1)?.note)
    }

    private fun awaitUi(check: () -> Boolean) {
        compose.waitUntil(15000) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            check()
        }
    }

    private fun openLocal(action: (Session) -> Unit) {
        val session = Sessions.current
        Prefs.selectNovelMode("scroll")
        DownloadManager.enqueue(title,listOf(ch),listOf(ch))
        val task = DownloadManager.find(14,19)!!
        val raw = JSONObject().put("data", JSONObject().put("id",19).put("content","<p>Начало</p><p>$body</p>")).toString()
        runBlocking {
            OfflineFiles(KV.context,task.key).save(raw, emptyList(),Long.MAX_VALUE,{}) { _,_,_ -> error("no network") }
        }
        KV.putString("offline08." + task.key.id, task.copy(phase = Phase.READY).json())
        at.save(session,14,19)
        DownloadManager.init(KV.context)
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    val route = Nav.stack.lastOrNull() as? Route.Novel
                    if (route == null) OfflineLibraryScreen {}
                    else NovelReaderScreen(route) {}
                }
            }
            awaitUi { compose.onAllNodesWithText("Открыть").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Открыть").performClick()
            awaitUi { compose.onAllNodesWithText("Маяк", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(800)
            compose.onNodeWithContentDescription("Добавить закладку").performClick()
            compose.runOnIdle {
                assertTrue((Nav.stack.last() as Route.Novel).localOnly)
                assertEquals(at.offset, BookmarkStore.items.single().textOffset)
                assertTrue(BookmarkStore.items.single().snippet.startsWith("Маяк"))
            }
            action(session)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun openLocalChapterBookmarkAndChangeMode() = openLocal { session ->
            compose.onNodeWithContentDescription("Настройки чтения").performClick()
            compose.mainClock.advanceTimeBy(1000)
            compose.onNodeWithText("А+").performClick()
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Страницы").performScrollTo().performClick()
            awaitUi { compose.onAllNodesWithContentDescription("Маяк", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Прокрутка").performScrollTo().performClick()
            awaitUi { compose.onAllNodesWithText("Маяк", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(500)
            assertEquals(at, NovelPosition.load(session,14,19))
            assertEquals(20f, KV.getFloat("reader.font",0f),0f)
    }

    @Test fun scrollAndReturnToBookmarkInSameChapter() = openLocal { session ->
        compose.onRoot().performTouchInput { swipeUp() }
        compose.mainClock.advanceTimeBy(2000)
        compose.waitForIdle()
        val moved = requireNotNull(NovelPosition.load(session,14,19))
        assertEquals(at.block, moved.block)
        assertTrue("The swipe should advance inside the same paragraph: $moved", moved.offset > at.offset)
        compose.onNodeWithContentDescription("Закладки и заметки").performClick()
        compose.mainClock.advanceTimeBy(1000)
        compose.onNodeWithText(BookmarkStore.items.single().snippet).performClick()
        compose.mainClock.advanceTimeBy(1200)
        compose.waitForIdle()
        assertEquals(at, NovelPosition.load(session,14,19))
        compose.onNodeWithContentDescription("Убрать закладку").assertExists()
    }

    @Test fun contentsKeepOriginalIndicesEvenWithRepeatedImages() {
        val blocks = listOf(Block.Para(listOf(Run("Текст"))), Block.Image("file:///same"),
            Block.Rule, Block.Heading("Остров"), Block.Image("file:///same"))
        assertEquals(listOf(1 to "Иллюстрация 1", 3 to "Остров", 4 to "Иллюстрация 2"), novelContents(blocks))
        assertTrue(novelContents(blocks.take(1)).isEmpty())
    }
}
