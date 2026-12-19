package io.github.sol01st.nobrowser.hook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.EmbedPage
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.core.UrlUtil
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 系统侧点击接管：只在 system_server 里拦，不勾任何 app 作用域。
 *
 * 钩子点是 `com.android.server.wm.ActivityStartInterceptor.intercept(...)`。
 * 它由 ActivityStarter 在启动 Activity 之前调用：返回 `true` 时，ActivityStarter 会改读
 * 这个拦截器对象上的 `mIntent / mRInfo / mAInfo / mResolvedType / mCallingUid / ...` 继续启动。
 * 所以我们可以：
 *
 * 1. 先 `chain.proceed()`，让系统原有的拦截（应用锁、有害应用等）先跑完；
 * 2. 没有命中系统拦截时，自己判一遍：
 *    - caller 是我们接管的 app、目标是该 app 规则里的网页容器（`scope=target` 那些类名）、
 *      能从 Intent 里取到 http 链接；
 *    - 命中的话把这次启动改写成 ExLink 的 `ClickMenuActivity`（网格菜单），
 *      原始请求（Intent / ResolveInfo / ActivityInfo / caller uid & pid / userId ...）
 *      存进 token 表；
 * 3. 用户在菜单里选「应用内打开」时，`ClickMenuActivity` 发一个带回 token 的
 *    `ACTION_REPLAY` Intent 过来，hook 把原始请求的字段原样写回去再返回 `true`，
 *    系统就会按原来的样子启动（微信的 MMWebViewUI 之类）。
 *
 * 安全约束：
 * - 全程 runCatching，任何异常都当「没拦」处理（返回 chain.proceed() 的结果）；
 * - **绝不在拦截器里做跨进程调用**：配置在后台线程刷新（实测 provider 调用可能卡 20 秒，
 *   放在 wm 线程里会把整个系统拖死）；
 * - 不勾任何 app 作用域，app 进程里没有任何 ExLink 的代码。
 */
internal object SystemClickHook {

    private const val TAG = "ExLinkSysClick"
    private const val INTERCEPTOR_CLASS = "com.android.server.wm.ActivityStartInterceptor"

    const val ACTION_REPLAY = "io.github.sol01st.nobrowser.action.SYS_CLICK_REPLAY"
    const val EXTRA_TOKEN = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TOKEN"
    const val EXTRA_URL = "io.github.sol01st.nobrowser.extra.SYS_CLICK_URL"
    const val EXTRA_CALLER = "io.github.sol01st.nobrowser.extra.SYS_CLICK_CALLER"
    const val EXTRA_TARGET = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TARGET"
    const val EXTRA_TOUCH_X = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TOUCH_X"
    const val EXTRA_TOUCH_Y = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TOUCH_Y"
    /** 发起页当前的状态栏外观（APPEARANCE_LIGHT_* 位），菜单宿主照它设，状态栏图标才不会反色。 */
    const val EXTRA_STATUS_APPEARANCE = "io.github.sol01st.nobrowser.extra.SYS_CLICK_STATUS_APPEARANCE"
    const val CLICK_MENU_CLASS = "io.github.sol01st.nobrowser.data.ClickMenuActivity"

    /** 配置刷新节流：两次刷新请求之间至少隔这么久。 */
    private const val CONFIG_REFRESH_MS = 5000L
    /** token 有效期。 */
    private const val TOKEN_TTL_MS = 60_000L
    /** 日志上限，防刷屏。 */
    private const val MAX_LOGS = 4000

    // ---------------------------------------------------------------- 扫码/长按识别放行
    // 系统侧拿不到调用栈（旧 app 内模式靠 looksLikeScan 看栈），改用 Intent extras 判定。
    // 2026-12-19 探针实测（微信 / QQ 各测「聊天点链接 / 扫一扫 / 长按识别」）：
    //   聊天点链接   geta8key_scene=0，无扫码字段，最近无扫码 Activity
    //   微信扫一扫   geta8key_scene=34, stastic_scene=14, key_scan_qr_code_get_a8key_resp, 最近启动 BaseScanUI
    //   微信长按识别 geta8key_scene=37, stastic_scene=13, code_scene=3, key_scan_qr_code_get_a8key_resp
    //   QQ 扫码/长按  fromQrcode=true, SourceActivityName=…qrscan…ScannerActivity/DispatchScanResultActivity,
    //                big_brother_source_key=biz_src_jc_sacan_qr（腾讯自己的拼写）
    // 命中就放行，页面直接在 app 内打开，不弹菜单。

    /** 微信里「扫码 / 长按识别二维码」对应的 geta8key_scene 值（探针实测）。 */
    private val WX_SCAN_SCENES = setOf(34, 37)
    /** 类名里带这些词就认为是扫码类 Activity。 */
    private val SCAN_CLS = Regex("(?i)scan|qrcode|barcode|capture")
    /** 前台 Activity 类名像扫码页时也放行（对齐旧 app 内模式的 looksLikeScan 类名那半边）。 */
    private val SCAN_TOP_CLS = Regex("(?i)(scanner|scanui|qrscan|qrcode|barcode|qbar|scanresult|scanactivity|dispatchscan|\\.qr\\.)")
    /** 扫码类 Activity 的新鲜窗口：太长会把「扫完码不久后点的手外链」也误放行。 */
    private const val RECENT_LAUNCH_MS = 2500L

    // 钉钉的扫码 / 长按识别二维码结果统一走轻应用容器中转页 qr.dingtalk.com/common_webview.html
    // （反编译 classes19/classes4：RuntimeNavigatorUtil.doOpenWebPage 用它当入口，扫码结果链
    // 接由 scanbase 打开；聊天里点链接走的是 ImmerseContainerActivityV2，不经过它）。
    // 所以钉钉里遇到这个中转页就是扫码来的，直接放行让钉钉自己打开。
    private const val DINGTALK_PKG = "com.alibaba.android.rimet"

    // 微信常驻主界面：聊天/通讯录/发现/我四个 tab 都在它里面，点链接时常是它当发起方。
    // 对齐 app 内模式：LauncherUI 当「聊天入口」代理判定（HookEngine.SHELL_CONTENT_PROXY），
    // 否则入口规则（caller 只登记 ChattingUI 等）会把微信整条跳过。
    private const val WECHAT_SHELL = "com.tencent.mm.ui.LauncherUI"
    private const val WECHAT_SHELL_PROXY = "com.tencent.mm.ui.chatting.ChattingUI"
    private fun isDingTalkQrRelay(url: String): Boolean {
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        val path = (u.path ?: "").lowercase()
        return host == "qr.dingtalk.com" && path.startsWith("/common_webview")
    }
    private class RecentLaunch(val cls: String, val at: Long)
    private val recentLaunches = ArrayList<RecentLaunch>()

