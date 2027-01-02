package io.github.sol01st.nobrowser.data.notice

import android.annotation.TargetApi
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.R

/**
 * 实时通知，即 Android 16（API 36）的 Live Updates。
 *
 * 和标准通知的区别不在文案，而在系统怎么对待它：
 *  - 用 `Notification.ProgressStyle` 声明这是一段「进行中的过程」；
 *  - `setRequestPromotedOngoing(true)` 申请被提升成状态栏胶囊 / 锁屏那一条；
 *  - 是不是真被提升由系统决定，应用只能申请，拿不到回执。
 *
 * 系统或机型不支持时 [build] 返回 null，调用方退回标准通知——
 * 用户选了这一档却什么都不发生是最糟的结果。
 *
 * 注意：小米的超级岛是另一套自研协议（`miui.focus.param`），
 * 这里走的是 Android 官方机制，HyperOS 上会显示成什么样以实测为准。
 */
object LiveNotice {

    /** Live Updates 从 API 36 开始有。 */
    private const val MIN_SDK = 36

    fun supported(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK

    fun build(
        ctx: Context,
        title: String,
        text: String,
        contentIntent: PendingIntent?,
        appIcon: Bitmap? = null,
        shortText: String = Str.t("打开中"),
        timeoutMs: Long = 0L,
    ): Notification? {
        if (!supported()) return null
        // 任何一环被系统拒绝都只是「没提升」，不能把异常抛到气泡那条链路上
        return runCatching { buildV36(ctx, title, text, contentIntent, appIcon, shortText, timeoutMs) }
            .getOrNull()
    }

    @TargetApi(MIN_SDK)
    private fun buildV36(
        ctx: Context,
        title: String,
        text: String,
        contentIntent: PendingIntent?,
        appIcon: Bitmap?,
        shortText: String,
        timeoutMs: Long,
    ): Notification {
        // 胶囊左边那枚图标就是 smallIcon；有目标应用图标就换成它
        val smallIcon = appIcon?.let { Icon.createWithBitmap(it) }
            ?: Icon.createWithResource(ctx, R.drawable.ic_notice_link)

        // 打开链接没有可量化的进度，用不确定进度表示「正在处理」
        val progress = Notification.ProgressStyle()
            .setProgressIndeterminate(true)
            .setStyledByProgress(true)
            .setProgressTrackerIcon(smallIcon)

        return Notification.Builder(ctx, StandardNotice.CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            // 提升成 promoted ongoing 的前提是这条通知本身不可滑掉
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(progress)
            .setRequestPromotedOngoing(true)
            // 状态栏胶囊里能塞下的短文本，只有几个字的空间
            .setShortCriticalText(shortText)
            .apply { if (timeoutMs > 0) setTimeoutAfter(timeoutMs) }
            .build()
    }
}
