package app.yume.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

internal enum class Section(val label: String) {
    FAVORITES("Любимые"), HISTORY("История"), LISTS("Списки сайта"), GENRES("Жанры"),
    ACTIVITY("Активность"), AWARDS("Достижения"), MEDIA("Аватар и шапка")
}

internal data class Visibility(
    val hidden: Map<String, String> = emptyMap(),
    val off: Set<Section> = emptySet(),
) {
    fun allows(site: Site, id: Int) = id > 0 && "${site.key}.$id" !in hidden
    fun restricted(site: Site) = hidden.keys.any { it.startsWith(site.key + ".") }
    fun shared(site: Site, id: Int) = site != Site.HENTAI && allows(site, id)
    fun show(section: Section) = section !in off

    fun encode() = JSONObject().put("hidden", JSONObject(hidden))
        .put("off", JSONArray(off.map { it.name })).toString()

    companion object {
        const val KEY = "profile.visibility.v1"
        fun decode(value: String?): Visibility {
            if (value == null) return Visibility()
            val root = JSONObject(value)
            val titles = root.getJSONObject("hidden")
            val sections = root.getJSONArray("off")
            return Visibility(titles.keys().asSequence().associateWith { titles.getString(it) },
                Section.entries.filter { section -> (0 until sections.length()).any { sections.getString(it) == section.name } }.toSet())
        }
    }
}

internal object ProfilePrivacy {
    var state by mutableStateOf(Visibility())
        private set

    fun reload() {
        state = runCatching { Visibility.decode(KV.getString(Visibility.KEY, null)) }
            .getOrElse { Visibility(off = Section.entries.toSet()) }
    }

    private fun save(session: Session, value: Visibility) {
        session.checkCurrent()
        KV.putString(Visibility.KEY, value.encode())
        state = value
        ActivityStore.invalidate()
    }

    fun set(session: Session, section: Section, visible: Boolean) {
        save(session, state.copy(off = if (visible) state.off - section else state.off + section))
    }

    fun hide(session: Session, title: Title) {
        val key = session.site.key + "." + title.id
        save(session, state.copy(hidden = state.hidden + (key to title.displayTitle)))
    }

    fun restore(session: Session, key: String) = save(session, state.copy(hidden = state.hidden - key))
}

/** Filter a snapshot from the exporting owner's preferences, never the live UI session. */
internal fun externalSnapshot(all: Map<String, *>): Map<String, Any?> {
    val policy = Visibility.decode(all[Visibility.KEY] as String?)
    val out = mutableMapOf<String, Any?>()
    val public = Site.entries.filterNot { it == Site.HENTAI }
    fun allowedKey(key: Int) = Discovery.noteSource(key)?.let { (site, id) -> policy.shared(site, id) } == true
    fun filterArray(value: Any?, keep: (JSONObject) -> Boolean): String {
        val input = JSONArray(value as String)
        val result = JSONArray()
        for (i in 0 until input.length()) input.getJSONObject(i).takeIf(keep)?.let { result.put(it) }
        return result.toString()
    }
    for ((k,v) in all) {
        if (k == Visibility.KEY || "hentai" in k || v == "hentai" ||
            k == "search.history" || k.startsWith("catalog.recent.")) continue
        if (!policy.show(Section.MEDIA) && (k.startsWith("profile.header") || k.startsWith("profile.avatar"))) continue
        if (!policy.show(Section.LISTS) && k.startsWith("profile.folderStyles.")) continue
        if (!policy.show(Section.FAVORITES) && k in setOf("fav.names.v1", "favmeta.v1")) continue
        when {
            k.startsWith("favorites.") || k.startsWith("history.") -> {
                val history = k.startsWith("history.")
                if (!policy.show(if (history) Section.HISTORY else Section.FAVORITES)) continue
                val site = when (k.split('.')[1]) {
                    "manga" -> Site.MANGA
                    "novels" -> Site.RANOBE
                    "v1" -> Site.ANIME
                    else -> continue
                }
                out[k] = filterArray(v) {
                    val t = if (history) it.getJSONObject("anime") else it
                    Discovery.accepts(site,t) && policy.shared(site,t.getInt("id"))
                }
            }
            k == "bookmarks.v1" || k == "highlights.v1" ->
                out[k] = filterArray(v) { allowedKey(it.getInt("titleKey")) }
            k in setOf("read.v1","readlast.v1","favmeta.v1") -> {
                if (!policy.show(Section.HISTORY) && k != "favmeta.v1") continue
                val obj = JSONObject(v as String)
                for (id in obj.keys().asSequence().toList()) {
                    val keep = if (k == "favmeta.v1") public.any {
                        it.key == id.substringBefore('-') && policy.shared(it, id.substringAfter('-').toInt())
                    } else allowedKey(id.toInt())
                    if (!keep) obj.remove(id)
                }
                out[k] = obj.toString()
            }
            k.startsWith("shelves.v1.") -> {
                val site = public.firstOrNull { Shelves.key(it) == k } ?: continue
                if (!policy.show(Section.FAVORITES)) continue
                val shelves = Shelves.decode(JSONObject(v as String))
                out[k] = shelves.copy(marks = shelves.marks.filterKeys { policy.shared(site,it) }).encode()
            }
            k.startsWith("search.annotation.") -> {
                val site = public.firstOrNull { it.key == k.split('.')[2] } ?: continue
                if (policy.shared(site,k.substringAfterLast('.').toInt())) out[k] = v
            }
            k.startsWith("reader.v1.manga.") -> {
                if (policy.show(Section.HISTORY) && policy.shared(Site.MANGA,k.split('.')[3].toInt())) out[k] = v
            }
            k.startsWith("manga.tprefs.") || k.startsWith("manga.mode.manga.") -> {
                if (policy.shared(Site.MANGA,k.substringAfterLast('.').toInt())) out[k] = v
            }
            // Legacy episode progress has no title mapping. Never guess a hidden episode's owner.
            k == "progress.v1" -> if (!policy.restricted(Site.ANIME) && policy.show(Section.HISTORY)) out[k] = v
            k == "activity.v1" -> if (policy.show(Section.ACTIVITY) && policy.show(Section.HISTORY))
                out[k] = ActivityStore.filtered(v as String, policy).toString()
            else -> out[k] = v
        }
    }
    return out
}
