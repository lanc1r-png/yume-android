@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.yume.android.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.yume.android.data.MangaTitlePrefs
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.yume.android.Prefs
import app.yume.android.Route
import app.yume.android.data.Api
import app.yume.android.data.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.calculateCentroid
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt
import app.yume.android.data.KV
import app.yume.android.data.MangaPage

import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

internal fun readerImageKey(session: Session, url: String) =
    "reader/" + session.owner + "/" + session.site.key + "/" + url

private fun pageRequest(ctx: Context, session: Session, url: String): ImageRequest.Builder {
    val key = readerImageKey(session,url)
    return ImageRequest.Builder(ctx).data(url).diskCacheKey(key).memoryCacheKey(key)
}

private fun prefetch(ctx: Context, session: Session, urls: List<String>) {
    val loader = SingletonImageLoader.get(ctx)
    for (u in urls) {
        loader.enqueue(
            pageRequest(ctx, session, u)
                .size(64, 64)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build(),
        )
    }
}

@Composable
fun ReaderScreen(route: Route.Reader, onClose: () -> Unit,
    loadPages: suspend (String, Chapter, Session) -> List<MangaPage> = Api::pages,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val title = route.title
    val chapters = route.chapters

    var index by remember { mutableIntStateOf(route.start.coerceIn(0, maxOf(chapters.size - 1, 0))) }
    var incoming by remember { mutableStateOf<ReaderVisit?>(null) }
    var visit by remember(index) {
        mutableStateOf(incoming?.takeIf { it.chapter == chapters.getOrNull(index) })
    }
    val pages = visit?.pages.orEmpty()
    var jump by remember { mutableStateOf<Bookmark?>(null) }
    var restart by remember(index) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var chromeHidden by remember { mutableStateOf(false) }
    var showComments by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var shown by remember(index) { mutableIntStateOf(0) }
    val session = remember { app.yume.android.data.Sessions.current }
    ProtectChapter(session, title.id, chapters.getOrNull(index)?.id)
    suspend fun content(c: Chapter): List<MangaPage> {
        val local = DownloadManager.local(session, title.id, c.id, route.localOnly)
        if (local != null) return local.pages
        val slug = requireNotNull(title.slugUrl) { "Нет адреса тайтла" }
        return loadPages(slug, c, session)
    }
    val layoutKey = "reader.layout." + session.site.key + "." + title.id
    var layout by remember { mutableStateOf(LayoutPrefs.read(layoutKey)) }
    var locked by remember { mutableStateOf(false) }
    OrientationLock(locked)
    val export = rememberOriginalExport(session)
    var titleMode by remember { mutableStateOf(KV.getString("manga.mode.${session.site.key}.${title.id}", "auto") ?: "auto") }

    val chapter = chapters.getOrNull(index)

    var tp by remember { mutableStateOf(MangaTitlePrefs.load(session, title.id)) }
    fun updTp(n: MangaTitlePrefs) { tp = n; n.save(session, title.id) }
    val own = tp.enabled
    val effAnim = if (own) tp.anim else Prefs.mangaAnim
    val effAutoBg = if (own) tp.autoBG else Prefs.mangaAutoBg
    val effAutoNext = if (own) tp.autoNext else Prefs.mangaAutoNext
    val effSpeed = if (own) tp.speed else Prefs.autoSpeed
    val effDim = if (own) tp.dim else Prefs.fDim
    val effWarm = if (own) tp.warm else Prefs.fWarm
    val effGray = if (own) tp.gray else Prefs.fGray
    var autoOn by remember { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }

    val autoVertical = run {
        val t = (title.type?.title ?: "").lowercase()
        if (t.contains("манхв") || t.contains("маньхуа") || t.contains("веб")) {
            true
        } else {
            val r = pages.map { it.ratio }.filter { it > 0f }.sorted()
            if (r.isEmpty()) false else r[r.size / 2] > 1.9f
        }
    }
    val vertical = when (if (titleMode == "auto") Prefs.mangaMode else titleMode) {
        "scroll" -> true
        "pages" -> false
        else -> autoVertical
    }

    val active = visit
    val visionPage = pages.getOrNull(shown)?.let { page ->
        active?.ready?.get(page.id)?.let { url -> VisionPage(session,active.chapter.id,page.id,url) }
    }
    var vision by remember(active,shown,visionPage) { mutableStateOf(false) }
    DisposableEffect(active) {
        val lifecycle = (ctx.findActivity() as? androidx.activity.ComponentActivity)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                active?.flush()
                autoOn = false
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); active?.flush() }
    }
    LaunchedEffect(active) {
        if (active != null) while (true) { delay(400); active.flush() }
    }

    LaunchedEffect(index, reloadTick) {
        if (visit != null && visit === incoming && jump == null) {
            incoming = null
            shown = visit!!.start
            loading = false
            error = null
            return@LaunchedEffect
        }
        incoming = null
        loading = true
        error = null
        visit?.flush()
        visit = null
        try {
            val ch = requireNotNull(chapters.getOrNull(index)) { "Глава не найдена" }
            val result = content(ch)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            session.checkCurrent()
            if (result.isEmpty()) kotlin.error("У главы нет страниц или она недоступна.")
            val bookmark = jump?.takeIf { it.chapterID == ch.id }
            val target = when {
                bookmark != null -> PageAnchor(bookmark.position.coerceAtLeast(0), bookmark.pageId, bookmark.fraction)
                restart -> null
                else -> ReaderEngine.load(session, title.id, ch.id)
            }
            val loaded = ReaderVisit(session, title, ch, result, target)
            if (loaded.missing) kotlin.error("Сохранённая страница отсутствует. Позиция сохранена.")
            jump = null
            restart = false
            shown = loaded.start
            visit = loaded
            if (!route.localOnly && Prefs.offPrefetch) {
                DownloadManager.enqueue(title, chapters, chapters.drop(index + 1).take(3), automatic = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Не удалось загрузить главу"
            autoOn = false
        }
        loading = false
    }

    // Prepare only the next chapter. No history or site view until pixels become current.
    val nearEnd = pages.isNotEmpty() && shown >= pages.size - 3
    LaunchedEffect(active, nearEnd, layout.continuous, autoOn, effAutoNext) {
        if (!nearEnd || active == null || !(layout.continuous || (autoOn && effAutoNext))) return@LaunchedEffect
        val next = chapters.getOrNull(index + 1) ?: return@LaunchedEffect
        if (incoming?.chapter == next) return@LaunchedEffect
        try {
            val result = kotlinx.coroutines.withContext(session) { content(next) }
            session.checkCurrent()
            if (result.isEmpty()) return@LaunchedEffect
            val anchor = ReaderEngine.load(session, title.id, next.id)
            val prepared = ReaderVisit(session, title, next, result, anchor)
            if (!prepared.missing) {
                incoming = prepared
                prefetch(ctx, session, result.drop(prepared.start).take(2).mapNotNull { it.urls.firstOrNull() })
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A foreground attempt still has the full error and retry UI. */ }
    }

    // фоновая предзагрузка: несколько страниц вперёд от текущей
    LaunchedEffect(shown, pages) {
        if (pages.isEmpty()) return@LaunchedEffect
        val from = shown.coerceIn(0, pages.size - 1)
        val urls = (from until minOf(from + 5, pages.size)).mapNotNull { pages[it].urls.firstOrNull() }
        prefetch(ctx, session, urls)
    }

    // системные панели скрываются вместе с интерфейсом читалки
    DisposableEffect(chromeHidden) {
        val window = ctx.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chromeHidden) controller?.hide(WindowInsetsCompat.Type.systemBars())
        else controller?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    DisposableEffect(Unit) {
        val window = ctx.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val oldStatus = controller?.isAppearanceLightStatusBars ?: false
        val oldNav = controller?.isAppearanceLightNavigationBars ?: false
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        view.keepScreenOn = Prefs.keepAwake
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
            controller?.isAppearanceLightStatusBars = oldStatus
            controller?.isAppearanceLightNavigationBars = oldNav
        }
    }

    fun go(delta: Int) {
        val n = index + delta
        if (n in chapters.indices) { jump = null; index = n }
    }

    val toggleChrome = { chromeHidden = !chromeHidden; if (!chromeHidden) autoOn = false }

    val endCard: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (index + 1 < chapters.size) "Глава закончилась" else "Это последняя глава",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.titleMedium,
            )
            if (index + 1 < chapters.size) {
                Button(onClick = { go(1) }, modifier = Modifier.padding(top = 14.dp).fillMaxWidth()) {
                    Text("Следующая глава")
                }
            }
        }
    }

    val readerBg = if (effAutoBg && MaterialTheme.colorScheme.background.luminance() > 0.5f) Color.White else Color.Black
    Box(Modifier.fillMaxSize().background(readerBg)) {
        if (pages.isNotEmpty()) {
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    if (effGray) {
                        drawIntoCanvas { c ->
                            val paint = Paint().apply { colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
                            c.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height), paint)
                            drawContent()
                            c.restore()
                        }
                    } else {
                        drawContent()
                    }
                },
            ) {
                if (active != null) BoxWithConstraints(Modifier.fillMaxSize()) {
                    val runAuto = autoOn && !vision && !showComments && !showSettings && !showChapters
                    val advance = {
                        if (active.complete && (layout.continuous || (runAuto && effAutoNext)) &&
                            index + 1 < chapters.size && !vision && !showComments && !showSettings && !showChapters) go(1)
                        else autoOn = false
                    }
                    key(active, vertical, constraints.maxWidth, constraints.maxHeight,
                        layout.spreads, layout.width, layout.trim, layout.rtl) {
                        val start = remember { active.position?.locate(pages) ?: active.start }
                        val fraction = remember { active.position?.fraction ?: 0f }
                        if (vertical) {
                            ScrollReader(active, start, fraction, layout, endCard, { shown = it },
                                toggleChrome, runAuto, effSpeed, advance,
                                incoming?.takeIf { layout.continuous && active.complete &&
                                    it.start == 0 && (it.initial?.fraction ?: 0f) == 0f && it.pages.first().urls.isNotEmpty() })
                        } else {
                            PagedReader(active, start, fraction, layout, effAnim, endCard,
                                { shown = it }, toggleChrome, runAuto, advance)
                        }
                    }
                }
            }
            if (effWarm > 0f) Box(Modifier.fillMaxSize().background(Color(0xFFFF9500).copy(alpha = effWarm * 0.35f)))
            if (effDim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = effDim * 0.75f)))
        }
        if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        error?.let { e ->
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(e, color = Color(0xFFFF8A80), textAlign = TextAlign.Center)
                Button(onClick = { reloadTick++ }) { Text("Повторить") }
                if (e.startsWith("Сохранённая")) TextButton(onClick = {
                    jump = null; restart = true; reloadTick++
                }) { Text("Начать с первой страницы") }
            }
        }

        AnimatedVisibility(
            visible = !chromeHidden,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)))
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Закрыть", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(title.displayTitle, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    chapter?.let {
                        Text(
                            "Том ${it.volume} · Глава ${it.number}",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                if (active != null) {
                    IconButton(onClick = { autoOn = !autoOn; if (autoOn) chromeHidden = true }) {
                        Icon(if (autoOn) Icons.Filled.Close else Icons.Filled.PlayArrow, if (vertical) "Автопрокрутка" else "Автолистание", tint = if (autoOn) Color(0xFFFFB74D) else Color.White)
                    }
                }
                IconButton(onClick = { showChapters = true }) { Icon(Icons.AutoMirrored.Filled.List, "Главы", tint = Color.White) }
                IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.MoreVert, "Режим чтения", tint = Color.White) }
            }
        }

        AnimatedVisibility(
            visible = !chromeHidden,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { go(-1) }, enabled = index > 0) {
                    Icon(Icons.Filled.KeyboardArrowLeft, "Предыдущая глава", tint = Color.White)
                }
                Text(
                    if (pages.isEmpty()) "…" else "${(pages.getOrNull(shown)?.id ?: pages.last().id) + 1} / ${pages.last().id + 1}",
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
                TextButton(enabled = chapter != null && !loading, onClick = { autoOn = false; showComments = true }) {
                    Text("Комментарии", color = Color.White)
                }
                IconButton(onClick = { go(1) }, enabled = index + 1 < chapters.size) {
                    Icon(Icons.Filled.KeyboardArrowRight, "Следующая глава", tint = Color.White)
                }
            }
        }
    }

    if (vision && visionPage != null) VisionDialog(visionPage,layout.rtl) { vision=false }

    if (showSettings) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showSettings = false }, sheetState = state) {
            Column(
                Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Режим чтения", style = MaterialTheme.typography.titleLarge)
                if (pages.any { it.urls.isEmpty() } || active?.failed?.isNotEmpty() == true) {
                    Text("Глава загружена не полностью")
                    TextButton(onClick = { showSettings = false; reloadTick++ }) { Text("Загрузить главу заново") }
                }
                FilledTonalButton(enabled=visionPage != null, onClick={
                    autoOn=false
                    showSettings=false
                    vision=true
                }) { Text("Reader Vision") }
                PageActions(session, title, active, shown, jump = { b ->
                    val dest = chapters.indexOfFirst { it.id == b.chapterID }
                    if (dest >= 0) {
                        jump = b
                        index = dest
                        reloadTick++
                        showSettings = false
                    } else android.widget.Toast.makeText(ctx, "Глава отсутствует", android.widget.Toast.LENGTH_SHORT).show()
                }, export = export)
                Text("Для этого тайтла", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, label) in listOf("auto" to "Авто", "pages" to "Страницы", "scroll" to "Лента")) {
                        FilterChip(
                            selected = titleMode == k,
                            onClick = {
                                titleMode = k
                                KV.putString("manga.mode.${session.site.key}.${title.id}", k)
                            },
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    "«Страницы» для манги: листаешь свайпом. «Лента» для манхвы: прокручиваешь вниз. " +
                        "«Авто»: сейчас выбрано «${if (autoVertical) "лента" else "страницы"}».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Свои настройки для этого тайтла", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    androidx.compose.material3.Switch(
                        checked = own,
                        onCheckedChange = { on ->
                            if (on && !tp.enabled) {
                                updTp(MangaTitlePrefs(true, Prefs.mangaAnim, Prefs.mangaAutoBg, Prefs.mangaAutoNext, Prefs.autoSpeed, Prefs.fDim, Prefs.fWarm, Prefs.fGray))
                            } else updTp(tp.copy(enabled = on))
                        },
                    )
                }
                Text("Листание страниц", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, label) in listOf("slide" to "Сдвиг", "fade" to "Плавно", "book" to "Как в книге")) {
                        FilterChip(
                            selected = effAnim == k,
                            onClick = { if (own) updTp(tp.copy(anim = k)) else Prefs.selectMangaAnim(k) },
                            label = { Text(label) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Фон под страницу по теме", Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = effAutoBg, onCheckedChange = { if (own) updTp(tp.copy(autoBG = it)) else Prefs.updateMangaAutoBg(it) })
                }
                ReaderOptions(layout, { layout = it; it.save(layoutKey) }, locked) { locked = it }
                Text("Фильтры", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Чёрно-белое", Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = effGray, onCheckedChange = { if (own) updTp(tp.copy(gray = it)) else Prefs.updateFGray(it) })
                }
                Text("Затемнение", style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(value = effDim, onValueChange = { if (own) updTp(tp.copy(dim = it)) else Prefs.updateFDim(it) })
                Text("Тёплый свет", style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(value = effWarm, onValueChange = { if (own) updTp(tp.copy(warm = it)) else Prefs.updateFWarm(it) })
                Text("Автопрокрутка ленты", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Скорость: ${effSpeed.toInt()}", Modifier.weight(1f))
                }
                androidx.compose.material3.Slider(
                    value = effSpeed, valueRange = 15f..240f,
                    onValueChange = { v -> val r = (v / 5).toInt() * 5f; if (own) updTp(tp.copy(speed = r)) else Prefs.updateAutoSpeed(r) },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("После главы открывать следующую", Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = effAutoNext, onCheckedChange = { if (own) updTp(tp.copy(autoNext = it)) else Prefs.updateMangaAutoNext(it) })
                }
                Text("Кнопка ▶ запускает прокрутку или листание. Касание центра возвращает управление.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (showChapters) {
        MangaChapterPicker(chapters, index, title.readKey, onPick = { index = it; showChapters = false }, onClose = { showChapters = false })
    }

    if (chapter != null) {
        CommentsSheet(
            open = showComments && !loading,
            sourcePage = pages.getOrNull(shown)?.postPage,
            pageNumbers = remember(pages) { pages.map { it.postPage } },
            title = "Глава ${chapter.number}",
            postId = chapter.id,
            postType = "chapter",
            onDismiss = { showComments = false },
        )
    }
}

/** Страница манги: перебирает запасные адреса и даёт повторить загрузку нажатием. */
@Composable
private fun MangaPageImage(
    visit: ReaderVisit,
    page: MangaPage,
    modifier: Modifier,
    contentScale: ContentScale,
    flow: Boolean,
    sharp: Boolean = false,
) {
    if (page.urls.isEmpty()) {
        Box(modifier.height(220.dp).background(Color.DarkGray), contentAlignment = Alignment.Center) {
            Text("Страница " + (page.id + 1) + " отсутствует на сайте", color = Color.White)
        }
        return
    }
    DisposableEffect(visit, page) {
        onDispose { visit.ready.remove(page.id) }
    }
    var idx by remember(page.id) { mutableIntStateOf(0) }
    var attempt by remember(page.id) { mutableIntStateOf(0) }
    val ctx = LocalPlatformContext.current
    val request = remember(page.urls, idx, attempt, sharp) {
        val b = pageRequest(ctx, visit.session, page.urls[idx.coerceAtMost(page.urls.lastIndex)])
        // для зума страница декодируется в большом разрешении, иначе при приближении она «мылится»
        if (sharp && !flow) b.size(2000, 3200)
        if (flow) b.size(coil3.size.Size(coil3.size.Dimension.Pixels(2000), coil3.size.Dimension.Undefined))
        b.build()
    }
    val loadingBox = Modifier.let {
        if (!flow) it.fillMaxSize() else if (page.ratio > 0f) it.fillMaxWidth().aspectRatio(1f / page.ratio)
        else it.fillMaxWidth().height(320.dp)
    }
    key(idx, attempt) {
    SubcomposeAsyncImage(
        model = request,
        contentDescription = "Страница " + (page.id + 1),
        modifier = modifier,
        contentScale = contentScale,
        onSuccess = {
            visit.failed.remove(page.id)
            visit.ready[page.id] = page.urls[idx]
        },
        onError = {
            visit.ready.remove(page.id)
            if (idx < page.urls.lastIndex) idx++ else visit.failed[page.id] = true
        },
        loading = {
            Box(loadingBox, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
            }
        },
        error = {
            if (idx < page.urls.lastIndex) {
                Box(loadingBox, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = {
                                idx = 0
                                attempt++
                            })
                        },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Filled.Refresh, null, tint = Color.White.copy(alpha = 0.8f))
                    Text(
                        "Страница ${page.id + 1} не загрузилась.\nНажми, чтобы повторить.",
                        color = Color.White.copy(alpha = 0.8f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
    )
}
}

private fun Modifier.trimSides(percent: Int): Modifier {
    if (percent == 0) return this
    return clipToBounds().layout { measurable, limits ->
        val width = (limits.maxWidth / (1f - percent / 50f)).roundToInt()
        val child = measurable.measure(limits.copy(minWidth = width, maxWidth = width))
        layout(limits.maxWidth, child.height) { child.place((limits.maxWidth - width) / 2, 0) }
    }
}

@Composable
internal fun ZoomSurface(onZoom: (Boolean) -> Unit, tap: (Float) -> Unit, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    val click by rememberUpdatedState(tap)
    fun update(factor: Float, center: androidx.compose.ui.geometry.Offset, pan: androidx.compose.ui.geometry.Offset,
               w: Int, h: Int) {
        val next = (scale * factor).coerceIn(1f, 4f)
        val ratio = next / scale
        fun move(old: Float, c: Float, d: Float, extent: Int): Float {
            val limit = extent * (next - 1) / 2
            return (old * ratio + (c - extent / 2f) * (1 - ratio) + d).coerceIn(-limit, limit)
        }
        x = move(x, center.x, pan.x, w)
        y = move(y, center.y, pan.y, h)
        scale = next
        onZoom(next > 1f)
    }
    Box(Modifier.fillMaxSize().clipToBounds()
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = {
                update(if (scale > 1f) 0f else 2.4f, it, androidx.compose.ui.geometry.Offset.Zero, size.width, size.height)
            }, onTap = { click(if (scale > 1f) 0.5f else it.x / size.width.coerceAtLeast(1)) })
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1 || scale > 1f) {
                        val c = event.calculateCentroid(useCurrent = false)
                        if (c != androidx.compose.ui.geometry.Offset.Unspecified) {
                            update(event.calculateZoom(), c, event.calculatePan(), size.width, size.height)
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = x; translationY = y
        }) { content() }
    }
}

@Composable
private fun ScrollReader(
    visit: ReaderVisit, start: Int, fraction: Float, layout: LayoutPrefs,
    endCard: @Composable () -> Unit, onPage: (Int) -> Unit, onTap: () -> Unit,
    auto: Boolean, speed: Float, advance: () -> Unit, incoming: ReaderVisit?,
) {
    val pages = visit.pages
    val state = remember { androidx.compose.foundation.lazy.LazyListState(start) }
    var restored by remember { mutableStateOf(fraction <= 0f) }
    var zoomed by remember { mutableStateOf(false) }
    val next by rememberUpdatedState(advance)
    val speedNow by rememberUpdatedState(speed)
    LaunchedEffect(state) {
        snapshotFlow { state.layoutInfo to visit.ready.toMap() }.collect { (info, ready) ->
            val visible = info.visibleItemsInfo.filter { it.index < pages.size && it.offset + it.size > 0 && it.offset < info.viewportEndOffset }
            val top = visible.firstOrNull() ?: return@collect
            if (!restored) {
                val item = visible.firstOrNull { it.index == start }
                if (item == null || start !in ready) {
                    if (item != null || ready.isEmpty()) return@collect
                } else {
                    androidx.compose.runtime.withFrameNanos { }
                    val height = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == start }?.size ?: return@collect
                    restored = true
                    state.scrollToItem(start, PageAnchor(0, null, fraction).pixels(height))
                    return@collect
                }
                restored = true
            }
            onPage(top.index)
            if (top.index !in ready) return@collect
            val last = visible.last()
            val end = last.index == pages.lastIndex && last.offset + last.size <= info.viewportEndOffset
            visit.display(top.index, PageAnchor.at(pages[top.index], -top.offset, top.size).fraction,
                end, visible.map { it.index })
        }
    }
    LaunchedEffect(auto, zoomed, restored, state) {
        if (!auto || zoomed || !restored) return@LaunchedEffect
        var last = 0L
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            if (last != 0L && !state.isScrollInProgress) {
                val i = state.firstVisibleItemIndex
                if (i in visit.failed || pages.getOrNull(i)?.urls?.isEmpty() == true) {
                    next()
                    return@LaunchedEffect
                }
                if (i >= pages.size) { next(); return@LaunchedEffect }
                if (i in visit.ready) {
                    state.scrollBy(speedNow * (now - last).coerceAtMost(64_000_000L) / 1_000_000_000f)
                    if (!state.canScrollForward) { next(); return@LaunchedEffect }
                }
            }
            last = now
        }
    }
    LaunchedEffect(incoming, zoomed) {
        if (incoming != null && !zoomed) {
            snapshotFlow { state.firstVisibleItemIndex >= pages.size && 0 in incoming.ready }.collect {
                if (it) next()
            }
        }
    }
    LaunchedEffect(layout.continuous, auto, zoomed, incoming) {
        if (layout.continuous && !auto && !zoomed && incoming == null) {
            snapshotFlow { !state.canScrollForward && visit.complete && state.layoutInfo.totalItemsCount > 0 }
                .collect { if (it) { delay(180); if (!state.canScrollForward) next() } }
        }
    }
    ZoomSurface({ zoomed = it }, { onTap() }) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), userScrollEnabled = !zoomed,
            verticalArrangement = Arrangement.spacedBy(layout.gap.dp)) {
            items(pages, key = { it.id }) { page ->
                MangaPageImage(visit, page, Modifier.fillMaxWidth().trimSides(layout.trim), ContentScale.FillWidth, true)
            }
            if (incoming != null) item(key = "next") {
                MangaPageImage(incoming, incoming.pages.first(), Modifier.fillMaxWidth().trimSides(layout.trim),
                    ContentScale.FillWidth, true)
            }
            item { Box(Modifier.fillParentMaxHeight().fillMaxWidth()) { endCard() } }
        }
    }
}

