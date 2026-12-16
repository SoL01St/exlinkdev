package io.github.sol01st.nobrowser.data.notice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.R

/**
 * 标准通知：状态栏显示 ExLink 的小图标，下拉能看见「确定打开 XX」，点一下直接跳。
 *
 * 用 IMPORTANCE_HIGH + 静音 + 不显示角标：HIGH 是 MIUI 焦点通知上岛横幅的前提
 * （canShowFloat 拿不到私有接口时按 importance>=4 判定）；声音仍然关掉，复制一次只浮一下、不响铃。
 */
object StandardNotice {

    const val CHANNEL_ID = "nxb_link_notice_v2"

    /** 固定 id：新链接覆盖旧的，下拉列表里永远只有一条 ExLink 提醒。 */
    const val NOTICE_ID = 20110

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        // 旧 channel 是 IMPORTANCE_DEFAULT，MIUI 不让上岛横幅；importance 建后不可改，换 id 重建
        runCatching { nm.deleteNotificationChannel("nxb_link_notice") }
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            Str.t("链接提醒"),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = Str.t("复制到链接时提醒可以直接跳到对应应用")
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    fun build(
        ctx: Context,
        title: String,
        text: String,
        contentIntent: PendingIntent?,
        extras: android.os.Bundle? = null,
        appIcon: Bitmap? = null,
        timeoutMs: Long = 0L,
        ongoing: Boolean = false,
    ): Notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
        // 有目标应用图标就用它：通知左上角就是那枚图标，比固定的链环更认得出来
        .apply {
            if (appIcon != null) {
                setSmallIcon(IconCompat.createWithBitmap(appIcon))
                setLargeIcon(appIcon)
            } else {
                setSmallIcon(R.drawable.ic_notice_link)
            }
        }
        .setContentTitle(title)
        .setContentText(text)
        // 刻意不用 BigTextStyle：它会把通知标成「可展开」，超级岛大卡底部
        // 就会多画一条展开／拖动把手。正文只有一句话，本来也用不到展开。
        .setContentIntent(contentIntent)
        .setAutoCancel(!ongoing)
        .setOngoing(ongoing)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .apply {
            if (timeoutMs > 0) setTimeoutAfter(timeoutMs)
            if (extras != null) addExtras(extras)
        }
        .build()
}
