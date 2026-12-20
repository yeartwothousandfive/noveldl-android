package com.noveldl.app.core.download

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.noveldl.app.MainActivity
import com.noveldl.app.NovelDlApplication
import com.noveldl.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds foreground progress notifications and completion/status alerts for [NovelDownloadWorker].
 */
@Singleton
class DownloadNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun createForegroundInfo(
        novelTitle: String,
        statusText: String,
        completed: Int,
        total: Int,
        indeterminate: Boolean,
    ): ForegroundInfo {
        val notification = buildProgressNotification(
            novelTitle = novelTitle,
            statusText = statusText,
            completed = completed,
            total = total,
            indeterminate = indeterminate,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    fun notifyCompleted(
        jobId: Long,
        novelTitle: String,
        volumeCount: Int,
        chapterCount: Int,
        skippedCount: Int,
    ) {
        val summary = buildString {
            append(if (volumeCount > 1) "$volumeCount EPUB volumes ready" else "EPUB 3 ready")
            append(" ($chapterCount chapters")
            if (skippedCount > 0) {
                append(", $skippedCount skipped")
            }
            append(")")
        }
        postTerminalNotification(
            jobId = jobId,
            title = novelTitle,
            body = summary,
        )
    }

    fun notifyCloudflarePaused(
        jobId: Long,
        novelTitle: String,
    ) {
        postTerminalNotification(
            jobId = jobId,
            title = "$novelTitle — Verification required",
            body = "Cloudflare challenge detected. Open Queue to verify in WebView and resume.",
        )
    }

    fun notifyFailed(
        jobId: Long,
        novelTitle: String,
        reason: String,
    ) {
        postTerminalNotification(
            jobId = jobId,
            title = "$novelTitle — Download failed",
            body = reason.take(180),
        )
    }

    private fun buildProgressNotification(
        novelTitle: String,
        statusText: String,
        completed: Int,
        total: Int,
        indeterminate: Boolean,
    ): Notification {
        val title = novelTitle.ifBlank { "Downloading Novel" }
        return NotificationCompat.Builder(context, NovelDlApplication.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_book)
            .setContentTitle(title)
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(createQueuePendingIntent())
            .setProgress(total.coerceAtLeast(0), completed.coerceAtLeast(0), indeterminate)
            .build()
    }

    private fun postTerminalNotification(
        jobId: Long,
        title: String,
        body: String,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val notification = NotificationCompat.Builder(context, NovelDlApplication.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_book)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(createQueuePendingIntent())
            .build()

        val notificationId = RESULT_NOTIFICATION_BASE_ID + (jobId.toInt() and 0x7FFF)
        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    private fun createQueuePendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_QUEUE, true)
        }
        return PendingIntent.getActivity(
            context,
            QUEUE_PENDING_INTENT_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID = 4101
        private const val RESULT_NOTIFICATION_BASE_ID = 4200
        private const val QUEUE_PENDING_INTENT_REQUEST_CODE = 4102
    }
}
