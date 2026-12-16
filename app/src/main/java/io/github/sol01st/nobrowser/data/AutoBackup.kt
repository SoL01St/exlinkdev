package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.Str

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock

/**
 * 定时自动备份。
 *
 * 做法很朴素：用 [AlarmManager] 挂一个 6 小时一次的**非精确**重复闹钟，每次醒来先看
 * 「距上次自动备份够不够一个周期」，够了才真备份。这样：
 *  - 不需要 SCHEDULE_EXACT_ALARM 权限（Android 12+ 精确闹钟要单独授权，且 HyperOS 会弹窗）；
 *  - 周期改了只是判断条件变了，不用重算下一次触发时刻；
 *  - 系统把闹钟延后（Doze）也只是晚一点，不会漏掉整轮。
 *
 * 闹钟在设备重启后会丢，所以 App 每次启动都重新挂一次（见 AppRoot）。
 * 后台被 HyperOS 完全冻结时仍然可能不触发，这是系统限制，页面上有说明。
 */
object AutoBackup {

    const val ACTION = "io.github.sol01st.nobrowser.AUTO_BACKUP"

    private const val FILE = "nxb_auto_backup"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_FREQ = "freq"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_LAST = "last_run"

    const val FREQ_DAILY = "daily"
    const val FREQ_THREE_DAYS = "three_days"
    const val FREQ_WEEKLY = "weekly"
    const val FREQ_MANUAL = "manual"

    /** 页面上的顺序：周期从短到长。 */
    val FREQS = listOf(FREQ_DAILY, FREQ_THREE_DAYS, FREQ_WEEKLY)

    /** 闹钟间隔：比最短周期（1 天）短得多，保证「到点」之后最多 6 小时就真的跑一次。 */
    private const val TICK_MS = 6L * 60 * 60 * 1000

    fun freqLabel(freq: String): String = when (freq) {
        FREQ_THREE_DAYS -> Str.t("每 3 天")
        FREQ_WEEKLY -> Str.t("每周")
        else -> Str.t("每天")
    }

    private fun intervalMs(freq: String): Long = when (freq) {
        FREQ_DAILY -> 24L * 60 * 60 * 1000
        FREQ_THREE_DAYS -> 3 * 24L * 60 * 60 * 1000
        FREQ_WEEKLY -> 7 * 24L * 60 * 60 * 1000
        else -> Long.MAX_VALUE
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_ENABLED, false)

    /** 旧版本存过 "manual"，现在周期只剩三档，读到旧值按「每天」处理。 */
    fun freq(ctx: Context): String =
        (sp(ctx).getString(KEY_FREQ, FREQ_DAILY) ?: FREQ_DAILY).takeIf { it != FREQ_MANUAL } ?: FREQ_DAILY

    fun wifiOnly(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_WIFI_ONLY, false)

    fun lastRun(ctx: Context): Long = sp(ctx).getLong(KEY_LAST, 0L)

    fun setEnabled(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, value).commit()
        schedule(ctx)
    }

    fun setFreq(ctx: Context, value: String) {
        sp(ctx).edit().putString(KEY_FREQ, value).commit()
        schedule(ctx)
    }

    fun setWifiOnly(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_WIFI_ONLY, value).commit()
    }

    // ---------- 闹钟 ----------

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx,
        1001,
        Intent(ctx, AutoBackupReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 按当前设置重排闹钟；关掉或不启用周期就直接取消。 */
    fun schedule(ctx: Context) {
        val manager = ctx.getSystemService(AlarmManager::class.java) ?: return
        if (!enabled(ctx) || freq(ctx) == FREQ_MANUAL) {
            manager.cancel(pending(ctx))
            return
        }
        manager.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + TICK_MS,
            TICK_MS,
            pending(ctx),
        )
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx))
    }

    // ---------- 执行 ----------

    /**
     * 到点就备份一份，返回给页面/日志看的结果；没到点返回 null。
     *
     * 本地永远备份；云端只在这两件事都成立时才上传：已配置连接 + 打开了「创建后自动上云」。
     */
    fun runIfDue(ctx: Context): String? {
        if (!enabled(ctx)) return null
        val freq = freq(ctx)
        if (freq == FREQ_MANUAL) return null
        val now = System.currentTimeMillis()
        val last = lastRun(ctx)
        if (last > 0L && now - last < intervalMs(freq)) return null
        return run(ctx, now)
    }

    /** 立刻跑一次（忽略周期），供调试或手动触发。 */
    fun runNow(ctx: Context): String = run(ctx, System.currentTimeMillis())

    private fun run(ctx: Context, now: Long): String {
        val store = RuleStore(ctx)
        val file = runCatching { store.backup() }.getOrNull()
        if (file == null) {
            BackupStatus.recordLocal(ctx, now, Str.t("自动备份失败"))
            sp(ctx).edit().putLong(KEY_LAST, now).commit()
            return Str.t("自动备份失败")
        }
        BackupStatus.recordLocal(ctx, FullBackup.timeOf(file.name).takeIf { it > 0L } ?: now)

        val cfg = CloudBackupPrefs.load(ctx)
        val wantCloud = cfg.ready && CloudBackupPrefs.autoUpload(ctx)
        if (!wantCloud) {
            sp(ctx).edit().putLong(KEY_LAST, now).commit()
            return Str.t("已自动备份 %s", file.name)
        }
        if (wifiOnly(ctx) && !isWifi(ctx)) {
            BackupStatus.recordCloud(ctx, now, Str.t("仅 Wi-Fi：当前不是 Wi-Fi"))
            sp(ctx).edit().putLong(KEY_LAST, now).commit()
            return Str.t("已自动备份本地；非 Wi-Fi，跳过云端")
        }
        return runCatching {
            WebDavClient.upload(cfg, file.name, file.readText())
            BackupStatus.recordCloud(ctx, now)
            Str.t("已自动备份并上传 %s", file.name)
        }.getOrElse { e ->
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            BackupStatus.recordCloud(ctx, now, msg)
            Str.t("已自动备份本地；上传失败：%s", msg)
        }.also {
            sp(ctx).edit().putLong(KEY_LAST, now).commit()
        }
    }

    private fun isWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
