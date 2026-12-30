package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.Route
import app.yume.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LibraryScreen(page: String) {
    val session = remember { Sessions.current }
    val site = session.site
    if (site == Site.HENTAI && page != "Коллекции") return
    val shelves = remember(session, Shelves.revision.intValue) { runCatching { Shelves.read(site) }.getOrNull() }
    val titles = FavoritesStore.items.filter { ProfilePrivacy.state.allows(site,it.id) }.distinctBy { it.id }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader(page, Nav::pop)
        if (shelves == null) {
            CenterMessage("Не удалось прочитать коллекции. Данные сохранены без изменений.")
            return@Column
        }
        when (page) {
            "Коллекции" -> Collections(session, titles, shelves)
            "Для вас" -> Picks(session, titles, shelves)
            "Календарь" -> CalendarList(session, titles, shelves)
        }
    }
}

@Composable
private fun LibraryRow(t: Title, subtitle: String, controls: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth().clickable { Nav.push(Route.Detail(t)) },
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(t.imageUrl, Modifier.size(52.dp, 76.dp).clip(RoundedCornerShape(10.dp)))
                Column {
                    Text(t.displayTitle, style = MaterialTheme.typography.titleMedium)
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium)
                }
            }
            controls()
        }
    }
}

@Composable
private fun Strip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun Choice(label: String, selected: Boolean, click: () -> Unit) {
    FilterChip(selected, click, label = { Text(label) })
}