    private fun recordLaunch(cls: String) {
        if (!SCAN_CLS.containsMatchIn(cls)) return
        val now = SystemClock.elapsedRealtime()
        synchronized(recentLaunches) {
            recentLaunches.add(RecentLaunch(cls, now))
            val it = recentLaunches.iterator()
            while (it.hasNext()) {
                if (now - it.next().at > RECENT_LAUNCH_MS) it.remove() else break
            }
            while (recentLaunches.size > 64) recentLaunches.removeAt(0)
        }
    }

    private fun recentScanClasses(): List<String> {
        val now = SystemClock.elapsedRealtime()
        synchronized(recentLaunches) {
            return recentLaunches
                .filter { now - it.at <= RECENT_LAUNCH_MS && SCAN_CLS.containsMatchIn(it.cls) }
                .map { it.cls.substringAfterLast('.') }
                .distinct()
        }
    }

    /** 判断这次启动是不是来自扫码 / 长按识别二维码。命中返回原因（写日志用），否则 null。 */
    private fun scanSource(intent: Intent, topCls: String? = null): String? {
        // 0) 前台页面本身就是扫码页（对齐旧 app 内模式 looksLikeScan(caller) 的类名判定）
        if (topCls != null && SCAN_TOP_CLS.containsMatchIn(topCls)) {
            return "top=${topCls.substringAfterLast('.')}"
        }
        val b = intent.extras ?: return null
        runCatching {
            // 1) QQ：fromQrcode=true
            for (k in listOf("fromQrcode", "from_qrcode", "fromQRCode")) {
                if (!b.containsKey(k)) continue
                val v = runCatching { b.get(k) }.getOrNull()
                if (v == true || v?.toString().equals("true", ignoreCase = true)) return "extra:$k"
            }
            // 2) QQ：来源 Activity 是扫码类
            for (k in listOf("SourceActivityName", "sourceActivityName", "preAct")) {
                val v = runCatching { b.get(k) }.getOrNull()?.toString() ?: continue
                if (SCAN_CLS.containsMatchIn(v)) return "extra:$k=${v.substringAfterLast('.')}"
            }
            // 3) 微信：扫码/识别二维码后取 a8key 的专用字段与场景号
            if (b.containsKey("key_scan_qr_code_get_a8key_resp")) return "wx:scan_resp"
            if (b.containsKey("code_scene")) return "wx:code_scene"
            val scene = runCatching { b.get("geta8key_scene")?.toString()?.toIntOrNull() }.getOrNull()
            if (scene != null && scene in WX_SCAN_SCENES) return "wx:geta8key_scene=$scene"
        }
        // 4) 兜底：最近几秒刚启动过扫码类 Activity（微信扫一扫会先开 BaseScanUI）
        val recent = recentScanClasses()
        if (recent.isNotEmpty()) return "recent=${recent.joinToString("/")}"
        return null
    }

    // 候选 URL 的通用 extras key（抓不到规则里配的 extrasKey 时用）
    private val URL_EXTRA_KEYS = listOf(
        "rawUrl", "url", "webUrl", "link", "target_url", "targetUrl",
        "extraUrl", "redirectUrl", "loadUrl", "original_url", "href", "uri",
    )

    /** sniffRealUrl 优先看的 key（小写比对）。 */
    private val PREFERRED_URL_KEYS: Set<String> = URL_EXTRA_KEYS
        .map { it.lowercase() }
        .toSet() + setOf("jumpurl", "jump_url", "targeturl", "target_url")

    @Volatile private var installed = false

    private var fIntent: Field? = null
    private var fRInfo: Field? = null
    private var fAInfo: Field? = null
    private var fCallingPackage: Field? = null
    private var fCallingUid: Field? = null
    private var fCallingPid: Field? = null
    private var fRealCallingUid: Field? = null
    private var fRealCallingPid: Field? = null
    private var fResolvedType: Field? = null
    private var fUserId: Field? = null
    private var fStartFlags: Field? = null
    private var fSupervisor: Field? = null
    private var fServiceContext: Field? = null
    /** ActivityStartInterceptor.mService：ActivityTaskManagerService，用来查当前前台 Activity。 */
    private var fService: Field? = null

    // ---------------------------------------------------------------- 前台页面（入口判定用）
    // 旧 app 内模式靠「发起方 Activity 类名」命中入口规则当门槛；system_server 里拿不到调用栈，
    // 改从 ActivityTaskManagerService.mRootWindowContainer.getTopResumedActivity() 取当前
    // resumed 的 ActivityRecord（.mActivityComponent）的类名。
    // 实现细节：ActivityTaskManagerService.mRootWindowContainer → getTopResumedActivity() →
    // ActivityRecord.mActivityComponent（ActivityRecord 字段）。
    @Volatile private var atmsRefsReady = false
    @Volatile private var fRootWindowContainer: Field? = null
    @Volatile private var mGetTopResumedActivity: Method? = null
    @Volatile private var fActivityComponent: Field? = null
    // 状态栏外观：RootWindowContainer.getTopFocusedDisplayContent() → DisplayContent.mDisplayPolicy
    // → DisplayPolicy.mLastAppearance（正在生效的 Appearance 位，含 LIGHT_STATUS_BARS）。
    @Volatile private var mGetTopFocusedDisplay: Method? = null
    @Volatile private var fDisplayPolicy: Field? = null
    @Volatile private var fLastAppearance: Field? = null

    private class TopActivity(val pkg: String, val cls: String)

    private fun ensureAtmsRefs(service: Any) {
        if (atmsRefsReady) return
        synchronized(this) {
            if (atmsRefsReady) return
            val rwcField = fieldOf(service.javaClass, "mRootWindowContainer") ?: return
            val rwc = runCatching { rwcField.get(service) }.getOrNull() ?: return
            val m = findMethodInHierarchy(rwc.javaClass) {
                it.name == "getTopResumedActivity" && it.parameterCount == 0
            } ?: return
            // 不要用 Class.forName（services 的类在这个类加载器里不一定能找到）；
            // 直接拿方法的返回类型（ActivityRecord）再查字段。
            val compField = fieldOf(m.returnType, "mActivityComponent") ?: return
            fRootWindowContainer = rwcField
            mGetTopResumedActivity = m
            fActivityComponent = compField
            // 状态栏外观链：getTopFocusedDisplayContent() → DisplayContent → mDisplayPolicy
            // → DisplayPolicy → mLastAppearance。同样靠返回类型/字段类型拿到类。
            val mDc = findMethodInHierarchy(rwc.javaClass) {
                it.name == "getTopFocusedDisplayContent" && it.parameterCount == 0
            }
            val fPolicy = mDc?.returnType?.let { fieldOf(it, "mDisplayPolicy") }
            val fApp = fPolicy?.type?.let { fieldOf(it, "mLastAppearance") }
            mGetTopFocusedDisplay = mDc
            fDisplayPolicy = fPolicy
            fLastAppearance = fApp
            atmsRefsReady = true
        }
    }