internal fun leafX(u: Float, turn: Float): Float {
    val progress = turn.coerceIn(0f, 1f)
    val curve = kotlin.math.sin(Math.PI * progress).toFloat()
    return (1f - progress) * (u + 0.78f * curve * u * (1f - u))
}

private fun Modifier.bend(turn: Float, rtl: Boolean): Modifier = drawWithContent {
    if (turn <= 0f) { drawContent(); return@drawWithContent }
    if (turn >= 1f) return@drawWithContent
    val count = 18
    val w = size.width
    val h = size.height
    val wave = kotlin.math.sin(Math.PI * turn).toFloat()
    for (i in 0 until count) {
        val start = i.toFloat() / count
        val end = (i + 1f) / count
        val a = leafX(start, turn)
        val b = leafX(end, turn)
        val x = (if (rtl) 1f - b else a) * w
        val source = (if (rtl) 1f - end else start) * w
        val sx = (b - a) * count
        val lift = 0.045f * wave * start * start
        clipRect(x, 0f, x + (b - a) * w + 0.5f, h) {
            withTransform({
                translate(x - source * sx, -h * lift / 2)
                scale(sx, 1f + lift, androidx.compose.ui.geometry.Offset.Zero)
            }) { this@drawWithContent.drawContent() }
            drawRect(Color.Black.copy(alpha = 0.38f * wave * start * start))
        }
    }
}


