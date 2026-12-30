@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package app.yume.android.ui

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.View
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.navigationBarsPadding
import app.yume.android.Pip
import app.yume.android.data.PlaybackCursor
import app.yume.android.data.qualityNumber
import app.yume.android.data.preferredQuality
import app.yume.android.data.Sessions
import app.yume.android.data.VariantsResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.yume.android.data.KV
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.yume.android.Prefs
import app.yume.android.Route
import app.yume.android.data.Api
import app.yume.android.data.HistoryStore
import app.yume.android.data.Kodik
import app.yume.android.data.PlayableVariant
import app.yume.android.data.ProgressStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val kodikHeaders = mapOf(
    "Referer" to "https://kodikplayer.com/",
    "Origin" to "https://kodikplayer.com",
    "User-Agent" to Kodik.UA,
)

private fun buildPlayer(ctx: android.content.Context, headers: Map<String, String>): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setUserAgent(headers["User-Agent"] ?: Api.UA)
        .setAllowCrossProtocolRedirects(true)
        .setDefaultRequestProperties(headers.filterKeys { it != "User-Agent" })
    return ExoPlayer.Builder(ctx)
        .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(http))
        .setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder()
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
}

@Composable
fun PlayerScreen(route: Route.Player, onClose: () -> Unit,
    nativePlayer: (android.content.Context, Map<String, String>) -> Player = ::buildPlayer,
    load: (suspend (Int) -> VariantsResult)? = null,
) {
    val episodes = route.episodes
    val session = remember { Sessions.current }
    var selected by remember(route) { mutableIntStateOf(route.start.coerceIn(0, episodes.lastIndex.coerceAtLeast(0))) }
    var fullscreen by remember { mutableStateOf(false) }
    var lastQualityTitle by remember { mutableStateOf<String?>(null) }
    var lastVoice by remember { mutableStateOf<String?>(null) }
    var lastSource by remember { mutableStateOf<String?>(null) }
    val index = selected
    val episode = episodes.getOrNull(index)
    if (episode == null || !session.site.isAnime || episode.id <= 0) {
        CenterMessage("Серия недоступна")
        return
    }

    val ctx = LocalContext.current
    val view = LocalView.current
    DisposableEffect(fullscreen, Pip.inPip) {
        val act = ctx.findActivity()
        val controller = act?.window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen && !Pip.inPip) {
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else if (!Pip.inPip) {
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    BackHandler(enabled = fullscreen) { fullscreen = false }

    key(route.uid, index, episode.id) {
        val title = route.title
        val scope = rememberCoroutineScope()
        val cursor = remember { PlaybackCursor(session, episode.id) }
        var resolver by remember { mutableStateOf<Job?>(null) }
        var timeout by remember { mutableStateOf<Job?>(null) }
        var chooser by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(false) }
        var stopped by remember { mutableStateOf(false) }
        var variants by remember { mutableStateOf<List<PlayableVariant>>(emptyList()) }
        var current by remember { mutableStateOf<PlayableVariant?>(null) }
        var qualities by remember { mutableStateOf<List<PlayableVariant>>(emptyList()) }
        var currentQuality by remember { mutableStateOf<PlayableVariant?>(null) }
        var showWeb by remember { mutableStateOf(false) }
        var resolving by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var note by remember { mutableStateOf<String?>(null) }
        var playbackError by remember { mutableStateOf<String?>(null) }
        var playInfo by remember { mutableStateOf<String?>(null) }
        var showComments by remember { mutableStateOf(false) }
        var voiceMenu by remember { mutableStateOf(false) }
        var qualityMenu by remember { mutableStateOf(false) }
        var player by remember { mutableStateOf<Player?>(null) }
        var lastWebStream by remember { mutableStateOf<String?>(null) }
        var attempts by remember { mutableStateOf<List<Pair<String, Map<String, String>>>>(emptyList()) }
        var attemptIndex by remember { mutableIntStateOf(0) }
        var subtitle by remember { mutableStateOf<String?>(null) }
        var speed by remember { mutableFloatStateOf(KV.getFloat("player.speed", 1f)) }
        LaunchedEffect(player) { player?.setPlaybackSpeed(speed) }
        fun savePosition() {
            val p = player ?: return
            cursor.capture(p.currentPosition, p.duration)
        }

        fun releasePlayer() {
            timeout?.cancel()
            timeout = null
            savePosition()
            val old = player
            player = null
            playing = false
            old?.release()
            if (cursor.active) ProgressStore.flush()
        }

        fun changeEpisode(target: Int) {
            if (!cursor.active || target !in episodes.indices || target == index) return
            resolver?.cancel()
            releasePlayer()
            cursor.close()
            selected = target
        }

        var pickRef: (PlayableVariant) -> Unit = {}
        var advanceRef: (Player, String) -> Unit = { _, _ -> }

        fun hostOf(u: String): String = try { Uri.parse(u).host ?: u.take(30) } catch (e: Exception) { u.take(30) }

        fun startAV(url: String, headers: Map<String, String>) {
            if (!cursor.active) return
            releasePlayer()
            cursor.preparing()
            finished = false
            playbackError = null
            val p = nativePlayer(ctx, headers)
            player = p
            p.setPlaybackSpeed(speed)
            val tag = "${attemptIndex + 1}/${attempts.size.coerceAtLeast(1)} · ${hostOf(url)}"
            playInfo = "Загрузка… $tag"
            // Если за 15 секунд плеер так и не начал играть, пробуем следующий вариант.
            timeout = scope.launch {
                delay(15000)
                if (cursor.active && !cursor.ready && player === p && p.playbackState != Player.STATE_READY && p.playbackState != Player.STATE_ENDED) {
                    advanceRef(p, "нет ответа 15 с ($tag)")
                }
            }
            val item = MediaItem.Builder().setUri(url).apply {
                subtitle?.let { sub ->
                    val mime = if (sub.lowercase().substringBefore("?").endsWith(".srt")) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT
                    setSubtitleConfigurations(
                        listOf(MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub)).setMimeType(mime).setLanguage("ru").setSelectionFlags(0).build()),
                    )
                }
            }.build()
            p.setMediaItem(item, cursor.millis)
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (cursor.active && player === p) {
                        playing = isPlaying
                        if (isPlaying) app.yume.android.data.ActivityStore.record(title, episode.id, episode.title)
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!cursor.active || player !== p) return
                    cursor.wantsPlay = playWhenReady
                    if (!playWhenReady) {
                        savePosition()
                        ProgressStore.flush()
                    }
                }

                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK && player === p && cursor.active) {
                        cursor.capture(newPosition.positionMs, p.duration)
                        ProgressStore.flush()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!cursor.active || player !== p) return
                    val code = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                    if (code in listOf(401, 403, 451, 429)) {
                        releasePlayer()
                        playInfo = null
                        playbackError = "Источник ограничил доступ (HTTP $code)"
                        return
                    }
                    advanceRef(p, error.errorCodeName + (if (code != null) " HTTP $code" else ""))
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (!cursor.active || player !== p) return
                    when (state) {
                        Player.STATE_READY -> {
                            timeout?.cancel()
                            cursor.prepared()
                            finished = false
                            playbackError = null
                            playInfo = null
                        }
                        Player.STATE_BUFFERING -> playInfo = "Буферизация… $tag"
                        Player.STATE_ENDED -> {
                            playInfo = null
                            finished = true
                            if (cursor.finish(p.duration, Prefs.autoNext, index < episodes.lastIndex)) changeEpisode(index + 1)
                        }
                    }
                }
            })
            p.playWhenReady = cursor.wantsPlay && !stopped
            p.prepare()
        }

        advanceRef = { p, detail ->
            if (cursor.active && player === p) {
                if (attemptIndex + 1 < attempts.size) {
                    attemptIndex++
                    val (u, h) = attempts[attemptIndex]
                    startAV(u, h)
                } else {
                    // пробуем качество пониже
                    val cq = currentQuality
                    val lower = qualities.filter { cq != null && qualityNumber(it.title) < qualityNumber(cq.title) }
                        .maxByOrNull { qualityNumber(it.title) }
                    if (lower != null) {
                        pickRef(lower)
                    } else {
                        releasePlayer()
                        playInfo = null
                        playbackError = "Видео не открылось: $detail"
                    }
                }
            }
        }

        fun playNative(q: PlayableVariant) {
            val sets = ArrayList<Map<String, String>>()
            sets.add(Api.playbackHeaders)
            sets.add(mapOf("Referer" to "https://animelib.org/", "Origin" to "https://animelib.org"))
            sets.add(emptyMap())
            val list = ArrayList<Pair<String, Map<String, String>>>()
            for (u in listOf(q.url) + q.alts) for (h in sets) list.add(u to h)
            attempts = list
            attemptIndex = 0
            playbackError = null
            startAV(list[0].first, list[0].second)
        }

        fun pickQuality(q: PlayableVariant) {
            currentQuality = q
            lastQualityTitle = q.title
            if (current?.isWeb == true) {
                attempts = listOf(q.url to kodikHeaders)
                attemptIndex = 0
                startAV(q.url, kodikHeaders)
            } else {
                playNative(q)
            }
        }

        pickRef = ::pickQuality

        fun kodikDirect(v: PlayableVariant) {
            resolver?.cancel()
            resolver = scope.launch {
                resolving = true
                try {
                    val links = Kodik.resolve(v.url)
                    ensureActive()
                    if (!cursor.active || current?.uid != v.uid) return@launch
                    require(links.isNotEmpty())
                    showWeb = false
                    qualities = links.map { PlayableVariant("${it.first}p", it.second) }
                    qualities.preferredQuality(lastQualityTitle)?.let { pickQuality(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    if (cursor.active && current?.uid == v.uid) {
                        note = "Прямой поток недоступен. Открываю веб-плеер."
                        showWeb = true
                    }
                } finally {
                    if (resolver === coroutineContext[Job]) resolving = false
                }
            }
        }

        fun select(v: PlayableVariant) {
            if (!cursor.active) return
            resolver?.cancel()
            resolving = false
            releasePlayer()
            lastWebStream = null
            currentQuality = null
            lastSource = v.player
            finished = false
            playbackError = null
            playInfo = null
            note = null
            showWeb = false
            qualities = emptyList()
            current = v
            lastVoice = v.title
            subtitle = v.subtitle
            if (v.kodik) {
                if (Prefs.kodikDirect) kodikDirect(v) else showWeb = true
            } else if (v.isWeb) {
                showWeb = true
            } else if (v.options.isNotEmpty()) {
                qualities = v.options
                v.options.preferredQuality(lastQualityTitle)?.let(::pickQuality)
            } else {
                attempts = listOf(v.url to Api.playbackHeaders)
                attemptIndex = 0
                startAV(v.url, Api.playbackHeaders)
            }
        }

        suspend fun loadEpisode() {
            if (!cursor.active) return
            loading = true
            error = null
            try {
                val r = load?.invoke(episode.id) ?: Api.variants(episode.id, title.id, session)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!cursor.active) return
                variants = r.variants
                val first = variants.firstOrNull { it.title == lastVoice && it.player == lastSource }
                    ?: variants.firstOrNull { it.player == lastSource }
                    ?: variants.firstOrNull() ?: kotlin.error("Нет доступного видео")
                ProgressStore.opened(episode.id)
                HistoryStore.recordEpisode(title, episode)
                select(first)
                if (r.note.isNotEmpty()) note = r.note
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cursor.active) {
                    releasePlayer()
                    error = "Не удалось загрузить серию"
                }
            }
            loading = false
        }

        LaunchedEffect(Unit) { loadEpisode() }

        // сохраняем позицию каждые 5 секунд
        LaunchedEffect(player) {
            while (player != null) {
                delay(5000)
                savePosition()
            }
        }

        // нет картинки при наличии звука: понижаем качество
        LaunchedEffect(player, currentQuality) {
            val p = player ?: return@LaunchedEffect
            delay(4500)
            if (player === p && p.playbackState == Player.STATE_READY && p.videoSize.width == 0) {
                val cq = currentQuality ?: return@LaunchedEffect
                val lower = qualities.filter { qualityNumber(it.title) < qualityNumber(cq.title) }.maxByOrNull { qualityNumber(it.title) }
                if (lower != null) {
                    pickQuality(lower)
                }
            }
        }

        DisposableEffect(Unit) {
            val lifecycle = (ctx.findActivity() as? androidx.activity.ComponentActivity)?.lifecycle
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                        savePosition()
                        if (cursor.active) ProgressStore.flush()
                    }
                    androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                        stopped = true
                        player?.pause()
                    }
                    androidx.lifecycle.Lifecycle.Event.ON_START -> stopped = false
                    else -> Unit
                }
            }
            lifecycle?.addObserver(observer)
            onDispose {
                lifecycle?.removeObserver(observer)
                releasePlayer()
                cursor.close()
            }
        }
        DisposableEffect(playing, showWeb, stopped) {
            Pip.enabled = !stopped && (playing || showWeb)
            view.keepScreenOn = Pip.enabled && Prefs.keepAwake
            onDispose {
                Pip.enabled = false
                view.keepScreenOn = false
            }
        }

        @Composable
        fun Video(modifier: Modifier) {
            Box(modifier.background(Color.Black)) {
                val p = player
                val web = current?.takeIf { it.isWeb && showWeb }
                when {
                    web != null -> key(web.uid) { KodikWeb(
                        url = web.url,
                        onStream = { if (cursor.active && current?.uid == web.uid) lastWebStream = it },
                        onFullscreen = {
                            val s = lastWebStream
                            if (s != null && cursor.active && current?.uid == web.uid) {
                                resolver?.cancel()
                                showWeb = false
                                qualities = listOf(PlayableVariant("поток", s))
                                attempts = listOf(s to kodikHeaders)
                                attemptIndex = 0
                                startAV(s, kodikHeaders)
                                true
                            } else {
                                false
                            }
                        },
                    ) }
                    p != null -> AndroidView(
                        factory = { c ->
                            PlayerView(c).apply {
                                useController = true
                                setShowSubtitleButton(true)
                                setFullscreenButtonClickListener { fullscreen = !fullscreen }
                            }
                        },
                        update = { v ->
                            if (v.player !== p) v.player = p
                            v.useController = !Pip.inPip
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    loading || resolving -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                }
                (playbackError ?: error?.takeIf { Pip.inPip })?.let {
                    Text(it, Modifier.align(Alignment.Center).padding(16.dp), color = Color(0xFFFFA726))
                }
                if (playbackError == null) playInfo?.let {
                    Text(it, Modifier.align(Alignment.BottomStart).padding(8.dp), color = Color(0xCCFFFFFF), style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        LaunchedEffect(playbackError, error) {
            if (playbackError != null || error != null) fullscreen = false
        }
        val immersive = fullscreen || Pip.inPip
        Column(Modifier.fillMaxSize()) {
            if (!immersive)
            Row(Modifier.statusBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Закрыть") }
                Column(Modifier.weight(1f)) {
                    Text(title.displayTitle, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                    Text(episode.title, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.TextButton(enabled = player != null || showWeb, onClick = {
                    if (!Pip.enter(ctx.findActivity())) note = "Режим «Картинка в картинке» недоступен"
                }) { Text("В окошке") }
            }
            Video(if (immersive) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            if (immersive) return@Column

            Column(
                Modifier.fillMaxSize().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (error != null || playbackError != null) {
                    OutlinedButton(onClick = {
                        releasePlayer()
                        playbackError = null
                        error = null
                        variants = emptyList()
                        current = null
                        qualities = emptyList()
                        if (!loading && cursor.active) {
                            loading = true
                            scope.launch { loadEpisode() }
                        }
                    }) { Text("Повторить загрузку") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { chooser = true }) { Text("Выбрать серию") }
                    if (player != null || showWeb) {
                        OutlinedButton(onClick = { fullscreen = true }) { Text("На весь экран") }
                    }
                    if (finished && player != null) {
                        OutlinedButton(onClick = {
                            cursor.replay()
                            finished = false
                            player?.seekTo(0)
                            player?.play()
                        }) { Text("Смотреть снова") }
                    }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

                if (variants.isNotEmpty()) {
                    Text("Источник и озвучка", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            OutlinedButton(onClick = { voiceMenu = true }) {
                                Text(current?.displayName() ?: "Озвучка", maxLines = 2)
                            }
                            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                                for (v in variants) {
                                    DropdownMenuItem(
                                        text = { Text((if (v.uid == current?.uid) "✓ " else "") + v.displayName()) },
                                        onClick = {
                                            voiceMenu = false
                                            if (v.uid != current?.uid) select(v)
                                        },
                                    )
                                }
                            }
                        }
                        if (qualities.size > 1) {
                            Box {
                                OutlinedButton(onClick = { qualityMenu = true }) { Text(currentQuality?.title ?: "Качество") }
                                DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false }) {
                                    for (q in qualities) {
                                        DropdownMenuItem(
                                            text = { Text((if (q.uid == currentQuality?.uid) "✓ " else "") + q.title) },
                                            onClick = {
                                                qualityMenu = false
                                                if (q.uid != currentQuality?.uid) pickQuality(q)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (showWeb) {
                    Text("В веб-плеере время, скорость и качество контролирует источник. При смене озвучки время может сброситься.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text("Скорость", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sp in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
                        androidx.compose.material3.FilterChip(
                            enabled = !showWeb, selected = speed == sp,
                            onClick = { speed = sp; KV.putFloat("player.speed", sp); player?.setPlaybackSpeed(sp) },
                            label = { Text(if (sp == 1f) "1×" else "${sp}×") },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { changeEpisode(index - 1) }, enabled = index > 0, modifier = Modifier.weight(1f)) { Text("Предыдущая") }
                    OutlinedButton(onClick = { changeEpisode(index + 1) }, enabled = index + 1 < episodes.size, modifier = Modifier.weight(1f)) { Text("Следующая") }
                }
                current?.takeIf { it.kodik && showWeb }?.let { v ->
                    OutlinedButton(enabled = !resolving, onClick = { kodikDirect(v) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (resolving) "Получаю поток…" else "Если видео чёрное: открыть прямым потоком")
                    }
                }
                OutlinedButton(onClick = { showComments = true }, modifier = Modifier.fillMaxWidth()) { Text("Комментарии к серии") }
            }
        }

        if (chooser && !immersive) {
            PartPicker(title, emptyList(), episodes, close = { chooser = false }, onSelected = { id ->
                changeEpisode(episodes.indexOfFirst { it.id == id })
            })
        }
        if (!immersive) {
            CommentsSheet(open = showComments, title = "Комментарии к серии " + episode.number.orEmpty(), postId = episode.id, postType = "episode", onDismiss = { showComments = false })
        }
    }
}

private fun PlayableVariant.displayName() =
    if (player.isBlank() || title.endsWith(" · $player")) title else "$title · $player"

/** Веб-плеер: страница Kodik встраивается как iframe на «странице сайта», так же делает сам сайт. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun KodikWeb(url: String, onStream: (String) -> Unit, onFullscreen: () -> Boolean) {
    var webError by remember { mutableStateOf<String?>(null) }
    val onStreamState = androidx.compose.runtime.rememberUpdatedState(onStream)
    val onFsState = androidx.compose.runtime.rememberUpdatedState(onFullscreen)
    var custom by remember { mutableStateOf<View?>(null) }
    val web = remember { mutableStateOf<WebView?>(null) }

    val activity = LocalContext.current.findActivity() as? androidx.activity.ComponentActivity
    DisposableEffect(Unit) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> web.value?.onPause()
                androidx.lifecycle.Lifecycle.Event.ON_START -> web.value?.onResume()
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            web.value?.let {
                it.stopLoading()
                it.loadUrl("about:blank")
                it.destroy()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.userAgentString = Kodik.UA
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.allowFileAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(v: WebView?, r: WebResourceRequest?, e: android.webkit.WebResourceError?) {
                            if (r?.isForMainFrame == true) webError = "Веб-плеер: ${e?.description}"
                        }

                        override fun onReceivedHttpError(v: WebView?, r: WebResourceRequest?, e: WebResourceResponse?) {
                            if (r?.url?.toString() == url) webError = "Веб-плеер: ответ ${e?.statusCode}"
                        }

                        override fun shouldInterceptRequest(v: WebView?, r: WebResourceRequest?): WebResourceResponse? {
                            val u = r?.url?.toString()
                            if (u != null && (u.contains(".m3u8") || u.contains(".mp4")) && !u.contains(".ts?")) {
                                v?.post { onStreamState.value(u) }
                            }
                            return null
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                            if (onFsState.value()) {
                                callback?.onCustomViewHidden()
                            } else {
                                custom = view
                            }
                        }

                        override fun onHideCustomView() {
                            custom = null
                        }
                    }
                    val html = """
                        <!doctype html><html><head>
                        <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
                        <style>html,body{margin:0;height:100%;background:#000}
                        iframe{position:absolute;top:0;left:0;width:100%;height:100%;border:0}</style>
                        </head><body>
                        <iframe src="$url" allow="autoplay; fullscreen; picture-in-picture" allowfullscreen></iframe>
                        </body></html>
                    """.trimIndent()
                    loadDataWithBaseURL("https://animelib.org/", html, "text/html", "utf-8", null)
                    web.value = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        webError?.let {
            Text(it, Modifier.align(Alignment.Center).padding(16.dp), color = Color(0xFFFFA726))
        }
        custom?.let { v ->
            AndroidView(
                factory = { c ->
                    FrameLayout(c).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        (v.parent as? android.view.ViewGroup)?.removeView(v)
                        addView(v)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
