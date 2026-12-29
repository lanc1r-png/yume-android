package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Catalog04Test {
    @get:Rule val compose = createEmptyComposeRule()

    private fun title(name: String) = Title.fromJson(JSONObject().put("id", 42).put("name", name))!!

    private fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
    }

    @Test fun preferencesAndNotesStayScoped() {
        init()
        val filter = CatalogFilter(sort = Sort.NAME, from = 1999, to = 2005, genres = setOf(7))
        CatalogModel.applyFilter(filter)
        LibrarySearch.save(Sessions.current, title("Манга"), "#лето")
        Prefs.selectPlatform("hentai")
        assertEquals(CatalogFilter(), CatalogModel.applied)
        LibrarySearch.save(Sessions.current, title("Закрытый"), "#лето")
        SearchHistory.add("личное")
        assertEquals("Закрытый", LibrarySearch.snapshot(Sessions.current).single().title.name)
        Prefs.selectPlatform("manga")
        assertTrue(SearchHistory.items.isEmpty())
        assertEquals(filter, CatalogModel.applied)
        assertEquals("Манга", LibrarySearch.snapshot(Sessions.current).single().title.name)
        BookmarkStore.add(Bookmark(titleKey = 101, chapterID = 2, chapterLabel = "Глава", position = 3, isText = true, snippet = "Пример", note = "Заметка"))
        val orphan = LibrarySearch.snapshot(Sessions.current).single { it.title.id == 101 }
        assertEquals(Site.RANOBE, orphan.site)
        assertTrue(orphan.annotation.contains("Заметка"))
        val encoded = BackupFormat.encode("user-1", KV.all()) { error("unexpected file") }
        val plan = BackupFormat.inspect(encoded, "user-1")
        assertTrue(LibrarySearch.annotationKey(Site.MANGA, 42) in plan.values)
        Sessions.switch("user-2", null)
        Prefs.selectPlatform("manga")
        assertTrue(LibrarySearch.snapshot(Sessions.current).isEmpty())
        assertEquals(CatalogFilter(), CatalogModel.applied)
    }

    @Test fun searchPersonalTagAndContinueViaCatalog() {
        init()
        val manga = title("Летняя история")
        LibrarySearch.save(Sessions.current, manga, "#каникулы")
        ReadStore.mark(manga.readKey, 81)
        CatalogModel.mode = SearchMode.NOTES
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            host.get().setContent { MaterialTheme { CatalogScreen() } }
            compose.onNode(hasSetTextAction()).performTextInput("каникулы")
            compose.waitUntil(8000) {
                compose.onAllNodesWithText("Летняя история").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Продолжить").performClick()
            compose.runOnIdle {
                assertEquals(81, (Nav.stack.last() as Route.Detail).resumeId)
                assertEquals("каникулы", CatalogModel.query)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }
}
