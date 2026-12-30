package app.yume.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.yume.android.Nav
import app.yume.android.Prefs
import app.yume.android.Router
import app.yume.android.ui.CatalogModel
import app.yume.android.ui.HomeModel
import kotlinx.coroutines.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

// Identity, not equality: logging back into the same account invalidates old work too.
class Session(val owner: String, val site: Site, internal val access: String?) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Session> {
        fun storageName(owner: String) = "yume03_$owner"
    }
    internal val commentAliases = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val replyKeys = java.util.concurrent.ConcurrentHashMap<String, String>()
    val job = SupervisorJob()
    val background = CoroutineScope(job + Dispatchers.IO + this)
    fun checkCurrent() {
        if (Sessions.current !== this) throw CancellationException("Сессия изменилась")
    }
    fun titleKey(id: Int) = "manga.tprefs.${site.key}.$id"
}

object Sessions {
    @Volatile var current = Session("guest", Site.ANIME, null)
        private set
    var generation by mutableIntStateOf(0)
        private set

    internal fun start(owner: String, access: String?) {
        KV.select(Session.storageName(owner))
        Prefs.reload()
        current = Session(owner, Site.current, access)
        ProfilePrivacy.reload()
        AuthStore.restore(current)
    }

    // Only called on main, together with replacing the Compose subtree.
    fun switch(owner: String = current.owner, access: String? = current.access) {
        ProgressStore.flush()
        current.job.cancel()
        start(owner, access)
        reload()
    }

    private fun reload() {
        Nav.stack.clear()
        Router.pendingQuery = null
        Router.pendingSort = null
        HomeModel.reset()
        CatalogModel.reset()
        RequestLog.items.clear()
        SiteListSync.reset()
        DownloadManager.reset()
        Stores.loadAll()
        FriendsModel.init()
        ProfileLook.init(KV.context)
        FolderStyles.load()
        OfflineStore.init(KV.context)
        DownloadManager.init(KV.context)
        generation++
    }
}
