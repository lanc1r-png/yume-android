package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.data.*
import kotlinx.coroutines.*

private class Results<T>(private val session: Session, private val key: (T) -> Int?) {
    val rows = mutableStateListOf<T>()
    var loading by mutableStateOf(false)
    var more by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    private var page = 1

    suspend fun load(request: suspend (Int) -> Pair<List<T>, Boolean>) {
        if (loading || !more) return
        error = null
        loading = true
        try {
            val (data, next) = request(page)
            session.checkCurrent()
            val seen = rows.map(key).toMutableSet()
            val fresh = data.filter { seen.add(key(it)) }
            rows.addAll(fresh)
            more = next && (fresh.isNotEmpty() || page == 1)
            page++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (e is ApiException && e.code == 429) e.message else "Не удалось загрузить"
        } finally {
            loading = false
        }
    }
}

@Composable
private fun More(result: Results<*>, click: () -> Unit) {
    when {
        result.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        result.error != null -> TextButton(onClick = click) { Text(result.error + " · Повторить") }
        result.more -> OutlinedButton(onClick = click) { Text("Показать ещё") }
        result.rows.isEmpty() -> Text("Нет совпадений", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HitRow(hit: SearchHit, note: Boolean = false) {
    val session = remember { Sessions.current }
    Surface(onClick = { if (session === Sessions.current) Parts.open(hit, false) },
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteImage(hit.title.imageUrl, Modifier.size(60.dp, 90.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(hit.site.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(hit.title.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val caption = if (note) hit.annotation else hit.title.authors.orEmpty().joinToString { it.title }
                if (caption.isNotBlank()) Text(caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (Parts.saved(hit.site, hit.title) != null) ResumeAction(hit, compact = true)
        }
    }
}

@Composable
internal fun UniversalResults(raw: String, mode: SearchMode, revision: Int) {
    val session = remember { Sessions.current }
    val query = raw.trim()
    var author by remember(query, mode) { mutableStateOf<NamedItem?>(null) }
    key(session, query, mode, revision, author, ProfilePrivacy.state) {
        val sites = remember { Discovery.sources(session.site) }
        val scope = rememberCoroutineScope()
        val people = remember { Results<NamedItem>(session) { it.id } }
        val sources = remember { sites.associateWith { Results<Title>(session) { it.id } } }
        val selected = author
        val authors = mode == SearchMode.AUTHORS && selected == null
        val remote = mode == SearchMode.ALL || mode == SearchMode.AUTHORS
        var suggestions by remember { mutableStateOf(emptyList<String>()) }
        var matches by remember { mutableStateOf(emptyList<SearchHit>()) }
        var known by remember { mutableStateOf(emptyList<NamedItem>()) }
        var ready by remember { mutableStateOf(false) }
        suspend fun load(site: Site) {
            sources.getValue(site).load { page ->
                val response = Api.search(session, site, query, page, selected?.id)
                response.items to response.hasNext
            }
        }
        suspend fun findPeople() = people.load { page -> Api.people(session, query, page) }
        LaunchedEffect(Nav.stack.isEmpty()) {
            if (Nav.stack.isNotEmpty() || query.isBlank()) return@LaunchedEffect
            delay(150)
            val library = LibrarySearch.snapshot(session)
            val matcher = Discovery.Matcher(query)
            withContext(Dispatchers.Default) {
                val ranked = library.mapNotNull { hit ->
                    ensureActive()
                    val fields = when {
                        mode == SearchMode.NOTES -> listOf(hit.annotation)
                        mode == SearchMode.LIBRARY -> hit.names + hit.title.authors.orEmpty().map { it.title } + hit.annotation
                        else -> hit.names
                    }
                    val score = fields.maxOfOrNull { matcher.score(it) } ?: 0
                    if (score > 0) hit to score else null
                }.sortedByDescending { it.second }.map { it.first }
                val writers = library.flatMap { it.title.authors.orEmpty() }
                    .filter { it.id != null && matcher.score(it.title) > 0 }.distinctBy { it.id }
                val alternatives = if (!remote && ranked.isNotEmpty()) emptyList()
                    else matcher.suggestions(if (authors) writers.map { it.title } else ranked.flatMap { it.names })
                Triple(ranked, writers, alternatives)
            }.let { (hits, writers, alternatives) ->
                session.checkCurrent()
                matches = hits
                known = writers
                suggestions = alternatives
                ready = true
            }
        }
        LaunchedEffect(Unit) {
            if (!remote || query.length < 2) return@LaunchedEffect
            delay(450)
            if (authors) findPeople() else sites.forEach { site -> launch { load(site) } }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp, 6.dp, 14.dp, 150.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (query.isBlank() || (remote && query.length < 2)) {
                item { Text(if (remote) "Введите хотя бы два символа" else "Введите запрос. Поиск только на устройстве.") }
            }
            if (selected != null) {
                item { TextButton(onClick = { author = null }) { Text("‹ Авторы · " + selected.title) } }
            } else if (suggestions.isNotEmpty()) {
                item {
                    Text("Возможно, вы искали", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(suggestions) { word -> SuggestionChip({ CatalogModel.query = word }, { Text(word) }) }
                    }
                }
            }
            if (authors) {
                val list = (known + people.rows).distinctBy { it.id }
                items(list, key = { "author-" + it.id }) { person ->
                    Surface(onClick = { author = person }, shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer) {
                        Text(person.title + "  ›", Modifier.fillMaxWidth().padding(16.dp))
                    }
                }
                if (query.length >= 2 && (known.isEmpty() || people.more || people.error != null)) {
                    item { More(people) { scope.launch { findPeople() } } }
                }
            } else {
                if (selected == null && matches.isNotEmpty()) {
                    item { Text("На устройстве", style = MaterialTheme.typography.titleMedium) }
                    items(matches, key = { "local-" + it.key }) { HitRow(it, mode == SearchMode.NOTES) }
                } else if (!remote && ready) item { Text("Совпадений нет") }
                if (remote && query.length >= 2) {
                    val localKeys = if (selected == null) matches.map { it.key }.toSet() else emptySet()
                    for (site in sites) {
                        val result = sources.getValue(site)
                        item { Text(site.title, style = MaterialTheme.typography.titleLarge) }
                        val hits = result.rows.filter { ProfilePrivacy.state.allows(site,it.id) }.map { SearchHit(site, it) }.filterNot { it.key in localKeys }
                        items(hits, key = { it.key }) { HitRow(it) }
                        if (hits.isEmpty() && result.rows.any { ProfilePrivacy.state.allows(site,it.id) }) item { Text("Уже показано в библиотеке") }
                        item { More(result) { scope.launch { load(site) } } }
                    }
                }
            }
        }
    }
}
