@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.Prefs
import app.yume.android.data.Site
import app.yume.android.Route
import app.yume.android.Router
import app.yume.android.data.Api
import app.yume.android.data.CatalogFilter
import app.yume.android.data.CatalogPage
import app.yume.android.data.HistoryStore
import app.yume.android.data.SearchHistory
import app.yume.android.data.Sort
import app.yume.android.data.Title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Данные главной живут вне экрана, чтобы не грузиться заново при переключении вкладок. */
object HomeModel {
    var fresh by mutableStateOf(emptyList<Title>())
    var popular by mutableStateOf(emptyList<Title>())
    var newest by mutableStateOf(emptyList<Title>())
    var top by mutableStateOf(emptyList<Title>())
    var loading by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var popularPage = 1
    var popularHasNext by mutableStateOf(true)

    private suspend fun fetch(session: app.yume.android.data.Session, sort: Sort, page: Int = 1): CatalogPage? = try {
        Api.catalog(CatalogFilter(sort = sort), page, session)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private var loadedFor = ""
    val cachedDates = androidx.compose.runtime.mutableStateMapOf<Sort, String>()
    fun reset() {
        loadedFor = ""
        loading = false
        loadingMore = false
        fresh = emptyList()
        popular = emptyList()
        newest = emptyList()
        top = emptyList()
        cachedDates.clear()
        error = null
    }

    private fun cacheKey(sort: Sort) = "home." + sort.name + "." + Site.current.key
    private fun today() = java.time.LocalDate.now().toString()

    private fun cached(sort: Sort): List<Title> = runCatching {
        val raw = app.yume.android.data.KV.getString(cacheKey(sort), null) ?: return emptyList()
        val obj = org.json.JSONObject(raw)
        val a = obj.getJSONArray("items")
        val list = (0 until a.length()).mapNotNull { Title.fromJson(a.getJSONObject(it)) }
        if (list.isNotEmpty()) cachedDates[sort] = obj.getString("day")
        list
    }.getOrDefault(emptyList())

    private suspend fun refresh(sort: Sort, session: app.yume.android.data.Session): CatalogPage? {
        val page = fetch(session, sort)?.takeIf { it.items.isNotEmpty() } ?: return null
        session.checkCurrent()
        val items = org.json.JSONArray(page.items.map { it.toJson() })
        val value = org.json.JSONObject().put("items", items).put("day", today())
        app.yume.android.data.KV.putString(cacheKey(sort), value.toString())
        cachedDates.remove(sort)
        return page
    }

    suspend fun load(force: Boolean = false) {
        if (loading) return
        val session = app.yume.android.data.Sessions.current
        val key = session.site.key
        if (loadedFor != key) {
            fresh = cached(Sort.LAST)
            popular = cached(Sort.VIEWS)
            newest = cached(Sort.NEWEST)
            top = cached(Sort.RATING)
            error = null
            popularHasNext = true
            popularPage = 1
            loadedFor = key
        }
        if (!force && fresh.isNotEmpty() && Sort.LAST !in cachedDates) return
        loading = true
        try {
            coroutineScope {
                // каждая лента показывается, как только загрузится, а не ждёт остальные
                val jobs = listOf(
                    launch { refresh(Sort.LAST, session)?.let { fresh = it.items } },
                    launch {
                        refresh(Sort.VIEWS, session)?.let {
                            popular = it.items
                            popularPage = 1
                            popularHasNext = it.hasNext
                        }
                    },
                    launch { refresh(Sort.NEWEST, session)?.let { newest = it.items } },
                    launch {
                        if (top.isEmpty() || cachedDates[Sort.RATING] != today() || force) {
                            refresh(Sort.RATING, session)?.let { top = it.items }
                        }
                    },
                )
                jobs.forEach { it.join() }
                session.checkCurrent()
                error = if (fresh.isEmpty() && popular.isEmpty() && newest.isEmpty() && top.isEmpty()) {
                    "Не удалось загрузить данные. Проверьте соединение."
                } else {
                    null
                }
            }
        } finally {
            if (session === app.yume.android.data.Sessions.current) loading = false
        }
    }

    suspend fun morePopular() {
        if (loadingMore || !popularHasNext) return
        val session = app.yume.android.data.Sessions.current
        loadingMore = true
        try {
            val r = fetch(session, Sort.VIEWS, popularPage + 1)
            session.checkCurrent()
            if (r != null) {
                val known = popular.map { it.id }.toSet()
                popular = popular + r.items.filter { it.id !in known }
                popularPage += 1
                popularHasNext = r.hasNext && r.items.isNotEmpty()
            } else {
                popularHasNext = false
            }
        } finally {
            if (session === app.yume.android.data.Sessions.current) loadingMore = false
        }
    }
}

@Composable
private fun PosterRow(list: List<Title>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(list, key = { it.id }) { t -> PosterCard(t, onClick = { Nav.push(Route.Detail(t)) }) }
    }
}

