package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import kotlinx.coroutines.*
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
class Discussion07Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()

    private fun init(): Discussion {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
        return Discussion(Sessions.current, 42, "chapter", 1)
    }

    private fun item(id: Int, parent: Int? = null) =
        CommentItem(id, "Сообщение $id", "Имя", null, 0, 0, "", "", 0, parent, null)

    @Test fun originalPagesAndPostScopes() {
        val target = init()
        val pages = Api.parsePages(JSONArray("""[{"url":"a"},null,{"url":"b"},{"url":"c","post_page":17}]"""), listOf("https://example.invalid"))
        assertEquals(listOf(1,2,3,17), pages.map { it.postPage })
        val current = target.copy(postPage = pages.last().postPage)
        val q = current.query(2, "chapter", 55, "parent_comment").toMap()
        assertEquals("17", q["post_page"])
        assertEquals("2", q["page"])
        assertEquals("55", q["parent_comment"])
        assertEquals(17, current.body("тест", 55).getInt("post_page"))
        val document = current.document("первая\nвторая", 55, 33, 2)
        assertEquals("первая\nвторая", J.text(document.get("comment")).trim())
        assertEquals(17, document.getInt("post_page"))
        assertEquals(33, document.getInt("root_id"))
        assertEquals(2, document.getInt("comment_level"))
        val whole = target.copy(postPage = null)
        assertFalse(whole.query(1, "chapter", null, "").toMap().containsKey("post_page"))
        assertFalse(whole.body("тест", null).has("post_page"))
        assertNotEquals(whole, Discussion(target.session, 42, "manga"))
        assertTrue(runCatching { Discussion(target.session, 42, "manga", 2) }.isFailure)
        Prefs.selectPlatform("anime")
        val episode = Discussion(Sessions.current, 42, "episode")
        assertFalse("chapter" in episode.types)
        assertNotEquals(episode, Discussion(Sessions.current, 42, "anime"))
    }

    @Test fun emptyMalformedForeignAndNestedResults() {
        val d = init()
        val r = d.parse(JSONObject("""{"data":[{"id":1,"comment":"один","post_page":1,"replies":[{"id":2,"text":"ответ"}]},{"id":2,"comment":"ответ","parent_comment":1}],"meta":{"current_page":1,"last_page":2}}"""), 1, null)
        assertEquals(listOf(1,2), r.items.map { it.id })
        assertEquals(1, r.items.last().parent)
        assertEquals(true, r.hasNext)
        assertTrue(d.parse(JSONObject("""{"data":[]}"""), 1, null).items.isEmpty())
        for (bad in listOf("{}", """{"data":[{"id":1,"post_page":3,"comment":"другое"}]}""",
            """{"data":[{"id":1,"post_id":91,"comment":"другое"}]}""",
            """{"data":[{"id":1,"site_ids":[4],"comment":"другое"}]}""",
            """{"meta":{"current_page":2},"data":[]}""")) {
            assertTrue(runCatching { d.parse(JSONObject(bad), 1, null) }.isFailure)
        }
        val replies = d.parse(JSONArray("""[{"id":3,"parent_id":1,"body":"ответ"},{"id":8,"parent_id":2,"comment":"чужое"}]"""), 1, 1)
        assertEquals(3, replies.items.single().id)
    }

    @Test fun retryRootAndBranchIndependently() = runBlocking {
        val attempts = mutableListOf<Pair<Int?, Int>>()
        val model = CommentsModel(init()) { _, batch, parent ->
            val key = parent to batch
            val fail = batch == 2 && key !in attempts
            attempts.add(key)
            if (fail) error("offline")
            val id = if (parent == null) batch else batch + 10
            Api.CommentsPage(listOf(item(id, parent), item(id, parent)), batch == 1)
        }
        model.open()
        model.open()
        assertEquals(1, attempts.size)
        model.more(1)
        model.more(1)
        model.more()
        assertFalse(model.main.finished)
        assertNotNull(model.main.error)
        assertNotNull(model.branch(1)!!.error)
        assertEquals(2, model.rows.size)
        model.more()
        model.more(1)
        assertTrue(model.main.finished)
        assertNull(model.main.error)
        assertEquals(listOf(1,1,2,2,2,2), attempts.map { it.second })
        assertEquals(2, model.threads()[1]!!.size)
        assertEquals(2, model.roots(model.threads()).size)
        val cache = DiscussionCache()
        val source = cache.get(model.target, Api::comments)
        source.savePosition(CommentSort.NEW, 4, 10)
        source.draft = "мой текст"
        assertSame(source, cache.get(model.target, Api::comments))
        assertEquals(4 to 10, source.position(CommentSort.NEW))
        assertEquals(0 to 0, source.position(CommentSort.POPULAR))
        assertEquals("", cache.get(model.target.copy(postPage = null), Api::comments).draft)
    }

    @Test fun latePageAndOldOwnerCannotCommit() = runBlocking {
        val target = init()
        val latch = CompletableDeferred<Unit>()
        val model = CommentsModel(target) { _, _, _ ->
            latch.await()
            Api.CommentsPage(listOf(item(23)), false)
        }
        val old = launch(start = CoroutineStart.UNDISPATCHED) { model.open() }
        model.detach()
        latch.complete(Unit)
        old.join()
        assertTrue(model.rows.isEmpty())
        val late = CommentsModel(target) { _, _, _ ->
            Sessions.switch("user-2", null)
            Api.CommentsPage(listOf(item(7)), false)
        }
        assertTrue(runCatching { late.open() }.exceptionOrNull() is CancellationException)
        assertTrue(late.rows.isEmpty())
    }

    @Test fun chapterChangeCancelsReplyAndKeepsExpansion() {
        init()
        val chapter = kotlinx.coroutines.flow.MutableStateFlow(42)
        var rendered = 0
        var cancelled = false
        var requests = 0
        val loader: CommentLoader = { target, _, parent ->
            when {
                target.postId == 43 -> Api.CommentsPage(listOf(item(90)), false)
                parent == null -> Api.CommentsPage(listOf(item(1).copy(replyCount = 2)), false)
                ++requests == 1 -> try { awaitCancellation() } finally { cancelled = true }
                else -> Api.CommentsPage(listOf(item(2,1), item(2,1), item(3,1)), false)
            }
        }
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalCommentLoader provides loader) {
                        val id = chapter.collectAsState().value
                        androidx.compose.runtime.SideEffect { rendered = id }
                        CommentsSheet("Глава $id", id, "chapter", true) {}
                    }
                }
            }
            fun settle() {
                compose.mainClock.advanceTimeBy(600)
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
            }
            fun changeChapter(id: Int) {
                compose.runOnUiThread { chapter.value = id }
                compose.waitUntil(5000) {
                    compose.mainClock.advanceTimeBy(100)
                    compose.waitForIdle()
                    rendered == id && compose.onAllNodesWithText("Глава $id").fetchSemanticsNodes().isNotEmpty()
                }
                settle()
            }
            settle()
            compose.onNodeWithText("Ответы (2)").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onNodeWithText("Скрыть ответы").assertExists()
            changeChapter(43)
            assertTrue(cancelled)
            compose.onNodeWithText("Сообщение 90").assertExists()
            compose.onNodeWithText("Сообщение 1").assertDoesNotExist()
            changeChapter(42)
            compose.onNodeWithText("Сообщение 90").assertDoesNotExist()
            compose.onNodeWithText("Скрыть ответы").assertExists()
            compose.onNodeWithText("Ещё ответы").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            compose.onAllNodesWithText("Сообщение 2").assertCountEquals(1)
            assertEquals(2, requests)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun readerSwitchCancelRetryAndReturn() {
        init()
        val book = Title.fromJson(JSONObject("""{"id":4,"name":"Манга","slug_url":"4-book"}"""))!!
        val route = Route.Reader(book, listOf(Chapter(42,"1","1","")), 0)
        val history = mutableListOf<Pair<Int?,Int>>()
        var cancelled = false
        val loader: CommentLoader = { target, batch, _ ->
            val id = target.postPage
            history.add(id to batch)
            when {
                id == 1 -> try { awaitCancellation() } finally { cancelled = true }
                id == null -> Api.CommentsPage(emptyList(), false)
                batch == 1 -> Api.CommentsPage(listOf(item(3)), true)
                history.count { it == (id to 2) } == 1 -> error("offline")
                else -> Api.CommentsPage(listOf(item(3),item(4),item(4)), false)
            }
        }
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalCommentLoader provides loader) {
                        ReaderScreen(route, {}) { _, _, _ -> listOf(
                            MangaPage(0, emptyList(), 0f, 0f),
                            MangaPage(1, emptyList(), 0f, 0f, postPage = 3))
                        }
                    }
                }
            }
            fun settle() {
                compose.mainClock.advanceTimeBy(600)
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
            }
            fun tap(text: String) {
                compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
                settle()
            }
            settle()
            assertTrue(history.isEmpty())
            compose.onNodeWithText("Комментарии").performClick()
            settle()
            assertEquals(1, history.size)
            tap("Далее")
            assertTrue(cancelled)
            compose.onNodeWithText("Страница 3").assertExists()
            tap("Ещё комментарии")
            compose.onNodeWithText("Сообщение 3").assertExists()
            tap("Повторить загрузку продолжения")
            compose.onAllNodesWithText("Сообщение 4").assertCountEquals(1)
            tap("Вся глава")
            compose.onNodeWithText("Комментариев пока нет").assertExists()
            tap("Эта страница")
            compose.onNodeWithText("Сообщение 4").assertExists()
            assertEquals(listOf(1 to 1, 3 to 1, 3 to 2, 3 to 2, null to 1), history)
        } finally { host.pause().stop().destroy() }
    }
}
