@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import app.yume.android.data.CatalogSettings
import app.yume.android.data.Sessions
import app.yume.android.data.SearchHit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateListOf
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
import app.yume.android.data.FilterOptions
import app.yume.android.data.NamedItem
import app.yume.android.data.SearchHistory
import app.yume.android.data.Sort
import app.yume.android.data.Title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

enum class SearchMode(val label: String) {
    ALL("Все источники"), CURRENT("Каталог"), AUTHORS("Авторы"), LIBRARY("Моя библиотека"), NOTES("Заметки и теги")
}

object CatalogModel {
    var query by mutableStateOf("")
    var mode by mutableStateOf(SearchMode.ALL)
    var applied by mutableStateOf(CatalogFilter())
        private set

    fun applyFilter(value: CatalogFilter) {
        CatalogSettings.save(Site.current, value)
        applied = value
        mode = SearchMode.CURRENT
    }

    val items = mutableStateListOf<Title>()
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var options by mutableStateOf(FilterOptions())
    var optionsLoading by mutableStateOf(false)

    private var page = 1
    var hasNext by mutableStateOf(true)
        private set
    private var generation = 0
    var loadedQuery = ""
        private set

    fun filter() = applied.copy(query = query)

    val activeCount get() = applied.activeCount

    private var loadedSite = ""

    /** После смены платформы фильтры и список от прежнего сайта не подходят. */
    fun reset() {
        loadedSite = "reset"
        optionsLoading = false
        error = null
        loadedQuery = ""
        loadedFilter = null
        syncSite()
    }

    fun syncSite() {
        val k = Site.current.key
        if (loadedSite == k) return
        if (loadedSite.isNotEmpty()) {
            query = ""
            mode = SearchMode.ALL
            options = FilterOptions()
            items.clear()
            generation++
            loading = false
        }
        applied = CatalogSettings.load(Site.current)
        loadedSite = k
    }

    var loadedFilter: CatalogFilter? = null
        private set

    suspend fun reload() {
        loadedFilter = filter()
        generation++
        loadedQuery = query
        page = 1
        hasNext = true
        items.clear()
        error = null
        loading = false
        loadMore()
    }

    suspend fun loadMore() {
        if (!hasNext || loading) return
        loading = true
        val gen = generation
        error = null
        try {
            val r = Api.catalog(filter(), page)
            if (gen != generation) return
            val known = items.map { it.id }.toSet()
            items.addAll(r.items.filter { it.id !in known })
            hasNext = r.hasNext
            page += 1
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == generation) error = e.message ?: "Не удалось загрузить каталог"
        } finally {
            if (gen == generation) loading = false
        }
    }

    suspend fun loadOptions(force: Boolean = false) {
        if (optionsLoading || (!force && !options.isEmpty)) return
        optionsLoading = true
        try {
            options = Api.filterOptions()
        } finally {
            optionsLoading = false
        }
    }
}

