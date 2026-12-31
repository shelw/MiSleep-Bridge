package com.misleep.bridge.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import com.misleep.bridge.MainActivity
import com.misleep.bridge.R

/**
 * Native notification side of the Live Island.
 *
 * Uses only the standard Android notification API (no overlay permission).
 * The channel is low-importance so status updates stay quiet; it is created
 * lazily and every post is skipped when POST_NOTIFICATIONS is not granted.
 */
class LiveNotification(private val context: Context) {

    private val manager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val newPromotionModel: Boolean = try {
        Notification.Builder::class.java.getMethod(
            "setRequestPromotedOngoing",
            Boolean::class.javaPrimitiveType
        )
        true
    } catch (_: Throwable) {
        false
    }

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager?.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "实时状态",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "心率监测、数据同步与同步异常状态"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            manager?.createNotificationChannel(channel)
        }
        if (manager?.getNotificationChannel(LIVE_CHANNEL_ID) == null) {
            val live = NotificationChannel(
                LIVE_CHANNEL_ID,
                "实时动态",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Android 16+ 实时动态（提升型常驻通知）"
                setSound(null, null)
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            manager?.createNotificationChannel(live)
        }
    }

    fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    /**
     * Shows or updates the single live notification. [ongoing] keeps it
     * non-dismissible while an activity is running; transient messages are
     * dismissible.
     */
    fun update(
        title: String,
        detail: String,
        ongoing: Boolean,
        tab: Int,
        error: Boolean = false
    ) {
        if (!canPost()) return
        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TAB, tab)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pendingIntent = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, flags)
        val useLiveUpdate = ongoing && Build.VERSION.SDK_INT >= 36 && canPromote()
        val channelId = if (useLiveUpdate) LIVE_CHANNEL_ID else CHANNEL_ID
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        builder
            .setSmallIcon(if (error) R.drawable.ic_warning else R.drawable.ic_health)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(pendingIntent)
            .setAutoCancel(!ongoing)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (useLiveUpdate) {
            val extras = Bundle().apply {
                putString("android.shortCriticalText", shortCriticalText(title, detail, error))
                if (newPromotionModel) {
                    // Android 16 QPR1+ / 17：请求位触发提升，colorized 必须为 false。
                    putBoolean("android.requestPromotedOngoing", true)
                    putBoolean("android.colorized", false)
                } else {
                    // Android 16 GA (36.0) 旧模型：用 colorized 触发提升。
                    putBoolean("android.colorized", true)
                }
            }
            builder.addExtras(extras)
            if (!newPromotionModel) builder.setColorized(true)
        }
        if (!ongoing) builder.setTimeoutAfter(TRANSIENT_TIMEOUT_MS)
        val useIsland = XiaomiSuperIsland.isIslandAvailable(context) &&
            XiaomiSuperIsland.hasFocusPermission(context)
        val notification: Notification
        if (useIsland) {
            val pics = Bundle().apply {
                putParcelable(
                    XiaomiSuperIsland.picKey(),
                    Icon.createWithResource(
                        context,
                        if (error) R.drawable.ic_warning else R.drawable.ic_health
                    )
                )
            }
            builder.addExtras(Bundle().apply { putBundle("miui.focus.pics", pics) })
            notification = builder.build()
            runCatching {
                notification.extras.putString(
                    "miui.focus.param",
                    XiaomiSuperIsland.buildParamJson(title, detail, ongoing, error)
                )
            }
        } else {
            notification = builder.build()
        }
        manager?.notify(NOTIFICATION_ID, notification)
    }

    fun cancel() {
        runCatching { manager?.cancel(NOTIFICATION_ID) }
    }

    /** 系统实时动态开关：API 36+ 才有，关闭时返回 false，退回普通通知。 */
    private fun canPromote(): Boolean = try {
        val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
        method.invoke(manager) as? Boolean ?: true
    } catch (_: Throwable) {
        true
    }

    private fun shortCriticalText(title: String, detail: String, error: Boolean): String {
        val text = when {
            error || title.contains("异常") || title.contains("失败") -> "同步异常"
            title.contains("心率") && Regex("\\d+").containsMatchIn(title) ->
                title.replace(" bpm", "").take(7)
            title.contains("同步") || title.contains("正在") -> "同步中"
            title.contains("完成") -> "已完成"
            else -> title
        }
        return text.take(7)
    }

    companion object {
        const val CHANNEL_ID = "misleep_live"
        const val LIVE_CHANNEL_ID = "misleep_live_updates"
        const val NOTIFICATION_ID = 1502
        const val EXTRA_TAB = "misleep_open_tab"
        private const val TRANSIENT_TIMEOUT_MS = 8_000L
    }
}
