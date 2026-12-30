package app.yume.android.data

import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONArray
import org.json.JSONObject

internal data class Mark(
    val folders: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val score: Int = 0,
    val follow: Boolean = false,
    val vote: Int = 0,
)

internal data class Rule(val status: ListStatus?, val tag: String, val min: Int, val fresh: Boolean) {
    fun matches(mark: Mark, actual: ListStatus?, updates: Boolean) =
        (status == null || status == actual) && (tag.isEmpty() || mark.tags.any { it.equals(tag, true) }) &&
            mark.score >= min && (!fresh || updates)
}

internal data class Shelves(val marks: Map<Int, Mark> = emptyMap(), val rules: Map<String, Rule> = emptyMap()) {
    operator fun get(id: Int) = marks[id] ?: Mark()
    fun edit(ids: Set<Int>, transform: (Mark) -> Mark) =
        copy(marks = marks + ids.associateWith { transform(get(it)) })

    fun encode(): String {
        val items = JSONObject()
        for ((id, m) in marks) items.put(id.toString(), JSONObject()
            .put("folders", JSONArray(m.folders)).put("tags", JSONArray(m.tags))
            .put("score", m.score).put("follow", m.follow).put("vote", m.vote))
        val smart = JSONObject()
        for ((name, r) in rules) smart.put(name, JSONObject().put("status", r.status?.key ?: "")
            .put("tag", r.tag).put("min", r.min).put("fresh", r.fresh))
        return JSONObject().put("items", items).put("smart", smart).toString()
    }

    companion object {
        val revision = mutableIntStateOf(0)
        fun key(site: Site) = "shelves.v1." + site.key
        fun read(site: Site) = KV.getString(key(site), null)?.let { decode(JSONObject(it)) } ?: Shelves()
        fun save(session: Session, next: Shelves) {
            session.checkCurrent()
            KV.putString(key(session.site), next.encode())
            revision.intValue++
        }

        fun decode(root: JSONObject): Shelves {
            fun names(a: JSONArray) = (0 until a.length()).map {
                (a.get(it) as String).also { s -> require(s.isNotBlank() && s.length <= 64) }
            }.toSet()
            fun score(o: JSONObject, k: String) = (o.get(k) as Int).also { require(it in 0..10) }
            val items = root.getJSONObject("items")
            val smart = root.getJSONObject("smart")
            val marks = items.keys().asSequence().associate { k ->
                val id = k.toInt()
                require(id > 0 && id.toString() == k)
                val m = items.getJSONObject(k)
                id to Mark(names(m.getJSONArray("folders")), names(m.getJSONArray("tags")),
                    score(m,"score"), m.get("follow") as Boolean,
                    (m.get("vote") as Int).also { require(it in -1..1) })
            }
            val rules = smart.keys().asSequence().associateWith { k ->
                require(k.isNotBlank() && k.length <= 64)
                val r = smart.getJSONObject(k)
                val status = r.get("status") as String
                Rule(if (status.isEmpty()) null else requireNotNull(ListStatus.of(status)),
                    (r.get("tag") as String).also { require(it.length <= 64) },
                    score(r,"min"), r.get("fresh") as Boolean)
            }
            return Shelves(marks, rules)
        }
    }
}

internal data class Suggestion(val title: Title, val reason: String, val weight: Int)

internal fun suggest(site: Site, shelves: Shelves, favorites: List<Title>, candidates: List<Title>): List<Suggestion> {
    if (site == Site.HENTAI) return emptyList()
    val known = favorites.map { it.id }.toSet()
    val pool = candidates.distinctBy { it.id }
    fun traits(t: Title) = (t.genres.orEmpty() + t.authors.orEmpty() + listOfNotNull(t.type))
        .map { it.title.trim() }.filter { it.isNotBlank() }.distinct()
    val affinity = mutableMapOf<String, Int>()
    for (t in (favorites + pool).distinctBy { it.id }) {
        val m = shelves[t.id]
        val weight = when {
            m.vote != 0 -> 4 * m.vote
            m.score >= 8 -> 3
            m.score in 1..4 -> -2
            t.id in known -> 1
            else -> 0
        }
        for (key in traits(t)) affinity[key] = (affinity[key] ?: 0) + weight
    }
    return pool.filter { it.id !in known && shelves[it.id].vote >= 0 }.map { t ->
        val features = traits(t)
        val match = features.filter { (affinity[it] ?: 0) > 0 }.maxByOrNull { affinity.getValue(it) }
        val liked = shelves[t.id].vote > 0
        val reason = when {
            liked -> "Вы выбрали «Нравится»"
            match != null -> "По вашим интересам · " + match
            else -> "С полок главной · " + site.title
        }
        Suggestion(t, reason, features.sumOf { affinity[it] ?: 0 } + if (liked) 100 else 0)
    }.sortedByDescending { it.weight }
}
