package app.yume.android.data

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal data class CalendarEntry(val id: Int, val at: Long, val number: String, val scheduled: Boolean) {
    fun json() = JSONArray().put(id).put(at).put(number).put(scheduled)

    companion object {
        fun parse(a: JSONArray) = CalendarEntry(a.getInt(0), a.getLong(1), a.getString(2), a.getBoolean(3))

        fun from(site: Site, id: Int, row: JSONObject, now: Long): CalendarEntry? {
            if (site == Site.HENTAI) return null
            fun stamp(key: String) = runCatching { Instant.parse(row.getString(key)).toEpochMilli() }.getOrNull()
            val scheduled = if (site.isAnime) stamp("aired_at") ?: stamp("air_at") ?: stamp("scheduled_at") else null
            val at = scheduled ?: stamp("created_at")?.takeIf { it <= now } ?: return null
            return CalendarEntry(id, at, J.s(row.opt("number")).orEmpty(), scheduled != null)
        }

        fun translation(data: JSONObject, title: Int, episode: Int): String? {
            require(Discovery.accepts(Site.ANIME, data) && J.int(data.opt("id")) == episode)
            if (data.has("anime_id")) require(J.int(data.opt("anime_id")) == title)
            return data.getJSONArray("players").objects().firstNotNullOfOrNull { p ->
                val type = p.optJSONObject("translation_type")
                val label = J.str(type?.opt("label")) ?: J.str(type?.opt("title")) ?: J.str(type?.opt("name"))
                label?.takeIf { it.isNotBlank() }
            }
        }
    }
}
