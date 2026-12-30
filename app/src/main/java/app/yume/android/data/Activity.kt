package app.yume.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Уникальные события за день. Для манги с 06 учитываем только завершённые главы. */
object ActivityStore {
    fun invalidate() { daysCache = null; version++ }
    private const val KEY = "activity.v1"
    data class Day(val episodes: Int = 0, val manga: Int = 0, val novels: Int = 0, val parts: List<String> = emptyList()) {
        val total get() = episodes + manga + novels
    }

    var version by mutableIntStateOf(0)
        private set

    fun dayKey(t: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))

    private fun load(): JSONObject = try {
        JSONObject(KV.getString(KEY, null) ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    fun record(title: Title, id: Int, label: String, time: Long = System.currentTimeMillis()) {
        val site = Sessions.current.site
        if (site == Site.HENTAI || Sessions.current.owner == "pending" || id <= 0 || title.id <= 0) return
        val kind = when (site) {
            Site.ANIME -> "episodes"
            Site.RANOBE -> "novels"
            else -> "manga"
        }
        val root = load()
        val day = dayKey(time)
        val d = root.optJSONObject(day) ?: JSONObject()
        val seen = d.optJSONArray("seen") ?: JSONArray()
        val tag = "${site.key}:$kind:${title.id}:$id"
        val legacy = "${site.key}:$kind:$id"
        for (i in 0 until seen.length()) if (seen.optString(i) in listOf(tag, legacy)) return
        val details = d.optJSONObject("details") ?: JSONObject()
        details.put(tag, title.displayTitle.take(160) + " · " + label.take(120))
        d.put("details",details).put("seen",seen.put(tag)).put(kind,d.optInt(kind)+1)
        root.put(day,d)
        KV.putString(KEY,root.toString())
        invalidate()
    }

    internal fun filtered(raw: String, policy: Visibility): JSONObject {
        val root = JSONObject(raw)
        val result = JSONObject()
        for (date in root.keys()) {
            if (runCatching { java.time.LocalDate.parse(date) }.isFailure) continue
            val source = root.optJSONObject(date) ?: continue
            val seen = source.optJSONArray("seen") ?: continue
            val d = JSONObject()
            val details = JSONObject()
            val tags = linkedSetOf<String>()
            for (i in 0 until seen.length()) {
                val tag = seen.optString(i)
                val parts = tag.split(':')
                if (parts.size !in 3..4 || (parts.last().toIntOrNull() ?: 0) <= 0) continue
                val site = Site.entries.firstOrNull { it.key == parts[0] } ?: continue
                val kind = when (site) {
                    Site.ANIME -> "episodes"
                    Site.MANGA -> "manga"
                    Site.RANOBE -> "novels"
                    Site.HENTAI -> continue
                }
                if (parts[1] != kind) continue
                if (parts.size == 3 && policy.restricted(site)) continue
                if (parts.size == 4 && !policy.shared(site,parts[2].toIntOrNull() ?: continue)) continue
                if (!tags.add(tag)) continue
                d.put(kind,d.optInt(kind)+1)
                if (parts.size == 4) source.optJSONObject("details")?.optString(tag)?.takeIf { it.isNotBlank() }
                    ?.let { details.put(tag,it) }
            }
            if (tags.isNotEmpty()) result.put(date,d.put("seen",JSONArray(tags.toList())).put("details",details))
        }
        return result
    }

    fun streak(days: Map<String, Day>, today: java.time.LocalDate = java.time.LocalDate.now()): Int {
        var cursor = if (today.toString() in days) today else today.minusDays(1)
        var count = 0
        while (cursor.toString() in days) { count++; cursor = cursor.minusDays(1) }
        return count
    }

    fun days(): Map<String, Day> {
        @Suppress("UNUSED_VARIABLE") val v = version
        if (daysVersion == version) daysCache?.let { return it }
        val policy = ProfilePrivacy.state
        val root = filtered(load().toString(),policy)
        val out = HashMap<String, Day>()
        val it = root.keys()
        while (it.hasNext()) {
            val k = it.next()
            val d = root.optJSONObject(k) ?: continue
            val details = d.getJSONObject("details")
            val parts = if (policy.show(Section.HISTORY)) details.keys().asSequence().map { details.getString(it) }.toList() else emptyList()
            out[k] = Day(d.optInt("episodes"), d.optInt("manga"), d.optInt("novels"), parts)
        }
        daysCache = out
        daysVersion = version
        return out
    }

    private var daysCache: Map<String, Day>? = null
    private var daysVersion = -1
}

/** Жанры из /user/{id}/stats: ищем в ответе список «название — число». */
object UserGenreStats {
    fun invalidate() { cache.clear(); loadedAt.clear() }
    data class Genre(val name: String, val count: Int)

    private val cache = HashMap<String, List<Genre>>()
    private val loadedAt = HashMap<String, Long>()

    fun genres(site: Site = Site.current): List<Genre> = cache[site.key] ?: try {
        JSONArray(KV.getString("userstats.genres.${site.key}", null) ?: "[]").objects()
            .mapNotNull { o -> J.str(o.opt("name"))?.let { Genre(it, o.optInt("count")) } }
            .also { cache[site.key] = it }
    } catch (e: Exception) {
        emptyList()
    }

    suspend fun load(userId: Int): List<Genre> {
        val session = Sessions.current
        val site = session.site
        val t = loadedAt[site.key]
        if (t != null && System.currentTimeMillis() - t < 1_800_000) return genres(site)
        loadedAt[site.key] = System.currentTimeMillis()
        val root = try {
            J.parse(Api.raw("/user/$userId/stats", operation = session))
        } catch (e: Exception) {
            session.checkCurrent()
            loadedAt.remove(site.key)
            null
        } ?: return genres(site)
        session.checkCurrent()
        val list = parse(root)
        if (list.isNotEmpty()) {
            cache[site.key] = list
            KV.putString(
                "userstats.genres.${site.key}",
                JSONArray(list.map { JSONObject().put("name", it.name).put("count", it.count) }).toString(),
            )
        }
        return genres(site)
    }

    private val nameKeys = listOf("rus_name", "name", "title", "label")
    private val countKeys = listOf("count", "value", "total", "cnt", "items_count", "chapters_count", "titles_count", "amount")

    private fun item(d: JSONObject): Genre? {
        val src = JSONObject(d.toString())
        for (k in listOf("genre", "item", "model")) {
            val sub = d.optJSONObject(k) ?: continue
            val it = sub.keys()
            while (it.hasNext()) { val kk = it.next(); if (!src.has(kk)) src.put(kk, sub.get(kk)) }
        }
        val name = nameKeys.firstNotNullOfOrNull { J.str(src.opt(it))?.takeIf { s -> s.isNotEmpty() } } ?: return null
        val n = countKeys.firstNotNullOfOrNull { J.int(d.opt(it)) ?: J.int(src.opt(it)) } ?: return null
        return Genre(name, n)
    }

    fun parse(root: Any): List<Genre> {
        var bestScore = 0
        var best: List<Genre> = emptyList()
        fun walk(v: Any?, path: String, depth: Int) {
            if (depth >= 6) return
            if (v is JSONArray) {
                val objs = v.objects()
                if (objs.isEmpty()) return
                val got = objs.mapNotNull { item(it) }
                if (got.size >= maxOf(2, objs.size / 2)) {
                    val score = got.size + (if (path.contains("genre")) 1000 else 0) - (if (path.contains("tag")) 500 else 0)
                    if (score > bestScore) { bestScore = score; best = got }
                }
                for (x in objs.take(3)) walk(x, path, depth + 1)
            } else if (v is JSONObject) {
                if (path.contains("genre")) {
                    val pairs = ArrayList<Genre>()
                    val it = v.keys()
                    while (it.hasNext()) { val k = it.next(); J.int(v.opt(k))?.let { pairs.add(Genre(k, it)) } }
                    if (pairs.size >= 2 && pairs.size + 900 > bestScore) { bestScore = pairs.size + 900; best = pairs }
                }
                val it = v.keys()
                while (it.hasNext()) { val k = it.next(); walk(v.opt(k), path + "/" + k.lowercase(), depth + 1) }
            }
        }
        walk(root, "", 0)
        return best.filter { it.count > 0 }.sortedByDescending { it.count }
    }
}
