package app.yume.android.data

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.json.JSONObject
import org.json.JSONArray
import kotlin.math.roundToInt

/** Zero based source slot, never an index into a filtered list of successful downloads. */
internal data class PageAnchor(val slot: Int, val stable: String?, val fraction: Float) {
    init {
        require(slot >= 0 && fraction in 0f..1f && (stable == null || stable.isNotBlank()))
    }

    fun pixels(height: Int) = (fraction * height).roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))

    fun locate(pages: List<MangaPage>): Int? {
        val same = pages.indexOfFirst { it.id == slot }
        if (stable == null) return same.takeIf { it >= 0 }
        val matches = pages.indices.filter { pages[it].stable == stable }
        if (matches.size == 1) return matches.single()
        return same.takeIf { it in matches }
    }

    fun json() = JSONObject().put("slot", slot).put("stable", stable).put("fraction", fraction)

    companion object {
        fun parse(o: JSONObject) = PageAnchor(o.get("slot") as Int,
            if (o.has("stable")) o.get("stable") as String else null, (o.get("fraction") as Number).toFloat())
        fun at(page: MangaPage, offset: Int, height: Int) =
            PageAnchor(page.id, page.stable, (offset.toFloat() / height.coerceAtLeast(1)).coerceIn(0f, 1f))
    }
}

internal object ReaderEngine {
    fun key(site: Site, title: Int, chapter: Int) = "reader.v1." + site.key + "." + title + "." + chapter
    fun load(session: Session, title: Int, chapter: Int): PageAnchor? {
        session.checkCurrent()
        return KV.getString(key(session.site, title, chapter), null)?.let { PageAnchor.parse(JSONObject(it)) }
    }

    fun spreads(pages: List<MangaPage>, enabled: Boolean): List<List<Int>> = buildList {
        var i = 0
        while (i < pages.size) {
            fun portrait(n: Int) = n in pages.indices && pages[n].ratio in 1f..2.2f
            if (enabled && portrait(i) && portrait(i + 1)) {
                add(listOf(i, i + 1))
                i += 2
            } else add(listOf(i++))
        }
    }
}

/** Belongs to one loaded chapter. Prefetched/adjacent pages cannot move the cursor. */
internal class ReaderVisit(
    val session: Session, private val title: Title, val chapter: Chapter,
    val pages: List<MangaPage>, val initial: PageAnchor?,
) {
    val ready = mutableStateMapOf<Int, String>()
    val failed = mutableStateMapOf<Int, Boolean>()
    val viewed = mutableStateMapOf<Int, Boolean>()
    var position by mutableStateOf(initial)
        private set
    private var opened = false
    private var finished = false
    private var dirty = false
    private val identities = pages.map { page ->
        page.stable?.let { "id:$it" } ?: "slot:" + page.id
    }
    init {
        session.checkCurrent()
        val raw = KV.getString(ReaderEngine.key(session.site, title.id, chapter.id), null)
        if (raw != null) runCatching {
            val seen = JSONObject(raw).optJSONArray("seen") ?: return@runCatching
            val saved = (0 until seen.length()).map { seen.getString(it) }.toSet()
            val counts = identities.groupingBy { it }.eachCount()
            for ((i, id) in identities.withIndex()) {
                if (id in saved && counts[id] == 1 && pages[i].urls.isNotEmpty()) viewed[i] = true
            }
        }
    }
    val start = initial?.locate(pages) ?: 0
    val missing = initial != null && initial.locate(pages) == null
    val complete get() = pages.isNotEmpty() && viewed.size == pages.size && failed.isEmpty()

    fun display(index: Int, fraction: Float, atEnd: Boolean, visible: List<Int> = listOf(index)) {
        if (session !== Sessions.current || missing || index !in pages.indices || index !in visible) return
        for (i in visible) if (i in pages.indices && ready.containsKey(i) && i !in failed && i !in viewed) {
            viewed[i] = true
            if (opened) dirty = true
        }
        if (!ready.containsKey(index) || failed.containsKey(index)) return
        val page = pages[index]
        val next = PageAnchor(page.id, page.stable, fraction.coerceIn(0f, 1f))
        if (!opened || next != position) {
            position = next
            dirty = true
        }
        val key = title.readKeyFor(session.site)
        if (!opened) {
            opened = true
            flush()
            ReadStore.resume(key, chapter.id)
            HistoryStore.recordChapter(title, chapter.id, chapter.title)
        }
        if (atEnd && complete && !finished) {
            finished = true
            flush()
            ReadStore.mark(key, chapter.id)
            ActivityStore.record(title, chapter.id, chapter.title)
            if (pages.none { p -> p.urls.any { it.startsWith("file:") } }) SiteSync.view(title.id, chapter.id)
        }
    }

    fun flush() {
        if (!dirty || session !== Sessions.current) return
        val anchor = position ?: return
        val seen = JSONArray(viewed.keys.map { identities[it] })
        KV.putString(ReaderEngine.key(session.site, title.id, chapter.id), anchor.json().put("seen", seen).toString())
        dirty = false
    }
}
