package app.yume.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ApiException(val code: Int, val body: String, val retryAfter: String? = null) : Exception(
    if (code == 429) {
        "Сайт просит подождать. Повторите попытку позже."
    } else if (code >= 500 || body.trimStart().startsWith("<")) {
        "Сайт сейчас не отвечает (ошибка $code). Попробуйте позже."
    } else {
        "Сервер вернул ошибку $code: $body"
    },
)

enum class Sort(val raw: String, val title: String, val aliases: List<String>) {
    RATING("rate_avg", "По рейтингу", listOf("rate_avg", "rating_score")),
    VIEWS("views", "По просмотрам", listOf("views")),
    NEWEST("created_at", "Новинки", listOf("created_at")),
    LAST("last_episode_at", "Свежие главы", listOf("last_chapter_at", "last_episode_at")),
    NAME("name", "По названию", listOf("name", "rus_name"));

    fun label(site: Site): String = when (this) {
        VIEWS -> if (site.isAnime) "По просмотрам" else "По чтению"
        LAST -> if (site.isAnime) "Свежие серии" else "Свежие главы"
        else -> title
    }

    /** Названия полей сортировки у разных сайтов отличаются, пробуем по очереди. */
    fun aliasesFor(site: Site): List<String> = when {
        this == LAST && site.isAnime -> listOf("last_episode_at", "last_chapter_at")
        site.isBook -> aliases
        else -> aliases
    }
}

data class CatalogFilter(
    val query: String = "",
    val sort: Sort = Sort.RATING,
    val genres: Set<Int> = emptySet(),
    val tags: Set<Int> = emptySet(),
    val types: Set<Int> = emptySet(),
    val statuses: Set<Int> = emptySet(),
    val from: Int? = null,
    val to: Int? = null,
) {
    val hasYear get() = from != null || to != null
    val yearLabel get() = when {
        !hasYear -> "Любой год"
        from == to -> from.toString()
        from == null -> "До $to"
        to == null -> "С $from"
        else -> "$from–$to"
    }
    val activeCount: Int get() = genres.size + tags.size + types.size + statuses.size + if (hasYear) 1 else 0
}

data class FilterOptions(
    val genres: List<NamedItem> = emptyList(),
    val tags: List<NamedItem> = emptyList(),
    val types: List<NamedItem> = emptyList(),
    val statuses: List<NamedItem> = emptyList(),
) {
    val isEmpty: Boolean get() = genres.isEmpty() && tags.isEmpty() && types.isEmpty() && statuses.isEmpty()
}

data class CatalogPage(val items: List<Title>, val hasNext: Boolean)

data class VideoServer(val id: String?, val label: String?, val url: String)

data class VariantsResult(val variants: List<PlayableVariant>, val note: String)

private val variantCounter = AtomicInteger(0)

/** Вариант воспроизведения: озвучка с набором качеств или веб-плеер (Kodik и др.). */
data class PlayableVariant(
    val title: String,
    val url: String,
    val subtitle: String? = null,
    val isWeb: Boolean = false,
    val kodik: Boolean = false,
    val player: String = "",
    val options: List<PlayableVariant> = emptyList(),
    val alts: List<String> = emptyList(),
    val uid: Int = variantCounter.incrementAndGet(),
)

object Api {
    private const val BASE = "https://api.cdnlibs.org/api"
    const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Mobile Safari/537.36"

    /** Заголовки для видео Animelib (как в iOS-версии). */
    val playbackHeaders: Map<String, String> = mapOf(
        "Referer" to "https://v5.animelib.org/",
        "Origin" to "https://v5.animelib.org",
    )

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val httpClient: OkHttpClient get() = client

