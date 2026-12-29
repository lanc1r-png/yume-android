package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.FavoritesScreen
import app.yume.android.ui.NewInFavoritesScreen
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
class Updates05Test {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun quietFavoritesOpenAndAcknowledge() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
        val t = Title.fromJson(JSONObject().put("id", 42).put("name", "История"))!!
        FavoritesStore.toggle(t)
        val now = System.currentTimeMillis()
        val record = ReleaseState().accept(PartSnapshot(setOf(1)), now).accept(PartSnapshot(setOf(1,3)), now)
        KV.putString("updates.ids.v1.manga.42", record.json())
        FavUpdater.reset()
        Prefs.selectPlatform("hentai")
        assertEquals(0, FavMetaStore.newCount(t))
        Sessions.switch("user-2", null)
        Prefs.selectPlatform("manga")
        assertEquals(0, FavMetaStore.newCount(t))
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
        assertEquals(1, FavMetaStore.newCount(t))
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            host.get().setContent {
                MaterialTheme {
                    if (Nav.stack.lastOrNull() is Route.NewInFavorites) NewInFavoritesScreen(onClose = Nav::pop)
                    else FavoritesScreen()
                }
            }
            compose.onNodeWithText("+1").assertDoesNotExist()
            compose.onNodeWithText("Обновления").performClick()
            compose.onNodeWithText("Отметить всё просмотренным").performClick()
            compose.runOnIdle {
                FavUpdater.reset()
                assertEquals(0, FavMetaStore.newCount(t))
                assertEquals(setOf(1,3), FavUpdater.state(t).current)
                assertFalse(FavUpdater.checking)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }
}
