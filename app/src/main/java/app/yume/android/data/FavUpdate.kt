package app.yume.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Сортировка избранного. */
enum class FavSort(val key: String, val title: String) {
    ADDED("added", "По добавлению"),
    UPDATED("updated", "По обновлению (новые серии и главы)"),
    OPENED("opened", "Недавно открытые"),
    TITLE("title", "По названию"),
    RATING("rating", "По рейтингу");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: ADDED
    }
}

/** Свои названия для папок избранного («Читаю», «В планах»…). */
object FavNames {
    fun invalidate() { cache = null; version++ }
    private const val KEY = "fav.names.v1"
    private var cache: Map<String, String>? = null
    var version by mutableIntStateOf(0)
        private set

    private fun all(): Map<String, String> {
        cache?.let { return it }
        val m = HashMap<String, String>()
        try {
            val o = JSONObject(KV.getString(KEY, null) ?: "{}")
            val it = o.keys()
            while (it.hasNext()) { val k = it.next(); J.str(o.opt(k))?.let { v -> m[k] = v } }
        } catch (e: Exception) {
            // повреждённые данные игнорируем
        }
        cache = m
        return m
    }

    private fun k(st: ListStatus, book: Boolean) = st.key + if (book) ".b" else ".a"

    fun get(st: ListStatus, book: Boolean): String? {
        @Suppress("UNUSED_VARIABLE") val v = version
        return all()[k(st, book)]?.takeIf { it.isNotEmpty() }
    }

    fun set(st: ListStatus, book: Boolean, name: String?) {
        val m = HashMap(all())
        val t = name?.trim().orEmpty()
        if (t.isEmpty()) m.remove(k(st, book)) else m[k(st, book)] = t.take(24)
        cache = m
        val o = JSONObject()
        for ((a, b) in m) o.put(a, b)
        KV.putString(KEY, o.toString())
        version++
    }
}

internal data class PartSnapshot(val ids: Set<Int>, val release: Long? = null, val events: List<CalendarEntry> = emptyList())

