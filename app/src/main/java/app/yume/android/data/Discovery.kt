package app.yume.android.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Year

internal object Discovery {
    fun sources(site: Site) = if (site == Site.HENTAI) listOf(site)
        else listOf(Site.ANIME, Site.MANGA, Site.RANOBE)

    // Some endpoints include scope on each item, others only honour the request headers.
    fun accepts(site: Site, row: JSONObject): Boolean {
        if (row.has("site_id") && J.int(row.opt("site_id")) != site.id.toInt()) return false
        if (!row.has("site_ids")) return true
        val ids = row.optJSONArray("site_ids") ?: return false
        val sites = (0 until ids.length()).mapNotNull { J.int(ids.opt(it)) }
        return site.id.toInt() in sites && (site == Site.HENTAI || Site.HENTAI.id.toInt() !in sites)
    }

    fun noteSource(key: Int): Pair<Site, Int>? = when {
        key == Int.MIN_VALUE || key == 0 || key == -500_000_000 -> null
        key > 0 -> Site.RANOBE to key
        key < -500_000_000 -> Site.HENTAI to (-key - 500_000_000)
        else -> Site.MANGA to -key
    }

    private const val en = "qwertyuiop[]asdfghjkl;'zxcvbnm,."
    private const val ru = "йцукенгшщзхъфывапролджэячсмитьбю"
    private val alphabet = "абвгдежзийклмнопрстуфхцчшщъыьэюя".toList().zip(
        "a b v g d e zh z i y k l m n o p r s t u f kh ts ch sh shch ' y ' e yu ya".split(" ")
    ).toMap()
    private val spaces = Regex("[^\\p{L}\\p{N}]+")
    fun normalize(s: String) = s.lowercase().replace('ё', 'е').replace(spaces, " ").trim()
    fun latin(s: String) = buildString {
        for (c in normalize(s)) append(alphabet[c]?.takeUnless { it == "'" } ?: if (c in "ъь") "" else c.toString())
    }

    fun keyboard(s: String): String? {
        val input = s.trim().lowercase()
        val (from, to) = if (input.any { it in 'a'..'z' }) en to ru else ru to en
        if (input.any { it.isLetter() && it !in from }) return null
        return buildString {
            for (c in input) append(to.getOrNull(from.indexOf(c)) ?: c)
        }.takeIf { it != input }
    }

    private val translit = alphabet.entries.filter { it.value != "'" }.sortedByDescending { it.value.length }
    fun cyrillic(query: String): String? {
        if (query.none { it in 'a'..'z' }) return null
        val result = StringBuilder()
        var index = 0
        while (index < query.length) {
            val entry = translit.firstOrNull { query.startsWith(it.value, index) }
            if (entry == null) result.append(query[index++]) else {
                result.append(entry.key)
                index += entry.value.length
            }
        }
        return result.toString()
    }

    // One insertion, deletion, substitution or adjacent transposition, in linear time.
    fun near(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length, b.length) < 4 || kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length > b.length) return near(b, a)
        val i = a.indices.firstOrNull { a[it] != b[it] } ?: return true
        if (a.length < b.length) return a.substring(i) == b.substring(i + 1)
        return a.substring(i + 1) == b.substring(i + 1) ||
            (i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] && a.substring(i + 2) == b.substring(i + 2))
    }

    class Matcher(text: String) {
        val query = normalize(text)
        private val variants = listOfNotNull(query, keyboard(text)?.let(::normalize), latin(query))
            .filter { it.isNotEmpty() }.distinct()
        fun score(value: String): Int {
            val s = normalize(value)
            val forms = listOf(s, latin(s))
            var best = 0
            for ((i, q) in variants.withIndex()) for ((j, candidate) in forms.withIndex()) {
                val rank = when {
                    q == candidate -> 100
                    candidate.startsWith(q) -> 90
                    q in candidate -> 80
                    q.split(' ').all { it in candidate } -> 70
                    near(q, candidate) || candidate.split(' ').any { near(q, it) } -> 55
                    else -> 0
                }
                best = maxOf(best, rank - i * 4 - j * 3)
            }
            return best
        }

        fun suggestions(local: List<String>): List<String> {
            if (query.length !in 3..80) return emptyList()
            val known = local + listOf("Наруто", "Ван-Пис", "Блич", "Тетрадь смерти", "Берсерк", "Атака титанов")
            if (known.any { normalize(it) == query }) return emptyList()
            val closest = known.asSequence().filter { it.length <= 100 }
                .map { it to score(it) }.filter { it.second >= 45 }.maxByOrNull { it.second }?.first
            if (closest != null) return listOf(closest)
            val layout = keyboard(query)?.takeIf { text ->
                text.any { it in "аеёиоуыэюяaeiou" } && text.none { it in "[];',." }
            }
            return listOfNotNull(layout, latin(query), cyrillic(query))
                .distinctBy(::normalize).filter { normalize(it) != query }.take(2)
        }
    }
}

internal object CatalogSettings {
    val upper get() = Year.now().value + 10
    fun valid(from: String, to: String): Boolean {
        fun valid(s: String) = s.isBlank() || (s.matches(Regex("[0-9]{4}")) && s.toInt() in 1800..upper)
        return valid(from) && valid(to) && (from.isBlank() || to.isBlank() || from <= to)
    }

