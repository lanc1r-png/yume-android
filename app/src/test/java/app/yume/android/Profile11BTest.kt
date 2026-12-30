package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class Profile11BTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun title(id: Int, name: String) = Title.fromJson(JSONObject().put("id", id).put("name", name))!!
    private val manga = title(42, "Север")

    @Before fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
    }

    @Test fun hideIsReversibleAndScoped() {
        val old = Sessions.current
        LibrarySearch.save(old, manga, "#snow")
        ProfilePrivacy.hide(old, manga)
        ProfilePrivacy.set(old, Section.GENRES, false)
        assertTrue(LibrarySearch.snapshot(old).isEmpty())
        Prefs.selectPlatform("ranobe")
        LibrarySearch.save(Sessions.current, title(42,"Юг"), "#snow")
        assertEquals("Юг", LibrarySearch.snapshot(Sessions.current).single().title.name)
        Sessions.switch("user-2", null)
        assertTrue(ProfilePrivacy.state.hidden.isEmpty())
        assertTrue(ProfilePrivacy.state.show(Section.GENRES))
        assertTrue(runCatching { ProfilePrivacy.hide(old, manga) }.isFailure)
        Sessions.switch("user-1", null)
        assertFalse(ProfilePrivacy.state.show(Section.GENRES))
        assertFalse(ProfilePrivacy.state.allows(Site.MANGA,42))
        Prefs.selectPlatform("manga")
        ProfilePrivacy.restore(Sessions.current,"manga.42")
        assertEquals(2, LibrarySearch.snapshot(Sessions.current).size)
    }

    @Test fun distinctPartsPerDayAndSource() {
        repeat(2) { ActivityStore.record(manga,5,"Глава 5") }
        ActivityStore.record(title(43,"Восток"),5,"Глава 5")
        ProfilePrivacy.hide(Sessions.current,manga)
        assertEquals(1,ActivityStore.days().values.single().manga)
        Prefs.selectPlatform("ranobe")
        ActivityStore.record(title(42,"Юг"),5,"Том 1")
        Prefs.selectPlatform("hentai")
        ActivityStore.record(title(42,"Приватный"),5,"Глава 5")
        val day = ActivityStore.days().values.single()
        assertEquals(2,day.total)
        assertEquals(1,day.novels)
        assertEquals(setOf("Восток · Глава 5","Юг · Том 1"),day.parts.toSet())
        ProfilePrivacy.set(Sessions.current,Section.HISTORY,false)
        assertTrue(ActivityStore.days().values.single().parts.isEmpty())
        Sessions.switch("guest",null)
        assertTrue(ActivityStore.days().isEmpty())
    }

    @Test fun homeClearsOnlyVisibleHistory() {
        val history = HistoryStore.forSite(Site.MANGA)
        history.record(manga,1,"Глава 1")
        history.record(title(43,"Восток"),2,"Глава 2")
        ProfilePrivacy.hide(Sessions.current,manga)
        history.clearVisible(Site.MANGA)
        Sessions.switch("user-1",null)
        assertEquals(42,history.items.single().title.id)
        assertTrue(LibrarySearch.snapshot(Sessions.current).isEmpty())
        ProfilePrivacy.restore(Sessions.current,"manga.42")
        assertEquals(42,LibrarySearch.snapshot(Sessions.current).single().title.id)
    }

    @Test fun legacyDaysAndMonthBoundary() {
        val raw = """{"2024-02-29":{"seen":["manga:manga:1","manga:manga:1","hentai:manga:3"]},"2024-03-01":{"seen":["anime:episodes:7"]}}"""
        KV.putString("activity.v1",raw)
        ActivityStore.invalidate()
        val days = ActivityStore.days()
        assertEquals(2,days.values.sumOf { it.total })
        assertEquals(2,ActivityStore.streak(days,LocalDate.parse("2024-03-02")))
        assertEquals(0,ActivityStore.streak(days,LocalDate.parse("2024-03-03")))
        ProfilePrivacy.hide(Sessions.current,manga)
        assertEquals(setOf("2024-03-01"),ActivityStore.days().keys)
        assertEquals(raw,KV.getString("activity.v1",null))
    }

    @Test fun shareFiltersWithoutChangingLocalData() {
        val key = "favorites.manga.v1"
        KV.putString(key,JSONArray(listOf(manga.toJson(),title(43,"Восток").toJson())).toString())
        KV.putString("favorites.hentai.v1",JSONArray(listOf(title(43,"Приватный").toJson())).toString())
        KV.putString("read.v1","""{"-42":[5],"-500000043":[1],"42":[8]}""")
        ActivityStore.record(manga,5,"Глава 5")
        LibrarySearch.save(Sessions.current,manga,"#snow")
        ProfilePrivacy.hide(Sessions.current,manga)
        val file = runBlocking { Backup.share(KV.context) }
        val shared = BackupFormat.inspect(file.readBytes(),"user-1").values
        assertEquals("Восток",JSONArray(shared[key] as String).getJSONObject(0).getString("name"))
        assertEquals(setOf("42"),JSONObject(shared["read.v1"] as String).keys().asSequence().toSet())
        assertFalse(shared.toString().contains("Север"))
        assertFalse(shared.toString().contains("Приватный"))
        assertFalse(shared.containsKey(LibrarySearch.annotationKey(Site.MANGA,42)))
        val local = BackupFormat.encode("user-1",KV.all()) { error("no files") }
        val original = BackupFormat.inspect(local,"user-1").values
        assertEquals(2,JSONArray(original[key] as String).length())
        assertTrue(original.containsKey("favorites.hentai.v1"))
    }

    @Test fun mediaSurviveHidingAndAccountSwitch() {
        val avatar = ProfileMedia("face.gif","gif",1.0,2.0)
        val banner = ProfileMedia("banner.mp4","video",2.0)
        for (media in listOf(avatar,banner)) {
            ProfileLook.file(media).writeText("GIF89a-test")
            ProfileLook.set(media == banner,media)
        }
        ProfilePrivacy.set(Sessions.current,Section.MEDIA,false)
        val share = runBlocking { Backup.share(KV.context) }
        assertTrue(BackupFormat.inspect(share.readBytes(),"user-1").files.isEmpty())
        Sessions.switch("user-2",null)
        assertNull(ProfileLook.activeAvatar)
        assertNull(ProfileLook.activeHeader)
        Sessions.switch("user-1",null)
        assertEquals(avatar,ProfileLook.activeAvatar)
        assertEquals(banner,ProfileLook.activeHeader)
        assertEquals("GIF89a-test",ProfileLook.file(banner).readText())
    }

    @Test fun openCalendarFromProfileAndChangeMonth() {
        ActivityStore.record(manga,5,"Глава 5")
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            fun settle() {
                repeat(2) {
                    compose.mainClock.advanceTimeBy(600)
                    compose.waitForIdle()
                }
            }
            host.get().setContent {
                MaterialTheme {
                    if (Nav.stack.lastOrNull() is Route.Stats) StatsScreen { Nav.pop() }
                    else ProfileScreen()
                }
            }
            settle()
            compose.onNodeWithText("Моя активность").performClick()
            settle()
            assertTrue(Nav.stack.lastOrNull() is Route.Stats)
            compose.onNodeWithText("Север · Глава 5").assertExists()
            compose.onNodeWithContentDescription("Предыдущий месяц").performClick()
            settle()
            compose.onNodeWithText("Север · Глава 5").assertDoesNotExist()
            val previous = LocalDate.now().withDayOfMonth(1).minusMonths(1)
            compose.onNodeWithContentDescription("$previous · 0").assertExists()
        } finally { host.pause().stop().destroy() }
    }
}
