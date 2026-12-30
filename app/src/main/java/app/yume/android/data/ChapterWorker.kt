package app.yume.android.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

class ChapterWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val session = Sessions.current
        if (session.owner != inputData.getString("owner") || session.site.key != inputData.getString("source"))
            return Result.success()
        var promoted = false
        val completed = DownloadManager.drain(session) {
            if (!promoted) {
                val manager = applicationContext.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel("downloads", "Загрузки", NotificationManager.IMPORTANCE_LOW))
                val notification = NotificationCompat.Builder(applicationContext, "downloads")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("Yume · загрузка глав")
                    .setContentText("Проверяем файлы для чтения без сети")
                    .setProgress(0, 0, true).setOngoing(true).setOnlyAlertOnce(true).build()
                val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
                try {
                    setForeground(ForegroundInfo(7001, notification, type))
                } catch (e: CancellationException) { throw e }
                catch (_: IllegalStateException) {
                    // Background launch restricted: keep the ordinary constrained WorkManager job.
                }
                promoted = true
            }
        }
        return if (completed) Result.success() else Result.retry()
    }
}
