package io.github.sol01st.nobrowser.hook

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.DefaultRules
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.EmbedPage
import io.github.sol01st.nobrowser.core.RedirectCache
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.core.UrlUtil

/**
 * 系统侧点击接管的 app 进程半边。
 *
 * [SystemClickHook] 在 system_server 里做粗筛（caller 是接管的 app、目标是网页容器、取到 http url、
 * 不算白名单）之后，把原始请求用 token 存起来、改写成启动 [ClickMenuActivity]。
 * 这里在 ExLink 自己的进程里接着做完整的判定（dispatch 规则、短链展开、点击跳转白名单、
 * 每次询问开关）并弹出与 app 内接管同一套网格菜单：
 *
 * - 「应用内打开」→ 发一个带回 token 的请求，system_server 把最初的启动原样放回去；
 * - 「目标应用 / 系统浏览器 / 其他浏览器 / 复制 / 分享」→ 走 HookEngine 里同一套出口；
 * - 点空白 / 返回 = 取消（什么都不启动）。
 */
internal object SystemClickMenu {

    private const val TAG = "sys-click"
    private val main = Handler(Looper.getMainLooper())

    /** 最近一次菜单对应的 token 与 url（放行 / 重发去重都要用）。 */
    @Volatile private var token: String? = null
    @Volatile private var currentUrl: String? = null

    /**
     * 短链展开还在路上。
     *
     * 系统侧菜单点「规则目标」时 HookEngine 先置 pendingRuleClick、菜单随即 dismiss；
     * 以前 onDismiss 立刻把透明的 ClickMenuActivity finish 掉，等 0.5~1 秒展开回来再
     * startActivity 时进程已经没有可见窗口，系统直接
     * `Abort background activity starts from <uid>`（logcat result code=102 START_ABORTED），
     * startActivity 又不抛异常，表现就是「第一次点没反应、再点一次才跳」。
     * 所以展开期间 dismiss 先记下来，等展开完成、补执行发出之后才 finish。
     */
    @Volatile private var expandInFlight = false
    private var finishDeferred = false

    private fun log(msg: String) {
        HookLog.write("sys-click $msg")
    }

    fun isCurrent(url: String): Boolean = currentUrl == url && token != null

    fun updateToken(newToken: String) {
        token = newToken
    }

    /** 菜单入口：由 [io.github.sol01st.nobrowser.data.ClickMenuActivity] 调用（主线程）。 */
    fun show(activity: Activity, newToken: String, url: String, callerPkg: String) {
        token = newToken
        currentUrl = url
        // 新菜单开始：上一轮可能残留的 defer 状态清掉
        expandInFlight = false
        finishDeferred = false
        // 上次菜单点过「其他浏览器」的痕迹会跨菜单残留：清掉，否则点「复制」时透明宿主被
        // 误判成还在等选择器，会多留 3 秒挡住触摸
        HookEngine.clearSelfPickerRequested()
        // 菜单里点「复制」时，用发起方（微信/QQ…）当复制来源，气泡与黑名单照常生效
        HookEngine.selfCopySource = callerPkg

        val raw = runCatching {
            activity.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(Constants.PREFS_KEY_RULES, null)
        }.getOrNull()
        HookEngine.applySelfConfig(raw)
        val apps = RulesCodec.decode(raw ?: DefaultRules.JSON)
        val app = apps.firstOrNull { it.enabled && it.packageName == callerPkg }
        if (app == null) {
            log("no-app cfg, replay pkg=$callerPkg")
            replayAndFinish(activity)
            return
        }

        val openUrl = UrlUtil.unwrapRedirect(url).ifBlank { url }

        // 白名单 / 客户端专用页：system_server 已经判过，这里按更实时的配置兜一层
        val white = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(openUrl, white) || EmbedPage.bypass(callerPkg, openUrl)) {
            log("skip(white/embed) pkg=$callerPkg url=${openUrl.take(120)}")
            replayAndFinish(activity)
            return
        }

        val hit = if (HookEngine.selfRulesEnabled()) {
            UrlUtil.matchDispatch(openUrl, HookEngine.selfDispatchRules(), DispatchRule.FROM_CLICK)
        } else {
            null
        }

