package io.github.sol01st.nobrowser.data.notice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.BrowserResolver
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.OpenIntent
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.data.ForwardActivity
import io.github.sol01st.nobrowser.data.NoticePrefs
import io.github.sol01st.nobrowser.data.RuleStore

/**
 * 通知侧的统一入口。
 *
 * 触发点在 [io.github.sol01st.nobrowser.data.ChooserPosProvider] 的 show 分支，
 * 和气泡是同一次调用里各走各的：气泡照常弹，通知额外补一条，两者互不影响。
 *
 * 通知本身只负责「摆一个入口」，真正的跳转还是交给 ForwardActivity，
 * 因为它是前台 Activity，能绕开 Android 10+ 的后台启动限制。
 */
object NoticePresenter {

    private const val DEDUP_MS = 3_000L

    /** 通知 id 的基准值，实际 id = 基准 + 持久化自增序号。 */
    private const val BASE_NOTICE_ID = 20110

    private var lastUrl: String = ""
    private var lastAt: Long = 0L
    private var lastNoticeId: Int = 0

    /** 气泡已经弹过了才调这里，样式为「无」时直接返回，完全不做多余的事。 */
    fun push(ctx: Context, pkg: String, url: String) {
        val style = NoticePrefs.style(ctx)
        if (style == NoticeStyle.NONE) return
        if (url.isBlank()) return
        if (!canPost(ctx)) return

        val now = System.currentTimeMillis()
        if (url == lastUrl && now - lastAt < DEDUP_MS) return
        lastUrl = url
        lastAt = now

        runCatching { notify(ctx, style, url) }
    }

    @SuppressLint("MissingPermission")
    private fun notify(ctx: Context, style: NoticeStyle, url: String) {
        StandardNotice.ensureChannel(ctx)

        val rule = matchRule(ctx, url)
        val rawTarget = rule?.target?.takeIf { it.isNotBlank() }
        // 目标应用已经被卸载：和气泡保持一致按浏览器处理。
        // 否则 displayPkg 指向一个不存在的包，名字退回「浏览器」、图标退成占位圆环，
        // 标题却还是「确定打开 …」，点下去又回退浏览器 —— 三处都对不上。
        val installedTarget = rawTarget?.takeIf {
            runCatching { ctx.packageManager.getApplicationInfo(it, 0) }.isSuccess
        }
        val effectiveRule = if (rawTarget != null && installedTarget == null) null else rule
        // 没命中规则时按系统默认浏览器来展示：右下角气泡认的就是它，
        // 不能拿 ExLink 自己的名字顶上，否则会弹出「不用内置浏览器打开 + 一长串链接」
        val displayPkg = installedTarget ?: BrowserResolver.resolve(ctx, url)
        val appName = BrowserResolver.label(ctx, displayPkg) ?: Str.t("浏览器")
        val title = if (installedTarget != null) Str.t("确定打开 %s", appName) else Str.t("用 %s 打开", appName)
        // 正文不再放链接：那条 URL 对用户没有信息量，还容易被当成可点的东西。
        // 大卡下行写「前往 <规则名> 查看内容」：命中规则时用规则自己的名字，
        // 没命中（或目标已卸载）就是走浏览器，直接写「浏览器」。
        val ruleLabel = effectiveRule?.name?.takeIf { it.isNotBlank() } ?: Str.t("浏览器")
        val body = Str.t("前往%s查看内容", ruleLabel)
        val appIcon = AppIcon.bitmap(ctx, displayPkg)
        val autoClearSec = NoticePrefs.autoClearSeconds(ctx)
        val timeoutMs = autoClearSec * 1000L

        // 和气泡同一套规则翻译：百度网盘这类只认 bdnetdisk:// 的目标，
        // 用 ACTION_VIEW + http 是打不开的
        val customTabs = runCatching { RuleStore(ctx).loadCustomTabs() }.getOrDefault(false)
        val openIntent = OpenIntent.build(ctx, url, effectiveRule, customTabs)
        val contentIntent = PendingIntent.getActivity(
            ctx,
            0,
            ForwardActivity.wrap(ctx, openIntent, url),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // 每条通知都换 id：同一个 id 被用户滑掉之后，再次 notify 只会被系统当成
        // 内容更新，超级岛不会重新浮出。序号落盘，跨进程重启也不会撞号。
        val noticeId = BASE_NOTICE_ID + NoticePrefs.nextSeq(ctx)

        val notification: Notification = when (style) {
            NoticeStyle.STANDARD -> StandardNotice.build(
                ctx, title, body, contentIntent,
                appIcon = appIcon,
                timeoutMs = timeoutMs,
            )

            // Android 16 的实时通知：状态栏出胶囊，到时自动收回。
            // 系统不支持或被拒绝时退回标准通知，别让用户选了没反应。
            NoticeStyle.LIVE -> LiveNotice.build(
                ctx, title, body, contentIntent,
                appIcon = appIcon,
                // 胶囊里只有几个字的空间，带上应用名才有辨识度
                shortText = Str.t("打开%s", appName),
                timeoutMs = timeoutMs,
            ) ?: StandardNotice.build(
                ctx, title, body, contentIntent,
                appIcon = appIcon,
                timeoutMs = timeoutMs,
            )

            NoticeStyle.MI_ISLAND -> StandardNotice.build(
                ctx,
                title,
                body,
                contentIntent,
                extras = IslandNotice.extras(
                    ctx,
                    // 大卡上行：应用名
                    appName,
                    // 大卡下行：前往 xx 查看内容
                    body,
                    appIcon,
                    NoticePrefs.islandGlow(ctx),
                    noticeId.toString(),
                    autoClearSec,
                    contentIntent,
                ),
                appIcon = appIcon,
                timeoutMs = timeoutMs,
                // 超级岛必须是常驻通知：可滑掉的通知上，系统会在大卡底部
                // 多画一条拖动把手（同类常驻通知也带 FLAG_ONGOING_EVENT）。
                ongoing = true,
            )

            NoticeStyle.NONE -> return
        }

        if (lastNoticeId != 0 && lastNoticeId != noticeId) {
            runCatching { NotificationManagerCompat.from(ctx).cancel(lastNoticeId) }
        }
        lastNoticeId = noticeId

        NotificationManagerCompat.from(ctx).notify(noticeId, notification)
    }

    private fun matchRule(ctx: Context, url: String): DispatchRule? = runCatching {
        val store = RuleStore(ctx)
        if (!store.loadRulesEnabled()) return@runCatching null
        UrlUtil.matchDispatch(url, store.loadDispatch(), DispatchRule.FROM_COPY)
    }.getOrNull()

    /** 收掉当前这条复制直达通知（关闭规则总开关时和气泡一起清）。 */
    fun clear(ctx: Context) {
        if (lastNoticeId == 0) return
        runCatching { NotificationManagerCompat.from(ctx).cancel(lastNoticeId) }
        lastNoticeId = 0
    }

    private fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
}
