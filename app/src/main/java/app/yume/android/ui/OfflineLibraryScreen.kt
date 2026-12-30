package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.Prefs
import app.yume.android.Route
import app.yume.android.data.*

@Composable
internal fun ProtectChapter(session: Session, title: Int, chapter: Int?) {
    if (session.owner == "pending" || chapter == null || chapter <= 0 || title <= 0 || !session.site.isBook) return
    val key = DownloadKey(session.owner, session.site, title, chapter)
    DisposableEffect(session, key) {
        DownloadManager.protect(key, true)
        onDispose { DownloadManager.protect(key, false) }
    }
}

private fun selectDownload(d: Download, read: Boolean) {
    val k = d.key
    if (d !in DownloadManager.visible) return
    val switch = Sessions.current.site != k.site
    if (switch) Prefs.selectPlatform(k.site.key)
    if (!k.matches(Sessions.current)) return
    if (switch) Nav.push(Route.Offline())
    if (read) Parts.local(d.book.title, k.chapter)?.let { Nav.push(it) }
    else DownloadManager.find(k.title, k.chapter)?.let { DownloadManager.resume(it) }
}

@Composable
fun OfflineLibraryScreen(onClose: () -> Unit) {
    val list = DownloadManager.visible.filter { ProfilePrivacy.state.allows(it.key.site,it.key.title) }
    var trip by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<List<Download>>(emptyList()) }
    val shown = if (trip) list.filter { it.pinned } else list
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader("Скачанные", onClose, subtitle = "Готово ${list.count { it.phase == Phase.READY }} из ${list.size} · ${DownloadManager.sizeText()}") {
            TextButton({ confirm = shown.filter { DownloadManager.canRemove(it) } },
                enabled = shown.any { DownloadManager.canRemove(it) }) { Text("Очистить") }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton({ Nav.push(Route.MyFiles()) }) { Text("Мои файлы") }
            FilterChip(!trip, { trip = false }, { Text("Все") })
            FilterChip(trip, { trip = true }, { Text("В дорогу") })
        }
        if (Prefs.offWifi) Text("Загрузка только по безлимитному Wi-Fi", Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall)
        if (shown.isEmpty()) CenterMessage(if (trip) "Закрепите главы, чтобы взять их в дорогу." else "Выберите главы для скачивания в карточке книги.")
        LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((_, group) in shown.groupBy { it.key.site to it.key.title }) {
                val first = group.first()
                val book = first.book.title
                val site = first.key.site
                val order = first.book.chapters.mapIndexed { i, ch -> ch.id to i }.toMap()
                val entries = group.sortedBy { order[it.key.chapter] ?: Int.MAX_VALUE }
                item {
                    Text(book.displayTitle, style = MaterialTheme.typography.titleLarge)
                    Text(site.title, style = MaterialTheme.typography.bodyMedium)
                    val ready = entries.filter { it.phase == Phase.READY }
                    val saved = Parts.saved(site, book)
                    val resume = ready.firstOrNull { it.key.chapter == saved } ?: ready.firstOrNull()
                    if (resume != null) Button({ selectDownload(resume, true) }) { Text("Продолжить") }
                    if (site != Sessions.current.site) TextButton({ Prefs.selectPlatform(site.key); Nav.push(Route.Offline()) }) {
                        Text("Переключиться для загрузки")
                    }
                }
                items(entries, key = { it.key.id }) { d ->
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("Том ${d.chapter.volume} · ${d.chapter.title}", style = MaterialTheme.typography.titleMedium)
                            Text(d.phase.label + " · %.1f МБ".format(d.bytes / 1048576.0))
                            if (d.note.isNotBlank()) Text(d.note, color = MaterialTheme.colorScheme.primary)
                            Row {
                                when (d.phase) {
                                    Phase.READY -> TextButton({ selectDownload(d, true) }) { Text("Открыть") }
                                    Phase.RUNNING, Phase.QUEUED -> TextButton({ DownloadManager.pause(d) }) { Text("Пауза") }
                                    Phase.CHECKING -> Unit
                                    else -> TextButton({ selectDownload(d, false) }) {
                                        Text(when (d.phase) {
                                            Phase.PARTIAL -> "Ремонт"
                                            Phase.PAUSED -> "Возобновить"
                                            else -> "Повторить"
                                        })
                                    }
                                }
                                TextButton({ DownloadManager.pin(d) }, enabled = d.phase != Phase.CHECKING) {
                                    Text(if (d.pinned) "Открепить" else "Закрепить")
                                }
                            }
                            Row {
                                if (d.phase == Phase.READY) TextButton({ DownloadManager.check(d) }) { Text("Проверить") }
                                TextButton({ confirm = listOf(d) }, enabled = DownloadManager.canRemove(d)) { Text("Удалить") }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirm.isNotEmpty()) AlertDialog(onDismissRequest = { confirm = emptyList() },
        title = { Text("Удалить выбранные главы (${confirm.size})?") },
        text = { Text("Открытые и закреплённые главы останутся на устройстве.") },
        confirmButton = { TextButton({ confirm.forEach { DownloadManager.remove(it) }; confirm = emptyList() }) { Text("Удалить") } },
        dismissButton = { TextButton({ confirm = emptyList() }) { Text("Отмена") } })
}
