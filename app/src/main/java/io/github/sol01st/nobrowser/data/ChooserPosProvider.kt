package io.github.sol01st.nobrowser.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import io.github.sol01st.nobrowser.core.ClickAllowEntry
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.data.notice.NoticePresenter
import org.json.JSONObject

/**
 * 模块与宿主进程之间的调用通道（authority 沿用 `io.github.sol01st.nobrowser.pos`）。
 *
 * 为什么要有它：libxposed 的 `getRemotePreferences()` 在目标进程里是只读的，
 * 宿主进程想读写模块配置只能由模块自己开一个极小的 provider，用
 * `contentResolver.call()` 同步调用。
 *
 * 现在走的都是「宿主进程拿不到 / 写不回」的东西：复制气泡的拖动偏移、
 * 剪贴板通道心跳、配置兜底读取（system_server 里 getRemotePreferences 可能失败）、
 * 浏览器列表、复制触发与判定日志。
 *
 * 以前还兼职存胶囊位置（"get" / "set" 两个方法，值是两个 0~1 的浮点）。
 * 胶囊位置自 0e766b8 起固定跟随点击、不再可拖，那两个方法连同存储键一起删了。
 */
class ChooserPosProvider : ContentProvider() {

    /** 气泡弹窗的全局去重：多个触发源可能同时到达，这里只放行第一次。 */
    private var lastShowUrl: String = ""
    private var lastShowAt: Long = 0L

    /** 复制触发的去重（应用通道和系统通道可能同时上报同一段文本）。 */
    private var lastOfferText: String = ""
    private var lastOfferAt: Long = 0L

    /**
     * 最近一次「带来源」的复制请求。
     *
     * 用来给同一段文本的无来源重复请求补上调用方：system_server 里如果是旧版模块代码，
     * 它上报时没有 sources，但同一段文本的带来源请求几毫秒前刚来过。
     */
    private var lastSourceText: String = ""
    private var lastSources: List<String> = emptyList()
    private var lastSourceAt: Long = 0L

    override fun onCreate(): Boolean {
        // provider 也是独立进程：通知文案要用同一份语言
        context?.let { LangState.load(it) }
        return true
    }

