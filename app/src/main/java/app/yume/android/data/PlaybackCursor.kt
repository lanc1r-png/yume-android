package app.yume.android.data

import app.yume.android.Prefs
import kotlin.math.roundToLong

/** One episode in one session. Pending seeks survive failed player preparation. */
internal class PlaybackCursor(
    val session: Session,
    val episodeId: Int,
    resume: Boolean = Prefs.resume,
) {
    private val stored = ProgressStore.get(episodeId)
    var millis = stored?.takeIf {
        resume && !it.finished && it.position.isFinite() && it.position > 0 &&
            it.duration.isFinite() && it.position < it.duration
    }?.let { (it.position * 1000).roundToLong() } ?: 0L
        private set
    var wantsPlay = true
    var ready = false
        private set
    var ended = false
        private set
    private var closed = false
    val active get() = !closed && session === Sessions.current && session.site.isAnime && episodeId > 0

    fun preparing() {
        ready = false
        ended = false
    }

    fun prepared() {
        if (!active) return
        ready = true
        ended = false
    }

    fun capture(position: Long, duration: Long) {
        if (!active || !ready || ended || duration <= 0 || position !in 0..duration) return
        millis = position
        ProgressStore.update(episodeId, position / 1000.0, duration / 1000.0)
    }

    fun finish(duration: Long, autoNext: Boolean, hasNext: Boolean): Boolean {
        if (!active || ended || !ready || duration <= 0) return false
        capture(duration, duration)
        ended = true
        ProgressStore.flush()
        return autoNext && hasNext
    }

    fun replay() {
        if (!active) return
        millis = 0
        wantsPlay = true
        preparing()
    }

    fun close() {
        if (active) ProgressStore.flush()
        closed = true
    }
}

internal fun qualityNumber(label: String) = label.trim().removeSuffix("p").toIntOrNull() ?: 0

internal fun List<PlayableVariant>.preferredQuality(previous: String?): PlayableVariant? =
    firstOrNull { it.title == previous }
        ?: filter { qualityNumber(it.title) in 1..1080 }.maxByOrNull { qualityNumber(it.title) }
        ?: firstOrNull()