@Composable
private fun Collections(session: Session, titles: List<Title>, data: Shelves) {
    var filter by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var editor by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val folders = data.marks.values.flatMap { it.folders }.distinct().sorted()
    val tags = data.marks.values.flatMap { it.tags }.distinct().sorted()
    val book = session.site.isBook
    val rule = data.rules[filter.removePrefix("r:")].takeIf { filter.startsWith("r:") }
    val shown = titles.filter { t ->
        val m = data[t.id]
        when {
            rule != null -> rule.matches(m, FavMetaStore.status(t), FavMetaStore.newCount(t) > 0)
            filter.startsWith("f:") -> filter.drop(2) in m.folders
            filter.startsWith("#") -> filter.drop(1) in m.tags
            filter == "sub" -> m.follow
            else -> true
        }
    }
    val targets = shown.filter { it.id in selected }
    fun select(key: String) { filter = key; selected = emptySet() }
    Column(Modifier.padding(horizontal = 14.dp)) {
        Strip {
            Choice("Все", filter.isEmpty()) { select("") }
            if (session.site != Site.HENTAI) Choice("Подписки", filter == "sub") { select("sub") }
            for (name in folders) Choice(name, filter == "f:$name") { select("f:$name") }
            for (name in data.rules.keys) Choice("Умная · $name", filter == "r:$name") { select("r:$name") }
            for (name in tags) Choice("#$name", filter == "#$name") { select("#$name") }
        }
        Strip {
            if (targets.isNotEmpty()) {
                FilledTonalButton(onClick = { editor = "Изменить" }) { Text("Изменить · " + targets.size) }
                TextButton(onClick = { selected = emptySet() }) { Text("Снять выбор") }
            } else {
                TextButton(onClick = { editor = "Новая подборка" }) { Text("Создать умную") }
                if (rule != null) TextButton(onClick = { editor = "Правила" }) { Text("Правила") }
            }
            if (shown.isNotEmpty()) TextButton(onClick = { selected = shown.map { it.id }.toSet() }) { Text("Выбрать все") }
        }
        if (targets.isEmpty()) Text("Выберите тайтлы, чтобы добавить их в коллекцию или изменить метки.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shown.isEmpty()) item { Text(if (titles.isEmpty()) "Добавьте тайтл в избранное" else "Нет совпадений") }
            items(shown, key = { it.id }) { t ->
                val m = data[t.id]
                val info = listOfNotNull(FavMetaStore.status(t)?.title(book), m.score.takeIf { it > 0 }?.let { "$it/10" },
                    m.folders.joinToString().ifEmpty { null }, m.tags.joinToString(" ") { "#$it" }.ifEmpty { null },
                    if (m.follow) "Подписка" else null).joinToString(" · ")
                LibraryRow(t, info) {
                    Choice(if (t.id in selected) "Выбрано" else "Выбрать", t.id in selected) {
                        selected = if (t.id in selected) selected - t.id else selected + t.id
                    }
                }
            }
        }
    }
    if (removing) AlertDialog(onDismissRequest = { removing = false },
        title = { Text("Удалить подборку?") },
        text = { Text("Исчезнет только правило. Тайтлы и их метки останутся.") },
        confirmButton = {
            TextButton(onClick = {
                Shelves.save(session, data.copy(rules = data.rules - filter.drop(2)))
                select("")
                removing = false
            }) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Отмена") } })
    editor?.let { action ->
        val editing = action == "Правила"
        val smart = action != "Изменить"
        val initial = rule.takeIf { editing }
        var name by remember { mutableStateOf(if (editing) filter.drop(2) else "") }
        var tag by remember { mutableStateOf(initial?.tag.orEmpty()) }
        var rating by remember { mutableStateOf(initial?.min ?: if (smart) 0 else -1) }
        var status by remember { mutableStateOf(initial?.status) }
        var setStatus by remember { mutableStateOf(false) }
        var fresh by remember { mutableStateOf(initial?.fresh ?: false) }
        var removeFolder by remember { mutableStateOf(false) }
        var removeTag by remember { mutableStateOf(false) }
        var follow by remember { mutableStateOf<Boolean?>(null) }
        val folder = name.trim()
        val label = tag.trim().removePrefix("#").trim()
        val valid = if (smart) folder.isNotBlank() && (editing || folder !in data.rules)
            else targets.isNotEmpty() && (folder.isNotBlank() || label.isNotBlank() || setStatus || rating >= 0 || follow != null)
        AlertDialog(onDismissRequest = { editor = null }, title = { Text(action) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (smart) "Все условия действуют вместе. Состав обновляется автоматически."
                    else "Выбрано · " + targets.size + ". Пустые поля сохранят прежние значения.")
                OutlinedTextField(name, { name = it.take(64) }, enabled = !editing, singleLine = true,
                    label = { Text(if (smart) "Название подборки" else "Коллекция") })
                if (smart && !editing && folder in data.rules) Text("Название уже занято")
                if (!smart) Strip {
                    for (f in folders) Choice(f, folder == f) { name = f }
                }
                if (!smart && folder.isNotEmpty()) Choice("Убрать из коллекции", removeFolder) { removeFolder = !removeFolder }
                OutlinedTextField(tag, { tag = it.take(64) }, singleLine = true, label = { Text("Тег") })
                Strip { for (s in tags) Choice("#$s", label == s) { tag = s } }
                if (!smart && label.isNotEmpty()) Choice("Снять тег", removeTag) { removeTag = !removeTag }
                Text(if (smart) "Минимальная оценка" else "Личная оценка")
                Strip {
                    for (n in (if (smart) 0 else -1)..10) Choice(when(n) {
                        -1 -> "Оставить"
                        0 -> if (smart) "Любая" else "Снять"
                        else -> n.toString()
                    }, rating == n) { rating = n }
                }
                Text("Статус")
                Strip {
                    if (!smart) Choice("Оставить", !setStatus) { setStatus = false; status = null }
                    Choice(if (smart) "Любой" else "Без статуса", status == null && (smart || setStatus)) {
                        setStatus = true; status = null
                    }
                    for (s in ListStatus.entries) Choice(s.title(book), status == s) { setStatus = true; status = s }
                }
                if (smart) {
                    Choice("Есть новые части", fresh) { fresh = !fresh }
                    if (editing) TextButton(onClick = { editor = null; removing = true }) { Text("Удалить подборку") }
                }
                else if (session.site != Site.HENTAI) Strip {
                    Choice("Подписаться", follow == true) { follow = if (follow == true) null else true }
                    Choice("Отписаться", follow == false) { follow = if (follow == false) null else false }
                }
            }
        }, confirmButton = {
            TextButton(enabled = valid, onClick = {
                session.checkCurrent()
                if (smart) {
                    Shelves.save(session, data.copy(rules = data.rules + (folder to Rule(status, label, rating, fresh))))
                    select("r:$folder")
                } else {
                    val ids = targets.map { it.id }.toSet()
                    Shelves.save(session, data.edit(ids) { m ->
                        m.copy(folders = when {
                            folder.isEmpty() -> m.folders
                            removeFolder -> m.folders - folder
                            else -> m.folders + folder
                        }, tags = when {
                            label.isEmpty() -> m.tags
                            removeTag -> m.tags - label
                            else -> m.tags + label
                        }, score = if (rating < 0) m.score else rating, follow = follow ?: m.follow)
                    })
                    if (setStatus) FavMetaStore.setStatuses(targets, status)
                    select("")
                }
                editor = null
            }) { Text("Сохранить") }
        }, dismissButton = { TextButton(onClick = { editor = null }) { Text("Отмена") } })
    }
}