@Composable
private fun PagedReader(
    visit: ReaderVisit, start: Int, fraction: Float, layout: LayoutPrefs, anim: String,
    endCard: @Composable () -> Unit, onPage: (Int) -> Unit, onCenterTap: () -> Unit,
    auto: Boolean, advance: () -> Unit,
) {
    val pages = visit.pages
    val groups = remember { ReaderEngine.spreads(pages, layout.spreads) }
    val initial = remember { groups.indexOfFirst { start in it }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = initial, pageCount = { groups.size + 1 })
    val scope = rememberCoroutineScope()
    var zoomed by remember { mutableStateOf(false) }
    val next by rememberUpdatedState(advance)
    val rtl = layout.rtl
    val sign = if (rtl) -1 else 1
    fun tap(x: Float) {
        val side = when {
            !Prefs.tapZones -> 0
            x < 0.3f -> -sign
            x > 0.7f -> sign
            else -> 0
        }
        val target = pager.currentPage + side
        if (side == 0) onCenterTap()
        else if (target in 0..groups.size) scope.launch { pager.animateScrollToPage(target) }
    }
    LaunchedEffect(pager.settledPage, layout.continuous, auto) {
        zoomed = false
        if (pager.settledPage == groups.size && (auto || layout.continuous)) {
            delay(250)
            if (!pager.isScrollInProgress) next()
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), reverseLayout = rtl,
            pageSpacing = layout.gap.dp, userScrollEnabled = !zoomed, beyondViewportPageCount = 1) { page ->
            val offset = (pager.currentPage - page) + pager.currentPageOffsetFraction
            Box(Modifier.fillMaxSize().zIndex(if (anim == "book" && offset > 0f) 1f else 0f)
                .graphicsLayer {
                    if (anim == "fade" || anim == "book") {
                        translationX = sign * offset * (size.width + layout.gap.dp.toPx())
                        if (anim == "fade") alpha = 1f - offset.absoluteValue.coerceIn(0f, 1f)
                        else if (offset <= -1f) alpha = 0f
                    }
                }.then(if (anim == "book" && offset > 0f) Modifier.bend(offset, rtl) else Modifier)) {
                if (page == groups.size) endCard()
                else {
                    val group = groups[page]
                    val isCurrent = pager.settledPage == page
                    var focus by remember { mutableIntStateOf(if (start in group) start else group.first()) }
                    val scroll = remember { androidx.compose.foundation.ScrollState(0) }
                    val tall = group.size == 1 && (pages[focus].ratio > 2.2f || layout.width)
                    val height = remember { mutableIntStateOf(0) }
                    val ready = group.all { it in visit.ready }
                    var restored by remember { mutableStateOf(!tall || page != initial || fraction == 0f) }
                    LaunchedEffect(isCurrent, focus, ready, height.intValue, pager.isScrollInProgress) {
                        if (!isCurrent || pager.isScrollInProgress) return@LaunchedEffect
                        onPage(focus)
                        if (!ready || (tall && height.intValue == 0)) return@LaunchedEffect
                        androidx.compose.runtime.withFrameNanos { }
                        if (!restored) {
                            scroll.scrollTo(PageAnchor(0, null, fraction).pixels(height.intValue))
                            restored = true
                        }
                        snapshotFlow { scroll.value to scroll.maxValue }.collect { (px, limit) ->
                            val part = if (tall) PageAnchor.at(pages[focus], px, height.intValue).fraction else 0f
                            visit.display(focus, part, page == groups.lastIndex && (!tall || px >= limit), group)
                        }
                    }
                    LaunchedEffect(auto, layout.seconds, ready, restored, zoomed, isCurrent, pager.isScrollInProgress) {
                        if (!auto || !isCurrent || !ready || !restored || zoomed || pager.isScrollInProgress) return@LaunchedEffect
                        while (true) {
                            delay(layout.seconds * 1000L)
                            if (tall && scroll.canScrollForward) {
                                scroll.animateScrollTo((scroll.value + (scroll.viewportSize * 0.88f).roundToInt()).coerceAtMost(scroll.maxValue))
                            } else {
                                pager.animateScrollToPage(page + 1)
                                break
                            }
                        }
                    }
                    ZoomSurface({ if (isCurrent) zoomed = it }, { x ->
                        if (group.size == 2) focus = if ((x < .5f) != rtl) group.first() else group.last()
                        tap(x)
                    }) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(layout.gap.dp)) {
                            for (i in if (rtl) group.reversed() else group) key(i) {
                                Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                                    if (tall) {
                                        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                                            MangaPageImage(visit, pages[i], Modifier.fillMaxWidth()
                                                .onSizeChanged { height.intValue = it.height }.trimSides(layout.trim),
                                                ContentScale.FillWidth, true)
                                        }
                                    } else {
                                        MangaPageImage(visit, pages[i], Modifier.fillMaxSize().trimSides(layout.trim),
                                            ContentScale.Fit, false, sharp = true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
