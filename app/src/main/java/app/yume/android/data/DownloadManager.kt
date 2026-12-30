package app.yume.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.mutableStateMapOf
import androidx.work.*
import app.yume.android.Prefs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal enum class Phase(val label: String) {
    QUEUED("В очереди"), RUNNING("Загрузка"), PAUSED("Пауза"), PARTIAL("Неполная загрузка"),
    ERROR("Ошибка"), CHECKING("Проверка"), READY("Готово")
}

internal data class LocalBook(val title: Title, val chapters: List<Chapter>) {
    fun json() = JSONObject().put("title", title.toJson()).put("chapters", JSONArray(chapters.map { it.toJson() })).toString()
}

internal data class Download(
    val key: DownloadKey, val book: LocalBook, val chapter: Chapter, val phase: Phase,
    val bytes: Long = 0, val pinned: Boolean = false, val legacy: Boolean = false,
    val note: String = "", val added: Long = System.currentTimeMillis(), val automatic: Boolean = false,
) {
    val active get() = phase == Phase.RUNNING || phase == Phase.QUEUED || phase == Phase.CHECKING
    fun json() = JSONObject().put("site", key.site.key).put("title", key.title).put("chapter", chapter.toJson())
        .put("phase", phase.name).put("bytes", bytes).put("pinned", pinned).put("legacy", legacy)
        .put("note", note).put("added", added).put("auto", automatic).toString()
    fun removable(open: Set<DownloadKey>) = !pinned && key !in open && !active
}

internal object DownloadManager {
    private const val PREFIX = "offline08."
    private val tasks = mutableStateMapOf<DownloadKey, Download>()
    private val open = mutableStateMapOf<DownloadKey, Int>()
    private val gate = Mutex()
    private var running: Pair<DownloadKey, Job>? = null
    private fun publicTo(site: Site, from: Site) = (site == Site.HENTAI) == (from == Site.HENTAI)
    val visible get() = tasks.values.filter { publicTo(it.key.site, Sessions.current.site) }.sortedBy { it.added }
    private fun bookKey(site: Site, id: Int) = PREFIX + "book." + site.key + "." + id

    fun find(title: Int, chapter: Int, site: Site = Sessions.current.site): Download? {
        val s = Sessions.current
        if (!site.isBook || title <= 0 || chapter <= 0 || s.owner == "pending") return null
        return tasks[DownloadKey(s.owner, site, title, chapter)]
    }
    fun sizeText() = "%.1f МБ".format(visible.sumOf { it.bytes } / 1048576.0)
    private fun put(d: Download) {
        require(d.key.owner == Sessions.current.owner)
        tasks[d.key] = d
        KV.putString(PREFIX + d.key.id, d.json())
    }

    fun reset() {
        running?.second?.cancel()
        running = null
        tasks.clear()
        open.clear()
    }