        // 点击跳转白名单：这条规则在这个 app 里记住过打开方式
        val allowed = hit?.let { HookEngine.selfClickAllowFor(callerPkg, it) }
        if (allowed != null) {
            log("click-allow hit pkg=$callerPkg rule=${hit.name} inside=${allowed.inside}")
            if (allowed.inside) {
                replayAndFinish(activity)
                return
            }
            // 短链：必须先拿到 302 展开后的地址再套模板，直接拿短链套模板取不到
            // 捕获组（track_id / item_id…），expandOrNull 返回 null 就会被当成兜底丢给浏览器。
            // 与 app 内旧路径一致：先查缓存，没有就后台展开，展开后再按新规则判一次白名单。
            if (hit.resolve302) {
                val cached = RedirectCache.get(openUrl)
                if (cached != null) {
                    val rule = rematch(cached, hit)
                    val finalUrl = UrlUtil.expandDispatch(cached, rule).ifBlank { cached }
                    log("click-allow short-cache pkg=$callerPkg rule=${rule.name}")
                    val again = HookEngine.selfClickAllowFor(callerPkg, rule)
                    if (again != null) {
                        if (again.inside) replayAndFinish(activity)
                        else HookEngine.selfOpenByRule(activity, finalUrl, cached, rule)
                        activity.finish()
                    } else {
                        decideAndShow(activity, app, callerPkg, finalUrl, cached, rule)
                    }
                    return
                }
                expandInBackground(activity, openUrl, hit) { rule, resolved, expanded ->
                    val again = HookEngine.selfClickAllowFor(callerPkg, rule)
                    log("click-allow short pkg=$callerPkg rule=${rule.name} inside=${again?.inside}")
                    if (again != null) {
                        if (again.inside) replayAndFinish(activity)
                        else HookEngine.selfOpenByRule(activity, resolved, expanded, rule)
                        activity.finish()
                    } else {
                        decideAndShow(activity, app, callerPkg, resolved, expanded, rule)
                    }
                }
                return
            }
            val expanded = UrlUtil.expandOrNull(openUrl, hit)
            if (expanded != null) HookEngine.selfOpenByRule(activity, expanded, openUrl, hit)
            else HookEngine.selfOpenExternal(activity, openUrl)
            activity.finish()
            return
        }

        // 短链（resolve302）：展开要联网，不能在主线程做
        if (hit != null && hit.resolve302) {
            val cached = RedirectCache.get(openUrl)
            if (cached != null) {
                val rule = rematch(cached, hit)
                val finalUrl = UrlUtil.expandDispatch(cached, rule).ifBlank { cached }
                log("302-cache pkg=$callerPkg rule=${rule.name}")
                decideAndShow(activity, app, callerPkg, finalUrl, cached, rule)
                return
            }
            // 目标确定型（extract 非空）：先弹菜单，后台展开只补深链参数、就地刷新
            if (app.askEachTime && hit.extract.isNotBlank()) {
                val initialUrl = UrlUtil.expandDispatch(openUrl, hit).ifBlank { openUrl }
                val refresh = showMenu(activity, callerPkg, initialUrl, openUrl, hit)
                expandInBackground(activity, openUrl, hit, refresh) { rule, resolved, expanded ->
                    if (refresh != null) {
                        refresh(rule, resolved)
                    } else {
                        decideAndShow(activity, app, callerPkg, resolved, expanded, rule)
                    }
                }
                return
            }
            // 目标待定型（extract 为空，如淘宝短链）或「不询问」：先展开再决定
            expandInBackground(activity, openUrl, hit) { rule, resolved, expanded ->
                decideAndShow(activity, app, callerPkg, resolved, expanded, rule)
            }
            return
        }

