package app.yume.android

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Картинка в картинке для плеера. */
object Pip {
    /** Автоматический переход только при активном воспроизведении. */
    var enabled by mutableStateOf(false)
    var inPip by mutableStateOf(false)

    fun enter(activity: Activity?): Boolean {
        if (activity == null || activity.isFinishing || activity.isDestroyed || Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            !activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        } catch (e: Exception) {
            false
        }
    }
}
