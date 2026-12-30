package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.FavoritesScreen
import app.yume.android.ui.LibraryScreen
import kotlinx.coroutines.runBlocking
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
class Library05Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()

    private fun title(id: Int) = Title.fromJson(JSONObject().put("id", id).put("name", "Книга $id"))!!
    private fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
        FavoritesStore.toggle(title(1))
        FavoritesStore.toggle(title(2))
        for (id in 1..2) KV.putString("updates.ids.v1.manga.$id", ReleaseState(checked = System.currentTimeMillis()).json())
        FavUpdater.reset()
    }

    @Test fun scopedRulesSearchAndBackup() {
        init()
        val session = Sessions.current
        val rule = Rule(ListStatus.ACTIVE, "Лето", 7, true)
        val initial = Shelves(rules = mapOf("Отдых" to rule)).edit(setOf(1,2)) {
            it.copy(score = 8, folders = setOf("Мои"), tags = setOf("лето"), follow = true)
        }
        val data = initial.edit(setOf(2)) { it.copy(score = 6) }
        Shelves.save(session, data)
        assertEquals(data, Shelves.read(Site.MANGA))
        assertTrue(rule.matches(data[1], ListStatus.ACTIVE, true))
        assertFalse(rule.matches(data[1], ListStatus.ACTIVE, false))
        assertFalse(rule.matches(data[1], ListStatus.DONE, true))
        assertFalse(rule.matches(data[2], ListStatus.ACTIVE, true))
        assertEquals(2, LibrarySearch.snapshot(session).count { "#лето" in it.annotation })
        assertTrue(runCatching { Shelves.decode(JSONObject(data.encode().replace("\"score\":8", "\"score\":12"))) }.isFailure)
        Prefs.selectPlatform("hentai")
        assertEquals(Shelves(), Shelves.read(Site.HENTAI))
        assertTrue(runCatching { Shelves.save(session, Shelves()) }.isFailure)
        Shelves.save(Sessions.current, data)
        val backup = BackupFormat.encode("user-1", KV.all()) { error("file") }
        val keys = BackupFormat.inspect(backup, "user-1").values.keys
        assertTrue(Shelves.key(Site.MANGA) in keys)
        assertFalse(Shelves.key(Site.HENTAI) in keys)
        Sessions.switch("user-2", null)
        Prefs.selectPlatform("manga")
        assertEquals(Shelves(), Shelves.read(Site.MANGA))
    }

    @Test fun rankingFeedbackAndPrivateSource() {
        val books = (1..3).map { title(it).copy(genres = listOf(NamedItem(null,
            if (it == 2) "Драма" else "Спорт", null, null))) }
        val all = books + books
        fun picks(s: Shelves) = suggest(Site.MANGA, s, books.take(1), all)
        val saved = Shelves()
        assertEquals(listOf(3,2), picks(saved).map { it.title.id })
        assertTrue(picks(saved).first().reason.contains("Спорт"))
        assertEquals(2, picks(saved.edit(setOf(2)) { it.copy(vote = 1) }).first().title.id)
        assertEquals(2, picks(saved.edit(setOf(3)) { it.copy(vote = -1) }).single().title.id)
        assertTrue(suggest(Site.HENTAI, saved, emptyList(), all).isEmpty())
    }

    @Test fun calendarSeparatesAirTimeFromTranslation() = runBlocking {
        val row = JSONObject("""{"id":1,"anime_id":9,"number":"7","created_at":"2024-01-01T00:00:00Z","air_at":"2099-01-01T00:00:00Z","players":[]}""")
        val snapshot = ReleaseScan.collect(Site.ANIME, 9) { JSONObject().put("data", org.json.JSONArray().put(row)) }
        val record = ReleaseState().accept(snapshot, 1)
        assertEquals(record, ReleaseState.parse(record.json()))
        assertTrue(record.events.single().scheduled)
        assertTrue(record.current.isEmpty())
        assertNull(CalendarEntry.translation(row, 9, 1))
        row.getJSONArray("players").put(JSONObject("""{"translation_type":{"label":"Субтитры"}}"""))
        assertEquals("Субтитры", CalendarEntry.translation(row, 9, 1))
        assertTrue(runCatching { CalendarEntry.translation(row, 8, 1) }.isFailure)
        assertNull(CalendarEntry.from(Site.HENTAI, 1, row, Long.MAX_VALUE))
        assertFalse(CalendarEntry.from(Site.MANGA, 1, row, Long.MAX_VALUE)!!.scheduled)
        assertNull(CalendarEntry.from(Site.RANOBE, 1, row, 1))
    }

    @Test fun homeFeedbackAndCalendarSubscription() {
        init()
        val home = app.yume.android.ui.HomeModel
        home.loading = true
        home.fresh = listOf(title(3))
        val now = System.currentTimeMillis()
        val event = CalendarEntry(8, now, "8", false)
        KV.putString("updates.ids.v1.manga.1", ReleaseState(current = setOf(8), checked = now, events = listOf(event)).json())
        FavUpdater.reset()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    val page = Nav.stack.lastOrNull() as? Route.Library
                    if (page == null) app.yume.android.ui.HomeScreen() else LibraryScreen(page.page)
                }
            }
            fun tap(label: String) {
                compose.mainClock.advanceTimeBy(500)
                compose.onNodeWithText(label).performClick()
            }
            tap("Для вас")
            tap("Не интересно")
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Книга 3").assertDoesNotExist()
            tap("Вернуть скрытые")
            tap("Нравится")
            compose.runOnIdle {
                assertEquals(1, Shelves.read(Site.MANGA)[3].vote)
                Nav.pop()
            }
            tap("Календарь")
            tap("Подписаться")
            tap("Подписки")
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Книга 1").assertExists()
            compose.runOnIdle {
                assertTrue(Shelves.read(Site.MANGA)[1].follow)
                assertFalse(Shelves.read(Site.MANGA)[2].follow)
            }
        } finally {
            host.pause().stop().destroy()
            home.reset()
        }
    }

    @Test fun favoritesToBulkCollection() {
        init()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    val page = Nav.stack.lastOrNull() as? Route.Library
                    if (page == null) FavoritesScreen() else LibraryScreen(page.page)
                }
            }
            fun tap(label: String) {
                compose.mainClock.advanceTimeBy(500)
                compose.onNodeWithText(label).performClick()
            }
            tap("Коллекции")
            tap("Выбрать все")
            tap("Изменить · 2")
            compose.mainClock.advanceTimeBy(500)
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("В дорогу")
            tap("Сохранить")
            compose.mainClock.advanceTimeBy(500)
            val chip = hasText("В дорогу") and SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.Selected)
            compose.onNode(chip).performClick()
            compose.mainClock.advanceTimeBy(500)
            compose.onNode(chip).assertIsSelected()
            compose.runOnIdle {
                val data = Shelves.read(Site.MANGA)
                assertEquals(setOf("В дорогу"), data[1].folders)
                assertEquals(data[1], data[2])
                assertEquals(2, FavoritesStore.items.size)
            }
        } finally { host.pause().stop().destroy() }
    }
}
