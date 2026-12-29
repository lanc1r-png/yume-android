package app.yume.android.data

import android.app.Application
import android.net.Uri
import app.yume.android.Prefs
import kotlinx.coroutines.*
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class Storage03Test {
    @Test fun switchPreviewRestoreAndRecover() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val legacy = ctx.getSharedPreferences("yume", 0)
            legacy.edit().putString("favorites.manga.v1", """[{"id":99}]""").commit()
            KV.init(ctx)
            Sessions.start("guest", null)
            Sessions.switch("user-1", null)
            Prefs.selectPlatform("manga")
            assertTrue(FavoritesStore.items.isEmpty())
            val title = Title.fromJson(JSONObject().put("id", 42))!!
            FavoritesStore.toggle(title)
            val old = Sessions.current
            MangaTitlePrefs(enabled = true).save(old, title.id)
            Prefs.selectPlatform("hentai")
            assertFalse(FavoritesStore.contains(title))
            assertFalse(MangaTitlePrefs.load(Sessions.current, title.id).enabled)
            val arriving = Sessions.current
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val late = arriving.background.launch {
                withContext(NonCancellable) {
                    ready.complete(Unit)
                    release.await()
                    arriving.checkCurrent()
                    FavoritesStore.toggle(title)
                }
            }
            ready.await()
            Sessions.switch("user-2", null)
            release.complete(Unit)
            withTimeout(5000) { late.join() }
            assertTrue(late.isCancelled)
            Prefs.selectPlatform("hentai")
            assertFalse(FavoritesStore.contains(title))
            Prefs.selectPlatform("manga")
            assertThrows(CancellationException::class.java) { MangaTitlePrefs().save(old, title.id) }
            assertFalse(FavoritesStore.contains(title))
            assertFalse(MangaTitlePrefs.load(Sessions.current, title.id).enabled)
            Sessions.switch("guest", null)
            Prefs.selectPlatform("manga")
            assertFalse(FavoritesStore.contains(title))
            Sessions.switch("user-1", null)
            Prefs.selectPlatform("manga")
            assertTrue(FavoritesStore.contains(title))
            assertTrue(MangaTitlePrefs.load(Sessions.current, title.id).enabled)
            assertEquals("""[{"id":99}]""", legacy.getString("favorites.manga.v1", null))

            val file = File(ctx.cacheDir, "test.plist")
            val uri = Uri.fromFile(file)
            val before = KV.all()
            file.writeText("<plist><dict>")
            assertTrue(runCatching { Backup.preview(ctx, uri) }.isFailure)
            assertEquals(before, KV.all())
            file.writeBytes(javaClass.getResourceAsStream("/mac.plist")!!.use { it.readBytes() })
            val pending = Backup.preview(ctx, uri)
            assertEquals(before, KV.all())
            KV.putFloat("reader.font", 19f)
            Backup.restore(ctx, pending)
            assertEquals(16f, KV.getFloat("reader.font", 0f))
            assertTrue(ProfileLook.file(ProfileLook.activeAvatar!!).length() > 0)
            val checkpoint = Backup.localPreview(ctx, true)
            assertEquals(19f, checkpoint.plan.values["reader.font"])
            val stale = Backup.preview(ctx, uri)
            Sessions.switch("user-2", null)
            assertTrue(runCatching { Backup.restore(ctx, stale) }.isFailure)
            assertNull(ProfileLook.activeAvatar)
            assertFalse(FavoritesStore.contains(title))
            assertFalse(Backup.setFolder(ctx, Uri.parse("content://invalid/not-a-tree")))
            assertTrue(Backup.lastFolderFailed())
            assertEquals("user-2", Backup.localPreview(ctx, false).plan.owner)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
