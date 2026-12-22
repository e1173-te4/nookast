package ru.e1173.nookast.offline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.work.ForegroundInfo
import ru.e1173.nookast.MainActivity
import ru.e1173.nookast.R
import ru.e1173.nookast.app.appGraph

/** The quiet notification Android wants from a transfer longer than its ten minutes for a job. */
internal object DownloadNotification {
    fun foregroundInfo(context: Context, episodeId: Int): ForegroundInfo {
        context.getSystemService<NotificationManager>()?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_nookast)
            .setContentTitle(context.getString(R.string.download_long_title))
            .setContentText(context.appGraph.downloads.titleOf(episodeId))
            .setContentIntent(open)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        // A number of its own per episode: two long transfers may run at once.
        val id = NOTIFICATION_BASE + (episodeId and 0xFFFF)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    private const val CHANNEL_ID = "downloads"
    private const val NOTIFICATION_BASE = 0x4E0000
}