        // 普通链接：模板变量取不到（微信常把分享链接截断）就退成「没命中规则」照样弹菜单
        val expanded = if (hit != null) UrlUtil.expandOrNull(openUrl, hit) else null
        if (hit != null && expanded == null) {
            log("expand-fail pkg=$callerPkg rule=${hit.name} url=${openUrl.take(120)}")
            decideAndShow(activity, app, callerPkg, openUrl, openUrl, null)
        } else {
            decideAndShow(activity, app, callerPkg, expanded ?: openUrl, openUrl, hit)
        }
    }

    /**
     * 已确定「给目标的地址 + 原始网页地址 + 命中规则」之后的出口。
     * 与 app 内 [HookEngine.handleIntent] 尾部 / deliver 的语义保持一致。
     */
    private fun decideAndShow(
        activity: Activity,
        app: TargetApp,
        callerPkg: String,
        url: String,
        browserUrl: String,
        destination: DispatchRule?,
    ) {
        val dest = destination
        if (!app.askEachTime) {
            if (dest != null) HookEngine.selfOpenByRule(activity, url, browserUrl, dest)
            else HookEngine.selfOpenExternal(activity, browserUrl)
            activity.finish()
            return
        }
        // 「未命中规则时直接跳转」：没有命中任何分发规则时不再弹菜单，直接交系统浏览器。
        if (dest == null && app.directWhenNoMatch) {
            log("no-match direct pkg=$callerPkg url=${browserUrl.take(120)}")
            // 微信/QQ 的客户端专用页（网页授权等）：后台探到就原样放回应用内，避免浏览器白屏
            if (EmbedPage.isProbeHost(callerPkg)) {
                val ctx = activity.applicationContext
                EmbedPage.probeAsync(callerPkg, browserUrl) {
                    log("client-only auto release (no-match direct) pkg=$callerPkg url=${browserUrl.take(120)}")
                    replayFromContext(ctx)
                }
            }
            HookEngine.selfOpenExternal(activity, browserUrl)
            activity.finish()
            return
        }
        val handle = showMenu(activity, callerPkg, url, browserUrl, dest)
        if (handle == null) {
            log("show menu failed pkg=$callerPkg url=${url.take(120)}")
            activity.finish()
            return
        }
        // 客户端专用页（微信网页授权、QQ 钱包这类）：探到就关掉菜单、原样放行
        if (EmbedPage.isProbeHost(callerPkg)) {
            EmbedPage.probeAsync(callerPkg, url) {
                val dlg = HookEngine.activeChooserDialog() ?: return@probeAsync
                if (!dlg.isShowing) return@probeAsync
                log("client-only auto release pkg=$callerPkg url=${url.take(120)}")
                runCatching { dlg.dismiss() }
                replayAndFinish(activity)
            }
        }
    }

    private fun showMenu(
        activity: Activity,
        callerPkg: String,
        url: String,
        browserUrl: String,
        destination: DispatchRule?,
    ): ((DispatchRule?, String) -> Unit)? {
        return HookEngine.showChooser(
            activity = activity,
            origin = Intent(),
            url = url,
            browserUrl = browserUrl,
            destination = destination,
            openInside = { replayAndFinish(activity) },
            remember = if (destination != null) {
                { rule, action -> HookEngine.rememberClickAllowFor(callerPkg, activity, rule, action) }
            } else {
                null
            },
            onDismiss = { finishAfterMenu(activity) },
            // 「应用内打开」那格要显示发起方（微信/QQ…）的图标，而不是透明宿主 ExLink 自己的
            hostPackage = callerPkg,
        )
    }

    /**
     * 菜单消失后的收尾。
     *
     * 点「其他浏览器」时选择器紧接着（菜单淡出后 40ms）弹在同一个透明的
     * ClickMenuActivity 上：选择器还开着的时候不能 finish（窗口 token 随 Activity 销毁失效，
     * 列表就弹不出来）。所以这种情况交给 showBrowserPicker 的 dismiss listener 去收尾；
     * 其它出口（应用内 / 目标 / 复制 / 分享 / 点空白）没有选择器，直接退出。
     */
    private fun finishAfterMenu(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (expandInFlight) {
            // 展开回来之后还要靠 activity 还活着的身份去 startActivity（否则被 BAL 拦）
            finishDeferred = true
            log("menu dismissed, expand in flight -> defer finish")
            return
        }
        if (!HookEngine.selfPickerRequestedRecently()) {
            log("finish after menu (no picker)")
            runCatching { activity.finish() }
            return
        }
        log("menu dismissed, picker requested -> defer finish")
        // 兜底：选择器压根没弹出来（例如没有第二个浏览器，直接 openExternal）时 3 秒后收尾
        main.postDelayed({
            if (activity.isFinishing || activity.isDestroyed) return@postDelayed
            val p = HookEngine.activePickerDialog()
            if (p == null || !p.isShowing) {
                log("deferred finish (picker absent)")
                runCatching { activity.finish() }
            }
        }, 3000L)
    }

    /** 短链后台展开：展开 → 重新匹配 → 回填缓存 → 回主线程。 */
    private fun expandInBackground(
        activity: Activity,
        openUrl: String,
        hit: DispatchRule,
        /**
         * 菜单已经弹出来时传 showMenu 返回的刷新句柄。
         *
         * 它的作用是让「宿主 Activity 已销毁」这种情况仍能补执行：用户点「规则目标」
         * → 菜单 dismiss → onDismiss 里的 finishAfterMenu 立刻 finish 掉这个透明
         * Activity；等网络展开完成（实测晚 583ms）时 activity.isFinishing 已为 true。
         * 早先这里直接 return，refreshCapsule 永远收不到通知，用户看到的就是
         * 「第一次点没反应、再点一次才跳」（第二次命中 302-cache、同步跳转）。
         * 有句柄说明菜单确实弹过、refreshCapsule 能用 applicationContext 补跳，
         * 所以这条路径不受 Activity 存活影响。
         */
        refresh: ((DispatchRule?, String) -> Unit)? = null,
        onDone: (rule: DispatchRule, resolved: String, expanded: String) -> Unit,
    ) {
        expandInFlight = true
        Thread {
            val expandedRaw = runCatching { UrlUtil.followRedirects(openUrl) }.getOrDefault(openUrl)
            val failed = expandedRaw == openUrl
            val rule: DispatchRule
            val resolved: String
            val expanded: String
            if (failed) {
                rule = hit
                expanded = openUrl
                resolved = UrlUtil.expandDispatch(openUrl, hit).ifBlank { openUrl }
                log("302 miss ${openUrl.take(100)}")
            } else {
                RedirectCache.put(openUrl, expandedRaw)
                expanded = expandedRaw
                rule = rematch(expandedRaw, hit)
                resolved = UrlUtil.expandDispatch(expandedRaw, rule).ifBlank { expandedRaw }
                log("302 ${openUrl.take(80)} -> ${expandedRaw.take(80)} rule=${rule.name}")
            }
            main.post {
                try {
                    if (activity.isFinishing || activity.isDestroyed) {
                        // 宿主没了，但菜单弹过：让 refreshCapsule 用 app ctx 补执行
                        if (refresh != null) onDone(rule, resolved, expanded)
                        return@post
                    }
                    onDone(rule, resolved, expanded)
                } finally {
                    expandInFlight = false
                    if (finishDeferred) {
                        finishDeferred = false
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            log("deferred finish after expand")
                            finishAfterMenu(activity)
                        }
                    }
                }
            }
        }.start()
    }

    private fun rematch(expanded: String, hit: DispatchRule): DispatchRule {
        if (!hit.redistribute || !HookEngine.selfRulesEnabled()) return hit
        val other = UrlUtil.matchDispatch(expanded, HookEngine.selfDispatchRules(), DispatchRule.FROM_CLICK)
        return if (other != null && other !== hit) other else hit
    }

    /** 透明宿主已经退出后（后台探测回调）用 applicationContext 重放原始启动。 */
    private fun replayFromContext(ctx: Context) {
        val t = token
        token = null
        currentUrl = null
        if (t.isNullOrBlank()) return
        runCatching {
            val i = Intent(SystemClickHook.ACTION_REPLAY)
                .setClass(ctx, io.github.sol01st.nobrowser.data.ClickMenuActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(SystemClickHook.EXTRA_TOKEN, t)
            ctx.startActivity(i)
        }.onFailure { log("replay ctx start failed $it") }
    }

    /**
     * 放行：发一个带回 token 的请求，让 system_server 把最初那次启动（微信的 MMWebViewUI）
     * 原样放回去。请求本身会被 [SystemClickHook] 认出来（action + 调用包名）并改写字段。
     */
    private fun replayAndFinish(activity: Activity) {
        val t = token
        token = null
        currentUrl = null
        if (!t.isNullOrBlank()) {
            runCatching {
                val i = Intent(SystemClickHook.ACTION_REPLAY)
                    .setClass(activity, io.github.sol01st.nobrowser.data.ClickMenuActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    .putExtra(SystemClickHook.EXTRA_TOKEN, t)
                activity.startActivity(i)
            }.onFailure { log("replay start failed $it") }
        }
        runCatching { activity.finish() }
    }
}
