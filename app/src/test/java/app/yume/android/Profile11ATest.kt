package app.yume.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.FriendsScreen
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class Profile11ATest {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val profile = """{"data":{"id":1,"username":"Первый","level":7}}"""
    private val list = """[{"id":10,"username":"Сохранённый","online":false}]"""
    private val other = """[{"id":11,"username":"Обновлённый","online":false}]"""

    @Before fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1","fixture")
    }

    private suspend fun seed() {
        AuthStore.refreshUser { if (it == "/auth/me") profile else "{}" }
        FriendsModel.load(1) { _, q -> if (q.toMap()["page"] == "2") "[]" else list }
    }

    @Test fun cachedOnlyForConfirmedOwnerAndRejectMismatch() = runBlocking {
        seed()
        Sessions.switch("user-2","fixture")
        assertNull(AuthStore.user)
        assertTrue(FriendsModel.friends.isEmpty())
        AuthStore.refreshUser { profile }
        assertEquals("user-2",Sessions.current.owner)
        assertNull(AuthStore.user)
        Sessions.switch("guest",null)
        assertNull(AuthStore.user)
        assertTrue(FriendsModel.friends.isEmpty())
        Sessions.switch("user-1","fixture")
        assertFalse(AuthStore.confirmed)
        AuthStore.refreshUser { throw IOException() }
        assertEquals("Первый", AuthStore.user?.username)
        assertEquals(7, AuthStore.user?.level)
        assertEquals(10, FriendsModel.friends.single().id)
    }

    @Test fun lateCoverAndListCannotPublishAfterSwitch() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val cover = launch(start = CoroutineStart.UNDISPATCHED) {
            AuthStore.refreshUser {
                if (it == "/auth/me") profile else {
                    gate.await()
                    """{"id":1,"cover":"https://example.invalid/old"}"""
                }
            }
        }
        val friends = launch(start = CoroutineStart.UNDISPATCHED) {
            FriendsModel.load(1) { _, _ -> gate.await(); list }
        }
        assertTrue(FriendsModel.loading)
        Sessions.switch("user-2","fixture")
        AuthStore.refreshUser { if (it == "/auth/me") """{"id":2,"username":"Второй"}""" else "{}" }
        gate.complete(Unit)
        joinAll(cover,friends)
        assertTrue(cover.isCancelled && friends.isCancelled)
        assertEquals("Второй",AuthStore.user?.username)
        assertNull(AuthStore.user?.cover)
        assertFalse(FriendsModel.loading)
        assertTrue(FriendsModel.friends.isEmpty())
    }

    @Test fun newerRefreshWinsAndPartialListDoesNotReplaceDiskCache() = runBlocking {
        seed()
        val gate = CompletableDeferred<Unit>()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            AuthStore.refreshUser { gate.await(); profile }
        }
        AuthStore.refreshUser { if (it == "/auth/me") profile.replace("Первый","Новый") else "{}" }
        gate.complete(Unit)
        old.join()
        assertEquals("Новый",AuthStore.user?.username)
        FriendsModel.load(1) { _, q -> if (q.toMap()["page"] == "2") throw IOException() else other }
        assertTrue(FriendsModel.failed)
        FriendsModel.init()
        assertEquals(10,FriendsModel.friends.single().id)
        FriendsModel.load(1) { _, _ -> "[{}]" }
        assertTrue(FriendsModel.failed)
        assertEquals(10,FriendsModel.friends.single().id)
        FriendsModel.load(1) { _, _ -> "[]" }
        FriendsModel.init()
        assertTrue(FriendsModel.friends.isEmpty())
    }

    @Test fun friendsScreenShowsCacheAndRetries() {
        runBlocking { seed() }
        var attempts = 0
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            host.get().setContent {
                MaterialTheme {
                    FriendsScreen(load = { id ->
                        attempts++
                        FriendsModel.load(id) { _, q ->
                            if (attempts == 1) throw IOException()
                            if (q.toMap()["page"] == "2") "[]" else other
                        }
                    }) {}
                }
            }
            compose.onNodeWithText("Сохранённый").assertExists()
            compose.onNodeWithText("Повторить").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Обновлённый").assertExists()
            compose.onNodeWithText("Сохранённый").assertDoesNotExist()
            assertEquals(2,attempts)
        } finally { host.pause().stop().destroy() }
    }
}