    /** provider 是常驻的：切了语言之后要重读一次，不然通知还停在旧语言。 */
    private fun reloadLang() {
        context?.let { LangState.load(it) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val sp = ctx.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

        return when (method) {
            // 诊断：设置页两个开关读到的真实系统状态（排障用，不影响功能）
            METHOD_DIAG -> Bundle().apply {
                putString(
                    KEY_DIAG,
                    "autoStart=" + KeepAlive.autoStartEnabled(ctx) +
                        " ignoringBattery=" + KeepAlive.ignoringBatteryOptimizations(ctx),
                )
            }

            // 点击跳转白名单：宿主勾了「始终允许」并点了右半边，把 (应用, 规则) 报上来。
            // 宿主进程写不回远程配置（libxposed 只读），只能由模块这边落盘并下发。
            // 只接受真正命中的规则：target 为空的会被 RuleStore.addClickAllow 拒掉。
            METHOD_CLICK_ALLOW_ADD -> {
                val ok = runCatching {
                    val o = JSONObject(arg ?: extras?.getString(KEY_JSON) ?: return@runCatching false)
                    val pkg = o.optString("pkg").trim()
                    val ruleJson = o.optJSONObject("rule") ?: return@runCatching false
                    val action = o.optString("action").takeIf { it == ClickAllowEntry.ACTION_INSIDE }
                        ?: ClickAllowEntry.ACTION_RULE
                    RuleStore(ctx).addClickAllow(pkg, DispatchRule.fromJson(ruleJson), action)
                }.getOrDefault(false)
                Bundle().apply { putBoolean(KEY_OK, ok) }
            }

            // 手动移出白名单（列表页逐条删除 / 规则改过之后清理）
            METHOD_CLICK_ALLOW_REMOVE -> {
                val ok = runCatching {
                    val o = JSONObject(arg ?: extras?.getString(KEY_JSON) ?: return@runCatching false)
                    RuleStore(ctx).removeClickAllow(o.optString("pkg").trim(), o.optString("ruleKey").trim())
                    true
                }.getOrDefault(false)
                Bundle().apply { putBoolean(KEY_OK, ok) }
            }

            // 复制直达气泡的拖动偏移：像素坐标，允许负值（相对默认位置）
            METHOD_GET_BUBBLE -> Bundle().apply {
                putString(KEY_POS, sp.getString(Constants.PREFS_KEY_BUBBLE_OFFSET, null))
            }

            METHOD_SET_BUBBLE -> {
                val raw = extras?.getString(KEY_POS)
                val valid = parseOffset(raw) != null
                if (valid && raw != null) {
                    sp.edit().putString(Constants.PREFS_KEY_BUBBLE_OFFSET, raw).commit()
                }
                Bundle().apply { putBoolean(KEY_OK, valid) }
            }

            // 剪贴板通道心跳：system_server 侧 hook 装成功时写一条开机计时，
            // 应用侧的兜底 hook 据此判断要不要装（两条互斥，避免同一次复制弹两遍）。
            METHOD_CHANNEL_GET -> Bundle().apply {
                putLong(KEY_AT, sp.getLong(Constants.PREFS_KEY_CHANNEL_AT, 0L))
            }

            METHOD_CHANNEL_SET -> {
                val at = extras?.getLong(KEY_AT, 0L) ?: 0L
                if (at > 0L) {
                    sp.edit().putLong(Constants.PREFS_KEY_CHANNEL_AT, at).commit()
                }
                Bundle().apply { putBoolean(KEY_OK, at > 0L) }
            }

            // 配置兜底读取：system_server 里 getRemotePreferences 可能拿不到，
            // 那条通道每次复制都会调这里，所以只返回已经落盘的 JSON，不做任何加工。
            METHOD_CONFIG_GET -> {
                val json = sp.getString(Constants.PREFS_KEY_RULES, null)
                Bundle().apply { putString(KEY_JSON, json) }
            }

            // 浏览器列表：宿主进程受自己的 <queries> 限制（同一个手机，微信里能看到 7 个、
            // 某些 app 里可能只剩默认那一个），这里由模块自己查全量，一次 IPC 换跨应用一致。
            // 结果只是包名 + 名称 + 是否真浏览器，不含图标，调用方自己按包名取。
            METHOD_BROWSERS -> Bundle().apply {
                putString(KEY_JSON, BrowserApps.loadJson(ctx))
            }

            // 复制气泡：Xposed 侧命中规则后调这里，让常驻服务显示自绘悬浮窗。
            // 三个触发源（系统通道 / 应用通道 / 历史遗留）可能同时到达，这里做主进程统一去重。
            METHOD_HIDE -> {
                // 关掉「规则总开关」时把已经浮在屏幕上的气泡和通知一并收掉
                BubbleOverlayService.hide(ctx)
                NoticePresenter.clear(ctx)
                Bundle().apply { putBoolean(KEY_OK, true) }
            }

            // 复制触发：Xposed 侧只把剪贴板文本和来源包名报上来，规则判断全部放在 app 进程。
            // system_server 里可能读不到模块配置（provider 冷启动、被冻结都会失败），
            // 判断留在这里才能保证「只要文本报到了，就按规则处理」。
            METHOD_OFFER -> {
                val text = extras?.getString("text") ?: arg
                val sources = offerSources(extras)
                val ok = !text.isNullOrBlank() && offerClipboard(ctx, text, sources)
                Bundle().apply { putBoolean(KEY_OK, ok) }
            }

            METHOD_SHOW -> {
                // 诊断用：`content call --arg "url|pkg"` 也能触发，省去 --extra 里冒号转义的麻烦
                val url = extras?.getString("url") ?: arg?.substringBefore('|')?.takeIf { it.isNotBlank() }
                val pkg = extras?.getString("pkg") ?: arg?.substringAfter('|', "") ?: ""
                val auto = extras?.getBoolean("auto", false) ?: false
                val now = System.currentTimeMillis()
                if (url.isNullOrBlank()) {
                    Bundle().apply { putBoolean(KEY_OK, false) }
                } else if (url == lastShowUrl && now - lastShowAt < SHOW_DEDUP_MS) {
                    Bundle().apply { putBoolean(KEY_OK, false) }
                } else {
                    lastShowUrl = url
                    lastShowAt = now
                    reloadLang()
                    val ok = BubbleOverlayService.show(ctx, pkg, url, auto)
                    // 气泡和通知并存：通知失败不影响气泡，反过来也一样
                    NoticePresenter.push(ctx, pkg, url)
                    Bundle().apply { putBoolean(KEY_OK, ok) }
                }
            }

            // 宿主进程把判定日志推过来：日志页从此不需要 root 读 logcat。
            // 只收一行文本，超过上限就滚动截断，写坏了最多丢日志，没有别的副作用。
            METHOD_LOG_APPEND -> {
                val line = extras?.getString(KEY_LINE)
                val ok = !line.isNullOrBlank() && appendLog(ctx, line)
                Bundle().apply { putBoolean(KEY_OK, ok) }
            }

            METHOD_LOG_CLEAR -> {
                val ok = runCatching {
                    val f = logFile(ctx)
                    if (f.exists()) f.delete() else true
                }.getOrDefault(false)
                Bundle().apply { putBoolean(KEY_OK, ok) }
            }

            else -> null
        }
    }

    private fun logFile(ctx: android.content.Context) = java.io.File(ctx.filesDir, "hook.log")

    /** 删除一行日志；超过 256 KB 时只留后半截，避免无限增长。 */
    /**
     * 复制触发的完整判定：总开关 → 黑名单 → 命中规则 / 像不像链接 → 弹气泡 + 通知。
     *
     * 放在 app 进程是因为这里能直接读 SharedPreferences，不需要跨进程问配置。
     *
     * [sources] 是调用方 uid 对应的全部包名（共享 uid 会有多个）；空表示没查到来源。
     *
     * 来源会丢的情况只有一种：system_server 里跑的是**安装新包之前的旧模块代码**
     * （模块 dex 在系统启动时注入，装 APK 不会热更新它），旧代码不带 sources，
     * 于是同一个复制会先来一条带来源的（应用通道）、再来一条不带来源的（系统通道）。
     *
     * 处理：带来源的那条记进 [lastSources]（按文本，2 秒有效），随后那条没来源的用它补上；
     * 补不到就**放行**。不知道这口复制是谁做的，就不能拿黑名单去套——旧 system_server
     * 还在跑的时候，按拦截算会让全机所有应用的复制都弹不出来，比偶尔漏拦一次严重得多。
     * 重启一次让 system_server 换上新代码，来源就一直带着，黑名单照常生效。
     */
    private fun offerClipboard(ctx: Context, text: String, sources: List<String>): Boolean {
        val now = System.currentTimeMillis()
        if (text == lastOfferText && now - lastOfferAt < OFFER_DEDUP_MS) return false
        lastOfferText = text
        lastOfferAt = now

        // 记下来源，供同一段文本的「无来源」重复请求复用
        if (sources.isNotEmpty()) {
            lastSourceText = text
            lastSources = sources
            lastSourceAt = now
        }
        val effective = sources.ifEmpty {
            if (text == lastSourceText && now - lastSourceAt < SOURCE_CACHE_MS) lastSources else emptyList()
        }

        val store = RuleStore(ctx)
        // 规则总开关关闭 = 复制后什么都不弹（气泡 / 标准 / 实时 / 超级岛一起）
        if (!store.loadRulesEnabled()) return false
        // 黑名单：列表内的应用什么都不弹。空表 = 不限制，与加这个功能之前完全一致。
        val blocked = store.loadCopyBlocklist().mapTo(HashSet()) { it.pkg }
        if (blocked.isNotEmpty() && effective.any { it in blocked }) {
            HookLogFile.append(
                ctx,
                "offer",
                "skip(blocklist) src=" + effective.joinToString(",").ifBlank { "unknown" } +
                    " len=" + text.length,
            )
            return false
        }
        val rule = UrlUtil.matchDispatch(text, store.loadDispatch(), DispatchRule.FROM_COPY)
        // 没命中规则时只放行「像链接」的文本：纯数字、验证码、邮箱不打扰
        if (rule == null && !UrlUtil.looksLikeLink(text)) return false
        val pkg = rule?.target.orEmpty()
        reloadLang()
        val ok = BubbleOverlayService.show(ctx, pkg, text)
        // 气泡和通知并存：通知失败不影响气泡，反过来也一样
        NoticePresenter.push(ctx, pkg, text)
        return ok
    }

    /** 来源包名：正常走 string array；`content call` 手工测试时用单值 source。 */
    private fun offerSources(extras: Bundle?): List<String> {
        extras ?: return emptyList()
        val array = extras.getStringArray("sources")
        if (array != null && array.isNotEmpty()) return array.filter { it.isNotBlank() }
        return listOfNotNull(extras.getString("source")?.takeIf { it.isNotBlank() })
    }

    private fun appendLog(ctx: android.content.Context, line: String): Boolean = runCatching {
        val f = logFile(ctx)
        if (f.length() > LOG_MAX_BYTES) {
            val kept = f.readLines().takeLast(LOG_KEEP_LINES)
            f.writeText(kept.joinToString("\n") + "\n")
        }
        f.appendText(line + "\n")
        true
    }.getOrDefault(false)

    /** 拖动偏移：像素，允许负值，限制在 ±4000 以内防止脏数据把气泡扔出屏幕。 */
    private fun parseOffset(raw: String?): Pair<Float, Float>? {
        val parts = raw?.split(',') ?: return null
        if (parts.size != 2) return null
        val dx = parts[0].trim().toFloatOrNull() ?: return null
        val dy = parts[1].trim().toFloatOrNull() ?: return null
        if (dx !in -4000f..4000f || dy !in -4000f..4000f) return null
        return dx to dy
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = Constants.CHOOSER_POS_AUTHORITY
        const val METHOD_DIAG = "diag"
        const val METHOD_GET_BUBBLE = "get_bubble"
        const val METHOD_SET_BUBBLE = "set_bubble"
        const val METHOD_SHOW = "show"
        const val METHOD_OFFER = "offer"
        const val METHOD_HIDE = "hide"
        const val METHOD_CHANNEL_GET = "channel_get"
        const val METHOD_CHANNEL_SET = "channel_set"
        /** 给 system_server 兜底读配置用：那边 getRemotePreferences 可能拿不到。 */
        const val METHOD_CONFIG_GET = "config_get"

        /** 全量浏览器列表：宿主进程的包可见性不全，改由模块自己查。 */
        const val METHOD_BROWSERS = "browsers"
        const val KEY_JSON = "json"
        const val KEY_DIAG = "diag"
        const val KEY_POS = "pos"
        const val KEY_OK = "ok"
        const val KEY_AT = "at"

        const val METHOD_CLICK_ALLOW_ADD = "click_allow_add"
        const val METHOD_CLICK_ALLOW_REMOVE = "click_allow_remove"

        const val METHOD_LOG_APPEND = "log_append"
        const val METHOD_LOG_CLEAR = "log_clear"
        const val KEY_LINE = "line"

        /** 同一链接 1.5 秒内只弹一次气泡。 */
        private const val SHOW_DEDUP_MS = 1500L
        private const val OFFER_DEDUP_MS = 1500L

        /** 无来源请求回查「最近一次带来源请求」的时间窗。 */
        private const val SOURCE_CACHE_MS = 2000L

        private const val LOG_MAX_BYTES = 256L * 1024
        private const val LOG_KEEP_LINES = 2000
    }
}