    fun init(ctx: Context) {
        reset()
        val s = Sessions.current
        if (s.owner == "pending") return
        val data = KV.all()
        val books = mutableMapOf<String, LocalBook>()
        for ((k,v) in data) {
            if (!k.startsWith(PREFIX) || k.startsWith(PREFIX + "book.") || v !is String) continue
            runCatching {
                val o = JSONObject(v)
                val site = Site.entries.first { it.key == o.getString("site") }
                val title = o.getInt("title")
                val chapter = requireNotNull(Chapter.from(o.getJSONObject("chapter")))
                val key = DownloadKey(s.owner, site, title, chapter.id)
                require(k == PREFIX + key.id)
                val id = bookKey(site, title)
                val book = books.getOrPut(id) {
                    val b = JSONObject(data[id] as String)
                    val t = requireNotNull(Title.fromJson(b.getJSONObject("title")))
                    require(t.id == title)
                    LocalBook(t, b.getJSONArray("chapters").objects().mapNotNull { Chapter.from(it) })
                }
                val phase = when (val old = Phase.valueOf(o.getString("phase"))) {
                    Phase.RUNNING -> Phase.QUEUED
                    Phase.READY -> Phase.CHECKING
                    else -> old
                }
                tasks[key] = Download(key, book, chapter, phase, o.getLong("bytes"), o.getBoolean("pinned"),
                    o.getBoolean("legacy"), o.optString("note"), o.getLong("added"), o.optBoolean("auto"))
            }
        }
        for (entry in OfflineStore.entries.values) {
            val book = LocalBook(entry.novel, entry.chapters)
            for (c in entry.chapters) {
                val bytes = entry.files[c.id] ?: continue
                if (c.id <= 0 || entry.novel.id <= 0) continue
                val key = DownloadKey(s.owner, Site.RANOBE, entry.novel.id, c.id)
                if (key !in tasks) tasks[key] = Download(key, book, c, Phase.CHECKING, bytes, legacy = true, added = entry.updated)
            }
        }
        val checks = tasks.values.filter { it.phase == Phase.CHECKING }
        val interrupted = tasks.values.filter { !it.legacy && it.phase != Phase.CHECKING }
        if (interrupted.isNotEmpty()) s.background.launch {
            for (d in interrupted) {
                val size = OfflineFiles(ctx, d.key).bytes()
                if (size != d.bytes) withContext(Dispatchers.Main) {
                    s.checkCurrent()
                    if (tasks[d.key] === d && running?.first != d.key) put(d.copy(bytes = size))
                }
            }
        }
        if (checks.isNotEmpty()) s.background.launch {
            for (d in checks) verify(s, d)
        }
        if (tasks.values.any { it.key.matches(s) && it.phase == Phase.QUEUED }) schedule(ctx, s, ExistingWorkPolicy.KEEP)
    }

