package app.yume.android.ui

import app.yume.android.data.ProfilePrivacy
import app.yume.android.data.Section

import android.content.pm.ActivityInfo
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.yume.android.data.*
import kotlinx.coroutines.*
import okhttp3.Request

internal data class LayoutPrefs(
    val rtl: Boolean = false,
    val spreads: Boolean = false,
    val width: Boolean = false,
    val gap: Int = 0,
    val trim: Int = 0,
    val seconds: Int = 8,
    val continuous: Boolean = false,
) {
    fun save(key: String) = KV.putString(key, listOf(rtl, spreads, width, gap, trim, seconds, continuous).joinToString("|"))

    companion object {
        fun read(key: String): LayoutPrefs {
            val parts = KV.getString(key, null)?.split("|") ?: return LayoutPrefs()
            return runCatching { LayoutPrefs(parts[0].toBoolean(), parts[1].toBoolean(), parts[2].toBoolean(),
                parts[3].toInt().coerceIn(0,32), parts[4].toInt().coerceIn(0,15),
                parts[5].toInt().coerceIn(2,60), parts[6].toBoolean()) }.getOrDefault(LayoutPrefs())
        }
    }
}

@Composable
internal fun ReaderOptions(p: LayoutPrefs, change: (LayoutPrefs) -> Unit, locked: Boolean, lock: (Boolean) -> Unit) {
    @Composable fun Option(text: String, value: Boolean, set: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f))
            Switch(value, set)
        }
    }
    Option("Блокировка ориентации", locked, lock)
    Option("Страницы справа налево", p.rtl) { change(p.copy(rtl = it)) }
    Option("Развороты в режиме страниц", p.spreads) { change(p.copy(spreads = it)) }
    Option("По ширине вместо целой страницы", p.width) { change(p.copy(width = it)) }
    Option("Переход в конце без кнопки", p.continuous) { change(p.copy(continuous = it)) }
    Text("Межстраничный зазор · " + p.gap + " dp")
    Slider(p.gap.toFloat(), { change(p.copy(gap = it.toInt())) }, valueRange = 0f..32f)
    Text("Скрыть боковые поля · " + p.trim + "%")
    Slider(p.trim.toFloat(), { change(p.copy(trim = it.toInt())) }, valueRange = 0f..15f)
    Text("Автолистание · " + p.seconds + " с")
    Slider(p.seconds.toFloat(), { change(p.copy(seconds = it.toInt())) }, valueRange = 2f..60f)
}

@Composable
internal fun OrientationLock(locked: Boolean) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, locked) {
        val previous = activity?.requestedOrientation
        if (locked) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose { if (locked && previous != null) activity.requestedOrientation = previous }
    }
}

@Composable
internal fun PageActions(session: Session, title: Title, visit: ReaderVisit?, shown: Int,
                         jump: (Bookmark) -> Unit, export: (String) -> Unit) {
    val key = title.readKeyFor(session.site)
    val anchor = visit?.position
    val url = visit?.ready?.get(shown)
    if (visit != null && anchor != null && anchor.locate(visit.pages) == shown && url != null) {
        TextButton(onClick = {
            session.checkCurrent()
            BookmarkStore.add(Bookmark(titleKey = key, chapterID = visit.chapter.id,
                chapterLabel = visit.chapter.title, position = anchor.slot, isText = false,
                snippet = "Страница " + (anchor.slot + 1), pageId = anchor.stable, fraction = anchor.fraction))
        }) { Text("Добавить закладку") }
        if (ProfilePrivacy.state.shared(session.site,title.id)) TextButton(onClick = { export(url) }) { Text("Сохранить оригинал") }
    }
    for (b in BookmarkStore.forTitle(key).filter { !it.isText }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(modifier = Modifier.weight(1f), onClick = { jump(b) }) {
                Text(b.chapterLabel + " · стр. " + (b.position + 1) + " " + b.note)
            }
            TextButton(onClick = { session.checkCurrent(); BookmarkStore.remove(b.id) }) { Text("Снять") }
        }
    }
}

// Keep the result registration outside the transient settings sheet.
@Composable
internal fun rememberOriginalExport(session: Session): (String) -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(session) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { uri ->
        val url = pending
        pending = null
        if (url != null && uri != null) scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    session.checkCurrent()
                    if (url.startsWith("file:")) {
                        val source = java.io.File(requireNotNull(android.net.Uri.parse(url).path))
                        require(source.canonicalPath.startsWith(java.io.File(ctx.filesDir, "Offline08/" + session.owner + "/" + session.site.key).canonicalPath + "/"))
                        source.inputStream().use { input ->
                            requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).use { out ->
                                require(input.copyTo(out) == source.length())
                            }
                        }
                        return@withContext
                    }
                    val req = Request.Builder().url(url).header("Referer", session.site.referer)
                        .header("User-Agent", Api.UA).build()
                    Api.httpClient.newCall(req).execute().use { response ->
                        val body = requireNotNull(response.body)
                        require(response.isSuccessful && body.contentType()?.type == "image")
                        session.checkCurrent()
                        requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            val stream = body.byteStream()
                            val buffer = ByteArray(65536)
                            var size = 0L
                            while (true) {
                                ensureActive()
                                session.checkCurrent()
                                val n = stream.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                size += n
                            }
                            require(size > 0 && (body.contentLength() < 0 || body.contentLength() == size))
                        }
                    }
                }
                "Оригинал сохранён"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "Не удалось сохранить оригинал" }
            Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
        }
    }
    return { url ->
        pending = url
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        picker.launch("Yume-" + System.currentTimeMillis() + if (ext in setOf("jpg","jpeg","png","webp","avif","gif")) ".$ext" else "")
    }
}