    /** 当前前台 resumed 的 Activity（包名 + 完整类名）；取不到返回 null。 */
    private fun topResumedActivity(service: Any?): TopActivity? {
        if (service == null) return null
        return runCatching {
            ensureAtmsRefs(service)
            val rwc = fRootWindowContainer?.get(service) ?: return@runCatching null
            val rec = mGetTopResumedActivity?.invoke(rwc) ?: return@runCatching null
            val comp = fActivityComponent?.get(rec) as? ComponentName ?: return@runCatching null
            TopActivity(comp.packageName, comp.className)
        }.getOrNull()
    }

    /**
     * 当前生效的状态栏外观位（APPEARANCE_LIGHT_STATUS_BARS 等）。
     *
     * 透明菜单宿主 Activity 会顶替发起页成为「控制状态栏的窗口」，不照抄它的外观，
     * 系统亮色模式下就会一律改成深色图标——发起页状态栏是深色（微信绿、酷安绿）时
     * 就显得反色了。取不到返回 -1，宿主退回旧的按系统深浅色处理。
     */
    private fun statusAppearance(service: Any?): Int {
        if (service == null) return -1
        return runCatching {
            ensureAtmsRefs(service)
            val rwc = fRootWindowContainer?.get(service) ?: return@runCatching -1
            val dc = mGetTopFocusedDisplay?.invoke(rwc) ?: return@runCatching -1
            val policy = fDisplayPolicy?.get(dc) ?: return@runCatching -1
            (fLastAppearance?.get(policy) as? Int) ?: -1
        }.getOrDefault(-1)
    }

    @Volatile private var mResolveIntent: Method? = null
    @Volatile private var mResolveActivity: Method? = null

    /** token -> 原始请求。 */
    private class Pending(
        val intent: Intent,
        val rInfo: ResolveInfo?,
        val aInfo: ActivityInfo?,
        val callingUid: Int,
        val callingPid: Int,
        val realCallingUid: Int,
        val realCallingPid: Int,
        val resolvedType: String?,
        val startFlags: Int,
        val userId: Int,
        val url: String,
        val at: Long,
        val caller: String,
        val target: String,
    )

    private val tokens = ConcurrentHashMap<String, Pending>()
    private val seq = AtomicLong(0)

    /**
     * 刚被「应用内打开」放行过的链接。
     *
     * QQ / TIM 点链接先启动的是转发壳 QQBrowserDelegationActivity，放行后它自己再
     * startActivity 一次真正的网页容器 QQBrowserActivity —— 这一跳不能再弹菜单
     * （旧 app 内模式由 caller 规则天然放行，系统侧只看得到包名，只能靠这条记录区分）。
     */
    private class ReplayPass(val caller: String, val target: String, val url: String, val at: Long)
    private const val REPLAY_PASS_MS = 4000L
    private val replayPasses = ArrayList<ReplayPass>()