@Composable
fun HomeScreen() {
    val scope = rememberCoroutineScope()
    val site = Site.of(Prefs.platform)
    LaunchedEffect(site) { HomeModel.load() }
    var query by remember { mutableStateOf("") }

    val policy = ProfilePrivacy.state
    val history = HistoryStore.items.filter { policy.show(Section.HISTORY) && policy.allows(site,it.title.id) }
    val fresh = HomeModel.fresh.filter { policy.allows(site,it.id) }
    val popular = HomeModel.popular.filter { policy.allows(site,it.id) }
    val newest = HomeModel.newest.filter { policy.allows(site,it.id) }
    val top = HomeModel.top.filter { policy.allows(site,it.id) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        site.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    IconButton(onClick = { scope.launch { HomeModel.load(force = true) } }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Обновить")
                    }
                }
                SearchField(query, onChange = { query = it }, onSubmit = {
                    val q = query.trim()
                    if (q.isNotEmpty()) {
                        SearchHistory.add(q)
                        Router.openCatalog(query = q)
                        query = ""
                    }
                })
            }
        }

        if (site != Site.HENTAI) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (page in listOf("Для вас", "Календарь")) {
                    androidx.compose.material3.FilledTonalButton(
                        onClick = { Nav.push(Route.Library(page)) }, modifier = Modifier.weight(1f),
                    ) { Text(page) }
                }
            }
        }
        val err = HomeModel.error
        if (err != null && fresh.isEmpty()) {
            item {
                CenterMessage(err, retryText = "Повторить", onRetry = { scope.launch { HomeModel.load(force = true) } })
            }
        }

        if (HomeModel.loading && fresh.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                }
            }
        }

        if (history.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(if (site.isAnime) "Продолжить смотреть" else "Продолжить читать", actionText = "Очистить", onAction = { HistoryStore.forSite(site).clearVisible(site) })
                    ContinueHero(history.first())
                    val rest = history.drop(1)
                    if (rest.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(rest, key = { it.title.id }) { h ->
                                ContinueCard(h, onClick = { Nav.push(Route.Detail(h.title)) })
                            }
                        }
                    }
                }
            }
        }

        val pool = top.ifEmpty { popular }
        if (pool.isNotEmpty()) {
            item {
                val day = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)
                TodayHero(pool[day % pool.size])
            }
        }

        if (fresh.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(Sort.LAST.label(site), onClick = { Router.openCatalog(sort = Sort.LAST) })
                    HomeModel.cachedDates[Sort.LAST]?.let { day ->
                        Text("Сохранено · $day", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    PosterRow(fresh.take(14))
                }
            }
        }

        if (popular.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(if (site.isAnime) "Сейчас смотрят" else "Сейчас читают", onClick = { Router.openCatalog(sort = Sort.VIEWS) })
                    HomeModel.cachedDates[Sort.VIEWS]?.let { day ->
                        Text("Сохранено · $day", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        popular.forEachIndexed { i, t ->
                            TitleRow(t, rank = i + 1, onClick = { Nav.push(Route.Detail(t)) })
                        }
                        if (HomeModel.popularHasNext) {
                            OutlinedButton(
                                onClick = { scope.launch { HomeModel.morePopular() } },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (HomeModel.loadingMore) CircularProgressIndicator(Modifier.padding(2.dp)) else Text("Показать ещё")
                            }
                        }
                    }
                }
            }
        }

        if (newest.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader("Новинки", onClick = { Router.openCatalog(sort = Sort.NEWEST) })
                    HomeModel.cachedDates[Sort.NEWEST]?.let { day ->
                        Text("Сохранено · $day", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    PosterRow(newest)
                }
            }
        }

        if (top.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader("Лучшее по рейтингу", onClick = { Router.openCatalog(sort = Sort.RATING) })
                    HomeModel.cachedDates[Sort.RATING]?.let { day ->
                        Text("Сохранено · $day", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    PosterRow(top)
                }
            }
        }
    }
}