    private suspend fun verify(session: Session, d: Download): SavedContent? {
        session.checkCurrent()
        val content = try {
            withContext(Dispatchers.IO) {
                if (d.legacy) OfflineStore.blocks(d.key)?.let { SavedContent(blocks = it) }
                else OfflineFiles(KV.context, d.key).read()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        withContext(Dispatchers.Main) {
            session.checkCurrent()
            if (tasks[d.key] === d) {
                val next = if (content != null) d.copy(phase = Phase.READY, note = "")
                    else d.copy(phase = Phase.PARTIAL, note = "Нужен ремонт")
                if (d.legacy) tasks[d.key] = next else if (d != next) put(next)
            }
        }
        return content
    }

    fun check(d: Download) {
        if (tasks[d.key] != d || d.active) return
        val s = Sessions.current
        val checking = d.copy(phase = Phase.CHECKING)
        tasks[d.key] = checking
        s.background.launch { verify(s, checking) }
    }

    suspend fun local(s: Session, title: Int, ch: Int, required: Boolean): SavedContent? {
        // Both readers look up the chapter from their main-thread LaunchedEffect.
        s.checkCurrent()
        val candidate = find(title, ch)?.takeIf { it.phase == Phase.READY || it.phase == Phase.CHECKING }
        val content = candidate?.let { verify(s, it) }
        s.checkCurrent()
        if (content == null && (required || candidate != null)) error("Глава неполная. Откройте «Скачанные» и выберите «Ремонт».")
        return content
    }

    fun protect(key: DownloadKey, enter: Boolean) {
        val n = (open[key] ?: 0) + if (enter) 1 else -1
        if (n > 0) open[key] = n else open.remove(key)
    }
    fun canRemove(d: Download) = running?.first != d.key && d.removable(open.keys) && open.keys.none {
        it.owner == d.key.owner && it.site == d.key.site && it.title == d.key.title
    }
    fun pin(d: Download) {
        if (tasks[d.key] != d) return
        if (d.legacy) KV.putString(bookKey(d.key.site, d.key.title), d.book.json())
        put(d.copy(pinned = !d.pinned))
    }
    fun remove(d: Download) {
        if (tasks[d.key] != d || !canRemove(d)) return
        val k = d.key
        if (!OfflineFiles(KV.context, k).folder.deleteRecursively()) return
        if (k.site.isRanobe && OfflineStore.isDownloaded(k.title, k.chapter)) OfflineStore.remove(k.title, k.chapter)
        tasks.remove(k)
        KV.remove(PREFIX + k.id)
        if (tasks.keys.none { it.site == k.site && it.title == k.title }) KV.remove(bookKey(k.site, k.title))
    }
    fun clearVisible() = visible.filter { ProfilePrivacy.state.allows(it.key.site,it.key.title) }.forEach(::remove)

    fun enqueue(title: Title, all: List<Chapter>, targets: List<Chapter>, automatic: Boolean = false, travel: Boolean = false) {
        val s = Sessions.current
        if (!s.site.isBook || s.owner == "pending" || title.id <= 0 || targets.isEmpty()) return
        val previous = tasks.values.filter { it.key.site == s.site && it.key.title == title.id }
        val book = LocalBook(title, (all + previous.firstOrNull()?.book?.chapters.orEmpty() + previous.map { it.chapter } + targets).distinctBy { it.id })
        val edit = KV.sp.edit().putString(bookKey(s.site, title.id), book.json())
        var added = false
        for (c in targets.distinctBy { it.id }) {
            if (c.id <= 0) continue
            val key = DownloadKey(s.owner, s.site, title.id, c.id)
            val existing = tasks[key]
            if (existing != null && (automatic || existing.active || existing.phase == Phase.READY)) {
                if (travel && !existing.pinned && existing.phase != Phase.CHECKING) pin(existing)
                continue
            }
            val next = Download(key, book, c, Phase.QUEUED, existing?.bytes ?: 0,
                travel || existing?.pinned == true, automatic = automatic)
            tasks[key] = next
            edit.putString(PREFIX + key.id, next.json())
            added = true
        }
        if (added) {
            edit.apply()
            schedule(KV.context, s)
        }
    }

    fun pause(d: Download) {
        if (tasks[d.key] != d || d.phase !in listOf(Phase.RUNNING, Phase.QUEUED)) return
        put(d.copy(phase = Phase.PAUSED, note = ""))
        running?.takeIf { it.first == d.key }?.second?.cancel()
    }

    fun resume(d: Download) {
        if (tasks[d.key] != d || !d.key.matches(Sessions.current)) return
        enqueue(d.book.title, d.book.chapters, listOf(d.chapter))
    }

    internal var workScheduler: ((Session) -> Unit)? = null
    private fun schedule(ctx: Context, s: Session, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        workScheduler?.let { it(s); return }
        val constraints = Constraints.Builder().setRequiredNetworkType(
            if (Prefs.offWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
        ).setRequiresStorageNotLow(true).build()
        val work = OneTimeWorkRequestBuilder<ChapterWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf("owner" to s.owner, "source" to s.site.key)).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("chapters08." + s.owner + "." + s.site.key,
            policy, work)
    }

    fun settingsChanged() {
        val session = Sessions.current
        if (!Prefs.offPrefetch) tasks.values.filter { it.automatic }.forEach(::pause)
        if (tasks.values.any { it.key.matches(session) && it.phase in setOf(Phase.QUEUED, Phase.RUNNING) }) schedule(KV.context, session, ExistingWorkPolicy.REPLACE)
    }

    private fun checkNetwork(s: Session) {
        s.checkCurrent()
        if (!Prefs.offWifi) return
        val cm = KV.context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true || cm.isActiveNetworkMetered) throw WifiRequired()
    }

    private fun quota(d: Download): Long {
        val limit = if (Prefs.offLimit > 0) Prefs.offLimit * 1073741824L else Long.MAX_VALUE
        if (limit != Long.MAX_VALUE && Prefs.offOverflow == "purge") {
            val estimate = estimate(d.key.site).coerceAtMost(limit)
            for (old in visible) {
                if (tasks.values.sumOf { it.bytes } <= limit - estimate) break
                if (old.phase == Phase.READY && !old.legacy && canRemove(old) &&
                    !(old.key.site.isRanobe && OfflineStore.isDownloaded(old.key.title, old.key.chapter)) &&
                    tasks.values.none { it.key.site == old.key.site && it.key.title == old.key.title && it.pinned } &&
                    ReadStore.isRead(old.book.title.readKeyFor(old.key.site), old.chapter.id)) remove(old)
            }
        }
        return limit - tasks.values.filter { it.key != d.key }.sumOf { it.bytes }
    }

    fun estimate(site: Site): Long {
        val sample = tasks.values.filter { it.key.site == site && it.phase == Phase.READY }
        return if (sample.isEmpty()) (if (site.isManga) 20L else 1L) * 1048576 else sample.sumOf { it.bytes } / sample.size
    }

    suspend fun drain(session: Session, foreground: suspend () -> Unit): Boolean = gate.withLock {
        while (session === Sessions.current) {
            val item = withContext(Dispatchers.Main) {
                tasks.values.filter { it.key.matches(session) && it.phase == Phase.QUEUED }
                    .minWithOrNull(compareBy<Download> { it.automatic }.thenBy { it.added })
            } ?: break
            if (!item.automatic) foreground()
            val files = OfflineFiles(KV.context, item.key)
            try {
                coroutineScope {
                    val transfer = async(Dispatchers.IO + session, start = CoroutineStart.LAZY) {
                        checkNetwork(session)
                        val limit = withContext(Dispatchers.Main) { session.checkCurrent(); quota(item) }
                        checkNetwork(session)
                        val slug = requireNotNull(item.book.title.slugUrl)
                        val pages = if (item.key.site.isManga) Api.chapterPages(slug, item.chapter, session, item.key.title) else emptyList()
                        val raw = if (item.key.site.isRanobe) Api.chapterRaw(slug, item.chapter) else null
                        val check = { checkNetwork(session) }
                        files.save(raw, pages, limit, check) { url, name, space -> files.network(url, name, space, check) }
                    }
                    val accepted = withContext(Dispatchers.Main) {
                        session.checkCurrent()
                        if (tasks[item.key] != item) false else {
                            put(item.copy(phase = Phase.RUNNING, note = ""))
                            running = item.key to transfer
                            true
                        }
                    }
                    if (!accepted) transfer.cancel()
                    val stop = session.job.invokeOnCompletion { transfer.cancel() }
                    try { transfer.await() } finally { stop.dispose() }
                }
                update(session, item, Phase.READY, files.bytes(), "")
            } catch (e: CancellationException) {
                withContext(NonCancellable) { update(session, item, Phase.QUEUED, files.bytes(), "") }
                currentCoroutineContext().ensureActive()
            } catch (_: WifiRequired) {
                update(session, item, Phase.QUEUED, files.bytes(), "Ждём Wi-Fi")
                return@withLock false
            } catch (e: Exception) {
                val size = files.bytes()
                val partial = size > 0 || e is PartialDownload
                update(session, item, if (partial) Phase.PARTIAL else Phase.ERROR, size,
                    if (e is SpaceLimit) e.message.orEmpty() else if (partial) "Нужен ремонт" else "Не удалось скачать главу")
            }
        }
        true
    }

    private suspend fun update(s: Session, item: Download, phase: Phase, bytes: Long, note: String) {
        withContext(Dispatchers.Main) {
            if (s !== Sessions.current) return@withContext
            if (running?.first == item.key) running = null
            val current = tasks[item.key] ?: return@withContext
            if (current.phase == Phase.RUNNING) put(current.copy(phase = phase, bytes = bytes, note = note))
            else if (current.phase == Phase.PAUSED) put(current.copy(bytes = bytes))
        }
    }
}
