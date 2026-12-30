@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.yume.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.Prefs
import app.yume.android.Route
import app.yume.android.ShellPolicy
import app.yume.android.data.*

internal object Parts {
    fun saved(site: Site, title: Title): Int? {
        val previous = HistoryStore.forSite(site).items.firstOrNull { it.title.id == title.id }?.chapterId
        if (site.isAnime) return previous
        return ReadStore.lastChapter(title.readKeyFor(site)) ?: previous
    }

    fun route(site: Site, title: Title, chapters: List<Chapter>, episodes: List<EpisodeShort>, id: Int?): Route? {
        if (site.isAnime) {
            val i = ShellPolicy.position(episodes.map { it.id }, id ?: episodes.firstOrNull()?.id ?: return null)
            return i?.let { Route.Player(title, episodes, it) }
        }
        val i = ShellPolicy.position(chapters.map { it.id }, id ?: chapters.firstOrNull()?.id ?: return null)
            ?: return null
        return if (site.isRanobe) Route.Novel(title, chapters, i) else Route.Reader(title, chapters, i)
    }

    fun local(title: Title, target: Int): Route? {
        val site = Sessions.current.site
        val entry = DownloadManager.find(title.id, target) ?: return null
        val saved = DownloadManager.visible.filter {
            it.key.site == site && it.key.title == title.id && it.phase in setOf(Phase.READY, Phase.CHECKING)
        }.map { it.chapter.id }.toSet()
        val all = entry.book.chapters
        val range = ShellPolicy.contiguous(all.map { it.id }, saved, target) ?: return null
        val chapters = all.slice(range)
        val start = chapters.indexOfFirst { it.id == target }
        return if (site.isRanobe) Route.Novel(entry.book.title, chapters, start, true)
            else Route.Reader(entry.book.title, chapters, start, true)
    }

    fun open(hit: SearchHit, resume: Boolean) {
        require(hit.site in Discovery.sources(Site.current))
        if (hit.site != Site.current) {
            val previous = CatalogModel.query
            val scope = CatalogModel.mode
            Prefs.selectPlatform(hit.site.key)
            CatalogModel.query = previous
            CatalogModel.mode = scope
        }
        val target = if (resume) saved(hit.site, hit.title) else null
        if (target != null && hit.site.isBook) {
            local(hit.title, target)?.let { Nav.push(it); return }
        }
        Nav.push(Route.Detail(hit.title, target))
    }

    fun matches(query: String, number: String?, name: String?): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        if (q.toDoubleOrNull() != null) return q == number || q.toDoubleOrNull() == number?.toDoubleOrNull()
        return ShellPolicy.matches(q, name.orEmpty() + " " + number.orEmpty())
    }
}

@Composable
internal fun ResumeAction(hit: SearchHit, compact: Boolean = false, onResume: (() -> Unit)? = null) {
    val session = remember { Sessions.current }
    val click = {
        if (session === Sessions.current) {
            if (onResume == null) Parts.open(hit, true) else onResume()
        }
    }
    if (compact) {
        FilledIconButton(onClick = click, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.PlayArrow, "Продолжить")
        }
    } else {
        Button(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Default.PlayArrow, null)
            Spacer(Modifier.width(6.dp))
            Text("Продолжить")
        }
    }
}

@Composable
internal fun PartPicker(title: Title, chapters: List<Chapter>, episodes: List<EpisodeShort>, onSelected: ((Int) -> Unit)? = null, close: () -> Unit) {
    val site = Site.current
    val anime = site.isAnime
    var query by remember { mutableStateOf("") }
    var volume by remember { mutableStateOf<String?>(null) }
    val volumes = remember(chapters, episodes) {
        (if (anime) episodes.mapNotNull { it.season } else chapters.map { it.volume }).distinct()
    }
    val options = remember(query, volume, chapters, episodes) {
        if (anime) episodes.filter { (volume == null || it.season == volume) && Parts.matches(query, it.number, it.name) }
            .map { it.id to listOfNotNull(it.season?.let { s -> "Сезон $s" }, it.title).joinToString(" · ") }
        else chapters.filter { (volume == null || it.volume == volume) && Parts.matches(query, it.number, it.name) }
            .map { it.id to "Том ${it.volume} · ${it.title}" }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (anime) "Выбор серии" else "Выбор главы", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Номер или название") })
            if (volumes.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(volume == null, { volume = null }, { Text("Все") }) }
                items(volumes) { v ->
                    FilterChip(volume == v, { volume = v }, { Text(if (anime) "Сезон $v" else "Том $v") })
                }
            }
            if (options.isEmpty()) Text("Совпадений нет. Измените номер или название.")
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 32.dp)) {
                items(options) { (id, label) ->
                    Surface(onClick = {
                        close()
                        if (onSelected != null) onSelected(id)
                        else Parts.route(site, title, chapters, episodes, id)?.let(Nav::push)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(label, Modifier.padding(vertical = 14.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Annotation(title: Title) {
    val session = remember { Sessions.current }
    var saved by remember(title.id) { mutableStateOf(LibrarySearch.text(session.site, title.id)) }
    var editing by remember { mutableStateOf(false) }
    TextButton(onClick = { editing = true }) {
        Text(saved.ifEmpty { "Добавить заметку или #тег" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (editing) {
        var text by remember { mutableStateOf(saved) }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("Личная заметка") }, text = {
            OutlinedTextField(text, { text = it.take(4000) }, label = { Text("Текст и #теги") }, maxLines = 6)
        }, confirmButton = {
            TextButton(onClick = {
                LibrarySearch.save(session, title, text)
                saved = text.trim()
                editing = false
            }) { Text("Сохранить") }
        }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Отмена") } })
    }
}