@Composable
private fun Picks(session: Session, titles: List<Title>, data: Shelves) {
    val pool = HomeModel.popular + HomeModel.newest + HomeModel.fresh + HomeModel.top
    val picks = suggest(session.site, data, titles, pool.filter { ProfilePrivacy.state.shared(session.site,it.id) })
    LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Здесь учитываются ваше избранное, оценки и ответы на этом устройстве.")
            if (data.marks.values.any { it.vote < 0 }) TextButton(onClick = {
                Shelves.save(session, data.copy(marks = data.marks.mapValues { (_, mark) ->
                    if (mark.vote < 0) mark.copy(vote = 0) else mark
                }))
            }) { Text("Вернуть скрытые") }
        }
        if (picks.isEmpty()) item { Text(if (HomeModel.loading) "Загружаем…" else "Пока нет предложений. Обновите главную.") }
        items(picks, key = { it.title.id }) { pick ->
            val id = pick.title.id
            val liked = data[id].vote > 0
            LibraryRow(pick.title, pick.reason) {
                Strip {
                    Choice("Нравится", liked) {
                        Shelves.save(session, data.edit(setOf(id)) { it.copy(vote = if (liked) 0 else 1) })
                    }
                    TextButton(onClick = {
                        Shelves.save(session, data.edit(setOf(id)) { it.copy(vote = -1) })
                    }) { Text("Не интересно") }
                }
            }
        }
    }
}

@Composable
private fun CalendarList(session: Session, titles: List<Title>, data: Shelves) {
    var onlyFollowed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val anime = session.site.isAnime
    val zone = ZoneId.systemDefault()
    val now = System.currentTimeMillis()
    val relevant = titles.filter { !onlyFollowed || data[it.id].follow }
    val events = relevant.flatMap { t -> FavUpdater.state(t).events.map { t to it } }
    val sorted = events.filter { it.second.at > now }.sortedBy { it.second.at } +
        events.filter { it.second.at <= now }.sortedByDescending { it.second.at }
    val dates = sorted.groupBy { Instant.ofEpochMilli(it.second.at).atZone(zone).toLocalDate() }
    val failed = relevant.count { FavUpdater.state(it).failed != null }
    Column(Modifier.padding(horizontal = 14.dp)) {
        Strip {
            Choice("Избранное", !onlyFollowed) { onlyFollowed = false }
            Choice("Подписки", onlyFollowed) { onlyFollowed = true }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(if (anime) "Время эфира не подтверждает перевод. Часовой пояс · " + zone.id
                    else "Даты добавления глав на сайте · " + zone.id)
                if (failed > 0) Text("Часть данных не обновилась. Показаны сохранённые даты.")
                if (events.isEmpty()) Text(when {
                    onlyFollowed && relevant.isEmpty() -> "Подпишитесь на тайтлы в коллекциях."
                    FavUpdater.checking -> "Идёт проверка избранного…"
                    else -> "Нет подтверждённых дат. Проверьте обновления избранного."
                })
                TextButton(onClick = { Nav.push(Route.NewInFavorites()) }) { Text("Обновления") }
            }
            for ((day, group) in dates) {
                item { Text(day.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")), style = MaterialTheme.typography.titleLarge) }
                items(group, key = { (t, e) -> t.id.toString() + "/" + e.id }) { (t, e) ->
                    val time = Instant.ofEpochMilli(e.at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
                    val part = if (anime) "Серия" else "Глава"
                    val kind = if (e.scheduled) "По расписанию" else "На сайте"
                    LibraryRow(t, "$part " + e.number + " · " + kind + " · " + time) {
                        val follow = data[t.id].follow
                        Strip {
                            Choice(if (follow) "Вы подписаны" else "Подписаться", follow) {
                                Shelves.save(session, data.edit(setOf(t.id)) { it.copy(follow = !follow) })
                            }
                        }
                        if (anime) {
                            var result by remember(e) { mutableStateOf("Перевод не проверен") }
                            var busy by remember(e) { mutableStateOf(false) }
                            Text(result, style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        val type = Api.translation(session, t.id, e.id)
                                        session.checkCurrent()
                                        result = type?.let { "На сайте указан перевод · " + it } ?: "Перевод не подтверждён"
                                    } catch (ex: CancellationException) {
                                        throw ex
                                    } catch (_: Exception) {
                                        result = "Не удалось проверить перевод"
                                    } finally { busy = false }
                                }
                            }) { Text(if (busy) "Проверяем…" else "Проверить перевод") }
                        }
                    }
                }
            }
        }
    }
}