    /** Клиент для картинок: страницы манги и иллюстрации ранобэ требуют Referer сайта. */
    val imageClient: OkHttpClient = client.newBuilder()
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("Referer", Site.current.referer)
                .header("User-Agent", UA)
                .build()
            chain.proceed(req)
        }
        .build()

    private val requests = Requests()
    private val waiting = AtomicInteger()
    var waitNote by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    suspend fun raw(
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        method: String = "GET",
        json: JSONObject? = null,
        site: Site? = null,
        operation: Session? = null,
        candidate: String? = null,
    ): String {
        val session = operation ?: coroutineContext[Session] ?: Sessions.current
        coroutineContext.ensureActive()
        session.checkCurrent()
        val source = site ?: session.site
        val low = coroutineContext[Session] != null
        val key = if (method == "GET" && candidate == null) listOf(session, source, path, query.toList()) else null
        val body = requests.run(session.background, key) {
            var attempt = 0
            while (true) {
                session.checkCurrent()
                try {
                    return@run requests.attempt(low) {
                        rawOnce(path, query, method, json, source, candidate ?: session.access, session)
                    }
                } catch (e: ApiException) {
                    if (e.code != 429 || method != "GET" || ++attempt > 3) throw e
                    val pause = retryMillis(e.retryAfter, System.currentTimeMillis(), 2500L * attempt)
                    waiting.incrementAndGet()
                    waitNote = "Сайт просит подождать…"
                    try { delay(pause) } finally {
                        if (waiting.decrementAndGet() == 0) waitNote = null
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
        session.checkCurrent()
        return body
    }

    private suspend fun rawOnce(
        path: String,
        query: List<Pair<String, String>>,
        method: String,
        json: JSONObject?,
        site: Site, token: String?, session: Session,
    ): String = withContext(Dispatchers.IO) {
        val builder = "$BASE$path".toHttpUrl().newBuilder()
        for ((k, v) in query) builder.addQueryParameter(k, v)
        val rb = Request.Builder()
            .url(builder.build())
            .header("Referer", site.referer)
            .header("Origin", site.origin)
            .header("Site-Id", site.id)
            .header("Accept", "application/json")
        token?.let { rb.header("Authorization", "Bearer $it") }
        if (method == "GET") {
            rb.get()
        } else {
            rb.method(method, (json?.toString() ?: "").toRequestBody("application/json".toMediaType()))
        }
        val started = System.currentTimeMillis()
        val reqUrl = builder.build().toString().removePrefix(BASE)
        try {
            val call = client.newCall(rb.build())
            suspendCancellableCoroutine<String> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        continuation.resumeWith(Result.failure(e))
                    }
                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        continuation.resumeWith(runCatching {
                            response.use { resp ->
                                session.checkCurrent()
                                val body = resp.body?.string().orEmpty()
                                session.checkCurrent()
                                RequestLog.add(method, reqUrl, resp.code, System.currentTimeMillis() - started, if (resp.isSuccessful) "" else body.take(60).replace("\n", " "))
                                if (!resp.isSuccessful) throw ApiException(resp.code, body.take(300), resp.header("Retry-After"))
                                body
                            }
                        })
                    }
                })
            }
        } catch (e: java.io.IOException) {
            session.checkCurrent()
            RequestLog.add(method, reqUrl, 0, System.currentTimeMillis() - started, e.message ?: "сбой сети")
            throw e
        }
    }

    private suspend fun rawRoot(path: String, query: List<Pair<String, String>> = emptyList(), operation: Session? = null): JSONObject {
        val text = raw(path, query, operation = operation)
        return J.parse(text) as? JSONObject ?: throw ApiException(0, "Некорректный ответ сервера")
    }

    // ---- Каталог ----

    suspend fun catalog(f: CatalogFilter, page: Int, operation: Session? = null): CatalogPage {
        val session = operation ?: coroutineContext[Session] ?: Sessions.current
        val site = session.site
        var lastError: Throwable = IllegalStateException("Не удалось загрузить каталог")
        for (sort in f.sort.aliasesFor(site)) {
            for (withSite in listOf(true, false)) {
                try {
                    return fetchCatalog(session, f, page, withSite, sort)
                } catch (e: ApiException) {
                    if (e.code == 422 || e.code == 400) lastError = e else throw e
                }
            }
        }
        if (f.activeCount > 0) error("Источник отклонил фильтры. Измените выбор или сбросьте его.")
        throw lastError
    }

    suspend fun people(session: Session, query: String, page: Int): Pair<List<NamedItem>, Boolean> {
        val root = rawRoot("/people", listOf("q" to query, "page" to page.toString(), "limit" to "35"), session)
        val rows = root.getJSONArray("data").objects()
        val people = rows.filter { Discovery.accepts(session.site, it) }.mapNotNull { row ->
            val id = J.int(row.opt("id")) ?: return@mapNotNull null
            val name = J.str(row.opt("rus_name")) ?: J.str(row.opt("name")) ?: return@mapNotNull null
            NamedItem(id, name, null, J.str(row.opt("slug_url")))
        }
        return people to (root.optJSONObject("meta")?.opt("has_next_page") as? Boolean ?: (rows.size == 35))
    }

    suspend fun search(session: Session, site: Site, query: String, page: Int, author: Int?): CatalogPage {
        require(site in Discovery.sources(session.site))
        val q = mutableListOf("site_id[]" to site.id, "page" to page.toString(), "limit" to "30")
        if (author == null) q.add("q" to query) else {
            q.add("target_id" to author.toString())
            q.add("target_model" to "people")
            q.add("fields[]" to "authors")
        }
        val root = J.parse(raw(site.apiPath, q, site = site, operation = session)) as? JSONObject
            ?: throw ApiException(0, "Некорректная выдача")
        val data = root.getJSONArray("data").objects()
        val list = data.filter { Discovery.accepts(site, it) }.mapNotNull { Title.fromJson(it) }
            .filter { it.id > 0 && (author == null || it.authors?.any { a -> a.id == author } != false) }
        return CatalogPage(list, root.optJSONObject("meta")?.opt("has_next_page") as? Boolean ?: (data.size == 30))
    }

    private suspend fun fetchCatalog(session: Session, f: CatalogFilter, page: Int, withSite: Boolean, sort: String): CatalogPage {
        val site = session.site
        val q = ArrayList<Pair<String, String>>()
        q.add("page" to page.toString())
        q.add("sort_by" to sort)
        q.add("sort_type" to "desc")
        if (withSite) q.add("site_id[]" to site.id)
        f.from?.let { q.add("year_min" to it.toString()) }
        f.to?.let { q.add("year_max" to it.toString()) }
        val text = f.query.trim()
        if (text.isNotEmpty()) q.add("q" to text)
        for (id in f.genres.sorted()) q.add("genres[]" to id.toString())
        for (id in f.tags.sorted()) q.add("tags[]" to id.toString())
        for (id in f.types.sorted()) q.add("types[]" to id.toString())
        for (id in f.statuses.sorted()) q.add("status[]" to id.toString())
        val root = rawRoot(site.apiPath, q, session)
        require(Discovery.accepts(site, root))
        val items = root.optJSONArray("data").objects().filter {
            Discovery.accepts(site, it) && (withSite || !site.isManga || it.has("site_id") || it.has("site_ids"))
        }.mapNotNull { Title.fromJson(it) }
        val hasNext = root.optJSONObject("meta")?.opt("has_next_page") as? Boolean ?: items.isNotEmpty()
        return CatalogPage(CatalogSettings.verify(f, items), hasNext)
    }

    suspend fun filterOptions(): FilterOptions = FilterOptions(
        genres = constantList("genres", listOf("genres")),
        tags = constantList("tags", listOf("tags")),
        types = constantList("types", listOf("types", "type")),
        statuses = constantList("status", listOf("status", "statuses")),
    )

    private suspend fun constantList(field: String, keys: List<String>): List<NamedItem> {
        try {
            val data = rawRoot("/constants", listOf("fields[]" to field)).optJSONObject("data") ?: return emptyList()
            var arr: JSONArray? = null
            for (k in keys) {
                val a = data.optJSONArray(k)
                if (a != null) {
                    arr = a
                    break
                }
            }
            if (arr == null) {
                val it = data.keys()
                while (it.hasNext()) {
                    val a = data.optJSONArray(it.next())
                    if (a != null) {
                        arr = a
                        break
                    }
                }
            }
            return arr.objects().mapNotNull { NamedItem.from(it) }.filter { it.id != null && it.title.isNotEmpty() }
        } catch (e: ApiException) {
            return emptyList()
        } catch (e: java.io.IOException) {
            return emptyList()
        }
    }

    // ---- Все тайтлы автора ----

    private val authorKnown = HashMap<String, String>()

    private suspend fun listRun(extra: List<Pair<String, String>>, page: Int): CatalogPage {
        val session = coroutineContext[Session] ?: Sessions.current
        val site = session.site
        for (withSite in listOf(true, false)) {
            val q = ArrayList<Pair<String, String>>()
            q.add("page" to page.toString())
            q.add("sort_by" to "rate_avg")
            q.add("sort_type" to "desc")
            q.addAll(extra)
            if (withSite) q.add("site_id[]" to site.id)
            try {
                val root = rawRoot(site.apiPath, q, session)
                val items = root.optJSONArray("data").objects().filter { Discovery.accepts(site, it) }.mapNotNull { Title.fromJson(it) }
                val hasNext = root.optJSONObject("meta")?.opt("has_next_page") as? Boolean ?: items.isNotEmpty()
                return CatalogPage(items, hasNext)
            } catch (e: ApiException) {
                if ((e.code == 422 || e.code == 400) && withSite) continue else throw e
            }
        }
        throw ApiException(0, "Не удалось загрузить список")
    }

    /**
     * Имя параметра фильтра по автору сайт нигде не описывает, поэтому пробуем варианты
     * (по id и по slug) и принимаем тот, что реально меняет выдачу.
     */
    suspend fun byAuthor(id: Int, slug: String?, page: Int): CatalogPage {
        val siteKey = (coroutineContext[Session] ?: Sessions.current).site.key
        authorKnown[siteKey]?.let { known ->
            val parts = known.split("|")
            val value = if (parts.size > 1 && parts[1] == "slug") (slug ?: id.toString()) else id.toString()
            return listRun(listOf(parts[0] to value), page)
        }
        val baseline = try {
            listRun(emptyList(), page).items.map { it.id }
        } catch (e: ApiException) {
            emptyList()
        } catch (e: java.io.IOException) {
            emptyList()
        }
        val names = listOf(
            "authors[]", "people[]", "author[]", "peoples[]", "persons[]", "authors", "people",
            "author", "person", "artists[]", "creators[]", "staff[]", "people_id", "author_id",
        )
        val values = ArrayList<Pair<String, String>>()
        values.add("id" to id.toString())
        if (!slug.isNullOrEmpty()) values.add("slug" to slug)
        for ((kind, value) in values) {
            for (name in names) {
                try {
                    val r = listRun(listOf(name to value), page)
                    val ids = r.items.map { it.id }
                    if (ids.isNotEmpty() && ids != baseline) {
                        authorKnown[siteKey] = "$name|$kind"
                        return r
                    }
                } catch (e: ApiException) {
                    // пробуем следующий вариант
                } catch (e: java.io.IOException) {
                    // пробуем следующий вариант
                }
            }
        }
        throw ApiException(404, "Фильтр по автору не сработал")
    }

    // ---- Тайтл ----

    private fun titlesIn(site: Site, root: Any?, out: LinkedHashMap<Int, Title> = LinkedHashMap(), depth: Int = 0): List<Title> {
        if (depth > 5) return out.values.toList()
        when (root) {
            is JSONObject -> {
                if (!Discovery.accepts(site, root)) return out.values.toList()
                if (root.has("id") && (root.has("slug_url") || root.has("rus_name") || root.has("name"))) {
                    Title.fromJson(root)?.let { if (it.slugUrl != null) out.putIfAbsent(it.id, it) }
                }
                val it = root.keys()
                while (it.hasNext()) titlesIn(site, root.opt(it.next()), out, depth + 1)
            }
            is JSONArray -> for (i in 0 until root.length()) titlesIn(site, root.opt(i), out, depth + 1)
        }
        return out.values.toList()
    }

    class Similar(val similar: List<Title>, val related: List<Title>, val note: String)

    /** Похожие и связанные тайтлы. */
    suspend fun similarTitles(slug: String): Similar {
        val session = coroutineContext[Session] ?: Sessions.current
        val base = session.site.apiPath + "/" + slug
        val notes = ArrayList<String>()
        val lists = ArrayList<List<Title>>()
        for (sub in listOf("similar", "relations")) {
            try {
                val root = J.parse(raw("$base/$sub", operation = session))
                lists.add(titlesIn(session.site, root).filter { it.slugUrl != slug })
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                lists.add(emptyList())
                notes.add("$sub: ${e.message}")
            }
        }
        val sim = lists[0]
        val simIds = sim.map { it.id }.toSet()
        return Similar(sim, lists[1].filter { it.id !in simIds }, notes.joinToString("; "))
    }

    internal suspend fun partSnapshot(session: Session, title: Title): PartSnapshot {
        val anime = session.site.isAnime
        val path = if (anime) "/episodes" else "/manga/" + requireNotNull(title.slugUrl?.takeIf { it.isNotBlank() }) + "/chapters"
        return ReleaseScan.collect(session.site, title.id) { page ->
            val query = buildList {
                if (anime) add("anime_id" to title.id.toString())
                if (page > 1) add("page" to page.toString())
            }
            rawRoot(path, query, session)
        }
    }

    suspend fun details(slug: String): Title {
        val base = listOf("summary", "genres", "authors", "otherNames")
        fun q(fields: List<String>) = fields.map { "fields[]" to it }
        val session = coroutineContext[Session] ?: Sessions.current
        val path = session.site.apiPath + "/" + slug
        val data = try {
            rawRoot(path, q(base + "rate_avg"), session)
        } catch (e: ApiException) {
            if (e.code == 429) throw e
            rawRoot(path, q(base), session)
        }
        val d = data.optJSONObject("data") ?: throw ApiException(0, "Нет данных о тайтле")
        if (!Discovery.accepts(session.site, d)) throw ApiException(0, "Другой источник")
        return Title.fromJson(d) ?: throw ApiException(0, "Нет данных о тайтле")
    }

    // ---- Ранобэ и манга: главы ----

    suspend fun chapters(slug: String): List<Chapter> {
        val root = rawRoot("/manga/$slug/chapters")
        return root.optJSONArray("data").objects().mapNotNull { Chapter.from(it) }
    }

    fun chapterPath(slug: String) = "/manga/$slug/chapter"

    fun chapterQuery(ch: Chapter) = listOf("number" to ch.number, "volume" to ch.volume)

    /** Ответ сайта с текстом главы как есть (для чтения и для скачивания). */
    suspend fun chapterRaw(slug: String, ch: Chapter): String = raw(chapterPath(slug), chapterQuery(ch))

    // ---- Манга: страницы ----

    private val cachedBases = java.util.WeakHashMap<Session, List<String>>()
    private const val FALLBACK_IMG = "https://img3.cdnlibs.org"

    private suspend fun imageBases(session: Session): List<String> {
        synchronized(cachedBases) { cachedBases[session] }?.let { return it }
        var list: List<String> = emptyList()
        try {
            val arr = rawRoot("/constants", listOf("fields[]" to "imageServers"), session)
                .optJSONObject("data")?.optJSONArray("imageServers")
            if (arr != null) {
                val mine = arr.objects().filter { srv ->
                    val ids = srv.optJSONArray("site_ids")
                    ids == null || ids.length() == 0 || (0 until ids.length()).any { J.int(ids.opt(it)) == session.site.id.toInt() }
                }
                val main = mine.filter { it.optString("id") == "main" }
                val rest = mine.filter { it.optString("id") != "main" }
                list = (main + rest).mapNotNull { J.str(it.opt("url")) }
                if (list.isNotEmpty()) {
                    synchronized(cachedBases) { cachedBases[session] = (list + FALLBACK_IMG).distinct() }
                }
            }
        } catch (e: ApiException) {
            // берём запасной сервер
        } catch (e: java.io.IOException) {
            // берём запасной сервер
        }
        if (FALLBACK_IMG !in list) list = list + FALLBACK_IMG
        return list
    }

    /** Путь страницы приходит как «//manga/…»: это часть адреса на сервере картинок, а не хост. */
    private fun resolve(path: String, base: String): String {
        if (path.startsWith("http")) return path
        val b = base.trimEnd('/')
        val p = path.trimStart('/')
        return "$b/$p"
    }

    private fun rawUrl(path: String, base: String): String? {
        if (path.startsWith("http")) return null
        return base + (if (path.startsWith("/")) path else "/$path")
    }

    suspend fun pages(slug: String, ch: Chapter, session: Session): List<MangaPage> =
        chapterPages(slug, ch, session, null)

    internal suspend fun chapterPages(slug: String, ch: Chapter, session: Session, expectedTitle: Int?): List<MangaPage> {
        require(session.site.isManga)
        val root = rawRoot(chapterPath(slug), chapterQuery(ch), session)
        val d = root.optJSONObject("data") ?: throw ApiException(0, "Глава недоступна")
        require(Discovery.accepts(session.site, root) && Discovery.accepts(session.site, d))
        if (d.has("id")) require(J.int(d.opt("id")) == ch.id) { "Сайт вернул другую главу" }
        if (expectedTitle != null && d.has("manga_id")) require(J.int(d.opt("manga_id")) == expectedTitle)
        val bases = imageBases(session)
        session.checkCurrent()
        return parsePages(d.getJSONArray("pages"), bases)
    }

    internal fun parsePages(raw: org.json.JSONArray, bases: List<String>): List<MangaPage> {
        fun num(v: Any?) = J.s(v)?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: 0f
        val rows = List(raw.length()) { raw.optJSONObject(it) }
        val numbers = rows.map { p -> J.int(p?.opt("page")) ?: J.int(p?.opt("number")) }
        val base = if (numbers.firstOrNull() == 0) 0 else 1
        var previous = -1
        val slots = numbers.mapIndexed { i, n ->
            val slot = n?.minus(base) ?: (previous + 1)
            if (slot <= previous || slot > raw.length() + 5000) i.also { previous = it }
            else slot.also { previous = it }
        }
        val valid = slots.zipWithNext().all { (a,b) -> a < b }
        return buildList {
            for ((i,p) in rows.withIndex()) {
                val slot = if (valid) slots[i] else i
                while (size < slot) add(MangaPage(size, emptyList(), 0f, 0f))
                val path = (J.str(p?.opt("url")) ?: J.str(p?.opt("image")))?.takeIf { it.isNotBlank() }
                val urls = linkedSetOf<String>()
                if (path != null) for (b in bases) {
                    urls.add(resolve(path, b))
                    rawUrl(path, b)?.let { urls.add(it) }
                }
                val stable = J.s(p?.opt("id"))?.takeIf { it.isNotBlank() && it != "0" }
                add(MangaPage(slot, urls.toList(), num(p?.opt("width")), num(p?.opt("height")), stable,
                    J.int(p?.opt("post_page"))?.takeIf { it > 0 } ?: slot + 1))
            }
        }
    }

    // ---- Аниме: серии и видео ----

    suspend fun episodes(animeId: Int): List<EpisodeShort> {
        val root = rawRoot("/episodes", listOf("anime_id" to animeId.toString()))
        return root.optJSONArray("data").objects().mapNotNull { EpisodeShort.from(it) }
    }

    private val cachedServers = java.util.WeakHashMap<Session, List<VideoServer>>()

    private suspend fun videoServers(session: Session): List<VideoServer> {
        session.checkCurrent()
        synchronized(cachedServers) { cachedServers[session]?.let { return it } }
        val root = rawRoot("/constants", listOf("fields[]" to "videoServers"), session)
        session.checkCurrent()
        val d = root.optJSONObject("data") ?: root
        val list = d.optJSONArray("videoServers").objects().mapNotNull { e ->
            val u = J.str(e.opt("url")) ?: return@mapNotNull null
            VideoServer(J.str(e.opt("id")), J.str(e.opt("label")), u)
        }
        if (list.isNotEmpty()) synchronized(cachedServers) { cachedServers[session] = list }
        return list
    }

    private fun absolute(href: String, base: String): String {
        if (href.startsWith("http")) return href
        if (href.startsWith("//")) return "https:$href"
        val b = base.trimEnd('/')
        val h = if (href.startsWith("/")) href else "/$href"
        return "$b$h"
    }

    internal suspend fun translation(session: Session, title: Int, id: Int): String? {
        session.checkCurrent()
        require(session.site == Site.ANIME)
        val root = rawRoot("/episodes/$id", operation = session)
        session.checkCurrent()
        require(Discovery.accepts(session.site, root))
        return CalendarEntry.translation(root.optJSONObject("data") ?: root, title, id)
    }

    internal fun episodeData(root: JSONObject, titleId: Int, episodeId: Int): JSONObject {
        val d = root.optJSONObject("data") ?: root
        require(Discovery.accepts(Site.ANIME, root) && Discovery.accepts(Site.ANIME, d))
        if (d.has("id")) require(J.int(d.opt("id")) == episodeId)
        if (d.has("anime_id")) require(J.int(d.opt("anime_id")) == titleId)
        return d
    }

    suspend fun variants(episodeId: Int, titleId: Int, session: Session): VariantsResult {
        session.checkCurrent()
        require(session.site.isAnime)
        val d = episodeData(rawRoot("/episodes/$episodeId", operation = session), titleId, episodeId)
        val servers = try {
            videoServers(session)
        } catch (e: ApiException) {
            emptyList()
        } catch (e: java.io.IOException) {
            emptyList()
        }
        val mainServer = servers.firstOrNull { (it.id ?: "").lowercase().contains("main") } ?: servers.firstOrNull()
        val base: String? = mainServer?.url
        val otherBases = servers.map { it.url }.filter { it != base }

        session.checkCurrent()
        val players = d.optJSONArray("players").objects()

        val native = ArrayList<PlayableVariant>()
        val web = ArrayList<PlayableVariant>()
        val seen = LinkedHashMap<String, Int>()
        for (p in players) {
            val name = J.str(p.opt("player")) ?: ""
            seen[name] = (seen[name] ?: 0) + 1
            val team = J.str(p.optJSONObject("team")?.opt("name")) ?: "—"
            val tt = p.optJSONObject("translation_type")
            val kind = J.str(tt?.opt("label")) ?: J.str(tt?.opt("title")) ?: J.str(tt?.opt("name")) ?: ""
            val label = if (kind.isEmpty()) team else "$team ($kind)"

            if (name.lowercase() == "animelib") {
                if (base == null) continue
                val video = p.optJSONObject("video")
                val list = video?.optJSONArray("quality").objects()
                val sub = p.optJSONArray("subtitles").objects().firstOrNull()?.let { J.str(it.opt("src")) }
                    ?.let { absolute(it, base) }
                val options = ArrayList<PlayableVariant>()
                for (q in list.sortedByDescending { J.int(it.opt("quality")) ?: 0 }) {
                    val href = J.str(q.opt("href")) ?: continue
                    val h = J.int(q.opt("quality"))?.let { "${it}p" } ?: "—"
                    options.add(
                        PlayableVariant(
                            title = h,
                            url = absolute(href, base),
                            subtitle = sub,
                            alts = otherBases.map { absolute(href, it) },
                        ),
                    )
                }
                val best = options.firstOrNull() ?: continue
                native.add(PlayableVariant(title = label, url = best.url, subtitle = sub, player = "Animelib", options = options))
            } else {
                val src = J.str(p.opt("src")) ?: continue
                val full = if (src.startsWith("//")) "https:$src" else src
                val isK = full.contains("kodik")
                val pn = name.ifEmpty { "Плеер" }
                web.add(PlayableVariant(title = "$label · $pn", url = full, isWeb = true, kodik = isK, player = pn))
            }
        }

        var note = ""
        if (native.isEmpty()) {
            val list = seen.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}×${it.value}" }
            note = if (seen.keys.any { it.lowercase() == "animelib" }) {
                if (base == null) "Animelib: адрес видео-сервера не получен (в ответе: $list)"
                else "Animelib: в ответе есть плеер, но без ссылок на видео"
            } else {
                "Animelib: сервер не отдал этот плеер (в ответе: ${list.ifEmpty { "пусто" }})"
            }
        }
        val result = native + web
        if (result.isEmpty()) throw ApiException(0, "Для этой серии нет доступного видео")
        return VariantsResult(result, note)
    }

    // ---- Комментарии ----

    data class CommentsPage(val items: List<CommentItem>, val hasNext: Boolean?)

    internal fun commentTypes(target: Discussion) =
        (listOfNotNull(target.session.commentAliases[target.type]) + target.types).distinct()

    internal suspend fun comments(target: Discussion, batch: Int, parent: Int?): CommentsPage {
        val session = target.session
        session.checkCurrent()
        val keys = if (parent == null) listOf("parent_comment")
            else (listOfNotNull(session.replyKeys[target.type]) + listOf("parent_comment", "parent_id", "parent_comment_id")).distinct()
        var last: ApiException? = null
        val types = commentTypes(target)
        for (alias in types) {
            for (key in keys) {
                try {
                    val text = raw("/comments", target.query(batch, alias, parent, key), operation = session)
                    val result = target.parse(J.parse(text), batch, parent)
                    session.checkCurrent()
                    session.commentAliases[target.type] = alias
                    if (parent != null) session.replyKeys[target.type] = key
                    return result
                } catch (e: WrongReplyBranch) {
                    if (key == keys.last()) throw e
                } catch (e: ApiException) {
                    if (e.code != 422 && e.code != 400) throw e
                    last = e
                }
            }
            if (parent != null || batch > 1 || session.commentAliases.containsKey(target.type)) break
        }
        throw last ?: ApiException(0, "Комментарии недоступны")
    }
}