@Composable
fun CatalogScreen() {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var showFilters by remember { mutableStateOf(false) }
    var rolling by remember { mutableStateOf(false) }

    val site = Site.of(Prefs.platform)
    val model = CatalogModel
    val query = model.query
    val mode = model.mode
    val universal = mode != SearchMode.CURRENT && (query.isNotBlank() || mode != SearchMode.ALL)
    var revision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(site, Router.pendingQuery, Router.pendingSort) {
        model.syncSite()
        Router.pendingQuery?.let { q ->
            model.query = q.take(160)
            if (q.isBlank()) model.applyFilter(model.applied.copy(sort = Router.pendingSort ?: Sort.RATING))
            else model.mode = SearchMode.ALL
            Router.pendingQuery = null
            Router.pendingSort = null
        }
    }
    LaunchedEffect(site, query, mode, model.applied, revision) {
        if (universal) return@LaunchedEffect
        if (query.isNotBlank()) delay(400)
        if (model.items.isEmpty() || query != model.loadedQuery || model.filter() != model.loadedFilter || revision > 0) {
            gridState.scrollToItem(0)
            model.reload()
        }
    }

    LaunchedEffect(gridState, universal, query, mode, model.applied) {
        if (universal) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (model.items.isNotEmpty() && model.filter() == model.loadedFilter && model.error == null &&
                last >= model.items.size - 5) model.loadMore()
        }
    }

    var randomError by remember(query, mode, model.applied) { mutableStateOf<String?>(null) }
    fun roll() {
        if (rolling) return
        rolling = true
        randomError = null
        val session = Sessions.current
        val f = model.filter()
        scope.launch {
            try {
                for (page in List(3) { Random.nextInt(2, 26) } + 1) {
                    val pick = try {
                        Api.catalog(f, page, session).items.filter { ProfilePrivacy.state.allows(site,it.id) }.randomOrNull()
                    } catch (e: app.yume.android.data.ApiException) {
                        if (e.code == 404 && page != 1) continue else throw e
                    }
                    session.checkCurrent()
                    if (model.filter() != f || model.mode != mode) return@launch
                    if (pick != null) {
                        Nav.push(Route.Detail(pick))
                        return@launch
                    }
                }
                randomError = "Нет совпадений. Попробуйте другие фильтры."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                randomError = e.message ?: "Не удалось выбрать тайтл"
            } finally {
                rolling = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (site == Site.HENTAI) "Приватный поиск" else if (universal) "Поиск" else site.title,
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    if (!universal) {
                        TextButton(onClick = { roll() }, enabled = !rolling) {
                            if (rolling) CircularProgressIndicator(Modifier.padding(2.dp)) else Text("Случайная")
                        }
                        val n = model.activeCount
                        OutlinedButton(onClick = { showFilters = true }) { Text(if (n > 0) "Фильтры ($n)" else "Фильтры") }
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(SearchMode.entries.toList()) { option ->
                        val label = when (option) {
                            SearchMode.ALL -> if (site == Site.HENTAI) "Только Хентай" else "Все три"
                            SearchMode.CURRENT -> "Каталог · " + site.title
                            else -> option.label
                        }
                        FilterChip(mode == option, {
                            if (mode in listOf(SearchMode.NOTES, SearchMode.LIBRARY) &&
                                option !in listOf(SearchMode.NOTES, SearchMode.LIBRARY)) model.query = ""
                            model.mode = option
                        }, { Text(label) })
                    }
                }
                if (!universal) {
                    randomError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val f = model.applied
                    val labels = buildList {
                        add(f.sort.label(site))
                        if (f.hasYear) add(f.yearLabel + " · только с датой")
                        fun group(ids: Set<Int>, values: List<NamedItem>, name: String) {
                            ids.forEach { id -> add(values.find { it.id == id }?.title ?: "$name #$id") }
                        }
                        group(f.genres, model.options.genres, "Жанр")
                        group(f.tags, model.options.tags, "Тег")
                        group(f.types, model.options.types, "Тип")
                        group(f.statuses, model.options.statuses, "Статус")
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(labels) { Pill(it) }
                    }
                }
            }
            if (universal) UniversalResults(query, mode, revision) else LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 146.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val err = CatalogModel.error
                if (err != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        CenterMessage(err, retryText = "Повторить", onRetry = { scope.launch { CatalogModel.loadMore() } })
                    }
                } else if (CatalogModel.items.isEmpty() && !CatalogModel.loading) {
                    item(span = { GridItemSpan(maxLineSpan) }) { CenterMessage("Ничего не найдено") }
                }

                items(CatalogModel.items.filter { ProfilePrivacy.state.allows(site,it.id) }, key = { it.id }) { t ->
                    Column {
                        GridCard(t, onClick = { Nav.push(Route.Detail(t)) })
                        if (Parts.saved(site, t) != null) ResumeAction(SearchHit(site, t))
                    }
                }

                if (CatalogModel.loading) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }

        }
        BottomSearch(
            Modifier.align(Alignment.BottomCenter),
            onSubmit = {
                if (mode != SearchMode.NOTES && mode != SearchMode.LIBRARY) SearchHistory.add(query)
                revision++
            },
            onPickHistory = { q ->
                CatalogModel.query = q
            },
        )
    }

    if (showFilters) FilterSheet({ showFilters = false }) { model.applyFilter(it); revision++; showFilters = false }
}

/** Плавающий поиск внизу экрана: поднимается над клавиатурой, над ним — недавние запросы. */
@Composable
private fun BottomSearch(modifier: Modifier, onSubmit: () -> Unit, onPickHistory: (String) -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val navBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    // Нижняя панель вкладок остаётся под клавиатурой, поэтому поднимаем только на разницу.
    val lift = (imeBottom - (FloatingBarHeight + 16.dp + navBottom)).coerceAtLeast(0.dp)
    Column(
        modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp + lift),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (ProfilePrivacy.state.hidden.isEmpty() && CatalogModel.query.isEmpty() && SearchHistory.items.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SearchHistory.items.toList()) { q ->
                    FilterChip(selected = false, onClick = { onPickHistory(q) }, label = { Text(q) })
                }
                item { TextButton(onClick = { SearchHistory.clear() }) { Text("Очистить") } }
            }
        }
        Surface(
            shape = androidx.compose.foundation.shape.CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            tonalElevation = 3.dp,
        ) {
            SearchField(CatalogModel.query, onChange = { CatalogModel.query = it.take(160) }, onSubmit = onSubmit,
                hint = when (CatalogModel.mode) {
                    SearchMode.NOTES -> "Заметка или #тег · локально"
                    SearchMode.LIBRARY -> "Поиск в библиотеке"
                    SearchMode.AUTHORS -> "Имя автора"
                    else -> "Поиск по названию"
                })
        }
    }
}