    private fun recordReplayPass(rec: Pending) {
        if (rec.caller.isEmpty() || rec.target.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        synchronized(replayPasses) {
            replayPasses.removeAll { now - it.at > REPLAY_PASS_MS }
            if (replayPasses.size >= 8) replayPasses.removeAt(0)
            replayPasses.add(ReplayPass(rec.caller, rec.target, rec.url, now))
        }
    }

    /** 同一个发起 app、同一条链接，但目标换成了另一个容器 → 壳的二次转发，放行一次。 */
    private fun consumeReplayPass(caller: String, target: String, url: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(replayPasses) {
            val it = replayPasses.iterator()
            while (it.hasNext()) {
                val p = it.next()
                if (now - p.at > REPLAY_PASS_MS) { it.remove(); continue }
                if (p.caller != caller || p.target == target) continue
                if (!sameLink(p.url, url)) continue
                it.remove()
                return true
            }
        }
        return false
    }

    /** 同一条链接：完全相同，或 host + path 相同（壳转发时可能补上 query 参数）。 */
    private fun sameLink(a: String, b: String): Boolean {
        if (a == b) return true
        val pa = runCatching { Uri.parse(a) }.getOrNull() ?: return false
        val pb = runCatching { Uri.parse(b) }.getOrNull() ?: return false
        val ha = pa.host ?: return false
        val hb = pb.host ?: return false
        val pathA = pa.path ?: ""
        val pathB = pb.path ?: ""
        return ha == hb && pathA == pathB && pathA.length > 1
    }

    /** 最近一次读到的配置（后台线程写、wm 线程读）。 */
    @Volatile private var cfgApps: List<TargetApp> = emptyList()
    @Volatile private var cfgAt: Long = 0L
    @Volatile private var cfgLoading = false

    private val logCount = AtomicLong(0)
    private val hitCount = AtomicLong(0)

    /** 最近一次手指落点（屏幕坐标）。system_server 里没有 app 的触摸钩子，
     *  从手势监控 MiuiGestureEventDispatcher 的输入事件里记一份，菜单窗口才能「跟随点击」。 */
    @Volatile private var lastTouchX = -1
    @Volatile private var lastTouchY = -1
    @Volatile private var lastTouchAt = 0L

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        runCatching {
            val cls = loader.loadClass(INTERCEPTOR_CLASS)
            // 两个重载：10 参的转发壳（内部调 11 参那个），ActivityStarter 直接调 11 参的。
            val method = cls.declaredMethods.filter { m ->
                m.name == "intercept" &&
                    m.returnType == java.lang.Boolean.TYPE &&
                    m.parameterTypes.size >= 10 &&
                    m.parameterTypes[0] == Intent::class.java &&
                    m.parameterTypes[1] == ResolveInfo::class.java &&
                    m.parameterTypes[2] == ActivityInfo::class.java
            }.maxByOrNull { it.parameterTypes.size } ?: run {
                module.log(Log.WARN, TAG, "intercept() not found in $INTERCEPTOR_CLASS")
                return@runCatching
            }

            fIntent = fieldOf(cls, "mIntent")
            fRInfo = fieldOf(cls, "mRInfo")
            fAInfo = fieldOf(cls, "mAInfo")
            fCallingPackage = fieldOf(cls, "mCallingPackage")
            fCallingUid = fieldOf(cls, "mCallingUid")
            fCallingPid = fieldOf(cls, "mCallingPid")
            fRealCallingUid = fieldOf(cls, "mRealCallingUid")
            fRealCallingPid = fieldOf(cls, "mRealCallingPid")
            fResolvedType = fieldOf(cls, "mResolvedType")
            fUserId = fieldOf(cls, "mUserId")
            fStartFlags = fieldOf(cls, "mStartFlags")
            fSupervisor = fieldOf(cls, "mSupervisor")
            fServiceContext = fieldOf(cls, "mServiceContext")
            fService = fieldOf(cls, "mService")

            method.isAccessible = true
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (hitCount.incrementAndGet() == 1L) {
                        log(module, "first hit")
                    }
                    val result = chain.proceed()
                    if ((result as? Boolean) == true) return true
                    return try {
                        if (handle(module, chain)) true else result
                    } catch (t: Throwable) {
                        log(module, "handle threw ${t.javaClass.simpleName} ${t.message}")
                        result
                    }
                }
            })
            installed = true
            module.log(
                Log.INFO, TAG,
                "click hook installed: intercept/${method.parameterTypes.size} " +
                    "fields=${listOf(fIntent, fRInfo, fAInfo, fCallingPackage, fCallingUid, fUserId, fSupervisor).count { it != null }}/7 " +
                    "atmsService=${fService != null}",
            )
            // 启动后后台读一次配置（绝不阻塞 wm 线程）
            requestConfigRefresh(module)
        }.onFailure { module.log(Log.WARN, TAG, "install failed: $it") }
        runCatching { installTouchCapture(module, loader) }
            .onFailure { module.log(Log.WARN, TAG, "touch capture failed: $it") }
        runCatching { installToastHook(module, loader) }
            .onFailure { module.log(Log.WARN, TAG, "toast hook failed: $it") }
    }

    // ---------------------------------------------------------------- 「已复制」Toast 的图标
    // 系统文本 Toast 的图标是系统按「调用进程的包名」取应用图标：旧 app 内模式 Toast 在微信/QQ
    // 进程里弹，图标自然对；系统侧菜单跑在 ExLink 进程里，弹出来就变成 ExLink 的图标。
    // 这里在 system_server 的 NotificationManagerService.getToastRecord 里（包名归属校验
    // 之后、真正建 ToastRecord 之前）把包名换成最近一次点击的发起方，系统就会按发起方取图标。
    // 只对「包名 = ExLink 自己 + 文字 = 已复制」生效，别的 Toast 一律不碰。

    @Volatile private var lastCallerPkg: String? = null
    @Volatile private var lastCallerAt: Long = 0L
    /** Toast 与点击之间的最大间隔：复制菜单里点完到 Toast 只有几百毫秒，给宽点防犹豫。 */
    private const val TOAST_CALLER_TTL_MS = 180_000L
    /** 「已复制」在各语言下的文案（与 Str.kt / StrTw.kt / StrHk.kt 保持一致）。 */
    private val COPIED_TEXTS = setOf("已复制", "已複製", "Copied")

    private fun rememberCaller(pkg: String) {
        lastCallerPkg = pkg
        lastCallerAt = SystemClock.elapsedRealtime()
    }

    private fun installToastHook(module: XposedModule, loader: ClassLoader) {
        val cls = runCatching { loader.loadClass("com.android.server.notification.NotificationManagerService") }
            .getOrNull() ?: return
        val method = cls.declaredMethods.firstOrNull { m ->
            m.name == "getToastRecord" && m.parameterTypes.size >= 11 &&
                m.parameterTypes[0] == Integer.TYPE &&
                m.parameterTypes[2] == String::class.java &&
                m.parameterTypes[5] == CharSequence::class.java
        } ?: run {
            log(module, "toast hook: getToastRecord not found")
            return
        }
        method.isAccessible = true
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                try {
                    val a = chain.args
                    val pkg = a.getOrNull(2) as? String
                    if (pkg == Constants.SELF_PACKAGE) {
                        val text = a.getOrNull(5)?.toString()
                        if (text != null && text in COPIED_TEXTS) {
                            val caller = lastCallerPkg
                            val age = SystemClock.elapsedRealtime() - lastCallerAt
                            if (caller != null && age in 0..TOAST_CALLER_TTL_MS) {
                                val args = a.toTypedArray()
                                args[2] = caller
                                log(module, "toast pkg ${Constants.SELF_PACKAGE} -> $caller")
                                return chain.proceed(args)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    log(module, "toast hook threw ${t.javaClass.simpleName}")
                }
                return chain.proceed()
            }
        })
        log(module, "toast hook installed: getToastRecord/${method.parameterTypes.size}")
    }

    /**
     * 记录最近一次触摸落点。
     *
     * 以前 app 内钩子模式是在宿主的 dispatchTouchEvent 里拿 rawX/rawY 给胶囊定位；
     * 系统侧单点拦截没有宿主钩子，改从 HyperOS 的手势监控 [MiuiGestureEventDispatcher]
     * （它拿到的是全屏原始触摸）里记一份，拦截时把坐标带进菜单 intent。
     */
    private fun installTouchCapture(module: XposedModule, loader: ClassLoader) {
        val cls = loader.loadClass("com.miui.server.input.gesture.MiuiGestureEventDispatcher")
        val method = cls.getDeclaredMethod("onInputEvent", android.view.InputEvent::class.java)
        method.isAccessible = true
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                // 必须在 chain.proceed() 之前读：原方法末尾 finishInputEvent 会把 MotionEvent
                // 交还系统回收，之后再读 rawX/rawY 会拿到空 pointer 数组，native 层直接 abort
                // system_server（16:40 那次软重启就是这么崩的）；被 runCatching 吞掉的读取
                // 失败正是「菜单不跟手」的根因。
                runCatching {
                    val ev = chain.args.firstOrNull() as? android.view.MotionEvent
                    if (ev != null && ev.pointerCount > 0) {
                        val a = ev.actionMasked
                        if (a == android.view.MotionEvent.ACTION_DOWN ||
                            a == android.view.MotionEvent.ACTION_UP
                        ) {
                            lastTouchX = ev.rawX.toInt()
                            lastTouchY = ev.rawY.toInt()
                            // 必须和 handle() 里的 now 用同一个时钟（elapsedRealtime）：
                            // 用 uptimeMillis 的话，设备深睡一会儿两者就差出几十秒，触摸永远被判 stale
                            lastTouchAt = SystemClock.elapsedRealtime()
                        }
                    }
                }
                return chain.proceed()
            }
        })
        module.log(Log.INFO, TAG, "touch capture installed: MiuiGestureEventDispatcher")
    }

    /** 返回 true = 本次启动被我们接管（ActivityStarter 改用我们写回的字段）。 */
    private fun handle(module: XposedModule, chain: XposedInterface.Chain): Boolean {
        val obj = chain.thisObject ?: return false
        val intent = fIntent?.get(obj) as? Intent ?: return false
        val callingPkg = fCallingPackage?.get(obj) as? String

        // 记录每次启动的目标 Activity（扫码类会先开 BaseScanUI，作为扫码判定的兜底信号）
        runCatching {
            val launchCls = (fAInfo?.get(obj) as? ActivityInfo)?.name
                ?: (fRInfo?.get(obj) as? ResolveInfo)?.activityInfo?.name
                ?: intent.component?.className
            if (launchCls != null) recordLaunch(launchCls)
        }

        // 1) 回放：ClickMenuActivity 选「应用内打开」发来的请求
        if (intent.action == ACTION_REPLAY) {
            if (callingPkg != Constants.SELF_PACKAGE) {
                log(module, "replay rejected caller=$callingPkg")
                return false
            }
            val token = intent.getStringExtra(EXTRA_TOKEN) ?: return false
            val rec = tokens.remove(token) ?: run {
                log(module, "replay miss token=$token")
                return false
            }
            if (!restoreOriginal(obj, rec)) {
                log(module, "replay restore failed token=$token")
                return false
            }
            recordReplayPass(rec)
            rememberCaller(rec.caller)
            log(module, "replay ok url=${rec.url.take(120)}")
            return true
        }

        if (callingPkg.isNullOrBlank()) return false

        // 非主用户（应用双开 / 手机分身，如 XSpace userId=999）：ExLink 只装在主用户，
        // 拦截后改写的 ClickMenuActivity 跨用户启动会被系统拒绝、原启动又被吞掉 →
        // 点链接完全没反应。分身里的请求一律放行，交给应用自己打开网页。
        val launchUserId = (fUserId?.get(obj) as? Int) ?: 0
        if (launchUserId != 0) {
            log(module, "skip:other-user caller=$callingPkg user=$launchUserId")
            return false
        }

        // 2) 配置：只用内存里的，绝不在这里读 provider（实测可能卡 20 秒）
        val now = SystemClock.elapsedRealtime()
        if (cfgApps.isEmpty() || now - cfgAt > CONFIG_REFRESH_MS) {
            requestConfigRefresh(module)
        }
        val app = cfgApps.firstOrNull { it.enabled && it.packageName == callingPkg }
        if (app == null) {
            // 只有名单里的 app 才值得记日志（其它系统噪声直接放行）
            if (cfgApps.isNotEmpty()) log(module, "skip:no-app caller=$callingPkg")
            else log(module, "skip:cfg-empty caller=$callingPkg")
            return false
        }

        // 3) 目标必须是这个 app 规则里的「网页容器」（scope=target 的类名，支持 * 通配）
        val target = (fAInfo?.get(obj) as? ActivityInfo)?.name
            ?: (fRInfo?.get(obj) as? ResolveInfo)?.activityInfo?.name
            ?: intent.component?.className
            ?: run {
                log(module, "skip:no-target caller=$callingPkg")
                return false
            }
        if (target.startsWith(Constants.SELF_PACKAGE)) return false
        val targetRules = app.targetRules()
        if (targetRules.isEmpty()) {
            log(module, "skip:no-target-rules caller=$callingPkg target=$target")
            return false
        }
        if (targetRules.none { it.matches(target) }) {
            log(module, "skip:target-mismatch caller=$callingPkg target=$target rules=${targetRules.joinToString { it.activityName }}")
            return false
        }

        // 3.5) 入口（caller）判定：恢复旧 app 内模式的「入口白名单」语义。
        // 旧模式看的是真正发起 startActivity 的 Activity 类名；system_server 拿不到调用栈，
        // 改看当前前台 resumed 的 Activity。只有它确实属于发起方包名时才拿来判，
        // 取不到 / 属于别的包名（悬浮窗、别的进程的弹窗等）就退回「不设入口门槛」，跟之前一样。
        val top = topResumedActivity(fService?.get(obj))
        val topOwn = top?.takeIf { it.pkg == callingPkg }
        // 微信 LauncherUI 当发起方时按聊天入口代理判定（app 内模式同样的壳兜底）
        val entryCls = when {
            topOwn == null -> null
            topOwn.cls == WECHAT_SHELL -> WECHAT_SHELL_PROXY
            else -> topOwn.cls
        }
        if (topOwn != null && app.callerRules().isNotEmpty() &&
            app.callerRules().none { it.matches(entryCls!!) }
        ) {
            log(
                module,
                "skip:no-entry caller=$callingPkg top=${topOwn.cls.substringAfterLast('.')} " +
                    "target=${target.substringAfterLast('.')}",
            )
            return false
        }
        if (topOwn != null && topOwn.cls == WECHAT_SHELL) {
            log(module, "shell-content caller=$callingPkg top=LauncherUI proxy=ChattingUI")
        }

        // 4) 取 URL
        val rawUrl = extractUrl(intent, app)
        if (rawUrl == null) {
            val dump = runCatching {
                val b = intent.extras
                if (b == null) "-" else b.keySet().take(6).joinToString(" | ") { k ->
                    val v = runCatching { b.get(k)?.toString() }.getOrNull() ?: "null"
                    k + "=" + v.take(220)
                }
            }.getOrDefault("?")
            log(module, "skip:no-url caller=$callingPkg target=$target data=${intent.dataString?.take(80)} extras=[$dump]")
            return false
        }
        var openUrl = UrlUtil.unwrapRedirect(rawUrl).ifBlank { rawUrl }
        if (!openUrl.startsWith("http", true)) {
            log(module, "skip:non-http caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }

        // 钉钉：扫码 / 长按识别二维码的结果走轻应用容器中转页（qr.dingtalk.com/common_webview.html），
        // 直接放行让钉钉自己打开。但「应用分享卡片」也走这同一个中转页 —— 只有确实像扫码来源时
        // 才整条放行，否则继续按空壳中转页去 extras 里嗅真实链接、照常判定弹菜单。
        if (callingPkg == DINGTALK_PKG && isDingTalkQrRelay(openUrl)) {
            val scan = scanSource(intent, topOwn?.cls)
            if (scan != null) {
                log(module, "skip:dingtalk-qr caller=$callingPkg by=$scan url=${openUrl.take(90)}")
                return false
            }
            val b = intent.extras
            val dump = if (b == null) "-" else b.keySet().take(8).joinToString(" | ") { k ->
                val v = runCatching { b.get(k)?.toString() }.getOrNull() ?: "null"
                k + "=" + v.take(140)
            }
            log(module, "dingtalk-relay not-scan top=${topOwn?.cls?.substringAfterLast('.')} extras=[$dump]")
        }

        // 空壳中转页（QQ 邮箱 wx.mail.qq.com/xmspamcheck/xmsafejump、钉钉 qr.dingtalk.com/common_webview.html）：
        // URL 本身不带真实链接，得反过来从 Intent 的 extras 里挖（与 app 内 HookEngine 同一套逻辑）。
        if (openUrl == rawUrl && UrlUtil.isBareRelay(rawUrl)) {
            if (UrlUtil.isMailDetailRelay(rawUrl)) {
                log(module, "skip:mail-detail caller=$callingPkg url=${rawUrl.take(120)}")
                return false
            }
            val sniffed = sniffRealUrl(intent, rawUrl)
            if (sniffed == null) {
                log(module, "skip:relay-bare caller=$callingPkg url=${rawUrl.take(120)}")
                return false
            }
            log(module, "relay-bare caller=$callingPkg url=${rawUrl.take(80)} sniffed=${sniffed.take(120)}")
            openUrl = sniffed
        }

        // 扫码 / 长按识别二维码来的：放行，页面直接在 app 内打开（与旧 app 内模式一致）
        val scan = scanSource(intent, topOwn?.cls)
        if (scan != null) {
            log(module, "skip:scan caller=$callingPkg by=$scan url=${openUrl.take(120)}")
            return false
        }

        // 5) 刚放行过的同一条链接被转发壳换成真正的网页容器：放行，别再弹一次菜单
        if (consumeReplayPass(callingPkg, target, openUrl)) {
            log(module, "replay-pass caller=$callingPkg target=$target url=${openUrl.take(120)}")
            return false
        }

        // 6) 白名单 / 客户端专用页：放行
        val white = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(openUrl, white)) {
            log(module, "whitelisted caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }
        if (EmbedPage.bypass(callingPkg, openUrl)) {
            log(module, "client-only caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }

        // 7) 拦截：存记录 → 改写成 ClickMenuActivity
        val token = "t" + seq.incrementAndGet() + "-" + now
        val userId = (fUserId?.get(obj) as? Int) ?: 0
        val callingUid = (fCallingUid?.get(obj) as? Int) ?: 0
        val callingPid = (fCallingPid?.get(obj) as? Int) ?: 0
        val rec = Pending(
            intent = Intent(intent),
            rInfo = fRInfo?.get(obj) as? ResolveInfo,
            aInfo = fAInfo?.get(obj) as? ActivityInfo,
            callingUid = callingUid,
            callingPid = callingPid,
            realCallingUid = (fRealCallingUid?.get(obj) as? Int) ?: callingUid,
            realCallingPid = (fRealCallingPid?.get(obj) as? Int) ?: callingPid,
            resolvedType = fResolvedType?.get(obj) as? String,
            startFlags = (fStartFlags?.get(obj) as? Int) ?: 0,
            userId = userId,
            url = openUrl,
            at = now,
            caller = callingPkg,
            target = target,
        )
        val cut = now - TOKEN_TTL_MS
        if (tokens.size > 16) tokens.values.removeAll { it.at < cut }
        tokens[token] = rec
        rememberCaller(callingPkg)

        val menuIntent = Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)).apply {
            component = ComponentName(Constants.SELF_PACKAGE, CLICK_MENU_CLASS)
            // 不要 Activity 级转场动画（菜单自己会缩放淡入；不关掉的话各宿主表现不一）
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(EXTRA_TOKEN, token)
            putExtra(EXTRA_URL, openUrl)
            putExtra(EXTRA_CALLER, callingPkg)
            putExtra(EXTRA_TARGET, target)
            // 菜单窗口跟随点击：带上最近一次手指落点（1.5s 内才算数）
            if (lastTouchX >= 0 && now - lastTouchAt < 1500L) {
                putExtra(EXTRA_TOUCH_X, lastTouchX)
                putExtra(EXTRA_TOUCH_Y, lastTouchY)
            }
            // 发起页当前的状态栏外观，菜单宿主照抄，避免弹出时图标反色
            val appearance = statusAppearance(fService?.get(obj))
            log(module, "status appearance=$appearance (service=${fService?.get(obj) != null} dc=${mGetTopFocusedDisplay != null} policy=${fDisplayPolicy != null} field=${fLastAppearance != null})")
            if (appearance >= 0) putExtra(EXTRA_STATUS_APPEARANCE, appearance)
        }
        if (lastTouchX >= 0 && now - lastTouchAt < 1500L) {
            log(module, "touch=${lastTouchX},${lastTouchY} age=${now - lastTouchAt}ms")
        } else {
            log(module, "touch stale age=${now - lastTouchAt}ms")
        }
        if (!rewriteAndResolve(obj, menuIntent)) {
            tokens.remove(token)
            log(module, "rewrite failed caller=$callingPkg url=${openUrl.take(120)} " +
                "resolveIntent=${mResolveIntent != null} resolveActivity=${mResolveActivity != null}")
            return false
        }
        val topTag = when {
            topOwn != null -> topOwn.cls.substringAfterLast('.')
            top != null -> "other:${top.pkg.substringAfterLast('.')}"
            else -> "-"
        }
        log(module, "intercept caller=$callingPkg top=$topTag target=$target url=${openUrl.take(120)} token=$token")
        return true
    }

    /** 把拦截器对象上的字段改成「启动我们的菜单 Activity」。 */
    private fun rewriteAndResolve(instance: Any, newIntent: Intent): Boolean {
        val supervisor = fSupervisor?.get(instance) ?: return false
        ensureSupervisorMethods(supervisor.javaClass)
        val resolveIntentMethod = mResolveIntent ?: return false
        val resolveActivityMethod = mResolveActivity ?: return false

        val callingUid = (fCallingUid?.get(instance) as? Int) ?: 0
        val callingPid = (fCallingPid?.get(instance) as? Int) ?: 0
        val realCallingUid = (fRealCallingUid?.get(instance) as? Int) ?: callingUid
        val realCallingPid = (fRealCallingPid?.get(instance) as? Int) ?: callingPid
        val startFlags = (fStartFlags?.get(instance) as? Int) ?: 0
        val originalUser = (fUserId?.get(instance) as? Int) ?: 0

        var effectiveUser = originalUser
        var resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, realCallingUid, realCallingPid)
        if (resolved == null && effectiveUser != 0) {
            effectiveUser = 0
            resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, realCallingUid, realCallingPid)
        }
        if (resolved == null) {
            // 包可见性过滤：用 SYSTEM_UID 兜底再解析一次（BrowserPicker 同款做法）
            resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, Process.SYSTEM_UID, Process.myPid())
        }
        if (resolved == null) return false

        val aInfo = invokeResolveActivity(resolveActivityMethod, supervisor, newIntent, resolved, startFlags)
            ?: return false

        fIntent?.set(instance, newIntent)
        fCallingPid?.set(instance, realCallingPid)
        fCallingUid?.set(instance, realCallingUid)
        fResolvedType?.set(instance, null)
        fRInfo?.set(instance, resolved)
        fAInfo?.set(instance, aInfo)
        if (effectiveUser != originalUser) fUserId?.set(instance, effectiveUser)
        return true
    }

    /** 把回放请求的字段恢复成最初那次启动（微信的 MMWebViewUI）。 */
    private fun restoreOriginal(instance: Any, rec: Pending): Boolean {
        return runCatching {
            fIntent?.set(instance, rec.intent)
            val r = rec.rInfo ?: return@runCatching false
            val a = rec.aInfo ?: return@runCatching false
            fRInfo?.set(instance, r)
            fAInfo?.set(instance, a)
            fResolvedType?.set(instance, rec.resolvedType)
            fCallingUid?.set(instance, rec.callingUid)
            fCallingPid?.set(instance, rec.callingPid)
            fRealCallingUid?.set(instance, rec.realCallingUid)
            fRealCallingPid?.set(instance, rec.realCallingPid)
            fUserId?.set(instance, rec.userId)
            fStartFlags?.set(instance, rec.startFlags)
            true
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- 配置（全在后台线程）

    /**
     * 后台刷新配置。**绝不能在 handle() 里同步调用**：实测 provider 调用可能花 20 秒，
     * 而 handle() 跑在持有 WindowManager 全局锁的线程上。
     *
     * 来源依次是 app 的 provider（实时配置）和 LSPosed remote prefs（可能读不到）。
     */
    private fun requestConfigRefresh(module: XposedModule) {
        if (cfgLoading) return
        cfgLoading = true
        cfgAt = SystemClock.elapsedRealtime()   // 从请求时刻开始算节流窗口
        Thread({
            try {
                val t0 = SystemClock.elapsedRealtime()
                var json: String? = null
                runCatching {
                    val ctx = systemContext() ?: return@runCatching
                    json = ctx.contentResolver.call(
                        Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/config"),
                        "config_get",
                        null,
                        null,
                    )?.getString("json")
                }
                val providerMs = SystemClock.elapsedRealtime() - t0
                if (json.isNullOrBlank()) {
                    val t1 = SystemClock.elapsedRealtime()
                    json = runCatching {
                        module.getRemotePreferences(Constants.PREFS_NAME)
                            .getString(Constants.PREFS_KEY_RULES, null)
                    }.getOrNull()
                    val remoteMs = SystemClock.elapsedRealtime() - t1
                    log(module, "config: provider=${providerMs}ms(empty) remote=${remoteMs}ms(${if (json.isNullOrBlank()) "empty" else "ok"})")
                } else {
                    log(module, "config: provider=${providerMs}ms ok(${json!!.length} chars)")
                }
                val raw = json
                if (!raw.isNullOrBlank()) {
                    val apps = runCatching { RulesCodec.decode(raw) }.getOrDefault(emptyList())
                    if (apps.isNotEmpty()) {
                        cfgApps = apps
                        log(module, "config loaded ${apps.size} apps")
                    }
                }
            } catch (t: Throwable) {
                log(module, "config refresh threw ${t.javaClass.simpleName} ${t.message}")
            } finally {
                cfgLoading = false
            }
        }, "ExLinkSysCfg").apply { isDaemon = true }.start()
    }

    private fun systemContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null)
        at.getMethod("getSystemContext").invoke(thread) as? Context
    }.getOrNull()

    // ---------------------------------------------------------------- URL 提取

    /**
     * 从 Intent 里拿 http(s) 链接。按「更可能准的」顺序：
     * 1. data（显式网页容器通常放这里）
     * 2. 该 app 规则里配过的 extrasKey（微信 rawUrl、QQ url、ExAuto 只认 data）
     * 3. 常见 URL key
     * 4. 扫一遍所有 extras 里的 String
     */
    private fun extractUrl(intent: Intent, app: TargetApp): String? {
        val data = intent.dataString?.trim()
        if (!data.isNullOrBlank() && isHttp(data)) return data

        val keys = LinkedHashSet<String>()
        app.rules.forEach { r ->
            val k = r.extrasKey
            if (k.isNotBlank() && k != "ExDat" && k != "ExAuto") keys.add(k)
        }
        keys.addAll(URL_EXTRA_KEYS)
        val extras = runCatching { intent.extras }.getOrNull()
        if (extras == null) return null
        for (k in keys) {
            val v = runCatching { extras.getString(k) }.getOrNull()?.trim()
            if (!v.isNullOrBlank() && isHttp(v)) return v
        }
        for (k in extras.keySet()) {
            val v = runCatching { extras.getString(k) }.getOrNull()?.trim()
            if (!v.isNullOrBlank() && isHttp(v)) return v
        }
        // 链接藏在一段文本/JSON 里（网易邮箱把页面地址塞在 extras 的 config 字符串中）：
        // 与 app 内 HookEngine.strictSniff 一样，对 extras 的值做 findUrl；
        // 另外还要兜住转义（`https:\/\/…`）、URL 编码（`https%3A%2F%2F…`）和 base64 三种包装。
        for (k in keys) {
            val v = runCatching { extras.get(k)?.toString() }.getOrNull() ?: continue
            looseFindUrl(v)?.let { return it }
        }
        for (k in extras.keySet()) {
            val v = runCatching { extras.get(k)?.toString() }.getOrNull() ?: continue
            looseFindUrl(v)?.let { return it }
        }
        return null
    }

    /** 在一段任意文本里找 http 链接：原文 → 反转义 `\/` → URL 解码 → base64 解码。 */
    private fun looseFindUrl(raw: String): String? {
        val v = raw.take(MAX_SNIFF_CHARS)
        UrlUtil.findUrl(v)?.let { return it }
        if (v.contains("\\/")) {
            UrlUtil.findUrl(v.replace("\\/", "/"))?.let { return it }
        }
        if (v.contains("%3A") || v.contains("%2F")) {
            val dec = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrNull()
            if (dec != null) UrlUtil.findUrl(dec)?.let { return it }
        }
        // base64（可能带换行/补零）：解出来像 JSON 或含 http 再认
        if (v.length in 16..4000 && v.none { it == ' ' || it == '\n' || it == '\r' }) {
            val dec = runCatching {
                String(android.util.Base64.decode(v, android.util.Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()
            if (dec != null && (dec.contains("http") || dec.contains("{"))) {
                UrlUtil.findUrl(dec)?.let { return it }
                if (dec.contains("\\/")) UrlUtil.findUrl(dec.replace("\\/", "/"))?.let { return it }
            }
        }
        return null
    }

    /** findUrl 兜底时单个 extras 值最多看这么多字符（防超大 JSON 拖慢 wm 线程）。 */
    private const val MAX_SNIFF_CHARS = 20000

    private fun isHttp(raw: String): Boolean =
        raw.startsWith("http://", true) || raw.startsWith("https://", true)

    /** 空壳中转页挖真实链接：从 Intent 的 extras 里找 http 候选（与 app 内 pickRealUrl 一套规则）。 */
    private fun sniffRealUrl(intent: Intent, relayUrl: String): String? {
        val candidates = ArrayList<Pair<String, String>>() // key -> url
        collectCandidates("", runCatching { intent.extras }.getOrNull(), 0, relayUrl, candidates)
        if (candidates.isEmpty()) return null
        val preferred = candidates.firstOrNull { (key, _) ->
            key.substringAfterLast('.').lowercase() in PREFERRED_URL_KEYS
        }
        return (preferred ?: candidates.first()).second
    }

    private fun collectCandidates(
        prefix: String,
        b: android.os.Bundle?,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (b == null || depth > 3) return
        for (k in b.keySet()) {
            if (k.contains("config", true)) continue
            val v = runCatching { b.get(k) }.getOrNull() ?: continue
            collectValue("$prefix$k", v, depth, relayUrl, out)
        }
    }

    private fun collectValue(
        key: String,
        v: Any?,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (v == null || depth > 5) return
        when (v) {
            is android.os.Bundle -> collectCandidates("$key.", v, depth + 1, relayUrl, out)
            is Map<*, *> -> for ((mk, mv) in v) collectValue("$key.$mk", mv, depth + 1, relayUrl, out)
            is Iterable<*> -> {
                var i = 0
                for (item in v) {
                    collectValue("$key[$i]", item, depth + 1, relayUrl, out)
                    i++
                }
            }
            is Array<*> -> v.forEachIndexed { i, item ->
                collectValue("$key[$i]", item, depth + 1, relayUrl, out)
            }
            is org.json.JSONObject -> for (mk in v.keys()) {
                collectValue("$key.$mk", v.opt(mk), depth + 1, relayUrl, out)
            }
            is org.json.JSONArray -> for (i in 0 until v.length()) {
                collectValue("$key[$i]", v.opt(i), depth + 1, relayUrl, out)
            }
            is CharSequence -> addCandidate(key, v.toString(), depth, relayUrl, out)
            else -> {
                val text = runCatching { v.toString() }.getOrNull() ?: return
                addCandidate(key, text, depth, relayUrl, out)
            }
        }
    }

    private fun addCandidate(
        key: String,
        text: String,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (text.isBlank() || text.length > 8192) return
        val head = text.trimStart()
        if (head.startsWith("{") || head.startsWith("[")) {
            val node = runCatching { org.json.JSONTokener(head).nextValue() }.getOrNull()
            if (node != null) {
                collectValue(key, node, depth + 1, relayUrl, out)
                return
            }
        }
        val url = UrlUtil.findUrl(text) ?: return
        if (url == relayUrl) return
        if (UrlUtil.isRelayHost(url)) return
        if (isStaticAsset(url)) return
        out.add(key to url)
    }

    /** 配置里夹带的脚本/图片地址：拦到这些等于没拦，还不如保持原链接。 */
    private fun isStaticAsset(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".map") ||
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".svg") ||
            path.endsWith(".json")
    }

    // ---------------------------------------------------------------- 反射工具

    private fun ensureSupervisorMethods(supervisorClass: Class<*>) {
        if (mResolveIntent == null) {
            mResolveIntent = findMethodInHierarchy(supervisorClass) { method ->
                method.name == "resolveIntent" &&
                    ResolveInfo::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterCount in 5..6 &&
                    method.parameterTypes[0] == Intent::class.java &&
                    method.parameterTypes[1] == String::class.java &&
                    method.parameterTypes[2] == Int::class.javaPrimitiveType
            }
        }
        if (mResolveActivity == null) {
            mResolveActivity = findMethodInHierarchy(supervisorClass) { method ->
                method.name == "resolveActivity" &&
                    ActivityInfo::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterCount in 3..4 &&
                    method.parameterTypes[0] == Intent::class.java &&
                    method.parameterTypes[1] == ResolveInfo::class.java &&
                    method.parameterTypes[2] == Int::class.javaPrimitiveType
            }
        }
    }

    private fun invokeResolveIntent(
        method: Method,
        supervisor: Any,
        intent: Intent,
        userId: Int,
        uid: Int,
        pid: Int,
    ): ResolveInfo? = runCatching {
        val result = when (method.parameterCount) {
            6 -> method.invoke(supervisor, intent, null, userId, 0, uid, pid)
            5 -> method.invoke(supervisor, intent, null, userId, 0, uid)
            else -> null
        }
        result as? ResolveInfo
    }.getOrNull()

    private fun invokeResolveActivity(
        method: Method,
        supervisor: Any,
        intent: Intent,
        rInfo: ResolveInfo,
        startFlags: Int,
    ): ActivityInfo? = runCatching {
        val result = when (method.parameterCount) {
            4 -> method.invoke(supervisor, intent, rInfo, startFlags, null)
            3 -> method.invoke(supervisor, intent, rInfo, startFlags)
            else -> null
        }
        result as? ActivityInfo
    }.getOrNull()

    private fun findMethodInHierarchy(cls: Class<*>, predicate: (Method) -> Boolean): Method? {
        var c: Class<*>? = cls
        while (c != null) {
            runCatching {
                val found = c.declaredMethods.firstOrNull(predicate)
                if (found != null) {
                    found.isAccessible = true
                    return found
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun fieldOf(cls: Class<*>, name: String): Field? {
        var c: Class<*>? = cls
        while (c != null) {
            runCatching {
                return c.getDeclaredField(name).apply { isAccessible = true }
            }
            c = c.superclass
        }
        return null
    }

    private fun log(module: XposedModule, msg: String) {
        if (logCount.getAndIncrement() >= MAX_LOGS) return
        module.log(Log.INFO, TAG, msg)
    }
}
