package io.github.hcmus.autolognet.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.hcmus.autolognet.R
import io.github.hcmus.autolognet.state.BadgeColor
import io.github.hcmus.autolognet.state.UiSnapshot

object ServiceNotifications {
    const val CHANNEL_STATUS_ID = "autolognet_status"
    const val CHANNEL_ALERT_ID = "autolognet_alerts"
    const val FOREGROUND_NOTIFICATION_ID = 1001
    private const val ALERT_NOTIFICATION_ID = 1002

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            "Trạng thái Wi-Fi trường",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Hiển thị trạng thái đăng nhập tự động dưới nền"
            setShowBadge(false)
        }
        val alertChannel = NotificationChannel(
            CHANNEL_ALERT_ID,
            "Thông báo đăng nhập & cảnh báo",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Thông báo khi tự đăng nhập lại hoặc cần kiểm tra mật khẩu"
        }
        nm.createNotificationChannel(statusChannel)
        nm.createNotificationChannel(alertChannel)
    }

    fun buildStatusNotification(context: Context, snapshot: UiSnapshot): Notification {
        ensureChannels(context)
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val openPending = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val checkIntent = Intent(context, WifiWatchService::class.java).apply {
            action = WifiWatchService.ACTION_CHECK_NOW
        }
        val checkPending = PendingIntent.getService(
            context,
            1,
            checkIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val accentColor = when (snapshot.badge) {
            BadgeColor.GREEN -> 0xFF22C55E.toInt()
            BadgeColor.AMBER -> 0xFFF59E0B.toInt()
            BadgeColor.GRAY -> 0xFF6B7280.toInt()
        }

        return NotificationCompat.Builder(context, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_wifi_status)
            .setColor(accentColor)
            .setContentTitle("AutoLogNet — ${snapshot.headline}")
            .setContentText(snapshot.detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, "Kiểm tra ngay", checkPending)
            .build()
    }

    fun postAlertIfAllowed(context: Context, snapshot: UiSnapshot) {
        val message = snapshot.alertMessage ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val openPending = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                2,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val title = if (snapshot.alertIsWarning) {
            "AutoLogNet — Cần kiểm tra"
        } else {
            "AutoLogNet"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT_ID)
            .setSmallIcon(R.drawable.ic_wifi_status)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        nm.notify(ALERT_NOTIFICATION_ID, notification)
    }
}