    private val year = Regex("(?<![0-9])(?:18|19|20|21)[0-9]{2}(?![0-9])")
    fun yearOf(t: Title) = t.releaseDateString?.let { year.find(it)?.value?.toInt() }

    fun verify(f: CatalogFilter, values: List<Title>): List<Title> {
        if (!f.hasYear) return values
        val dated = values.filter { yearOf(it) != null }
        if (dated.isEmpty() && values.isNotEmpty()) error("Источник не сообщает год. Снимите фильтр года.")
        if (dated.any { yearOf(it)!! !in (f.from ?: 1800)..(f.to ?: upper) }) {
            error("Источник не применил фильтр года. Измените период или снимите фильтр.")
        }
        return dated
    }

    private fun key(site: Site) = "catalog.filters." + site.key
    fun save(site: Site, f: CatalogFilter) {
        require(valid(f.from?.toString().orEmpty(), f.to?.toString().orEmpty()))
        KV.putString(key(site), JSONObject().put("sort", f.sort.name)
            .put("genres", JSONArray(f.genres)).put("tags", JSONArray(f.tags))
            .put("types", JSONArray(f.types)).put("statuses", JSONArray(f.statuses))
            .put("from", f.from).put("to", f.to).toString())
    }

    fun load(site: Site): CatalogFilter = runCatching {
        val o = JSONObject(KV.getString(key(site), null) ?: return CatalogFilter())
        fun ids(k: String) = o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
        CatalogFilter(sort = Sort.valueOf(o.getString("sort")), genres = ids("genres"), tags = ids("tags"),
            types = ids("types"), statuses = ids("statuses"), from = J.int(o.opt("from")), to = J.int(o.opt("to")))
    }.getOrDefault(CatalogFilter())
}

internal data class SearchHit(val site: Site, val title: Title, val annotation: String = "") {
    val key get() = site.key + ":" + title.id
    val names get() = listOfNotNull(title.name, title.rusName, title.engName) + title.otherNames.orEmpty()
}

internal object LibrarySearch {
    fun annotationKey(site: Site, id: Int) = "search.annotation." + site.key + "." + id
    fun save(session: Session, title: Title, text: String) {
        session.checkCurrent()
        val key = annotationKey(session.site, title.id)
        if (text.isBlank()) KV.remove(key)
        else KV.putString(key, JSONObject().put("title", title.toJson()).put("text", text.trim()).toString())
    }
    fun text(site: Site, id: Int) = runCatching {
        JSONObject(KV.getString(annotationKey(site, id), null) ?: return "").getString("text")
    }.getOrDefault("")

    fun snapshot(session: Session): List<SearchHit> {
        session.checkCurrent()
        val sites = Discovery.sources(session.site)
        val notes = mutableMapOf<Pair<Site, Int>, MutableList<String>>()
        fun add(key: Int, value: String) {
            val ref = Discovery.noteSource(key) ?: return
            if (ref.first in sites && value.isNotBlank()) notes.getOrPut(ref) { mutableListOf() }.add(value)
        }
        BookmarkStore.items.forEach { add(it.titleKey, it.note + " " + it.snippet) }
        HighlightStore.items.forEach { add(it.titleKey, it.note + " " + it.snippet) }
        val all = KV.all()
        return sites.flatMap { site ->
            val titles = linkedMapOf<Int, Title>()
            fun include(t: Title) { if (ProfilePrivacy.state.allows(site,t.id)) titles.putIfAbsent(t.id, t) }
            if (ProfilePrivacy.state.show(Section.FAVORITES)) FavoritesStore.forSite(site).items.forEach(::include)
            if (ProfilePrivacy.state.show(Section.HISTORY)) HistoryStore.forSite(site).items.forEach { include(it.title) }
            DownloadManager.visible.filter { it.key.site == site && it.phase == Phase.READY }.forEach { include(it.book.title) }
            val prefix = "search.annotation." + site.key + "."
            for ((k, v) in all) if (k.startsWith(prefix) && v is String) runCatching {
                val obj = JSONObject(v)
                val t = Title.fromJson(obj.getJSONObject("title")) ?: return@runCatching
                if (k != annotationKey(site, t.id)) return@runCatching
                include(t)
                notes.getOrPut(site to t.id) { mutableListOf() }.add(obj.getString("text"))
            }
            // Imported bookmarks may outlive the 30-entry history. Keep their text searchable.
            for ((ref, _) in notes) if (ref.first == site && ref.second !in titles) {
                val stub = JSONObject().put("id", ref.second).put("name", "Тайтл №" + ref.second)
                Title.fromJson(stub)?.let(::include)
            }
            val shelves = runCatching { Shelves.read(site) }.getOrNull()
            for (id in titles.keys) {
                val mark = shelves?.get(id) ?: continue
                if (mark.tags.isNotEmpty()) notes.getOrPut(site to id) { mutableListOf() }
                    .add(mark.tags.joinToString(" ") { "#$it" })
            }
            titles.values.map { SearchHit(site, it, notes[site to it.id].orEmpty().joinToString(" · ")) }
        }
    }
}