@Composable
private fun OptionBlock(title: String, kind: String, list: List<NamedItem>, selected: Set<Int>, toggle: (String, Int) -> Unit) {
    if (list.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in list) {
                val id = item.id ?: continue
                FilterChip(
                    selected = id in selected,
                    onClick = { toggle(kind, id) },
                    label = { Text(item.title) },
                )
            }
        }
    }
}

@Composable
private fun FilterSheet(onDismiss: () -> Unit, apply: (CatalogFilter) -> Unit) {
    var draft by remember { mutableStateOf(CatalogModel.applied) }
    var from by remember { mutableStateOf(draft.from?.toString().orEmpty()) }
    var to by remember { mutableStateOf(draft.to?.toString().orEmpty()) }
    val valid = CatalogSettings.valid(from, to)
    fun toggle(kind: String, id: Int) {
        fun flip(set: Set<Int>) = if (id in set) set - id else set + id
        draft = when (kind) {
            "genres" -> draft.copy(genres = flip(draft.genres))
            "tags" -> draft.copy(tags = flip(draft.tags))
            "types" -> draft.copy(types = flip(draft.types))
            else -> draft.copy(statuses = flip(draft.statuses))
        }
    }
    val site = Site.of(Prefs.platform)
    val scope = rememberCoroutineScope()
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(Unit) { CatalogModel.loadOptions() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(
            Modifier.weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text("Фильтры", style = MaterialTheme.typography.headlineSmall)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Сортировка", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in Sort.entries) {
                        FilterChip(
                            selected = draft.sort == s,
                            onClick = { draft = draft.copy(sort = s) },
                            label = { Text(s.label(site)) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Год выхода", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val numbers = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
                    OutlinedTextField(from, { from = it }, Modifier.weight(1f), label = { Text("С") }, singleLine = true, keyboardOptions = numbers)
                    OutlinedTextField(to, { to = it }, Modifier.weight(1f), label = { Text("По") }, singleLine = true, keyboardOptions = numbers)
                }
                if (!valid) Text("Укажите годы от 1800 до " + CatalogSettings.upper + " по возрастанию.", color = MaterialTheme.colorScheme.error)
                TextButton(enabled = from.length == 4, onClick = { to = from }) { Text("Только этот год") }
                Text("Тайтлы без даты не попадут в выдачу.", style = MaterialTheme.typography.bodySmall)
            }
            if (CatalogModel.optionsLoading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.padding(2.dp))
                    Text("Загружаю жанры и теги…")
                }
            } else if (CatalogModel.options.isEmpty) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Не удалось загрузить жанры и теги.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { scope.launch { CatalogModel.loadOptions(force = true) } }) { Text("Повторить") }
                }
            }

            if (!CatalogModel.optionsLoading && !CatalogModel.options.isEmpty) {
                val missing = listOfNotNull(
                    "типы".takeIf { CatalogModel.options.types.isEmpty() },
                    "статусы".takeIf { CatalogModel.options.statuses.isEmpty() },
                    "жанры".takeIf { CatalogModel.options.genres.isEmpty() },
                    "теги".takeIf { CatalogModel.options.tags.isEmpty() },
                )
                if (missing.isNotEmpty()) Text("Источник не предоставил " + missing.joinToString() + ". Можно сбросить прежний выбор.")
            }
            OptionBlock("Тип", "types", CatalogModel.options.types, draft.types, ::toggle)
            OptionBlock("Статус", "statuses", CatalogModel.options.statuses, draft.statuses, ::toggle)
            OptionBlock("Жанры", "genres", CatalogModel.options.genres, draft.genres, ::toggle)
            OptionBlock("Теги", "tags", CatalogModel.options.tags, draft.tags, ::toggle)

        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { draft = CatalogFilter(); from = ""; to = "" }, modifier = Modifier.weight(1f)) {
                Text("Сбросить")
            }
            Button(enabled = valid, onClick = {
                apply(draft.copy(from = from.toIntOrNull(), to = to.toIntOrNull()))
            }, modifier = Modifier.weight(1f)) { Text("Показать") }
        }
    }
}