/** Milliseconds since 1970. A missing baseline is distinct from a verified empty list. */
internal data class ReleaseState(
    val current: Set<Int> = emptySet(),
    val retired: Set<Int> = emptySet(),
    val unread: Set<Int> = emptySet(),
    val checked: Long? = null,
    val failed: Long? = null,
    val changed: Long? = null,
    val release: Long? = null,
    val events: List<CalendarEntry> = emptyList(),
) {
    fun due(now: Long): Boolean {
        val last = failed ?: checked ?: return true
        return now < last || now - last >= if (failed == null) 1_800_000L else 300_000L
    }

    fun accept(snapshot: PartSnapshot?, now: Long): ReleaseState {
        if (snapshot == null) return copy(failed = now)
        val ids = snapshot.ids
        val added = if (checked == null) emptySet() else (ids - current) - retired
        return ReleaseState(ids, (retired + current) - ids, (unread intersect ids) + added,
            now, null, if (added.isEmpty()) changed else now, snapshot.release, snapshot.events)
    }

    fun json() = JSONObject().put("ids", JSONArray(current)).put("retired", JSONArray(retired))
        .put("unread", JSONArray(unread)).put("checked", checked).put("failed", failed)
        .put("changed", changed).put("release", release).put("events", JSONArray(events.map { it.json() })).toString()

    companion object {
        fun parse(raw: String): ReleaseState {
            val o = JSONObject(raw)
            fun ids(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
            fun time(key: String) = (o.opt(key) as? Number)?.toLong()
            val current = ids("ids")
            return ReleaseState(current, ids("retired"), ids("unread") intersect current,
                time("checked"), time("failed"), time("changed"), time("release"),
                o.optJSONArray("events")?.let { a -> List(a.length()) { CalendarEntry.parse(a.getJSONArray(it)) } }.orEmpty())
        }
    }
}

internal object ReleaseScan {
    // Validate all pages before replacing a title's last successful result.
    suspend fun collect(site: Site, titleId: Int, page: suspend (Int) -> JSONObject): PartSnapshot {
        val ids = linkedSetOf<Int>()
        val events = mutableMapOf<Int, CalendarEntry>()
        val now = System.currentTimeMillis()
        var latest: Long? = null
        var number = 1
        while (true) {
            val root = page(number)
            require(Discovery.accepts(site, root))
            val rows = root.getJSONArray("data")
            val before = ids.size
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                require(Discovery.accepts(site, row))
                val parent = if (site.isAnime) "anime_id" else "manga_id"
                if (row.has(parent)) require(J.int(row.opt(parent)) == titleId)
                val id = row.get("id").toString().toInt()
                require(id > 0)
                CalendarEntry.from(site, id, row, now)?.let { events[id] = it }
                ids.add(id)
                val date = J.str(row.opt("created_at")) ?: continue
                val ms = runCatching { java.time.Instant.parse(date).toEpochMilli() }.getOrNull() ?: continue
                if (ms <= System.currentTimeMillis()) latest = maxOf(latest ?: ms, ms)
            }
            val meta = root.optJSONObject("meta")
            if (meta?.has("current_page") == true) require(meta.getInt("current_page") == number)
            val more = when {
                meta?.has("has_next_page") == true -> meta.getBoolean("has_next_page")
                meta?.has("last_page") == true -> number < meta.getInt("last_page")
                else -> false
            }
            if (!more) {
                if (number > 1) require(rows.length() > 0)
                val upcoming = events.values.filter { it.at > now }.sortedBy { it.at }
                val past = events.values.filter { it.at <= now }.sortedByDescending { it.at }
                return PartSnapshot(ids - upcoming.map { it.id }.toSet(), latest, upcoming.take(20) + past.take(40))
            }
            require(ids.size > before)
            number++
        }
    }

    suspend fun run(
        titles: List<Title>,
        fetch: suspend (Title) -> PartSnapshot,
        commit: suspend (Map<Int, PartSnapshot?>) -> Unit,
    ) {
        for (chunk in titles.distinctBy { it.id }.chunked(4)) {
            val results = coroutineScope {
                chunk.map { t ->
                    async {
                        val snapshot = try {
                            fetch(t)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        t.id to snapshot
                    }
                }.awaitAll()
            }
            commit(results.toMap())
        }
    }
}

object FavUpdater {
    private val records = androidx.compose.runtime.mutableStateMapOf<Int, ReleaseState>()
    private var queued = false
    var checking by mutableStateOf(false)
        private set

    private fun prefix(site: Site) = "updates.ids.v1." + site.key + "."

    fun reset() {
        checking = false
        queued = false
        records.clear()
        val prefix = prefix(Sessions.current.site)
        for ((key, raw) in KV.all()) {
            if (!key.startsWith(prefix) || raw !is String) continue
            val id = key.removePrefix(prefix).toIntOrNull() ?: continue
            runCatching { ReleaseState.parse(raw) }.getOrNull()?.let { records[id] = it }
        }
    }

    internal fun state(t: Title) = records[t.id] ?: ReleaseState()

    private fun persist(session: Session, changes: Map<Int, ReleaseState>) {
        session.checkCurrent()
        val edit = KV.sp.edit()
        for ((id, record) in changes) {
            edit.putString(prefix(session.site) + id, record.json())
            records[id] = record
        }
        edit.apply()
    }

    fun markSeen(titles: List<Title>) {
        val changes = titles.filter { state(it).unread.isNotEmpty() }
            .associate { it.id to state(it).copy(unread = emptySet()) }
        if (changes.isNotEmpty()) persist(Sessions.current, changes)
    }

    fun refreshIfDue() = refresh()
    fun retryFailed() = refresh(retry = true)
    fun checkAll() = refresh(force = true)

    private fun refresh(force: Boolean = false, retry: Boolean = false) {
        if (checking) { queued = true; return }
        val session = Sessions.current
        val now = System.currentTimeMillis()
        val todo = FavoritesStore.forSite(session.site).items.filter {
            when {
                retry -> state(it).failed != null
                force -> true
                else -> state(it).due(now)
            }
        }
        if (todo.isEmpty()) return
        checking = true
        session.background.launch {
            try {
                ReleaseScan.run(todo, { Api.partSnapshot(session, it) }) { results ->
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        session.checkCurrent()
                        val live = FavoritesStore.forSite(session.site).items.map { it.id }.toSet()
                        val stamp = System.currentTimeMillis()
                        persist(session, results.filterKeys { it in live }.mapValues { (id, snapshot) ->
                            (records[id] ?: ReleaseState()).accept(snapshot, stamp)
                        })
                    }
                }
            } finally {
                kotlinx.coroutines.withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    if (session === Sessions.current) {
                        checking = false
                        if (queued) { queued = false; refreshIfDue() }
                    }
                }
            }
        }
    }
}
