@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package app.yume.android

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.yume.android.data.*
import app.yume.android.ui.PlayerScreen
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class Player10Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val title = Title.fromJson(JSONObject("""{"id":13,"name":"Аниме"}"""))!!
    private val episodes = (1..3).map { EpisodeShort(100 + it, null, "$it", if (it < 3) "1" else "2", null) }
    private val choices = listOf("2160p","720p","1080p").map { PlayableVariant(it, "https://example.invalid/$it") }

    @Before fun initPlayer() {
        KV.init(RuntimeEnvironment.getApplication())
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("anime")
        Prefs.updateResume(true)
        Prefs.updateAutoNext(true)
        Pip.inPip = false
    }

    @Test fun pendingSeekErrorsAndAccountSwitch() {
        val s = Sessions.current
        ProgressStore.update(101, 12.345, 60.0)
        val cursor = PlaybackCursor(s,101)
        assertEquals(12345L, cursor.millis)
        cursor.capture(0,60000)
        cursor.prepared()
        cursor.capture(0,-1)
        cursor.capture(60001,60000)
        assertEquals(12345L, cursor.millis)
        cursor.capture(29333,60000)
        cursor.preparing()
        cursor.capture(0,60000)
        assertEquals(29333L, cursor.millis)
        assertEquals(0L, PlaybackCursor(s,101,false).millis)
        Sessions.switch("user-2",null)
        cursor.prepared()
        cursor.capture(33000,60000)
        assertFalse(cursor.finish(60000,true,true))
        assertNull(ProgressStore.get(101))
        Sessions.switch("user-1",null)
        assertEquals(29333L, PlaybackCursor(Sessions.current,101).millis)
    }

    @Test fun finishedOnlyAdvancesOnceAndReplayStartsAtZero() {
        val s = Sessions.current
        val c = PlaybackCursor(s,101)
        assertFalse(c.finish(20000,true,true))
        c.prepared()
        assertTrue(c.finish(20000,true,true))
        assertFalse(c.finish(20000,true,true))
        c.capture(0,20000)
        assertTrue(ProgressStore.get(101)!!.finished)
        assertEquals(0L, PlaybackCursor(s,101).millis)
        c.replay()
        c.prepared()
        c.capture(2345,20000)
        assertEquals(2345L, PlaybackCursor(s,101).millis)
        assertFalse(c.finish(20000,false,true))
        c.replay()
        c.prepared()
        assertFalse(c.finish(20000,true,false))
        c.close()
        c.capture(100,20000)
        assertTrue(ProgressStore.get(101)!!.finished)
    }

    @Test fun rejectsWrongEpisodeTitleAndSource() {
        val data = JSONObject().put("id", 101).put("anime_id", 13).put("site_id", Site.ANIME.id)
        val root = JSONObject().put("data", data)
        assertSame(data, Api.episodeData(root,13,101))
        assertTrue(runCatching { Api.episodeData(root,13,102) }.isFailure)
        assertTrue(runCatching { Api.episodeData(root,14,101) }.isFailure)
        data.put("site_id", Site.MANGA.id)
        assertTrue(runCatching { Api.episodeData(root,13,101) }.isFailure)
    }

    @Test fun prefersExplicitQualityOtherwiseCapsAtFullHd() {
        assertEquals("1080p", choices.preferredQuality(null)?.title)
        assertEquals("720p", choices.preferredQuality("720p")?.title)
        assertEquals("2160p", choices.preferredQuality("2160p")?.title)
        assertNull(emptyList<PlayableVariant>().preferredQuality("1080p"))
    }

    private fun settle(ms: Long = 700) {
        repeat(2) {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
        }
    }

    @Test fun pickerCancelsPreviousRequestAndRetryStaysOnChosenEpisode() {
        val calls = mutableListOf<Int>()
        var cancelled = false
        val route = Route.Player(title, episodes, 0)
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    PlayerScreen(route, {}) { id ->
                        calls.add(id)
                        if (id == 101) try { awaitCancellation() } finally { cancelled = true }
                        throw ApiException(404,"missing")
                    }
                }
            }
            settle()
            compose.onNodeWithText("Выбрать серию").performClick()
            settle()
            compose.onNodeWithText("Сезон 2").performClick()
            settle()
            compose.onNodeWithText("Сезон 2 · Серия 3").performSemanticsAction(SemanticsActions.OnClick)
            settle()
            assertEquals(listOf(101,103), calls)
            compose.onNodeWithText("Повторить загрузку").performClick()
            compose.waitUntil(5000) {
                settle(100)
                calls.size >= 3
            }
            compose.onNodeWithText("Серия 3").assertExists()
            assertTrue(cancelled)
            assertEquals(listOf(101,103,103), calls)
            assertNull(ProgressStore.get(103))
            assertFalse(Pip.enabled)
        } finally { host.pause().stop().destroy() }
    }

    // A real PlayerView binds the Media3 interface. No media item reaches the decoder or network.
    private class Video(ctx: Context) : ForwardingPlayer(ExoPlayer.Builder(ctx).build()) {
        var at = 0L
        var wants = false
        private val observers = mutableListOf<Player.Listener>()
        override fun addListener(listener: Player.Listener) { observers.add(listener) }
        override fun removeListener(listener: Player.Listener) { observers.remove(listener) }
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) { at = startPositionMs }
        override fun getCurrentPosition() = at
        override fun getDuration() = 60000L
        override fun setPlayWhenReady(playWhenReady: Boolean) {
            wants = playWhenReady
            observers.toList().forEach { it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        }
        override fun prepare() { observers.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) } }
        fun end() { observers.toList().forEach { it.onPlaybackStateChanged(Player.STATE_ENDED) } }
    }

    @Test fun switchVoiceQualityAndEpisodeInPlayerView() {
        val videos = mutableListOf<Video>()
        val route = Route.Player(title,episodes,0)
        val variants = listOf("А","Б").map { PlayableVariant(it,choices.first().url, player = "Test", options = choices) }
        ProgressStore.update(102, 7.0,60.0)
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance = false
            host.get().setContent {
                MaterialTheme {
                    PlayerScreen(route, {}, { ctx, _ -> Video(ctx).also { videos.add(it) } }) { VariantsResult(variants,"") }
                }
            }
            settle()
            val first = videos.single()
            compose.runOnIdle { first.at = 17777; first.playWhenReady = false }
            compose.onNodeWithText("А · Test").performClick()
            settle()
            compose.onNodeWithText("Б · Test").performClick()
            settle()
            assertEquals(17777L,videos.last().at)
            assertFalse(videos.last().wants)
            compose.runOnIdle { videos.last().at = 21456 }
            compose.onNodeWithText("1080p").performClick()
            settle()
            compose.onNodeWithText("720p").performClick()
            settle()
            assertEquals(21456L,videos.last().at)
            assertFalse(videos.last().wants)
            compose.onNodeWithText("Следующая").performScrollTo().performClick()
            settle()
            assertEquals(7000L,videos.last().at)
            assertEquals(21.456,ProgressStore.position(101),0.001)
            compose.runOnIdle { first.end() }
            settle()
            compose.onNodeWithText("Серия 2").assertExists()
            compose.runOnIdle {
                assertTrue(Prefs.autoNext)
                videos.last().end()
                assertTrue(ProgressStore.get(102)!!.finished)
            }
            compose.waitUntil(5000) {
                settle(100)
                compose.onAllNodesWithText("Серия 3").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Серия 3").assertExists()
        } finally { host.pause().stop().destroy() }
    }
}
