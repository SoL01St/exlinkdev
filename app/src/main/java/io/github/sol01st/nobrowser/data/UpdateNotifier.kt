package io.github.sol01st.nobrowser.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.R

/**
 * 自动检查更新的通知。
 *
 * 只在后台自动检查发现新版本时发一条；手动点「检查更新」走的是页内弹窗，不发通知。
 * 同一个版本只发一次：记住上次通知过的版本号，升级后自动失效。
 */
object UpdateNotifier {

    private const val CHANNEL_ID = "nxb_update_notice"
    private const val NOTICE_ID = 20210
    private const val PREFS = "nxb_ui"
    private const val KEY_NOTIFIED = "update_notified_version"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            Str.t("更新提醒"),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = Str.t("自动检查更新时发现新版本会在这里提醒")
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    /** 没通知权限就静默跳过：自动检查不该弹授权框。 */
    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    /**
     * 发现新版本时发通知；同一版本只发一次。
     *
     * @return 是否真的发了通知
     */
    fun notifyNewVersion(ctx: Context, version: String): Boolean {
        if (!canPost(ctx)) return false
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val notified = sp.getString(KEY_NOTIFIED, null)
        if (notified == version) return false
        // 已经升级到这个版本或更高就别再提醒了
        if (!UpdateChecker.isNewer(version, BuildConfig.VERSION_NAME)) {
            sp.edit().remove(KEY_NOTIFIED).commit()
            return false
        }
        ensureChannel(ctx)

        val open = PendingIntent.getActivity(
            ctx,
            0,
            Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.RELEASES_PAGE))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notice_link)
            .setContentTitle(Str.t("发现新版本 %s", version))
            .setContentText(Str.t("点击前往下载，当前版本 %s", BuildConfig.VERSION_NAME))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        return runCatching {
            ctx.getSystemService(NotificationManager::class.java)?.notify(NOTICE_ID, notification)
            sp.edit().putString(KEY_NOTIFIED, version).commit()
            true
        }.getOrDefault(false)
    }
}
