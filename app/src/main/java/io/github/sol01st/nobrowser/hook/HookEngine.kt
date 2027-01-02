package io.github.sol01st.nobrowser.hook

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import io.github.sol01st.nobrowser.core.ActionIconPaths
import io.github.sol01st.nobrowser.core.BrowserResolver
import io.github.sol01st.nobrowser.core.CapsuleStyle
import io.github.sol01st.nobrowser.core.ClickAllowEntry
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.CustomTabs
import io.github.sol01st.nobrowser.core.DefaultRules
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.EmbedPage
import io.github.sol01st.nobrowser.core.GestureAction
import io.github.sol01st.nobrowser.core.GestureConfig
import io.github.sol01st.nobrowser.core.LinkRule
import io.github.sol01st.nobrowser.core.RedirectCache
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.SmallWindow
import io.github.sol01st.nobrowser.core.SmallWindowMode
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * 宿主进程内的拦截引擎。这里不能触碰 Compose / 模块 UI 的任何类。
 *
 * 判定模型（入口白名单）：
 * 1. 应用配了 scope=caller 的规则时，只有登记过的发起方页面（聊天、朋友圈、评论区…）才进入判定，
 *    其它入口一律放行——扫一扫、钱包账单、服务栏、生活服务、小程序这些必须在应用内完成的，
 *    永远不需要写排除名单。
 * 2. 应用没有 caller 规则时，退回按目标 Activity 精确匹配（兼容旧配置与暂未录到发起方的应用）。
 * 3. 取 URL 只在指定字段里取，ExAuto 也只在目标是网页容器时才嗅探。
 * 4. 扫码/长按识别二维码按「发起方类名 + 调用栈」识别，直接放行。
 * 5. 交给浏览器前先把应用自家的外链中转页解包成真实地址。
 */
internal object HookEngine {

    private const val TAG = "ExLinkNoBrowser"
    private val PROCEED = Any()

    /** 当前显示中的胶囊。客户端专用页探测命中后靠它把胶囊关掉再放行。 */
    @Volatile
    private var activeChooser: Dialog? = null

    /**
     * 当前显示中的浏览器列表。和 [activeChooser] 一样是独立 Dialog 窗口，
     * 切屏/进后台时一并关掉，避免窗口残留导致输入法焦点错乱（空白键盘）。
     */
    @Volatile
    private var activePicker: Dialog? = null

    /** 最近一次胶囊成功上屏的时间（elapsedRealtime）；用来判断「这次到底弹没弹出来」。 */
    @Volatile
    private var lastChooserShownAt: Long = 0L

    /**
     * 扫码 / 长按识别二维码的调用链特征。
     * 微信里「聊天或朋友圈点链接」和「长按识别二维码」用的是同一个发起方（LauncherUI / SnsBrowseUI），
     * 光看 caller 区分不开；但识别一定走扫码插件，栈里会出现这些类。
     * QQ 则是发起方自己就叫 DispatchScanResultActivity。
     */
    private val SCAN_STACK_HINTS = listOf(
        "plugin.scanner", "scanner.ui", "scanner", ".qr.", "qrcode", "qrscan",
        "scanui", "barcode", "qbar", "scanresult", "scanactivity", "dispatchscan",
    )

    /** 嗅探时优先看的链接字段：这些 key 明确表达「要打开的网页」，命中就不必再猜。 */
    private val URL_KEYS = listOf(
        "url", "targetUrl", "target_url", "link", "jumpUrl", "jump_url",
        "extraUrl", "webUrl", "redirectUrl", "loadUrl", "rawUrl",
    )

    /** 日志总开关（由配置顶层的 logging 字段下发），关掉后宿主进程不再写判定日志。 */
    @Volatile
    private var loggingEnabled = true

    /**
     * 胶囊图标缓存：`尺寸|包名` -> 位图。
     *
     * `getApplicationIcon` 要解析 AdaptiveIcon，再光栅化成 28dp 位图，每次弹胶囊跑一遍
     * 有明显开销（连着点几条链接能感觉到）。key 带上像素尺寸：换分辨率或折叠屏时不能复用。
     */
    private val chooserIconCache = android.util.LruCache<String, android.graphics.Bitmap>(24)

    /** 目标应用名缓存，省掉每次弹胶囊都查一次 PackageManager。 */
    private val chooserLabelCache = HashMap<String, String>()

    /**
     * 连点去重：`activityHash|url` -> 上次处理时刻。
     *
     * 微信里同一条链接会被它自己反复 startActivity（实测一次点击链路能拦到 9 次），
     * 每次都会重新起线程展开、重新弹胶囊，用户看到的就是胶囊闪来闪去。
     * 只在「胶囊还在显示」时去重，避免真的没弹出来时把点击吞掉。
     */
    private val recentClicks = java.util.WeakHashMap<String, Long>()

    private val clickLock = Any()

    /** 同一条链接在这个时间内重复触发，只处理第一次。 */
    private const val CLICK_DEDUPE_MS = 1500L

    private fun d(msg: String) {
        if (!loggingEnabled) return
        Log.d(TAG, msg)
        // 同步推一份给模块 App：日志页读这个，不再依赖 root 读 logcat
        HookLog.write(msg)
    }

    private fun i(msg: String) {
        if (!loggingEnabled) return
        Log.i(TAG, msg)
        HookLog.write(msg)
    }

    @Volatile
    private var currentApp: TargetApp? = null

    /**
     * 链接去向规则（全局，与宿主应用无关）。
     *
     * 空表是默认状态：此时所有链接照旧交给系统浏览器，行为与本功能加入前完全一致。
     */
    @Volatile
    private var dispatchRules: List<DispatchRule> = emptyList()

    /** 全部规则总开关：关掉后所有分发规则都不参与匹配。 */
    @Volatile
    private var rulesEnabled: Boolean = true

    /** 跳转是否一律用小窗（设置页「使用小窗打开」）。 */
    @Volatile
    private var smallWindowMode: SmallWindowMode = SmallWindowMode.OFF

    /** 交给浏览器的链接是否用 Custom Tabs 打开（设置页开关，默认关）。 */
    @Volatile
    private var customTabs: Boolean = false

    /** 胶囊四个手势的动作（设置页「点击接管 › 胶囊手势」），缺省就是老手势。 */
    @Volatile
    private var gestures: GestureConfig = GestureConfig()

    /**
     * 点击跳转白名单（分应用分规则）。
     *
     * 命中的 (宿主包名, 规则身份) 直接跳转、不再弹胶囊。跨应用不共享：
     * 同一条规则在别的应用里照样问，否则等于把那些应用的「每次询问」一起废掉。
     */
    @Volatile
    private var clickAllowlist: List<ClickAllowEntry> = emptyList()

    /** 最近一次按下/抬起的屏幕坐标与时间；跟随位置用，[TOUCH_FRESH_MS] 内有效。 */
    private var touchX = 0
    private var touchY = 0
    private var touchAt = 0L

    /**
     * 上一次跟随点击算出来的落点（胶囊视觉坐标，含 0 起点）。
     *
     * 有些弹窗没有对应的一次点击：WebView 二次拦截、offer 通道、短链展开后就地刷新。
     * 那时沿用最近一次的落点，比固定一个比例更接近用户手指刚才的位置；
     * 一次都没记过才退回 [DEFAULT_CHOOSER_RATIO]。
     */
    @Volatile
    private var lastFollowPos: Pair<Int, Int>? = null

    /** 宿主侧缓存的远程配置对象，避免每次拦截都重新跨进程取一遍。 */
    private var remotePrefs: android.content.SharedPreferences? = null

    /** 保留模块入口，选择框拖动后要把位置写回同一份远程配置。 */
    @Volatile
    private var moduleRef: XposedModule? = null

    /** 上次加载的配置指纹，内容变了才重新解析。 */
    @Volatile
    private var configSignature = Int.MIN_VALUE

    /** 上次真正去读远程配置的时间（elapsedRealtime）。 */
    private var lastConfigCheckAt = 0L

    /** 配置检查的最小间隔：一次点击链路里 refreshConfig 会被多处触发，reloadPrefs 还要跨进程。 */
    private val configCheckInterval = 600L

    private var installed = false

    fun onPackageLoaded(module: XposedModule, packageName: String, loader: ClassLoader) {
        if (packageName == Constants.SELF_PACKAGE) return
        moduleRef = module
        val raw = readRawConfig(module)
        val app = decodeRules(raw).firstOrNull { it.packageName == packageName && it.enabled } ?: return
        currentApp = app
        dispatchRules = RulesCodec.decodeDispatch(raw)
        rulesEnabled = RulesCodec.rulesEnabledOf(raw)
        smallWindowMode = RulesCodec.smallWindowModeOf(raw)
        customTabs = RulesCodec.customTabsOf(raw)
        gestures = RulesCodec.gesturesOf(raw)
        clickAllowlist = RulesCodec.clickAllowlistOf(raw)
        applyLang(raw)
        configSignature = signatureOf(raw)
        i("attached to $packageName, rules=${app.rules.size}, ask=${app.askEachTime}, dispatch=${dispatchRules.size}")
        install(module, loader)
    }

    /**
     * 配置只在进程启动时读一次的话，用户改完设置而应用一直挂在后台就永远不生效。
     * 这里每次拦截前对一次配置指纹，变了就重新加载。
     */
    @Synchronized
    private fun refreshConfig(module: XposedModule, packageName: String) {
        // 同一次点击里 hook 会被多方法触发，没必要每次都把远程配置重新读一遍；
        // 600ms 内复用上一次的结果，用户改完设置等下一次点击照样能生效。
        val now = SystemClock.elapsedRealtime()
        if (now - lastConfigCheckAt < configCheckInterval) return
        lastConfigCheckAt = now
        val raw = readRawConfig(module)
        val signature = signatureOf(raw)
        if (signature == configSignature) return
        configSignature = signature
        currentApp = decodeRules(raw).firstOrNull { it.packageName == packageName && it.enabled }
        dispatchRules = RulesCodec.decodeDispatch(raw)
        rulesEnabled = RulesCodec.rulesEnabledOf(raw)
        smallWindowMode = RulesCodec.smallWindowModeOf(raw)
        customTabs = RulesCodec.customTabsOf(raw)
        gestures = RulesCodec.gesturesOf(raw)
        clickAllowlist = RulesCodec.clickAllowlistOf(raw)
        applyLang(raw)
        i("config reloaded for $packageName, ask=${currentApp?.askEachTime}, dispatch=${dispatchRules.size}")
    }

    /**
     * 配置源：框架远程配置 —— 模块 App 通过 XposedService 写入，宿主读的是同一份，
     * 零 root，改完即生效；读不到时退回内置默认规则。
     */
    private fun readRawConfig(module: XposedModule): String? = runCatching {
        val prefs = remotePrefs ?: module.getRemotePreferences(Constants.PREFS_NAME)
            .also { remotePrefs = it }
        // 框架给的这份配置是「进程内的快照」：主进程写完，本进程不重新读文件就永远
        // 看旧值（改完规则要 force-stop 宿主就是这么来的）。先尽量让底层重新读一次
        // （LSPosed 的实现里是 reload()）；拿不到这个方法就维持原来「启动时读一次」
        // 的行为，不会因此变差。
        reloadPrefs(prefs)
        prefs.getString(Constants.PREFS_KEY_RULES, null)
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 探到过一次 reload() 就缓存 Method，避免每次拦截都做反射查找。 */
    @Volatile private var reloadMethod: java.lang.reflect.Method? = null
    @Volatile private var reloadProbed = false

    /**
     * 让框架给的配置对象重新读一次磁盘。
     *
     * LSPosed 的 SharedPreferences 实现内部有一份内存快照，不重新加载的话 getString
     * 永远返回进程启动时的值——这就是「改完规则要 force-stop 宿主」的来源。不同版本
     * 的方法名可能不一样，所以按名字探测；探测不到就放弃，退化成原来的行为。
     */
    private fun reloadPrefs(prefs: android.content.SharedPreferences) {
        val method = reloadMethod ?: run {
            if (reloadProbed) return
            reloadProbed = true
            runCatching { prefs.javaClass.getMethod("reload") }
                .getOrNull()
                .also { reloadMethod = it } ?: return
        }
        runCatching { method.invoke(prefs) }
    }

    /**
     * 宿主进程里也要按用户的界面语言说话（胶囊文案、提示、日志）。
     *
     * 语言写在同一份远程配置里，宿主读配置时顺带同步一次；
     * 宿主拿不到模块自己的 SharedPreferences，所以只能走这条通道。
     */
    private fun applyLang(raw: String?) {
        val lang = RulesCodec.langOf(raw)
        // 正常下发的都是解析后的 zh / zh-TW / en；万一收到 system，
        // 宿主这边按系统语言兜底解析一次，别把 SYSTEM 直接当成语言用。
        val effective = if (lang == "system") {
            io.github.sol01st.nobrowser.data.AppLang.resolveSystem()
        } else {
            io.github.sol01st.nobrowser.data.AppLang.ofKey(lang)
        }
        io.github.sol01st.nobrowser.core.LangState.lang = effective
    }

    private fun signatureOf(raw: String?): Int =
        raw?.let { it.length * 31 + it.hashCode() } ?: 0

    private fun decodeRules(raw: String?): List<TargetApp> {
        loggingEnabled = RulesCodec.loggingOf(raw)
        val list = RulesCodec.decode(raw ?: DefaultRules.JSON)
        return if (list.isEmpty()) RulesCodec.decode(DefaultRules.JSON) else list
    }

    private fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        // 复制气泡的兜底通道：只在这个被接管的应用进程里 hook 剪贴板写入。
        // 系统框架那条通道可用时它自己会跳过，两条不会同时触发。
        CopyDirectHook.installApp(module, loader)
        val activityClass = runCatching { loader.loadClass("android.app.Activity") }.getOrNull() ?: return
        val hooker = buildHooker(module)
        val intent = Intent::class.java
        val intType = Int::class.javaPrimitiveType!!
        val bundle = Bundle::class.java

        hookMethod(module, activityClass, "startActivity", arrayOf(intent), hooker)
        hookMethod(module, activityClass, "startActivity", arrayOf(intent, bundle), hooker)
        hookMethod(module, activityClass, "startActivityForResult", arrayOf(intent, intType), hooker)
        hookMethod(module, activityClass, "startActivityForResult", arrayOf(intent, intType, bundle), hooker)
        installInstrumentationHook(module, loader)
        installResumeTracking(module, loader)
        installTouchTracking(module, loader)
        installWebViewHook(module, loader)
    }

    /**
     * 胶囊的宿主。
     *
     * QQ 点链接会先经过 `QQBrowserDelegationActivity` 这种**转发壳**：它是个透明壳，
     * 启动完真正的浏览器就 finish。把 Dialog 挂上去，用户什么也看不到（表现为
     * 「点了没反应、也不跳转」）。这里换成栈顶那个真正的页面。
     */
    private fun resolveHost(activity: Activity, caller: String): Activity {
        if (!caller.contains("Delegation", ignoreCase = true)) return activity
        val top = nonShellTopActivity()
        return if (top != null && top !== activity && !top.isFinishing && !top.isDestroyed) top else activity
    }

    /** 宿主确实只有转发壳（马上要销毁）——这时候弹胶囊没有意义，直接给浏览器。 */
    private fun hostIsShell(host: Activity): Boolean =
        host.javaClass.name.contains("Delegation", ignoreCase = true)

    /**
     * 找一个能当胶囊宿主的页面，跳过 QQ 的转发壳。
     *
     * QQ 是单栈架构：聊天页其实是 `SplashActivity` 里的 Fragment，点链接时它会被
     * 透明的 `QQBrowserDelegationActivity` 盖住（此时 SplashActivity 已 paused）。
     * 所以先找「没 paused 的非壳」，找不到再退到「任意非壳」（paused 的窗口还在，
     * 照样能显示 Dialog），最后才认壳。
     */
    private fun nonShellTopActivity(): Activity? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null)
        val map = at.getDeclaredField("mActivities").apply { isAccessible = true }
            .get(thread) as? Map<*, *> ?: return null
        var pausedFallback: Activity? = null
        var shellFallback: Activity? = null
        for (record in map.values) {
            val r = record ?: continue
            val act = runCatching {
                r.javaClass.getDeclaredField("activity").apply { isAccessible = true }.get(r)
            }.getOrNull() as? Activity ?: continue
            if (act.isFinishing || act.isDestroyed) continue
            if (act.javaClass.name.contains("Delegation", ignoreCase = true)) {
                shellFallback = act
                continue
            }
            val paused = runCatching {
                r.javaClass.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(r)
            }.getOrDefault(true)
            if (!paused) return act
            if (pausedFallback == null) pausedFallback = act
        }
        pausedFallback ?: shellFallback
    }.getOrNull()

    /** 当前进程栈顶（未 paused）的 Activity；取不到返回 null。 */
    private fun topActivity(): Activity? = resumedActivity() ?: runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null)
        val map = at.getDeclaredField("mActivities").apply { isAccessible = true }
            .get(thread) as? Map<*, *> ?: return null
        var best: Activity? = null
        for (record in map.values) {
            val r = record ?: continue
            val paused = runCatching {
                r.javaClass.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(r)
            }.getOrDefault(true)
            if (paused) continue
            val act = runCatching {
                r.javaClass.getDeclaredField("activity").apply { isAccessible = true }.get(r)
            }.getOrNull() as? Activity ?: continue
            best = act
        }
        best
    }.getOrNull()

    /**
     * 当前真正处于 resumed 的页面。
     *
     * 反射 `ActivityThread.mActivities` 拿栈顶在部分机型/应用上不可靠（字段结构变化、
     * 记录 paused 标记没跟着更新），微信就是典型：聊天页已在栈顶，读到的却还是
     * LauncherUI。这里直接跟踪 `Activity.onResume/onPause`，比反射稳得多。
     */
    @Volatile
    private var resumedRef: java.lang.ref.WeakReference<Activity>? = null

    private fun resumedActivity(): Activity? {
        val act = resumedRef?.get() ?: return null
        if (act.isFinishing || act.isDestroyed) return null
        return act
    }

    /**
     * 「内容页面」：当前真正承载内容的那个 Activity。
     *
     * 微信的 LauncherUI 只是首页壳，聊天页 / 通讯录 / 发现 / 我 都是压在上面的独立 Activity。
     * 点链接时微信用 Application Context 或 LauncherUI 发起，who 拿不到真正的来源，
     * 只能靠栈来找：先取 resumed 且不是壳的页面，再退到栈里任意不是壳的页面。
     * 这一条是「聊天里点链接被判成来源不匹配而放行」的根因修复。
     */
    private fun contentActivity(): Activity? {
        val resumed = resumedActivity()
        if (resumed != null && resumed.javaClass.name != MAIN_SHELL) return resumed
        val found = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            val map = at.getDeclaredField("mActivities").apply { isAccessible = true }
                .get(thread) as? Map<*, *> ?: return null
            var fallback: Activity? = null
            for (record in map.values) {
                val r = record ?: continue
                val act = runCatching {
                    r.javaClass.getDeclaredField("activity").apply { isAccessible = true }.get(r)
                }.getOrNull() as? Activity ?: continue
                if (act.isFinishing || act.isDestroyed) continue
                if (act.javaClass.name == MAIN_SHELL) continue
                val paused = runCatching {
                    r.javaClass.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(r)
                }.getOrDefault(true)
                if (!paused) return act
                if (fallback == null) fallback = act
            }
            fallback
        }.getOrNull()
        return found ?: resumed
    }

    /**
     * 胶囊「跟随点击」的坐标来源：`Activity.dispatchTouchEvent`。
     *
     * 只记按下/抬起两个事件、只写三个字段，别的什么都不做——点链接那次
     * `startActivity` 弹胶囊时，用最近一次坐标把胶囊摆到手指附近。
     * 复制、通知这类没有触摸的入口拿不到坐标，调用方会退回记住的位置。
     */
    private fun installTouchTracking(module: XposedModule, loader: ClassLoader) {
        val activityClass = runCatching { loader.loadClass("android.app.Activity") }.getOrNull()
            ?: return
        val motionClass = runCatching { loader.loadClass("android.view.MotionEvent") }.getOrNull()
            ?: return
        val hooker = object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                runCatching { (chain.getArgs().getOrNull(0) as? MotionEvent)?.let(::recordTouch) }
                return chain.proceed()
            }
        }
        hookMethod(module, activityClass, "dispatchTouchEvent", arrayOf(motionClass), hooker)
    }

    /** 记下手指位置。CANCEL 清掉有效期，别拿一次已经取消的触摸去定位。 */
    private fun recordTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> {
                touchX = event.rawX.toInt()
                touchY = event.rawY.toInt()
                touchAt = SystemClock.uptimeMillis()
            }

            MotionEvent.ACTION_CANCEL -> touchAt = 0L
        }
    }

    private fun installResumeTracking(module: XposedModule, loader: ClassLoader) {
        val activityClass = runCatching { loader.loadClass("android.app.Activity") }.getOrNull() ?: return
        val onResume = object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                (chain.getThisObject() as? Activity)?.let { resumedRef = java.lang.ref.WeakReference(it) }
                return chain.proceed()
            }
        }
        val onPause = object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                val act = chain.getThisObject() as? Activity
                if (act != null && resumedRef?.get() === act) resumedRef = null
                // 宿主切到后台／最近任务时关掉浮层：菜单和列表都是独立 Dialog 窗口，
                // 不跟着 Activity 生命周期走，切屏后会残留；叠加菜单为了不抢键盘焦点设的
                // FLAG_ALT_FOCUSABLE_IM，切回来时输入法状态错乱 → 弹出一块空白键盘。
                dismissFloatingPanels()
                return chain.proceed()
            }
        }
        hookMethod(module, activityClass, "onResume", emptyArray(), onResume)
        hookMethod(module, activityClass, "onPause", emptyArray(), onPause)
    }

    /**
     * 关掉当前浮层（点击菜单 + 浏览器列表）。宿主 onPause 时调用。
     *
     * 只 dismiss 还在显示的窗口；每个窗口自己的 onDismissListener 会照常收尾（关掉为
     * 这次点击开的空白容器）。这里不直接调 closeContainer，避免打断正在进行的展开／跳转。
     */
    private fun dismissFloatingPanels() {
        runCatching {
            activeChooser?.let { d -> if (d.isShowing) d.dismiss() }
            activePicker?.let { d -> if (d.isShowing) d.dismiss() }
        }.onFailure { XLog.w("dismiss floating panels failed", it) }
    }

    /**
     * 兜底通道：`Instrumentation.execStartActivity`。
     *
     * 所有 Activity 启动最终都汇到这里，包括用 Application Context 发起的那些。
     * 百度贴吧点私聊里的链接就是走这条路：Activity 层 hook 完全看不到，
     * 只有这一层能拿到「谁（页面）+ 跳去哪（Intent）」。已经在 Activity 层判定过的
     * Intent 会被跳过，不会重复拦或重复打日志。
     */
    private fun installInstrumentationHook(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val cls = loader.loadClass("android.app.Instrumentation")
            val methods = cls.declaredMethods.filter { it.name == "execStartActivity" }
            if (methods.isEmpty()) return
            for (method in methods) {
                val params = method.parameterTypes
                val intentAt = params.indexOfFirst { it == Intent::class.java }
                val whoAt = params.indexOfFirst { Context::class.java.isAssignableFrom(it) }
                if (intentAt < 0 || whoAt < 0) continue
                val activityAt = params.indexOfFirst { it == Activity::class.java }
                val bundleAt = params.indexOfFirst { it == Bundle::class.java }
                val hooker = object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        try {
                            val args = chain.getArgs()
                            val who = args.getOrNull(whoAt) as? Context ?: return chain.proceed()
                            val intent = args.getOrNull(intentAt) as? Intent ?: return chain.proceed()
                            if (intent.getBooleanExtra(Constants.EXTRA_GUARD, false)) return chain.proceed()
                            if (alreadyHandled(intent)) return chain.proceed()
                            val app = currentApp ?: return chain.proceed()
                            if (who.packageName != app.packageName) return chain.proceed()
                            // 发起方：who 命中 caller 名单就直接用它（最常见，零反射开销）；
                            // 不命中（Application Context、或 QQ 单栈里的透明壳/常驻壳）时才去
                            // 读栈顶。微信/QQ 常拿 LauncherUI 或 Application Context 起网页容器，
                            // 只信 who 会把「聊天里点链接」判成来源不匹配而放行。
                            // 绝不能拿「要启动的那个 Activity」当发起方，那是目标不是来源。
                            val whoActivity = who as? Activity
                            val whoName = whoActivity?.javaClass?.name
                            val matchedWho = whoName != null &&
                                app.callerRules().any { it.matches(whoName) }
                            // 微信的 LauncherUI 同时承载「微信/通讯录/发现/我」四个 tab，
                            // 拿它当发起方会把发现页、购物、游戏里点的链接也算成聊天入口。
                            // 这种 who 一律改用栈顶：聊天页在栈顶时仍然命中 ChattingUI。
                            // 微信的 LauncherUI 同时承载「微信/通讯录/发现/我」四个 tab，
                            // 拿它当发起方会把发现页、购物、游戏里点的链接也算成聊天入口。
                            // 这种 who 一律改用栈顶：聊天页在栈顶时仍然命中 ChattingUI。
                            val owner: Activity = if (whoName == MAIN_SHELL) {
                                contentActivity() ?: whoActivity
                            } else if (whoActivity != null && matchedWho) {
                                whoActivity
                            } else {
                                contentActivity() ?: topActivity() ?: whoActivity
                            } ?: return chain.proceed()
                            val rawCaller = owner.javaClass.name
                            // 微信兜底：who 和栈里都只拿到 LauncherUI 时（微信常用 Application
                            // Context 或首页壳起网页容器，聊天页这一刻可能还没 resume），不能按
                            // 「来源不在名单」直接放行，否则聊天里点链接会整条漏掉。按内容入口
                            // 继续判定，白名单 / 分发规则照常生效。
                            val caller = if (rawCaller == MAIN_SHELL &&
                                app.packageName == WECHAT_PACKAGE
                            ) {
                                d("shell-content pkg=${app.packageName} target=${intent.component?.className ?: intent.dataString?.take(40)}")
                                SHELL_CONTENT_PROXY
                            } else {
                                rawCaller
                            }
                            val bundle = if (bundleAt >= 0) args.getOrNull(bundleAt) as? Bundle else null
                            val result = handleIntent(app, owner, intent, bundle, caller)
                            // execStartActivity 返回 int（resultCode），吞掉时必须给 0，
                            // 返回 null 会让系统侧拆箱 NPE —— 那就是「点了没反应」的根因。
                            return if (result === PROCEED) chain.proceed() else 0
                        } catch (t: Throwable) {
                            XLog.w("execStartActivity intercept error", t)
                            return chain.proceed()
                        }
                    }
                }
                module.hook(method).intercept(hooker)
                i("hooked execStartActivity/${params.size}")
            }
        }.onFailure { XLog.w("hook execStartActivity failed: $it") }
    }

    /**
     * 补充通道：WebView 自己加载网页的那一刻。
     *
     * 有些应用（网易邮箱是典型）点链接时**不把 URL 放进 Intent**，而是先跳到自家
     * 中转页、再用静态字段/内部通道把地址传给网页容器，`startActivity` 里能看到的
     * 只有一个空 Intent——这就是 `skip(no-url)` 的来源。真正要打开的那条地址，
     * 最终一定会落到网页容器的 `WebView.loadUrl`，从这里取最准。
     */
    private fun installWebViewHook(module: XposedModule, loader: ClassLoader) {
        val webViewClass = runCatching { loader.loadClass("android.webkit.WebView") }.getOrNull() ?: return
        val str = String::class.java
        val map = Map::class.java
        val webHooker = buildWebHooker(module)
        hookMethod(module, webViewClass, "loadUrl", arrayOf(str), webHooker)
        hookMethod(module, webViewClass, "loadUrl", arrayOf(str, map), webHooker)
        // 有的容器不用 loadUrl，改走 loadDataWithBaseURL / postUrl，同样要判定
        hookMethod(
            module, webViewClass, "loadDataWithBaseURL",
            arrayOf(str, str, str, str, str), webHooker,
        )
        hookMethod(
            module, webViewClass, "postUrl",
            arrayOf(str, ByteArray::class.java), webHooker,
        )
    }

    private fun buildWebHooker(module: XposedModule) = object : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val web = chain.getThisObject() as? android.webkit.WebView ?: return chain.proceed()
            val url = chain.getArgs().firstOrNull() as? String ?: return chain.proceed()
            val activity = runCatching { web.context as? Activity }.getOrNull() ?: return chain.proceed()
            runCatching { refreshConfig(module, activity.packageName) }
            val app = currentApp ?: return chain.proceed()
            return try {
                if (handleWebUrl(app, activity, web, url)) null else chain.proceed()
            } catch (t: Throwable) {
                XLog.w("webview intercept error", t)
                chain.proceed()
            }
        }
    }

    /**
     * 网页容器里的加载判定。
     *
     * 只有**登记过的发起方**（caller 规则，含网页容器本身）才进入判定，其它 WebView
     * 一律放行——应用自己渲染的站内页面、新闻流、广告位都不该被这条通道碰到。
     * 命中就返回 true 吞掉 loadUrl，交给统一的 [deliver] 出口。
     */
    private fun handleWebUrl(
        app: TargetApp,
        activity: Activity,
        web: android.webkit.WebView,
        rawUrl: String,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val normalized = UrlUtil.normalize(rawUrl) ?: return false
        // 胶囊左半边「应用内打开」会把这次加载原样放回来，不能再拦一遍（会无限弹）
        val pendingPassthrough = synchronized(containerLock) { passthroughUrls[activity] }
        if (pendingPassthrough != null && pendingPassthrough == normalized) {
            synchronized(containerLock) { passthroughUrls.remove(activity) }
            releaseContainer(activity)
            return false
        }
        // 胶囊里选过「应用内打开」的地址：宿主用自己的网页容器打开它，放行这次加载。
        // 不加这层判断，容器会被再拦一次并隐藏，用户看到的就是黑屏 + 又弹一颗胶囊。
        // 注意两侧地址可能不一样：宿主容器加载的往往是自家中转页（coolapk.com/link?url=…），
        // 而我们登记的是解包后的真实地址，所以两个 key 都要试一次。
        var allowedAt = synchronized(containerLock) { replayAllow.remove(normalized) }
        if (allowedAt == null) {
            val unwrapped = UrlUtil.unwrapRedirect(normalized)
            if (unwrapped != normalized) {
                allowedAt = synchronized(containerLock) { replayAllow.remove(unwrapped) }
            }
        }
        if (allowedAt != null && SystemClock.elapsedRealtime() - allowedAt <= REPLAY_ALLOW_MS) {
            d("webview-allow-replay pkg=${activity.packageName} url=$normalized")
            releaseContainer(activity)
            return false
        }
        if (!normalized.startsWith("http")) {
            releaseContainer(activity)
            return false
        }
        val caller = activity.javaClass.name
        if (app.callerRules().none { it.matches(caller) }) return false

        // 同站导航放行：InAppBrowser 登记成 caller 后，内置浏览器每次主文档加载都会判定，
        // 广告位/统计页/站内跳转会被误弹胶囊；只拦跨站那一次导航。
        val curHost = runCatching { web.url?.let { java.net.URI(it).host?.lowercase() } }.getOrNull()
        val newHost = UrlUtil.hostOf(normalized)
        if (curHost != null && newHost != null &&
            (curHost == newHost || newHost.endsWith("." + curHost) || curHost.endsWith("." + newHost))
        ) {
            d("webview-same-site pkg=${activity.packageName} $curHost -> $newHost")
            releaseContainer(activity)
            return false
        }

        // 邮件详情页是站内页面（正文 + 一封邮件里的链接都在里面渲染），整条放行，
        // 不要去 extras 里嗅探「摘要里的文本链接」——那会把邮件卡片点击误判成外链。
        if (UrlUtil.isMailDetailRelay(normalized)) {
            d("webview-mail-detail pkg=${activity.packageName} url=$normalized")
            releaseContainer(activity)
            return false
        }

        // 先解包再判白名单：容器里加载的可能是闲鱼 url-firewall 这类中转页，
        // 域名本身在白名单里，先判会把真实外链整条放过去。
        var openUrl = UrlUtil.unwrapRedirect(normalized)
        if (openUrl == normalized && UrlUtil.isBareRelay(normalized)) {
            pickRealUrl(activity.intent ?: Intent(), null, normalized)?.let { openUrl = it }
        }

        val activeWhite = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(openUrl, activeWhite)) {
            d("webview-whitelisted pkg=${activity.packageName} url=$openUrl")
            releaseContainer(activity)
            return false
        }

        // 容器里加载的如果是「必须客户端打开」的页面，原样放行
        if (EmbedPage.bypass(activity.packageName, openUrl)) {
            i("webview-client-only pkg=${activity.packageName} url=$openUrl")
            releaseContainer(activity)
            return false
        }
        val hit = if (rulesEnabled) {
            UrlUtil.matchDispatch(openUrl, dispatchRules, DispatchRule.FROM_CLICK)
        } else {
            null
        }
        i("intercept-webview pkg=${activity.packageName} caller=$caller url=$openUrl")
        synchronized(containerLock) { containersToClose[activity] = true }
        // 容器页面是宿主为这条链接刚建的，里面还没内容：先把它藏起来，别让用户对着
        // 「加载中…」等胶囊。胶囊是独立的 Dialog 窗口，宿主 Activity 不可见也能正常显示。
        hideContainer(activity)
        // 兜底：1.5 秒内胶囊没弹出来（宿主窗口异常、Dialog 构造失败等），就把这次加载
        // 原样放回去。只恢复可见性不重载的话，容器会永远停在「加载中…」空白页。
        // 记录本次拦截的时刻：只有「这次之后压根没有胶囊上屏」才允许把加载放回去，
        // 否则会把已经吞掉的页面又自己加载出来（表现就是「弹了胶囊、浏览器同时打开了」）。
        val interceptAt = SystemClock.elapsedRealtime()
        runCatching {
            activity.window?.decorView?.postDelayed({
                val shown = lastChooserShownAt >= interceptAt
                val stillPending = synchronized(containerLock) { containersToClose.containsKey(activity) }
                if (!shown && activeChooser?.isShowing != true && stillPending) {
                    i("reload after no-chooser url=$openUrl")
                    releaseContainer(activity)
                    synchronized(containerLock) { passthroughUrls[activity] = normalized }
                    runCatching { web.loadUrl(rawUrl) }
                }
            }, 1500)
        }
        // 吞掉 loadUrl 只是不让这一次加载继续，WebView 自己可能还排着一次加载/重绘
        runCatching { web.stopLoading() }

        // 短链（得物 dw4.co、淘宝 e.tb.cn 这类）必须先展开再匹配、再填模板；
        // 展开是网络调用，不能占主线程。
        val openInsideAction: () -> Unit = {
            restoreContainer(activity)
            synchronized(containerLock) { passthroughUrls[activity] = normalized }
            web.loadUrl(rawUrl)
        }
        if (hit != null && hit.resolve302) {
            val cached = RedirectCache.get(openUrl)
            if (cached != null) {
                val rule = rematchDispatch(cached, hit)
                val resolved = UrlUtil.expandDispatch(cached, rule).ifBlank { cached }
                i("webview 302-cache $openUrl -> $cached rule=${rule.name}")
                deliver(activity, app, activity.intent ?: Intent(), resolved, cached, rule, openInside = openInsideAction)
                return true
            }
            // 目标确定型（extract 非空，展开只为取参数）：先弹胶囊，后台展开只补参数、就地刷新，
            // 图标从头到尾都对，用户不必干等网络。
            // 目标待定型（extract 为空，如 m.tb.cn -> 淘宝或闲鱼）：仍先展开后再弹，避免图标跳变
            // 与宿主确认弹窗。
            if (app.askEachTime && isTargetFixedShortcut(hit)) {
                deliverThenExpand(activity, app, activity.intent ?: Intent(), openUrl, hit, openInsideAction)
            } else {
                expandInBackground(activity, openUrl, hit, null) { rule, resolved, expanded ->
                    deliver(activity, app, activity.intent ?: Intent(), resolved, expanded, rule, openInside = openInsideAction)
                }
            }
            return true
        }

        if (hit != null) {
            // 与点击通道同理：这条链接给不出模板要的捕获组时（微信常把分享链接截成只剩
            // 接口基地址的残片，如 …/api/web/share），别再塞给目标应用，但也别替用户决定
            // 直接开浏览器。按「没命中规则」走：照常弹菜单，容器留着给「应用内打开」用。
            val expanded = UrlUtil.expandOrNull(openUrl, hit)
            if (expanded == null) {
                i("expand-fail(web) pkg=${activity.packageName} rule=${hit.name} -> ask url=$openUrl")
                deliver(
                    activity = activity,
                    app = app,
                    origin = activity.intent ?: Intent(),
                    url = openUrl,
                    browserUrl = openUrl,
                    destination = null,
                    openInside = openInsideAction,
                )
                return true
            }
            deliver(
                activity = activity,
                app = app,
                origin = activity.intent ?: Intent(),
                url = expanded,
                browserUrl = openUrl,
                destination = hit,
                openInside = openInsideAction,
            )
            return true
        }

        deliver(
            activity = activity,
            app = app,
            origin = activity.intent ?: Intent(),
            url = openUrl,
            browserUrl = openUrl,
            destination = null,
            openInside = {
                restoreContainer(activity)
                synchronized(containerLock) { passthroughUrls[activity] = normalized }
                web.loadUrl(rawUrl)
            },
        )
        return true
    }

    /**
     * 藏掉空白容器：Activity 窗口不可见，下面的邮件页就露出来了。
     *
     * 网易在启动 InAppBrowser 之后还会刷新自己的标题栏，一次设置会被它改回来，
     * 所以隔几个时间点重复设一次（只改可见性，不动布局，重复设置无副作用）。
     */
    private fun hideContainer(activity: Activity) {
        val apply = Runnable {
            runCatching {
                val window = activity.window ?: return@runCatching
                // 只藏 decorView 还会画窗口背景（主题色块）和启动动画，所以整窗透明：
                // 背景置空 + alpha 0，系统合成时这一层完全看不见。
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
                val lp = window.attributes
                if (lp != null && lp.alpha != 0f) {
                    lp.alpha = 0f
                    window.attributes = lp
                }
                window.decorView?.visibility = View.INVISIBLE
            }
        }
        apply.run()
        val decor = runCatching { activity.window?.decorView }.getOrNull() ?: return
        decor.postDelayed(apply, 120)
        decor.postDelayed(apply, 400)
        decor.postDelayed(apply, 900)
        d("hide web container ${activity.javaClass.name}")
    }

    /** 胶囊左半边「应用内打开」时把容器放回来，继续在应用里渲染。 */
    private fun restoreContainer(activity: Activity) {
        runCatching {
            val window = activity.window ?: return@runCatching
            val lp = window.attributes
            if (lp != null && lp.alpha == 0f) {
                lp.alpha = 1f
                window.attributes = lp
            }
            window.decorView?.visibility = View.VISIBLE
            synchronized(containerLock) { containersToClose.remove(activity) }
            d("restore web container ${activity.javaClass.name}")
        }
    }

    /** 这次加载不拦：容器该露就露。 */
    private fun releaseContainer(activity: Activity) {
        restoreContainer(activity)
    }

    /**
     * 容器级状态按 Activity 分开记。
     *
     * 以前是单例字段：同一个应用同时开出两个网页容器（邮件里连开两个链接、贴吧点开
     * 两个帖子）时，后一个的拦截会盖掉前一个，重放/关闭可能作用到错的容器上。
     * WeakHashMap 不持有已销毁的 Activity。
     */
    private val containerLock = Any()

    /** 胶囊左半边放行时写一次，下一次同地址的 loadUrl 直接过。 */
    private val passthroughUrls = java.util.WeakHashMap<Activity, String>()

    /** WebView 通道里被拦下、等出口走完就要关掉的容器。 */
    private val containersToClose = java.util.WeakHashMap<Activity, Boolean>()

    /**
     * 正在显示「选浏览器」列表的宿主 Activity。
     *
     * 胶囊 dismiss 后 350ms 会去关那个空的网页容器；如果用户正在列表里挑浏览器，
     * 容器先被关掉就等于把列表的宿主 Activity 一起 finish 了。列表开着期间挂个标记，
     * 让那段延迟收尾跳过，改成列表自己消失时再关。
     */
    private val pickerHold = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<Activity, Boolean>(),
    )

    /**
     * Activity 通道弹胶囊后，用户点了「应用内打开」的那条地址。
     *
     * 宿主可能把它交给自己的网页容器（酷安开「使用应用内浏览器」后就是 WebViewActivity），
     * 容器随即发起的那次 loadUrl 如果不放行，会被 WebView 通道二次拦截并隐藏成黑屏。
     * 按地址放行一次，8 秒后失效，不影响之后的正常点击。
     */
    private val replayAllow = java.util.HashMap<String, Long>()

    /**
     * 关掉为这条链接临时开出来的网页容器。
     *
     * 胶囊是挂在容器 Activity 上的 Dialog，所以不能在拦截那一刻就关——必须等用户
     * 点完胶囊（或规则直接跳转）之后。多次调用是安全的：关过一次就清空引用。
     */
    private fun closeContainer(activity: Activity) {
        // 只有这个 Activity 自己登记过容器才关，避免误关用户正常的页面
        val tracked = synchronized(containerLock) { containersToClose.remove(activity) != null }
        if (!tracked) return
        runCatching {
            if (!activity.isFinishing && !activity.isDestroyed) activity.finish()
            d("close web container ${activity.javaClass.name}")
        }
    }

    private fun hookMethod(
        module: XposedModule,
        clazz: Class<*>,
        name: String,
        params: Array<Class<*>>,
        hooker: XposedInterface.Hooker,
    ) {
        runCatching {
            val method = clazz.getDeclaredMethod(name, *params)
            module.hook(method).intercept(hooker)
            i("hooked $name/${params.size}")
        }.onFailure { XLog.w("hook $name failed: $it") }
    }

    private fun buildHooker(module: XposedModule) = object : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val activity = chain.getThisObject() as? Activity
            if (activity != null) {
                runCatching { refreshConfig(module, activity.packageName) }
            }
            val app = currentApp ?: return chain.proceed()
            return try {
                val result = handle(app, chain)
                if (result === PROCEED) chain.proceed() else result
            } catch (t: Throwable) {
                XLog.w("intercept error", t)
                chain.proceed()
            }
        }
    }

    private fun handle(app: TargetApp, chain: XposedInterface.Chain): Any? {
        val activity = chain.getThisObject() as? Activity ?: return PROCEED
        val args = chain.getArgs()
        if (args.isEmpty()) return PROCEED
        val intent = args[0] as? Intent ?: return PROCEED
        // 同一次点击会依次命中 startActivity / startActivityForResult 等多个重载，
        // 每个重载都跑一遍完整判定（Uri 解析、白名单、解包…）纯粹是浪费，也会让
        // 应用自己的页面切换明显「卡一下」。同一个 Intent 只判定一次。
        if (alreadyHandled(intent)) return PROCEED
        val bundle = args.getOrNull(args.size - 1) as? Bundle
        // 微信聊天里点链接，真正调用 startActivity 的经常是首页壳 LauncherUI（聊天界面挂在
        // 它里面，或由它代为发起），只按发起方判定会把聊天入口整条漏掉。这种情况下改用栈里
        // 的内容页面；再退不到内容页面时按内容入口继续判定。
        if (activity.javaClass.name == MAIN_SHELL && app.packageName == WECHAT_PACKAGE) {
            val content = contentActivity()
            if (content != null && content.javaClass.name != MAIN_SHELL) {
                return handleIntent(app, content, intent, bundle, content.javaClass.name)
            }
            d("shell-content(activity) pkg=${app.packageName} caller=${activity.javaClass.name}")
            return handleIntent(app, activity, intent, bundle, SHELL_CONTENT_PROXY)
        }
        return handleIntent(app, activity, intent, bundle)
    }

    /**
     * 已判定过的 Intent，按**对象身份**去重。
     *
     * 不能用 WeakHashMap / HashMap：Intent.equals 是「内容相等」（action、data、component、
     * extras…），用户在同一个聊天里点两次同一条链接，第二次会被误判成「已经处理过」而
     * 直接放行。必须用 IdentityHashMap 比对象引用。
     */
    private val handledIntents = java.util.IdentityHashMap<Intent, Long>(16)
    private val handledLock = Any()

    /** 同一条 Intent 的判定结果只保留这么久；超过就当没判过。 */
    private const val HANDLED_TTL_MS = 3000L

    /** 胶囊里选「应用内打开」后，给宿主网页容器留的放行窗口。 */
    private const val REPLAY_ALLOW_MS = 8000L

    /** 微信常驻主界面：四个 tab 都在它里面，不能当「内容场景」的发起方。 */
    private const val MAIN_SHELL = "com.tencent.mm.ui.LauncherUI"

    private const val WECHAT_PACKAGE = "com.tencent.mm"

    /**
     * 微信壳兜底用的「虚拟发起方」。
     *
     * who 与栈顶都只能拿到 LauncherUI 时，说明微信用 Application Context 或首页壳发起了
     * 这次网页容器跳转；聊天页那一刻取不到，但内容入口判定不能因此丢掉。用规则表里已有的
     * 聊天入口类名继续判定，日志会另外打一行 `shell-content` 标明这次是兜底进来的。
     */
    private const val SHELL_CONTENT_PROXY = "com.tencent.mm.ui.chatting.ChattingUI"

    /**
     * @return true 表示这个 Intent 已经判定过，调用方应直接放行。
     *
     * 以前超 256 条直接 clear()，清空那一瞬间旧 Intent 会被重新判定一次（同一条链接
     * 一秒内被应用触发多次的情况下能观察到重复胶囊）。现在只清过期项，极端情况才整体清。
     */
    private fun alreadyHandled(intent: Intent): Boolean = synchronized(handledLock) {
        val now = SystemClock.elapsedRealtime()
        if (handledIntents.size > 128) {
            handledIntents.entries.removeAll { now - it.value > HANDLED_TTL_MS }
            if (handledIntents.size > 128) handledIntents.clear()
        }
        val prev = handledIntents[intent]
        if (prev != null && now - prev < HANDLED_TTL_MS) {
            true
        } else {
            handledIntents[intent] = now
            false
        }
    }

    /**
     * 判定主体，Activity 层与 Instrumentation 层共用。
     *
     * 有的应用（百度贴吧是典型）不走 `Activity.startActivity`，而是用 Application
     * Context 直接拉起网页容器，Activity 层根本看不到，只能从 Instrumentation 兜住。
     */
    private fun handleIntent(
        app: TargetApp,
        activity: Activity,
        intent: Intent,
        bundle: Bundle?,
        /** Instrumentation 层传入的真实发起方类名；为空则用 activity 自身。 */
        callerOverride: String? = null,
    ): Any? {
        if (intent.getBooleanExtra(Constants.EXTRA_GUARD, false)) return PROCEED

        val pkg = activity.packageName
        val caller = callerOverride ?: activity.javaClass.name
        val target = intent.component?.className

        val hasCallerPolicy = app.rules.any { it.enabled && it.isCaller() }
        val callerRules = app.callerRules().filter { it.matches(caller) }
        val targetRules = app.targetRules()

        val matched: List<LinkRule>
        if (hasCallerPolicy) {
            // 入口白名单：没登记的发起方一律放行（扫码、钱包账单、服务栏、小程序都走这里）
            if (callerRules.isEmpty()) {
                d("skip(no-entry) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
            // 配了目标容器限制时，目标也必须像网页容器，避免入口页面发起的原生跳转被误拦
            if (targetRules.isNotEmpty() && (target == null || targetRules.none { it.matches(target) })) {
                d("skip(target-mismatch) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
            matched = callerRules
        } else {
            if (target == null) {
                d("skip(no-target) pkg=$pkg caller=$caller")
                return PROCEED
            }
            matched = targetRules.filter { it.matches(target) }
            if (matched.isEmpty()) {
                d("skip(no-entry) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
        }

        // 长按识别二维码打开网页：保持应用内打开，不弹窗
        if (looksLikeScan(caller)) {
            d("skip(scan) pkg=$pkg caller=$caller target=$target")
            return PROCEED
        }

        val rawUrl = matched.asSequence()
            .mapNotNull { extractUrl(it, intent, bundle, target) }
            .mapNotNull { UrlUtil.normalize(it) }
            .firstOrNull()
        if (rawUrl == null) {
            d("skip(no-url) pkg=$pkg caller=$caller target=$target keys=${matched.joinToString { it.extrasKey }}")
            return PROCEED
        }
        if (!rawUrl.startsWith("http")) return PROCEED

        // 闲鱼 / QQ 邮箱 / 钉钉会把外链包在自家域名下跳转，交给浏览器前先解包成真实地址，
        // 否则用户在浏览器里只会看到提示页或接口报错（如 QQ 邮箱的 ret -5002 Invalid url）。
        // 顺序很关键：**先解包、再判白名单**。中转页域名往往本身就在白名单里（闲鱼的
        // h5.m.goofish.com、QQ 邮箱的 wx.mail.qq.com），先判白名单会把整条外链放过去。
        var openUrl = UrlUtil.unwrapRedirect(rawUrl)
        if (openUrl != rawUrl) {
            i("unwrap pkg=$pkg url=$rawUrl to=$openUrl")
        } else if (UrlUtil.isBareRelay(rawUrl)) {
            // QQ 邮箱的「邮件详情」页（wx.mail.qq.com/list/readtemplate）不是中转页：
            // 正文就在里面，真实外链在 HTML 里。嗅探只会捞到卡片摘要里的文本链接，直接放行。
            if (UrlUtil.isMailDetailRelay(rawUrl)) {
                i("skip(mail-detail) pkg=$pkg url=$rawUrl")
                return PROCEED
            }
            // QQ 邮箱的 xmsafejump、钉钉的 common_webview.html 都是「空壳中转页」：
            // data 里只有页面地址，真实链接在 Intent 的其它字段里，反过去挖一次
            val sniffed = pickRealUrl(intent, bundle, rawUrl)
            i("relay-bare pkg=$pkg url=$rawUrl sniffed=${sniffed ?: "-"} extras=${dumpExtras(intent, bundle)}")
            if (sniffed == null) {
                // 挖不到真实链接，说明这个中转页本身就是站内页面（QQ 的「邮件详情」
                // 就是 wx.mail.qq.com/list/readtemplate，真实内容在自家 WebView 里取）。
                // 这种情况下拦下来只会把用户丢到浏览器看一个中转页，不如原样放行。
                i("skip(relay-bare) pkg=$pkg url=$rawUrl")
                return PROCEED
            }
            openUrl = sniffed
        }

        val activeWhite = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(openUrl, activeWhite)) {
            i("whitelisted pkg=$pkg url=$openUrl")
            return PROCEED
        }

        // 只能在客户端里打开的页面（微信服务通知的医保码、QQ 会员、钱包理财通…）：
        // 地址特征或已缓存结论命中就直接放行，真正联网的探测在后台异步做。
        if (EmbedPage.bypass(pkg, openUrl)) {
            i("skip(client-only) pkg=$pkg url=$openUrl")
            return PROCEED
        }

        // 这里不再「提前标记要隐藏的容器」：本次 startActivity 会被吞掉，容器根本不会起来，
        // 标记只会残留下来，等用户点胶囊「应用内打开」重放 Intent 时命中，把刚启动的容器
        // 设成 alpha=0 且再也没有恢复路径——表现就是贴吧那种「页面一片空白」。
        // 需要隐藏的场景只有 WebView 通道（先起来容器、再从 loadUrl 拦），那里自己 hide。
        i("intercept pkg=$pkg caller=$caller target=$target url=$openUrl")
        // 微信这类宿主会把同一次点击反复触发（实测同一个 m.tb.cn 在 25 秒内被拦到 9 次），
        // 每次都要重新起线程展开、重新弹胶囊，用户看到的就是胶囊闪来闪去。
        // 只要胶囊还挂在屏幕上，同一条链接 1.5 秒内只处理第一次；其余请求照样吞掉
        // （不能放行，胶囊一关用户就以为点了没反应）。
        val clickKey = System.identityHashCode(activity).toString() + "|" + openUrl
        val clickNow = SystemClock.elapsedRealtime()
        val clickLast = synchronized(clickLock) {
            val last = recentClicks[clickKey]
            recentClicks[clickKey] = clickNow
            recentClicks.entries.removeAll { clickNow - it.value > CLICK_DEDUPE_MS * 4 }
            last
        }
        if (clickLast != null && clickNow - clickLast < CLICK_DEDUPE_MS && activeChooser?.isShowing == true) {
            i("skip(dup-click) pkg=$pkg url=$openUrl gap=${clickNow - clickLast}")
            return null
        }
        // 转发壳当宿主会让胶囊消失：换成真实页面
        val host = resolveHost(activity, caller)
        if (hostIsShell(host)) {
            // 除了壳之外一个能用的页面都没有：弹胶囊也没人看得见，至少把链接交出去
            i("host is shell -> browser pkg=$pkg url=$openUrl")
            openExternal(activity, openUrl)
            return null
        }

        // 链接去向：规则表为空时返回 null，后面走的还是原来那条「交给系统浏览器」的路。
        val hit = if (rulesEnabled) {
            UrlUtil.matchDispatch(openUrl, dispatchRules, DispatchRule.FROM_CLICK)
        } else {
            null
        }

        // 短链展开是网络调用，必须离开主线程；展开完可能命中另一条规则，所以再匹配一次。
        // 先看缓存：同一条分享会被连点（微信实测一次点击链路能拦到 9 次），
        // 第二次起直接拿上次结果，不联网、不等待，图标也不会在淘宝 / 闲鱼之间跳。
        if (hit != null && hit.resolve302) {
            val cached = RedirectCache.get(openUrl)
            if (cached != null) {
                val rule = rematchDispatch(cached, hit)
                val finalUrl = UrlUtil.expandDispatch(cached, rule).ifBlank { cached }
                i("dispatch 302-cache pkg=$pkg rule=${rule.name} url=$cached")
                deliver(host, app, intent, finalUrl, cached, rule)
                return null
            }
            // 目标确定型（extract 非空，展开只为取参数）：先弹胶囊，后台展开只补参数、就地刷新，
            // 图标从头到尾都对，用户不必干等网络。
            // QQ 的 Delegation 壳会在后台展开期间 finish；deliverThenExpand 已用 resolveHost 得到的
            // 稳定页面为锚点，且启动统一走 ATM 直调，不会再弹「即将离开 QQ」。
            // 目标待定型（extract 为空，如 m.tb.cn -> 淘宝或闲鱼）：仍先展开后再弹，避免图标跳变。
            if (app.askEachTime && isTargetFixedShortcut(hit)) {
                deliverThenExpand(host, app, intent, openUrl, hit, null)
            } else {
                expandInBackground(host, openUrl, hit, null) { rule, resolvedUrl, expanded ->
                    deliver(host, app, intent, resolvedUrl, expanded, rule)
                }
            }
            return null
        }

        if (hit != null) {
            // 模板要用捕获组拼深链，但这条链接给不出参数时 expandOrNull 返回 null：
            // 微信常把分享链接截成 `…/api/web/share` 这种只剩接口基地址的残片。
            // 以前把原始地址原样塞给目标应用，应用自己判无效后一声不响地退回去，
            // 用户看到的就是「点了没反应」；改成交给浏览器，至少打开一个页面。
            val expanded = UrlUtil.expandOrNull(openUrl, hit)
            if (expanded == null) {
                i("expand-fail pkg=$pkg rule=${hit.name} -> ask url=$openUrl")
                // 这条规则此刻用不了，但不能替用户做决定：直接丢给浏览器等于把这次询问悄悄吞掉。
                // 按「没命中规则」走一遍——照常弹菜单，只是少一格目标应用，应用内 / 浏览器 /
                // 复制链接都还在；关掉「每次询问」的应用仍按老路直开浏览器。
                deliver(host, app, intent, openUrl, openUrl, null)
                return null
            }
            deliver(host, app, intent, expanded, openUrl, hit)
            return null
        }
        deliver(host, app, intent, openUrl, openUrl, null)
        return null
    }

    /**
     * 拦截后的分发出口。
     *
     * 三条路：问一下再走（弹胶囊）、直接去目标应用、直接去浏览器。
     * 目标为 null 时一切照旧，就是加这个功能之前的行为。
     *
     * 「先询问」是每个应用自己的开关（[TargetApp.askEachTime]），默认开。
     * 打开时胶囊的右半边会显示这条链接命中的目标应用。
     * 长按：左半边立刻走系统浏览器，右半边立刻复制这条链接（按住不动 250ms 就触发，不用松手）。
     */
    private fun deliver(
        activity: Activity,
        app: TargetApp,
        origin: Intent,
        url: String,
        /**
         * 浏览器出口用的地址：**规则展开之前**的原始网页地址。
         *
         * [url] 可能已经被 expandDispatch 换成了 `meituanwaimai://…` 这类 app scheme，
         * 浏览器不认，交给系统只会被转给对应应用——胶囊右半边长按「用浏览器打开」
         * 看起来就像又打开了目标应用。
         */
        browserUrl: String,
        destination: DispatchRule?,
        /** WebView 通道（网易邮箱那类拿不到 Intent 地址的宿主）才传，用于「应用内打开」放行。 */
        openInside: (() -> Unit)? = null,
    ): ((DispatchRule?, String) -> Unit)? {
        // 宿主不一定在 UI 线程发起 startActivity：QQ 的 WebAccelerator 就整条跑在
        // thread_light_* 线程池里。胶囊是 Dialog、失败提示是 Toast，构造/显示都要求线程
        // 已经有 Looper，否则直接抛 "Can't create handler inside thread ... that has not
        // called Looper.prepare()"，异常被外层 runCatching 吞掉，而 intent 已经被拦下来，
        // 用户看到的就是「点了没反应」。
        //
        // 拦截（返回 null 吞掉原跳转）已经在调用线程同步完成，这里只是选出口，
        // 切到主线程不影响结果，也顺手把 openByRule / openExternal / Toast 都放回主线程。
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    openExternalDetached(activity, browserUrl)
                    return@runOnUiThread
                }
                deliver(activity, app, origin, url, browserUrl, destination, openInside)
            }
            return null
        }
        // 关闭「每次询问」时原来不探测：微信/QQ 的客户端专用页直接丢给浏览器。这里补最小路径，
        // 先按原出口走，探到客户端专用再把用户拉回应用内。
        // 未命中规则 + 开了「未命中时直接跳转」也走浏览器出口，同样需要这层探测兜底。
        val directNoMatch = destination == null && app.directWhenNoMatch
        if ((!app.askEachTime || directNoMatch) && EmbedPage.isProbeHost(activity.packageName)) {
            val back: () -> Unit = openInside ?: {
                runCatching {
                    activity.startActivity(Intent(origin).putExtra(Constants.EXTRA_GUARD, true))
                }.onFailure { XLog.w("reopen client-only failed", it) }
            }
            EmbedPage.probeAsync(activity.packageName, url) {
                i("client-only auto release (no-ask) pkg=${activity.packageName} url=$url")
                runCatching { back() }
            }
        }
        // 点击跳转白名单：这条规则在这个宿主里已经被「记住」过，直接跳、不弹胶囊。
        // key 带宿主包名，别的应用里点同样的链接照样问（跨应用共享等于废掉它们的询问）。
        val allowed = destination?.let { clickAllowFor(activity.packageName, it) }
        if (allowed != null) {
            // 记住的是「应用内打开」：不跳出去，等于放行这一次加载。
            // 不需要等短链展开、也不需要探测客户端专用页——本来就没打算交给浏览器。
            if (allowed.inside) {
                i("click-allow inside pkg=${activity.packageName} rule=${destination.name}")
                openInsideDirect(activity, origin, browserUrl, openInside)
                return null
            }
            if (destination.resolve302) {
                // 短链：不展开就不知道真实目标，拿短链地址启动只会停在跳转页。
                // 展开后再判一次（redistribute 可能换成另一条规则），仍然命中白名单才直跳。
                expandInBackground(activity, url, destination, null) { rule, resolved, expanded ->
                    val again = clickAllowFor(activity.packageName, rule)
                    if (again != null) {
                        i("click-allow short pkg=${activity.packageName} rule=${rule.name} inside=${again.inside}")
                        if (again.inside) {
                            openInsideDirect(activity, origin, browserUrl, openInside)
                        } else {
                            ruleJump(activity, resolved, expanded, rule)
                        }
                    } else {
                        i("click-allow short miss after expand pkg=${activity.packageName} rule=${rule.name}")
                        deliver(activity, app, origin, resolved, expanded, rule, openInside)
                    }
                }
                return null
            }
            i("click-allow hit pkg=${activity.packageName} rule=${destination.name}")
            // 客户端专用页（微信网页授权、QQ 钱包这类）就算被记住也不能丢给浏览器：
            // 先按原出口走，探到浏览器打不开再把用户拉回应用内（与关闭询问时的处理一致）。
            if (EmbedPage.isProbeHost(activity.packageName)) {
                val back: () -> Unit = openInside ?: {
                    runCatching {
                        activity.startActivity(Intent(origin).putExtra(Constants.EXTRA_GUARD, true))
                    }.onFailure { XLog.w("reopen client-only failed", it) }
                }
                EmbedPage.probeAsync(activity.packageName, url) {
                    i("client-only auto release (click-allow) pkg=${activity.packageName} url=$url")
                    runCatching { back() }
                }
            }
            ruleJump(activity, url, browserUrl, destination)
            return null
        }
        // 没命中时留一行日志：白名单只有一个 (包名, 规则) 对不上就会静默变成弹菜单，
        // 靠这行才能看出是「配置没下发」还是「规则身份对不上」。
        if (destination != null) {
            i(
                "click-allow miss pkg=${activity.packageName} rule=${destination.name} " +
                    "n=${clickAllowlist.size}",
            )
        }
        return when {
            directNoMatch -> {
                i("no-match direct pkg=${activity.packageName} url=${browserUrl.take(120)}")
                openExternal(activity, browserUrl)
                null
            }

            app.askEachTime -> {
                val handle = showChooser(
                    activity, origin, url, browserUrl, destination, openInside,
                    remember = if (destination != null) {
                        { rule, action -> rememberClickAllow(activity, rule, action) }
                    } else {
                        null
                    },
                )
                // 客户端专用页（微信网页授权、QQ 钱包这类）：先弹胶囊，不阻塞点击；
                // 后台探到「浏览器打不开」就把胶囊关掉、原样放行，用户看到的是胶囊闪一下。
                EmbedPage.probeAsync(activity.packageName, url) {
                    val dialog = activeChooser ?: return@probeAsync
                    if (!dialog.isShowing) return@probeAsync
                    i("client-only auto release pkg=${activity.packageName} url=$url")
                    runCatching { dialog.dismiss() }
                    if (openInside != null) {
                        runCatching { openInside() }
                    } else {
                        runCatching {
                            activity.startActivity(
                                Intent(origin).putExtra(Constants.EXTRA_GUARD, true),
                            )
                        }.onFailure { XLog.w("reopen client-only failed", it) }
                    }
                }
                handle
            }

            destination != null -> {
                openByRule(activity, url, browserUrl, destination)
                null
            }

            else -> {
                openExternal(activity, browserUrl)
                null
            }
        }
    }

    /**
     * 这条规则在这个宿主里记住的打开方式（点击跳转白名单）。
     *
     * 规则身份用 [RuleMerge.dispatchKey]（target + matchMode + 归一化 match）：
     * 规则改名不影响，改了目标或匹配条件就自动失效、下次照常询问。
     */
    private fun clickAllowFor(pkg: String, rule: DispatchRule): ClickAllowEntry? {
        if (clickAllowlist.isEmpty() || pkg.isBlank()) return null
        val key = RuleMerge.dispatchKey(rule)
        return clickAllowlist.firstOrNull { it.pkg == pkg && it.ruleKey == key }
    }

    /**
     * 勾了勾选框之后点某一格：把「这条规则 + 这个打开方式」写进白名单。
     *
     * 只有 [GestureAction.memorable] 的动作会被记（跳目标应用 / 应用内打开）。
     * hook 跑在宿主进程，写不回模块配置（libxposed 在目标进程里只读），
     * 所以交给模块的 provider 去落盘并下发；失败只记日志，不影响本次跳转。
     */
    private fun rememberClickAllow(activity: Activity, rule: DispatchRule, action: String) {
        rememberClickAllowFor(activity.packageName, activity, rule, action)
    }

    /**
     * 勾了勾选框之后点某一格：把「这个应用 + 这条规则 + 打开方式」写进点击跳转白名单。
     *
     * [pkg] 必须显式传：系统侧点击接管时 [activity] 是 ExLink 自己的透明菜单 Activity，
     * 它的 packageName 不是发起方应用。
     */
    internal fun rememberClickAllowFor(pkg: String, activity: Activity, rule: DispatchRule, action: String) {
        runCatching {
            val payload = org.json.JSONObject().apply {
                put("pkg", pkg)
                put("rule", rule.toJson())
                put("action", action)
            }
            Thread {
                val ok = runCatching {
                    val uri = Uri.parse("content://${Constants.CHOOSER_POS_AUTHORITY}/click_allow_add")
                    activity.contentResolver
                        .call(uri, "click_allow_add", payload.toString(), null)
                        ?.getBoolean("ok") == true
                }.getOrDefault(false)
                i("click-allow remember pkg=$pkg rule=${rule.name} action=$action ok=$ok")
            }.start()
        }.onFailure { XLog.w("remember click-allow failed", it) }
    }

    // ------------------------------------------------ 系统侧点击接管（SystemClickMenu 用）

    /**
     * 在 ExLink 自己的进程里把配置灌进本对象的状态。
     *
     * 系统侧点击接管时，菜单 Activity 跑在 ExLink 进程里（不是宿主进程），
     * 这里读的是自己的 SharedPreferences（实时值），灌完 [showChooser] 等才能按配置工作。
     */
    internal fun applySelfConfig(raw: String?) {
        dispatchRules = RulesCodec.decodeDispatch(raw)
        rulesEnabled = RulesCodec.rulesEnabledOf(raw)
        smallWindowMode = RulesCodec.smallWindowModeOf(raw)
        customTabs = RulesCodec.customTabsOf(raw)
        gestures = RulesCodec.gesturesOf(raw)
        clickAllowlist = RulesCodec.clickAllowlistOf(raw)
        loggingEnabled = RulesCodec.loggingOf(raw)
        applyLang(raw)
        configSignature = signatureOf(raw)
    }

    internal fun selfDispatchRules(): List<DispatchRule> = dispatchRules

    internal fun selfRulesEnabled(): Boolean = rulesEnabled

    internal fun selfClickAllowFor(pkg: String, rule: DispatchRule): ClickAllowEntry? = clickAllowFor(pkg, rule)

    /**
     * 系统侧点击接管的出口。参数用 [Context] 而不是 Activity：短链后台展开完成时
     * 透明宿主 ClickMenuActivity 往往已经被 finish（用户点了「规则目标」→ 菜单
     * dismiss → finishAfterMenu），补执行只能靠 applicationContext。
     */
    internal fun selfOpenByRule(context: Context, url: String, browserUrl: String, rule: DispatchRule) {
        openByRule(context, url, browserUrl, rule)
    }

    internal fun selfOpenExternal(context: Context, browserUrl: String) {
        openExternal(context, browserUrl)
    }

    internal fun selfLog(msg: String) = i(msg)

    internal fun activeChooserDialog(): Dialog? = activeChooser

    internal fun activePickerDialog(): Dialog? = activePicker

    /** 系统侧菜单用：把 system_server 记下的手指落点当成「刚发生的触摸」，菜单窗口就能跟着它弹出。 */
    internal fun setSelfTouch(x: Int, y: Int) {
        touchX = x
        touchY = y
        touchAt = SystemClock.uptimeMillis()
    }

    /**
     * 系统侧菜单（ClickMenuActivity）里刚点过「其他浏览器」的时间。
     *
     * 选择器挂在同一个透明 Activity 上、而且要等菜单淡出后才创建（CHOOSER_FADE_MS + 40ms），
     * 菜单 dismiss 后的收尾据此判断要不要等它，别提前把 Activity finish 掉。
     */
    @Volatile private var selfPickerRequestedAt = 0L

    internal fun selfPickerRequestedRecently(): Boolean =
        selfPickerRequestedAt > 0L && SystemClock.uptimeMillis() - selfPickerRequestedAt < 2000L

    /**
     * 清掉「刚点过其他浏览器」的痕迹。
     *
     * 它是进程级的静态时间戳，跨菜单共用：上一次点过「其他」→ 取消后 2 秒内又点了
     * 一条链接，新菜单点「复制」时 [selfPickerRequestedRecently] 还是 true，
     * 透明宿主 ClickMenuActivity 就被误判成「选择器还没收尾」而多留 3 秒（透明窗口全屏拦触摸，
     * 屏幕像卡死）。每次新菜单开始、以及选择器关闭时都要清。
     */
    internal fun clearSelfPickerRequested() {
        selfPickerRequestedAt = 0L
    }

    /** 规则直跳。被白名单直接放行和胶囊点右半边走的是同一条出口。 */
    private fun ruleJump(activity: Activity, url: String, browserUrl: String, rule: DispatchRule) {
        openByRule(activity, url, browserUrl, rule)
    }

    /**
     * 「应用内打开」的唯一实现：WebView 通道放行这次加载，Activity 通道重放原 Intent。
     *
     * 抽出来是因为两处要用：胶囊里点「应用内打开」，和白名单记住「应用内打开」之后
     * 不再弹胶囊的那一跳。重放前必须登记 [replayAllow]，否则宿主开着「应用内浏览器」
     * 时会再走一次 WebView 通道、二次拦截（黑屏 + 弹胶囊）。
     */
    private fun openInsideDirect(
        activity: Activity,
        origin: Intent,
        browserUrl: String,
        /** WebView 通道专用：放行这次被吞掉的加载，而不是重开那个空 Intent。 */
        openInside: (() -> Unit)?,
    ) {
        if (openInside != null) {
            runCatching { openInside() }.onFailure { XLog.w("open inside web failed", it) }
            return
        }
        runCatching {
            val again = Intent(origin).putExtra(Constants.EXTRA_GUARD, true)
            // 宿主给的常常是自家中转页（酷安 coolapk.com/link?url=…、贴吧 checkurl）：
            // 拦截时已经解包出真实地址，重放也得换成它，否则只会停在提示页或跳转页上。
            val originData = origin.dataString
            if (!originData.isNullOrBlank() && originData != browserUrl) {
                runCatching { again.data = Uri.parse(browserUrl) }
            }
            val keys = LinkedHashSet<String>()
            UrlUtil.normalize(browserUrl)?.let { keys.add(it) }
            originData?.let { UrlUtil.normalize(it)?.let { k -> keys.add(k) } }
            if (keys.isNotEmpty()) {
                synchronized(containerLock) {
                    val now = SystemClock.elapsedRealtime()
                    replayAllow.entries.removeAll { now - it.value > REPLAY_ALLOW_MS }
                    keys.forEach { replayAllow[it] = now }
                }
                d("replay-allow key=$keys")
            }
            activity.startActivity(again)
        }.onFailure { XLog.w("reopen inside failed", it) }
    }

    /**
     * resolve302 短链分两类，弹胶囊的时机必须区别对待：
     * - 目标待定型（extract 为空，如淘宝短链 m.tb.cn → 淘宝或闲鱼）：必须展开完才知道去哪个 App，
     *   否则会先显示淘宝图标再跳闲鱼，并在 QQ 里误触发宿主确认。保持「先展开后弹」。
     * - 目标确定型（extract 非空，如汽水音乐/喜马拉雅/皮皮虾，展开只为取 track_id 等参数）：
     *   目标 App 从短链域名就已经定了，展开不会换 target（rematch 即便命中同 target 的兄弟规则，
     *   图标也还是那一个）。可以「先弹胶囊、后台只补深链参数」，用户不必干等网络那一下。
     */
    private fun isTargetFixedShortcut(rule: DispatchRule): Boolean = rule.extract.isNotBlank()

    /**
     * 目标确定型短链的「先弹胶囊、后台补参数」入口。
     *
     * deliver 在非主线程会 runOnUiThread 并返回 null——那样刷新句柄就丢了，展开完成后
     * onUnrefreshed 再 deliver 一次会弹出第二颗胶囊。所以这里自己保证在 UI 线程调用，
     * 拿到真实句柄再交给 expandInBackground 就地刷新。
     */
    private fun deliverThenExpand(
        activity: Activity,
        app: TargetApp,
        intent: Intent,
        openUrl: String,
        hit: DispatchRule,
        openInside: (() -> Unit)?,
    ) {
        val start: () -> Unit = {
            val initialUrl = UrlUtil.expandDispatch(openUrl, hit).ifBlank { openUrl }
            val refresh = deliver(activity, app, intent, initialUrl, openUrl, hit, openInside = openInside)
            expandInBackground(activity, openUrl, hit, refresh) { rule, resolved, expanded ->
                deliver(activity, app, intent, resolved, expanded, rule, openInside = openInside)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) start() else activity.runOnUiThread(start)
    }

    /**
     * 短链后台展开：展开 → 重新匹配 → 回填缓存 → 回主线程刷新已经弹出的胶囊。
     *
     * [refresh] 是 [showChooser] / [deliver] 返回的句柄。它非空说明胶囊已经在屏幕上，
     * 这里只就地换右半边的图标和跳转目标，绝不再弹第二颗——那正是以前
     * 「先弹淘宝、过一会又弹闲鱼」的来源。
     */
    private fun expandInBackground(
        activity: Activity,
        openUrl: String,
        hit: DispatchRule,
        refresh: ((DispatchRule?, String) -> Unit)?,
        onUnrefreshed: (rule: DispatchRule, url: String, browserUrl: String) -> Unit,
    ) {
        Thread {
            val expanded = runCatching { UrlUtil.followRedirects(openUrl) }.getOrDefault(openUrl)
            if (expanded == openUrl) {
                // 展开失败（超时 / 页面里没有跳转脚本）：按初始规则回退，避免吞掉用户点击。
                i("302 miss $openUrl fallback=${hit.name}")
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) {
                        openExternalDetached(activity, openUrl)
                    } else {
                        val fallbackUrl = UrlUtil.expandDispatch(openUrl, hit).ifBlank { openUrl }
                        if (refresh != null) refresh(hit, fallbackUrl)
                        else onUnrefreshed(hit, fallbackUrl, openUrl)
                    }
                }
                return@Thread
            }
            RedirectCache.put(openUrl, expanded)
            val rule = rematchDispatch(expanded, hit)
            val resolved = UrlUtil.expandDispatch(expanded, rule).ifBlank { expanded }
            i("302 $openUrl -> $expanded rule=${rule.name} switched=${rule !== hit}")
            activity.runOnUiThread {
                when {
                    // 宿主 Activity 已销毁时仍然优先走 refresh：补点「规则目标」靠的是
                    // refreshCapsule 里的 detached 路径，它能开目标 App；而 openExternalDetached
                    // 只会开浏览器，用户点了「规则目标」却看到浏览器，等于吞掉这次点击。
                    refresh != null -> refresh(rule, resolved)
                    activity.isFinishing || activity.isDestroyed -> openExternalDetached(activity, expanded)
                    else -> onUnrefreshed(rule, resolved, expanded)
                }
            }
        }.start()
    }

    /**
     * 展开后重新匹配：短链本身看不出目标（m.tb.cn 既可能是淘宝商品，也可能是闲鱼分享），
     * 必须拿**展开后的真实地址**去匹配。以前是拿旧规则套出来的模板结果去匹配，
     * 命中闲鱼规则时地址已经是 taobao://…h5Url=<编码后的闲鱼地址>，提取正则再也匹配不上。
     *
     * 只有标了 redistribute 的规则才允许换目标，普通规则不会被别的条目抢走。
     */
    private fun rematchDispatch(expanded: String, hit: DispatchRule): DispatchRule {
        if (!hit.redistribute || !rulesEnabled) return hit
        val other = UrlUtil.matchDispatch(expanded, dispatchRules, DispatchRule.FROM_CLICK)
        return if (other != null && other !== hit) other else hit
    }

    /**
     * 按规则把链接交给目标应用。
     *
     * 失败一律回退浏览器：目标没装、目标不收这条链接（没做 App Links 验证）、
     * 启动入口被系统拒绝，这几种情况用户看到的都应该是「浏览器打开了网页」，
     * 而不是点了没反应。
     */
    private fun openByRule(
        context: Context,
        url: String,
        /** 原始网页地址：所有「退回浏览器」的兜底都用它，url 可能已经是浏览器打不开的 scheme。 */
        browserUrl: String,
        rule: DispatchRule,
    ) {
        try {
        val pkg = rule.target
        runCatching {
            if (pkg.isBlank() || !isPackageInstalled(context, pkg)) {
                i("target missing: $pkg -> browser")
                openExternal(context, browserUrl)
                return
            }

            val intent = when (rule.action) {
                DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                    setPackage(pkg)
                }

                DispatchRule.OPEN_SCHEME -> {
                    val raw = UrlUtil.expandDispatch(url, rule).ifBlank { url }
                    Intent.parseUri(raw, Intent.URI_INTENT_SCHEME).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        // 交给目标应用，别让系统挑；http(s) 深链（得物那类）还要求 BROWSABLE
                        setPackage(pkg)
                        if (raw.startsWith("http", true)) {
                            addCategory(Intent.CATEGORY_BROWSABLE)
                        }
                        putExtra(Constants.EXTRA_GUARD, true)
                    }
                }

                DispatchRule.OPEN_COPY -> {
                    copyToClipboard(context, url)
                    context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(Constants.EXTRA_GUARD, true)
                    }
                }

                else -> Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Constants.EXTRA_GUARD, true)
                    if (rule.activity.isNotBlank()) {
                        component = android.content.ComponentName(pkg, rule.activity)
                    } else {
                        setPackage(pkg)
                    }
                }
            }

            if (intent == null) {
                i("no launch intent for $pkg -> browser")
                openExternal(context, browserUrl)
                return
            }

            val small = SmallWindow.bundle(context, smallWindowMode.forClick, pkg)
            // 给 system_server 侧认领：同包已有小窗就复用（adopt），新建的做几何看护。
            if (small != null) intent.putExtra(Constants.EXTRA_FREEFORM, true)
            i("dispatch action=${rule.action} pkg=$pkg url=$url small=${small != null}")
            // 先走 ATM 直调：QQ 把 Instrumentation 换成了自己的实现（execStartActivity 里做
            // 「即将离开QQ」确认），只有绕开它才不会弹框。
            var started = startExternalDirect(context, intent, small)
            if (!started && small != null) {
                // ATM 不认时退回 Application context：小窗尺寸仍然对，但 QQ 会拦一道确认框
                started = runCatching {
                    // 必须走 applicationContext：Activity.startActivity 仍会被 QQ 的
                    // Instrumentation 拦出「即将离开 QQ」确认框，app ctx 才绕得开。
                    val ctx: Context = context.applicationContext ?: context
                    ctx.startActivity(intent, small)
                    true
                }.onFailure { XLog.w("small window via app ctx failed", it) }.getOrDefault(false)
                i("small window via app ctx: $started")
            }
            if (!started) {
                // 直连失败时先走宿主自己的 startActivity（可能被 QQ 的确认框拦一下，但至少能起来）
                started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
            }
            if (!started) {
                i("dispatch blocked by host -> browser")
                openExternal(context, browserUrl)
            }
        }.onFailure {
            // ActivityNotFoundException / SecurityException 都走这里，退回浏览器保证有反应
            i("dispatch failed: ${it.javaClass.simpleName} -> browser")
            runCatching { openExternal(context, browserUrl) }
        }
        } finally {
            // 目标应用/浏览器已经起来，临时网页容器收掉（WebView 通道拦截时才有值）
            if (context is Activity) closeContainer(context)
        }
    }

    private fun isPackageInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /**
     * 系统侧点击接管时「复制」写的剪贴板来源。
     *
     * 菜单跑在 ExLink 自己的进程里，system_server 那个剪贴板 hook 看到 uid 是我们自己
     * 就跳过（防循环），所以那样复制完不会弹复制气泡。由 [SystemClickMenu] 把发起方
     * 包名填进来，复制后主动走一次 offer，气泡/黑名单/通知的行为就与旧版宿主进程里
     * 的「复制」一致。
     */
    @Volatile
    internal var selfCopySource: String? = null

    private fun copyToClipboard(context: Context, text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            // 标记成「自己写的」：不然 OPEN_COPY 写进去的链接会被复制链路再抓一次，弹第二次气泡
            CopyDirectHook.selfWrite {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("link", text))
            }
        }
        if (context.packageName == Constants.SELF_PACKAGE && text.isNotBlank()) {
            // 系统侧菜单（ExLink 进程）里复制的：自己补一次「剪贴板变了」上报
            runCatching {
                val src = selfCopySource
                Thread {
                    runCatching {
                        val extras = Bundle().apply {
                            putString("text", text)
                            if (src != null) {
                                putString("source", src)
                                putStringArray("sources", arrayOf(src))
                            }
                        }
                        context.contentResolver.call(
                            Uri.parse("content://${Constants.CHOOSER_POS_AUTHORITY}/offer"),
                            "offer",
                            null,
                            extras,
                        )
                    }
                }.start()
            }
        }
    }

    /** 这次 startActivity 是不是由「扫码 / 识别二维码」触发的。 */
    private fun looksLikeScan(caller: String): Boolean {
        val c = caller.lowercase()
        if (SCAN_STACK_HINTS.any { c.contains(it) }) return true
        return runCatching {
            Throwable().stackTrace.any { frame ->
                val n = frame.className.lowercase()
                SCAN_STACK_HINTS.any { n.contains(it) }
            }
        }.getOrDefault(false)
    }

    /**
     * 取值策略：
     * - ExDat：只用 intent.data；
     * - ExAuto：data 优先，取不到时在网页容器里嗅探；
     * - 其它：先按指定 key 取，再退化到 intent.data（部分版本的入口只把链接放在 data 上）。
     */
    private fun extractUrl(rule: LinkRule, intent: Intent, bundle: Bundle?, target: String?): String? {
        return when (rule.extrasKey) {
            Constants.KEY_EX_DAT -> intent.dataString
            Constants.KEY_EX_AUTO -> intent.dataString ?: strictSniff(intent, bundle, target)
            else -> intent.getStringExtra(rule.extrasKey)?.takeIf { it.isNotBlank() }
                ?: bundle?.getString(rule.extrasKey)?.takeIf { it.isNotBlank() }
                ?: intent.dataString
        }
    }

    /**
     * 受限嗅探：只对网页容器生效，取值顺序是
     *   1. 常见链接字段（URL_KEYS）——明确表达「要打开哪个网页」，命中即用；
     *   2. 退回 extras / bundle 里第一个 http 串（QQ 邮箱、贴吧这类会把 URL 塞进别的 key）。
     * 不要求「整份 extras 里只有一个链接」：那个约束会把带附加参数的正常跳转判成不可信，
     * 误拦风险改由「入口 caller + 目标 target」双重条件来兜。
     */
    private fun strictSniff(intent: Intent, bundle: Bundle?, target: String?): String? {
        if (!targetLooksWeb(target)) return null
        for (key in URL_KEYS) {
            UrlUtil.findUrl(intent.getStringExtra(key))?.let { return it }
            UrlUtil.findUrl(bundle?.getString(key))?.let { return it }
        }
        intent.extras?.let { extras ->
            for (key in extras.keySet()) {
                UrlUtil.findUrl(runCatching { extras.get(key)?.toString() }.getOrNull())?.let { return it }
            }
        }
        bundle?.let { b ->
            for (key in b.keySet()) {
                UrlUtil.findUrl(runCatching { b.get(key)?.toString() }.getOrNull())?.let { return it }
            }
        }
        return null
    }

    private fun targetLooksWeb(target: String?): Boolean {
        if (target == null) return false
        val t = target.lowercase()
        return t.contains("webview") || t.contains("browser") || t.contains("webactivity") ||
            t.contains("webcontainer") || t.contains("immerse") || t.contains("hybrid")
    }

    /**
     * 空壳中转页兜底：递归挖 Intent / Bundle 里的所有链接，排除中转域名本身和当前 data，
     * 优先取名字像链接的字段（url / target / link…）。
     *
     * 三层都要进：QQ 邮箱把目标地址塞在 extra 的 `i.arg_safe_check_params` 里，它是
     * **HashMap**（toString 以 `{` 开头），旧实现只递归 Bundle、见到 `{` 就跳过，于是
     * 一律判成空壳中转页放行——邮件里的链接全部变成「不拦截、在邮箱内打开」。
     * 现在 Bundle / Map / 集合 / 数组 / JSON 字符串都展开。
     *
     * 两个坑都是实操踩出来的：
     * - QQ 的 ARK 卡片（邮件提醒、公众号、支付卡）会往 extras 塞 `h5_ark_check_config`
     *   这类 JSON，里面是 `cdn.ark.qq.com/devtools/...` 的脚本地址。取出来就会把用户
     *   点的那封邮件换成一个 js 文件，表现成「点了没反应」；
     * - 所以：键名带 config 的整段不看，静态资源后缀也跳过，长度过大的值不解析。
     * 挖不到就返回 null，让调用方保持原地址（原地址至少是用户点的那条）。
     */
    private fun pickRealUrl(intent: Intent, bundle: Bundle?, relayUrl: String): String? {
        val candidates = ArrayList<Pair<String, String>>() // key -> url
        collectCandidates("", intent.extras, 0, relayUrl, candidates)
        collectCandidates("", bundle, 0, relayUrl, candidates)
        if (candidates.isEmpty()) return null
        val preferred = candidates.firstOrNull { (key, _) ->
            key.substringAfterLast('.').lowercase() in URL_KEYS
        }
        return (preferred ?: candidates.first()).second
    }

    /** 遍历一层 Bundle；键名带 config 的是 ARK 卡片的脚本配置，整段不看。 */
    private fun collectCandidates(
        prefix: String,
        b: Bundle?,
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

    /** 把任意值展开继续找：Bundle / Map / 集合 / 数组 / JSON 对象与数组 / 字符串。 */
    private fun collectValue(
        key: String,
        v: Any?,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (v == null || depth > 5) return
        when (v) {
            is Bundle -> collectCandidates("$key.", v, depth + 1, relayUrl, out)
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

    /** 从一段文本里取候选链接：JSON 先解析再展开，纯文本直接找 http。 */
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

    /** 诊断用：把 extras 里每个字段和值的前 260 个字符打出来（只在空壳中转页这一支调用）。 */
    private fun dumpExtras(intent: Intent, bundle: Bundle?): String {
        val sb = StringBuilder()
        fun put(prefix: String, k: String, v: Any?) {
            if (sb.length > 1400) return
            val text = runCatching { v?.toString() }.getOrNull() ?: return
            if (sb.isNotEmpty()) sb.append(" | ")
            sb.append(prefix).append(k).append('=').append(text.take(260))
        }
        intent.extras?.let { e ->
            for (k in e.keySet()) put("i.", k, runCatching { e.get(k) }.getOrNull())
        }
        bundle?.let { b ->
            for (k in b.keySet()) put("b.", k, runCatching { b.get(k) }.getOrNull())
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    /**
     * 用浏览器打开；[context] 可以是 Activity，也可以是已销毁 Activity 的
     * applicationContext —— 短链后台展开完成时宿主 Activity 常常已经 finish，
     * 补执行必须能在没有 Activity 的情况下工作（见 refreshCapsule 里的补执行分支）。
     */
    private fun openExternal(context: Context, url: String, pkg: String? = null) {
        runCatching {
            val small = SmallWindow.bundle(context, smallWindowMode.forClick, pkg)
            // Custom Tabs 只在没走小窗时用：小窗是用户选的呈现方式，
            // 再叠 Custom Tabs 的顶栏/任务语义只会互相打架，小窗优先。
            // 浏览器不支持时 CustomTabs.intent 返回 null，下面照旧普通打开。
            val tab = if (customTabs && small == null) {
                CustomTabs.intent(context, url, pkg)
            } else {
                null
            }
            if (tab != null) {
                val host = (context as? Activity)
                    ?.takeIf { !it.isFinishing && !it.isDestroyed }
                i("open external customTabs pkg=${tab.`package`} host=${host != null} url=$url")
                // 官方要求 Custom Tab 不要设 NEW_TASK / NEW_DOCUMENT：
                // 设了会另起任务，返回就回不到宿主。宿主 Activity 还在时不设，
                // 先走 ATM 直调绕开 QQ 的「即将离开」确认，失败再用宿主 Activity
                // 自己启动（不能用 applicationContext，那个必须带 NEW_TASK）。
                // 宿主已经没了才补 NEW_TASK，此时 Custom Tabs 只剩界面形态。
                val started = runCatching {
                    if (startExternalDirect(context, tab)) {
                        true
                    } else if (host != null) {
                        host.startActivity(tab)
                        true
                    } else {
                        tab.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        (context.applicationContext ?: context).startActivity(tab)
                        true
                    }
                }.getOrDefault(false)
                if (started) return@runCatching
                XLog.w("open external customTabs failed, fallback plain url=$url")
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Constants.EXTRA_GUARD, true)
                // 指定浏览器（胶囊长按选中的那一项）：setPackage 只影响这一次，不动系统默认。
                if (!pkg.isNullOrBlank()) setPackage(pkg)
            }
            // Application context 不够：QQ 换过 Instrumentation，execStartActivity 里还会弹
            // 「即将离开QQ 打开其他应用」的确认框。这里直接走 Binder 调 ActivityTaskManager。
            if (small != null) view.putExtra(Constants.EXTRA_FREEFORM, true)
            if (!startExternalDirect(context, view, small)) {
                val ctx: Context = context.applicationContext ?: context
                if (small != null) ctx.startActivity(view, small) else ctx.startActivity(view)
            }
        }.onFailure { XLog.w("open external failed", it) }
        // 浏览器已经起来，宿主为这条链接临时开的空白网页容器可以收掉了
        if (context is Activity) closeContainer(context)
    }

    /** 一条「可选浏览器」。[browser] = 声明了 CATEGORY_APP_BROWSER，排前面，不当普通链接处理。 */
    private data class BrowserEntry(val pkg: String, val label: String, val browser: Boolean)

    /**
     * 通过模块自己的 provider 查全量浏览器列表。
     *
     * hook 跑在宿主进程里，`queryIntentActivities` 只返回宿主 `<queries>` 允许的包——
     * 同一个手机，微信里能看到 7 个浏览器，某些 app 里可能只剩默认那一个。
     * provider 在模块进程里查（manifest 声明了 QUERY_ALL_PACKAGES），结果才是全机一致的。
     *
     * 拿不到（模块被冻结、provider 冷启动失败、JSON 坏了、列表为空）时返回 null，
     * 调用方退回进程内查询，不会因为一次 IPC 失败就弹不出列表。
     */
    private fun remoteBrowsers(activity: Activity): List<BrowserEntry>? = runCatching {
        val uri = Uri.parse("content://${Constants.CHOOSER_POS_AUTHORITY}/browsers")
        val bundle = activity.contentResolver.call(uri, "browsers", null, null)
            ?: return@runCatching null
        val json = bundle.getString("json") ?: return@runCatching null
        val array = org.json.JSONArray(json)
        if (array.length() == 0) return@runCatching null
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val pkg = obj.optString("pkg").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BrowserEntry(
                pkg,
                obj.optString("label").ifBlank { pkg },
                obj.optBoolean("browser", false),
            )
        }
    }.getOrNull()

    /** provider 不可用时的兜底：在宿主进程里查，受宿主 `<queries>` 限制，可能不全。 */
    private fun localBrowsers(activity: Activity): List<BrowserEntry> = runCatching {
        val pm = activity.packageManager
        val browserPkgs = runCatching {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(APP_BROWSER_CATEGORY),
                android.content.pm.PackageManager.MATCH_ALL,
            ).mapNotNull { it.activityInfo?.packageName }.toHashSet()
        }.getOrDefault(emptySet())
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        pm.queryIntentActivities(probe, android.content.pm.PackageManager.MATCH_ALL)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.enabled }
            .map { info ->
                val label = runCatching { pm.getApplicationLabel(info).toString() }
                    .getOrDefault(info.packageName)
                // 与模块进程的 BrowserApps 用同一套判定，别用 CATEGORY_APP_BROWSER：
                // 1DM+ 这类下载器声明了那个 category，会被错认成浏览器混进列表。
                val browser = io.github.sol01st.nobrowser.data.BrowserApps.isBrowser(
                    info.packageName,
                    label,
                )
                BrowserEntry(info.packageName, label, browser)
            }
            .sortedWith(compareByDescending<BrowserEntry> { it.browser }.thenBy { it.label.lowercase() })
    }.getOrDefault(emptyList())

    /**
     * 胶囊左半边长按的出口：等胶囊淡出动画走完再弹浏览器列表。
     *
     * 两个 Dialog 同一帧上屏会互相抢焦点（第二个可能拿不到 window token，表现为
     * BadTokenException 或者点一下没反应），所以隔一帧再弹。
     */
    private fun pickBrowser(
        activity: Activity,
        url: String,
        anchor: android.graphics.Rect?,
        originX: Int = -1,
        originY: Int = -1,
    ) {
        if (activity.packageName == Constants.SELF_PACKAGE) {
            selfPickerRequestedAt = SystemClock.uptimeMillis()
        }
        android.os.Handler(Looper.getMainLooper()).postDelayed({
            runCatching { showBrowserPicker(activity, url, anchor, originX, originY) }
                .onFailure {
                    XLog.w("browser picker failed", it)
                    openExternal(activity, url)
                }
        }, CHOOSER_FADE_MS + 40L)
    }

    /** 指定浏览器还在不在：卸载了就当没设置过，退回列表。 */
    private fun isPackageEnabled(activity: Activity, pkg: String): Boolean = runCatching {
        activity.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false)

    /**
     * 分享链接：走系统分享面板。
     *
     * 这里必须用系统的 chooser——分享面板本身就是它，自己画一个既重复又拿不到
     * 各应用自己的分享面板。链接是纯文本，带 EXTRA_GUARD 免得再被我们自己拦一次。
     */
    private fun shareLink(activity: Activity, url: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
                putExtra(Constants.EXTRA_GUARD, true)
            }
            val chooser = Intent.createChooser(send, Str.t("分享链接")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val small = SmallWindow.bundle(activity, smallWindowMode.forClick)
            if (!startExternalDirect(activity, chooser, small)) {
                val ctx: Context = activity.applicationContext ?: activity
                if (small != null) ctx.startActivity(chooser, small) else ctx.startActivity(chooser)
            }
        }.onFailure { XLog.w("share link failed", it) }
        // 宿主为这次点击临时开的空白容器可以收掉了
        closeContainer(activity)
    }

    /**
     * 「这次用哪个浏览器打开」的列表。
     *
     * 第一行固定是系统默认浏览器：能解析出包名就 setPackage 直开，解析不出就按旧行为
     * 起一个不带包名的 ACTION_VIEW（系统会弹自己的选择器）。其余行来自
     * queryIntentActivities，只保留认出来的浏览器，并排除宿主自身（避免「用微信打开」）
     * 与模块自身，按名称排序。
     *
     * 只有一个可选目标时没有选择的意义，直接按旧行为打开，不再多要一次点击。
     */
    private fun showBrowserPicker(
        activity: Activity,
        url: String,
        anchor: android.graphics.Rect?,
        /** 点菜单格子时记下的屏幕坐标；-1 表示没记到（长按触发等），退回 anchor。 */
        originX: Int = -1,
        originY: Int = -1,
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            openExternalDetached(activity, url)
            return
        }
        runCatching {
            val pm = activity.packageManager
            val density = activity.resources.displayMetrics.density
            fun dp(v: Int) = (v * density + 0.5f).toInt()
            val dark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val fill = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
            val stroke = if (dark) 0x28FFFFFF else 0x00000000
            val pressFill = if (dark) 0x1AFFFFFF else 0x0F000000
            val shadowColor = if (dark) 0x78000000 else 0x23000000
            val glyphColor = if (dark) 0xFFF5F5F7.toInt() else 0xFF111114.toInt()
            val subColor = if (dark) 0x99FFFFFF.toInt() else 0x8A000000.toInt()

            val defaultPkg = runCatching { BrowserResolver.resolve(activity, url) }.getOrNull()

            fun labelOf(pkg: String): String {
                chooserLabelCache[pkg]?.let { return it }
                val label = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrNull() ?: pkg
                chooserLabelCache[pkg] = label
                return label
            }

            fun iconOf(pkg: String?): android.graphics.Bitmap? {
                if (pkg == null) return null
                val px = dp(PICKER_ICON_DP)
                val key = px.toString() + "|" + pkg
                chooserIconCache.get(key)?.let { return it }
                val bmp = runCatching {
                    val source = pm.getApplicationIcon(pkg)
                    val bitmap = android.graphics.Bitmap.createBitmap(
                        px,
                        px,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                    val canvas = Canvas(bitmap)
                    source.setBounds(0, 0, px, px)
                    source.draw(canvas)
                    bitmap
                }.getOrNull()
                if (bmp != null) chooserIconCache.put(key, bmp)
                return bmp
            }

            // 优先用模块进程查到的全量列表（不受宿主 <queries> 限制），拿不到再退回进程内查询。
            // 只列认出来是浏览器的：京东 / 天猫 / 微博 / WPS 这些也声明了能打开 http，
            // 拿它们当浏览器用没意义——要把链接交给别的应用时用「分享链接」，覆盖更广。
            val all = remoteBrowsers(activity) ?: localBrowsers(activity)
            // 不截断：浏览器可能装得很多，宁可整列滚动也不要悄悄漏掉后面的
            val others = all.filter {
                it.browser &&
                    it.pkg != activity.packageName &&
                    it.pkg != Constants.SELF_PACKAGE &&
                    it.pkg != defaultPkg
            }

            // 没有第二个可选目标（例如只装了默认浏览器一个）：直接按旧行为打开
            if (others.isEmpty()) {
                i(
                    "browser pick fallback default=${defaultPkg ?: "-"} " +
                        "browsers=${all.count { it.browser }} total=${all.size} url=$url",
                )
                openExternal(activity, url, defaultPkg)
                return@runCatching
            }
            i("browser pick show n=${others.size} default=${defaultPkg ?: "-"}")

            val dialog = Dialog(activity)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            /** 系统侧菜单：窗口模糊是整块窗口矩形，窗口必须 = 卡片本身（不留阴影 padding），
             *  否则模糊会在卡片外多出一圈直角框。 */
            val selfMode = activity.packageName == Constants.SELF_PACKAGE
            val shadowPadDp = if (selfMode) 0 else CHOOSER_SHADOW_DP

            val card = RoundCard(activity).apply {
                fillColor = fill
                strokeColor = stroke
                shadowColorValue = shadowColor
                darkGlass = dark
            }
            if (selfMode) card.setNoShadowPad()
            // 行放在 ScrollView 里：浏览器多的时候不截断，超出卡片高度就滚动
            val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val scroll = android.widget.ScrollView(activity).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(
                    rows,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            card.addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )

            fun rowBackground(): Drawable = android.graphics.drawable.StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    GradientDrawable().apply {
                        cornerRadius = dp(11).toFloat()
                        setColor(pressFill)
                    },
                )
                addState(
                    intArrayOf(),
                    GradientDrawable().apply {
                        cornerRadius = dp(11).toFloat()
                        setColor(0x00000000)
                    },
                )
            }

            fun addRow(pkg: String?, label: String, subtitle: String?, onTap: () -> Unit) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(9), dp(14), dp(9))
                    isClickable = true
                    isFocusable = true
                    background = rowBackground()
                    setOnClickListener { onTap() }
                }
                val iconView = android.widget.ImageView(activity).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                    val bmp = iconOf(pkg)
                    if (bmp != null) setImageBitmap(bmp)
                    else setImageDrawable(BrowserGlyphDrawable(glyphColor))
                }
                row.addView(
                    iconView,
                    LinearLayout.LayoutParams(dp(PICKER_ICON_DP), dp(PICKER_ICON_DP))
                        .apply { rightMargin = dp(10) },
                )
                val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(
                    TextView(activity).apply {
                        text = label
                        textSize = 15f
                        setTextColor(glyphColor)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                )
                if (subtitle != null) {
                    texts.addView(
                        TextView(activity).apply {
                            text = subtitle
                            textSize = 11f
                            setTextColor(subColor)
                            maxLines = 1
                        },
                    )
                }
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                rows.addView(
                    row,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            // 第一行永远是系统默认浏览器：认不出默认包名时文案退成「系统浏览器」，
            // 点击仍然按旧行为走（不带 setPackage，系统自己决定谁接）
            addRow(
                defaultPkg,
                defaultPkg?.let { labelOf(it) } ?: Str.t("系统浏览器"),
                if (defaultPkg != null) Str.t("系统默认") else null,
            ) {
                dialog.dismiss()
                i("browser pick default pkg=${defaultPkg ?: "-"} url=$url")
                openExternal(activity, url, defaultPkg)
            }
            others.forEach { entry ->
                addRow(entry.pkg, entry.label, null) {
                    dialog.dismiss()
                    i("browser pick pkg=${entry.pkg} url=$url")
                    openExternal(activity, url, entry.pkg)
                }
            }

            dialog.setContentView(card)
            dialog.setCanceledOnTouchOutside(true)

            val win = dialog.window ?: return@runCatching
            if (selfMode) {
                // 窗口背景给一个圆角 16dp 的透明 drawable：跨窗口模糊按它的 outline 圆角裁形状
                win.setBackgroundDrawable(roundedWindowBg(16f * activity.resources.displayMetrics.density))
            } else {
                win.setBackgroundDrawableResource(android.R.color.transparent)
            }
            win.setGravity(Gravity.TOP or Gravity.START)
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            applyNoImeSteal(win)
            // 遮罩不一步到位：先 0，等卡片开始动了再一起淡上来，
            // 否则整屏「唰」地暗一下，跟卡片的出现不是一件事，看着发闷。
            win.attributes = win.attributes.apply { dimAmount = 0f }

            val bounds = activity.windowManager.currentWindowMetrics.bounds
            val bars = activity.window?.decorView?.rootWindowInsets
                ?.getInsets(WindowInsets.Type.systemBars())
            val screenW = bounds.width()
            val availH = (bounds.height() - (bars?.top ?: 0) - (bars?.bottom ?: 0)).coerceAtLeast(1)

            // 卡片宽度按内容算：量出最长的一行文字，再加上图标与左右内边距。
            // 以前写死 220dp，浏览器只剩两三个短名字时右边会空掉一大截；
            // 上下限负责兜住两头——太短不至于窄成一条，太长就交给行内的 ellipsize 截断。
            val labelPaint = android.text.TextPaint().apply {
                textSize = 15f * activity.resources.displayMetrics.scaledDensity
            }
            val subPaint = android.text.TextPaint().apply {
                textSize = 11f * activity.resources.displayMetrics.scaledDensity
            }
            val widestText = runCatching {
                var w = labelPaint.measureText(defaultPkg?.let { labelOf(it) } ?: Str.t("系统浏览器"))
                if (defaultPkg != null) w = maxOf(w, subPaint.measureText(Str.t("系统默认")))
                others.forEach { e -> w = maxOf(w, labelPaint.measureText(e.label)) }
                w
            }.getOrDefault(0f)
            // 卡片四边各留了 CHOOSER_SHADOW_DP 的自绘阴影 padding，宽度要一起算上，
            // 否则量出来的宽度里内容区会被阴影吃掉 2×10dp。
            val pickerW = (widestText + dp(PICKER_ROW_LEAD_DP + PICKER_ICON_DP + PICKER_ICON_GAP_DP +
                PICKER_ROW_TAIL_DP) + dp(shadowPadDp) * 2 + dp(6))
                .toInt()
                .coerceIn(
                    dp(PICKER_MIN_WIDTH_DP),
                    minOf(dp(PICKER_MAX_WIDTH_DP), (screenW * 0.82f).toInt()),
                )

            card.measure(
                View.MeasureSpec.makeMeasureSpec(pickerW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            // 浏览器装满一屏时锁高度，交给 ScrollView；否则卡片会被顶到屏幕外
            val maxCardH = (availH * 0.62f).toInt()
            if (card.measuredHeight > maxCardH) {
                val visibleRows = (scroll.measuredHeight - (card.measuredHeight - maxCardH))
                    .coerceAtLeast(dp(60))
                (scroll.layoutParams as LinearLayout.LayoutParams).apply {
                    height = visibleRows
                    scroll.layoutParams = this
                }
                card.measure(
                    View.MeasureSpec.makeMeasureSpec(pickerW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(maxCardH, View.MeasureSpec.EXACTLY),
                )
            }
            win.setLayout(
                card.measuredWidth.coerceAtLeast(1),
                card.measuredHeight.coerceAtLeast(1),
            )

            // Dialog 与胶囊共用同一个坐标原点（状态栏下方），anchor 已经是视觉坐标，
            // 窗口坐标仍然要减掉自绘阴影的 padding
            val shadowPad = dp(shadowPadDp)
            val innerW = (card.measuredWidth - shadowPad * 2).coerceAtLeast(1)
            val innerH = (card.measuredHeight - shadowPad * 2).coerceAtLeast(1)
            val maxX = (screenW - innerW).coerceAtLeast(0)
            val maxY = (availH - innerH).coerceAtLeast(0)
            // 跟手定位：优先用点菜单格子时记下的屏幕坐标（由 pickBrowser 显式传进来，
            // 不经过任何会被 ACTION_CANCEL 清掉的全局状态）。
            // 没记到时才退回胶囊窗口位置 anchor，最后才退回屏幕中部，绝不落到 (0,0)。
            // Dialog 原点在可用区左上（状态栏下方），屏幕坐标要减掉状态栏。
            val hasOrigin = originX >= 0 && originY >= 0
            val rawX = when {
                hasOrigin -> originX
                anchor != null -> (anchor.left + anchor.right) / 2
                else -> bounds.width() / 2
            }
            val rawY = when {
                hasOrigin -> originY
                anchor != null -> (anchor.top + anchor.bottom) / 2
                else -> bounds.height() / 2
            }
            val fingerX = rawX - bounds.left
            val fingerY = rawY - bounds.top - (bars?.top ?: 0)
            // 水平居中于触点，垂直优先在触点上方；上面放不下翻到下方
            var x = fingerX - innerW / 2
            var y = fingerY - innerH - dp(6)
            if (y < 0) y = fingerY + dp(6)
            x = x.coerceIn(0, maxX)
            y = y.coerceIn(0, maxY)

            // 终态窗口坐标（内容区左上要减掉自绘阴影 padding）
            val finalWinX = x - shadowPad
            val finalWinY = y - shadowPad
            val finalWinW = card.measuredWidth.coerceAtLeast(1)
            val finalWinH = card.measuredHeight.coerceAtLeast(1)

            // 展开起点：手指点的那一格（用作 pivot 轴心，窗口位置本身固定为终态）。
            val cellHalf = dp(GRID_CELL_DP / 2)
            val startFx = fingerX
            val startFy = fingerY

            // 尺寸可以先在这里定好（show 前设尺寸有效）；**位置必须在 show 之后再设**，
            // 见下面 dialog.show() 后面那段：Dialog.show() 会把之前设的 x/y 清零。
            win.setLayout(finalWinW, finalWinH)
            win.attributes = win.attributes.apply {
                x = finalWinX
                y = finalWinY
            }

            // 展开观感改在卡片自己身上做：以点击那一格为轴心，缩放 + 淡入。
            // 只动 View 的变换，不碰窗口几何，位置一定按 finalWinX/Y 落。
            runCatching {
                card.pivotX = (startFx - finalWinX).toFloat().coerceIn(0f, finalWinW.toFloat())
                card.pivotY = (startFy - finalWinY).toFloat().coerceIn(0f, finalWinH.toFloat())
            }
            card.scaleX = PICKER_EXPAND_SCALE
            card.scaleY = PICKER_EXPAND_SCALE

            pickerHold.add(activity)
            activePicker = dialog
            dialog.setOnDismissListener {
                if (activePicker === dialog) activePicker = null
                pickerHold.remove(activity)
                i("picker dismissed self=${activity.packageName == Constants.SELF_PACKAGE}")
                // 系统侧菜单的透明宿主（ClickMenuActivity）：选择器就是它最后的内容，
                // 列表关掉（选了浏览器 / 点空白）之后由这里收掉，不再靠菜单 dismiss 的轮询。
                if (activity.packageName == Constants.SELF_PACKAGE) {
                    // 选择器已经收尾，把「刚点过其他浏览器」的标记清掉，免得影响下一次菜单的收尾判断
                    clearSelfPickerRequested()
                    activity.window?.decorView?.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            i("finish after picker dismiss")
                            runCatching { activity.finish() }
                        }
                    }, 60L)
                }
                // 与胶囊一致的收尾：列表被取消（点空白 / 返回键）时，宿主为这次点击开的
                // 空白容器还是空的，得关掉，否则白白停在「加载中…」的白页上
                activity.window?.decorView?.postDelayed({
                    val stillTracked = synchronized(containerLock) {
                        containersToClose.containsKey(activity)
                    }
                    if (stillTracked && !activity.isFinishing && !activity.isDestroyed) {
                        i("close after picker dismiss ${activity.javaClass.name}")
                        closeContainer(activity)
                    }
                }, DISMISS_RESTORE_DELAY_MS)
            }
            // 内容先藏起来：窗口从格子尺寸插值到列表尺寸期间，行会被挤压变形，
            // 只让圆角卡片本身参与形变，落定后再把行内容淡进来。
            scroll.alpha = 0f
            card.alpha = 0f
            dialog.show()
            // **show 之后再定位**：Dialog.show() 会把 show 之前设的 x/y 清零
            // （实测 want=702,252 但 show 后 attributes 立刻变成 0,0，窗口落在屏幕左上角）。
            // 这时 WindowManager 已经 attach，改 attributes 才会真正生效。
            // 卡片此刻 alpha=0、窗口透明，挪位置不会被看到，不会闪。
            val win3 = dialog.window
            if (win3 != null) {
                runCatching {
                    val lp = win3.attributes
                    lp.width = finalWinW
                    lp.height = finalWinH
                    lp.gravity = Gravity.TOP or Gravity.START
                    lp.x = finalWinX
                    lp.y = finalWinY
                    win3.attributes = lp
                }.onFailure { XLog.w("picker place failed", it) }
            }
            i("picker shown follow tap=$rawX,$rawY -> win=$finalWinX,$finalWinY ${finalWinW}x${finalWinH} hasOrigin=$hasOrigin")
            var pickerEnterBlur = 0
            card.post {
                // 先录毛玻璃，再启动放大淡入动画。
                // captureBackdrop 用 getLocationOnScreen 按布局坐标采样宿主背景，与卡片自身
                // 的 alpha／scale 无关，但必须在 scale=1 时读位置，所以先还原缩放再录。
                // 若等动画结束才录，整个过程卡片是纯色底（白），落定瞬间才变玻璃，会闪一块白。
                runCatching {
                    card.scaleX = 1f
                    card.scaleY = 1f
                    CapsuleGlass.setup(
                        density = card.resources.displayMetrics.density,
                        dark = dark,
                    )
                    var pickerBlurPx = 0
                    if (activity.packageName == Constants.SELF_PACKAGE) {
                        // 系统侧菜单里打开的选择器：同上，宿主窗口录不到，改用系统窗口模糊。
                        // 半径先置 0，下面跟卡片展开一起淡入（否则先闪一块满尺寸的模糊矩形）。
                        val px = CapsuleGlass.blurRadiusPx(card.resources.displayMetrics.density)
                        val ok = win3 != null &&
                            runCatching { activity.windowManager.isCrossWindowBlurEnabled() }.getOrDefault(false) &&
                            runCatching { win3.setBackgroundBlurRadius(0); true }.getOrDefault(false)
                        XLog.i(
                            "picker glass self-mode blurBehind=$ok px=$px " +
                                "translucent=${windowTranslucent(win3)}",
                        )
                        if (ok) {
                            pickerBlurPx = px
                            card.blurBehind = true
                            // 首帧（post 之前）按「纯色底」画过一遍；ViewPropertyAnimator 只动
                            // RenderNode 的 alpha/scale、不会再触发 onDraw，必须显式重画一次
                            card.invalidate()
                        }
                    } else {
                        activity.window?.decorView?.let { host -> card.captureBackdrop(host) }
                    }
                    pickerEnterBlur = pickerBlurPx
                }.onFailure { XLog.w("picker glass setup failed", it) }
                if (!card.glassReady) i("picker glass not ready, fallback to solid card")

                // 录完玻璃再回到起始缩放，启动展开动画：全程都是毛玻璃，不会有纯白过程。
                card.scaleX = PICKER_EXPAND_SCALE
                card.scaleY = PICKER_EXPAND_SCALE
                card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(PICKER_EXPAND_MS)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
                if (pickerEnterBlur > 0 && win3 != null) {
                    ValueAnimator.ofFloat(0f, pickerEnterBlur.toFloat()).apply {
                        duration = PICKER_EXPAND_MS
                        interpolator = DecelerateInterpolator(1.5f)
                        addUpdateListener { anim ->
                            if (!dialog.isShowing) return@addUpdateListener
                            runCatching {
                                win3.setBackgroundBlurRadius((anim.animatedValue as Float).toInt())
                            }
                        }
                        start()
                    }
                }
                scroll.animate().alpha(1f).setDuration(PICKER_CONTENT_FADE_MS).start()
                // 不暗化背景（用户要求）：dimAmount 保持 0，菜单之外的画面维持原亮度
            }
        }.onFailure {
            pickerHold.remove(activity)
            XLog.w("show browser picker failed", it)
            openExternal(activity, url)
        }
    }

    /**
     * 菜单和浏览器列表都是独立 Dialog 窗口：一 show 就成了 focused window，
     * 输入法在那个窗口里找不到输入框，顺手把键盘收掉 —— 键盘弹着的时候点链接，
     * 表现就是键盘先缩回去、菜单再弹出来，中间闪一下。
     *
     * [WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM] 让这个窗口不抢输入法焦点
     * （IME 继续挂在宿主页面上），[WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED]
     * 再保证弹出时不主动改动键盘状态，菜单就直接叠在键盘上方出现。
     *
     * 必须在 dialog.show() 之前调用；自带窗口的模糊/圆角不受影响，菜单里也没有输入框。
     */
    private fun applyNoImeSteal(win: Window) {
        runCatching {
            win.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            win.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
            )
        }.onFailure { XLog.w("apply no-ime-steal failed", it) }
    }

    /**
     * 宿主 Activity 已经结束时的兜底：拿 application context 直接把链接交给浏览器。
     *
     * 这时候走不了 [startExternalDirect]（要宿主 Activity 的 AppThread），也没有宿主的
     * Instrumentation 可绕，只能按最普通的方式起一次 ACTION_VIEW。失败也无所谓——
     * 至少不是静默什么都没发生。
     */
    private fun openExternalDetached(context: Context, url: String) {
        runCatching {
            // 宿主 Activity 已经没了，NEW_TASK 躲不掉：Custom Tabs 在这里
            // 只剩界面形态（无地址栏），返回落点和普通打开一致。
            val tab = if (customTabs) CustomTabs.intent(context, url) else null
            val view = (tab ?: Intent(Intent.ACTION_VIEW, Uri.parse(url))).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Constants.EXTRA_GUARD, true)
            }
            context.applicationContext.startActivity(view)
            i("open detached (activity gone) customTabs=${tab != null} url=$url")
        }.onFailure { XLog.w("open external (detached) failed", it) }
    }

    /**
     * 直接用 Binder 调 ActivityTaskManager.startActivity 启动外部应用。
     *
     * QQ 把 Instrumentation 换成了自己的实现（execStartActivity 里做「即将离开QQ」确认），
     * 所以 Activity / Application context 的 startActivity 都会被它拦一道；只有绕过
     * 应用层的 Instrumentation、直接走系统服务才能不弹框。
     */
    private fun startExternalDirect(context: Context, intent: Intent, options: Bundle? = null): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        // 跑在 ExLink 自己进程里（system-only 的透明菜单宿主）：普通 app 进程受 hidden API
        // 限制，ActivityTaskManager.getService 反射必抛 NoSuchMethodException，直连没有意义，
        // 还会每次在日志里留一条 [W]。直接交回调用方走普通 startActivity。
        if (context.packageName == Constants.SELF_PACKAGE) return false
        return runCatching {
            // 宿主进程里非 SDK 接口默认受 hidden API 限制，先尝试解除
            runCatching {
                val vm = Class.forName("dalvik.system.VMRuntime").getMethod("getRuntime").invoke(null)
                vm?.javaClass?.getMethod("setHiddenApiExemptions", Array<String>::class.java)
                    ?.invoke(vm, arrayOf("Landroid/app/", "Landroid/os/", "Landroid/content/"))
            }
            val atm = Class.forName("android.app.ActivityTaskManager")
            val service = atm.getMethod("getService").invoke(null) ?: return false
            val atClass = Class.forName("android.app.ActivityThread")
            val appThread = atClass.getDeclaredField("mAppThread").apply { isAccessible = true }
                .get(atClass.getMethod("currentActivityThread").invoke(null))
            val method = service.javaClass.methods
                .filter { it.name == "startActivity" && it.parameterTypes.size >= 10 }
                .maxByOrNull { it.parameterTypes.size } ?: return false
            val types = method.parameterTypes
            val intentIdx = types.indexOfFirst { it == Intent::class.java }
            val callingPkgIdx = types.indexOfFirst { it == String::class.java }
            var intSeen = 0
            val args = types.mapIndexed { index, t ->
                when {
                    t.name == "android.app.IApplicationThread" -> appThread
                    t == Intent::class.java -> intent
                    t == String::class.java -> when (index) {
                        callingPkgIdx -> context.packageName
                        // intent 后面紧邻的那个 String 是 resolvedType。
                        // ACTION_VIEW 有 data，留空也能解析；但 ACTION_SEND 只有 type、
                        // 没有 data，resolvedType 再留空系统就找不到目标，表现是「点了没反应」。
                        intentIdx + 1 -> intent.type
                        else -> null
                    }
                    // 第一个 int 是 requestCode，第二个是 flags
                    t == Int::class.javaPrimitiveType -> if (intSeen++ == 1) intent.flags else 0
                    t == Long::class.javaPrimitiveType -> 0L
                    t == Boolean::class.javaPrimitiveType -> false
                    // ActivityOptions 的 bundle：小窗几何靠它带进去
                    t == Bundle::class.java -> options
                    else -> null
                }
            }.toTypedArray()
            method.invoke(service, *args)
            XLog.i("start external via ATM: ${intent.data} window=${options != null}")
            true
        }.onFailure { XLog.w("ATM start failed, fallback to context", it) }.getOrDefault(false)
    }
    /** 一次都没记过落点时的默认值：可用区域中部偏下，单手拇指的自然位置。 */
    private val DEFAULT_CHOOSER_RATIO = 0.5f to 0.62f

    /** 阴影留白：阴影在这个范围内自绘，窗口尺寸 = 胶囊尺寸 + 2 × 留白。 */
    private const val CHOOSER_SHADOW_DP = 10

    /** 跟随点击时，手指坐标的有效期：超过这个时间就认为不是刚才那一下，退回记住的位置。 */
    private const val TOUCH_FRESH_MS = 2000L

    /** 跟随点击时，胶囊与手指之间留的间距。 */
    private const val FOLLOW_GAP_DP = 5

    /** 胶囊离可用区上下沿至少留这么多，贴着屏幕边弹出看着像卡住了。 */
    private const val FOLLOW_EDGE_MARGIN_DP = 18

    /**
     * 手指落在可用区这个比例之下时优先向上弹。
     *
     * 0.55 而不是 0.5：拇指自然停留的位置略偏下，取中点会让一半的日常点击都往上翻，
     * 反而失去「默认下方」的意义。0.55 时只有明显靠下的点击才翻。
     */
    private const val FOLLOW_LOWER_PREFER_ABOVE = 0.55f

    /** 手指移动超过这个距离就取消长按判定（防止按住时手抖触发长按）。 */
    private const val CHOOSER_SLOP_DP = 10

    /** 按住不动多久触发长按功能（左＝系统浏览器，右＝复制链接）。 */
    private const val CHOOSER_LONG_PRESS_MS = 250L
    /** 胶囊出现/消失的淡入淡出时长。 */
    private const val CHOOSER_FADE_MS = 160L
    /** 菜单入场：以点击点为轴心从 0.86 长大，时长与起始缩放。退出仍走 CHOOSER_FADE_MS。 */
    private const val CHOOSER_ENTER_MS = 220L
    private const val CHOOSER_ENTER_SCALE = 0.86f

    /** 胶囊被取消（点外面/返回键）后多久检查容器是否还藏着，过了就放回来。 */
    private const val DISMISS_RESTORE_DELAY_MS = 350L

    /** 允许拖出屏幕的水平余量。 */
    private const val CHOOSER_OVERSCROLL_DP = 16

    /** 图标显示尺寸。 */
    private const val CHOOSER_ICON_DP = 28

    /**
     * 网格勾选框选中时的填充色。
     *
     * HyperOS 蓝 #3482FF：跟系统多选圈同一支，比 iOS 蓝 #007AFF 更贴近这台设备的观感。
     * 只用于勾选框填充，别处（复制/分享/其他那几个符号）仍然单色。
     */
    private const val GRID_ACCENT_BLUE = 0xFF3482FF.toInt()

    /**
     * 网格每格的宽度。
     *
     * 66dp × 4 = 264dp，加上卡片两侧阴影留白共 284dp（420dp 屏的 68%）。
     * 早前 96dp 时四颗图标之间空得发慌、72dp 时仍然偏松，66dp 配上 28dp 的
     * 图标（占比 42%）就紧凑了；「应用内」这种三字 11sp 也刚好放得下。
     */
    private const val GRID_CELL_DP = 66

    /** 经典胶囊右侧那颗勾选圆的内容区直径。只是个开关，不该跟胶囊等高。 */
    private const val CLASSIC_DOT_DP = 18

    /** 勾选圆嵌进经典胶囊中间时额外加的直径（视觉 22dp，跟两边 28dp 的图标成比例）。 */
    private const val CLASSIC_DOT_IN_EXTRA_DP = 4

    /** 经典胶囊的内容高（图标 28 + 上下各 7）：嵌在中间的圆的点击热区按这个高度撑满。 */
    private const val CLASSIC_CAPSULE_HEIGHT_DP = 42

    /** 勾选圆的点击热区边长。视觉 18dp 太小按不准，热区撑到 44dp 但只向右、下、上扩。 */
    private const val CLASSIC_DOT_TOUCH_DP = 44

    /** 浏览器选择列表的卡片宽度、图标尺寸与最多显示条数（超出滚动）。 */
    /**
     * 列表卡片宽度按最长一行文字算出来，再夹在这个区间里。
     * 下限压到 160dp：只剩两三个短名字（如「Via」「Chrome」）时，
     * 200dp 依然会在右边空出一条，160dp 刚好够 图标 + 名字 + 呼吸位。
     */
    private const val PICKER_MIN_WIDTH_DP = 160
    private const val PICKER_MAX_WIDTH_DP = 300
    /** addRow 里的内边距与图标间距，算宽度时要一起算进去。 */
    private const val PICKER_ROW_LEAD_DP = 12
    private const val PICKER_ICON_GAP_DP = 10
    private const val PICKER_ROW_TAIL_DP = 14
    private const val PICKER_ICON_DP = 24
    /** 浏览器列表：形变时长、内容淡入。 */
    private const val PICKER_EXPAND_MS = 240L
    private const val PICKER_EXPAND_SCALE = 0.90f
    private const val PICKER_CONTENT_FADE_MS = 140L

    /** 系统给「浏览器」这个角色留的分类，比看谁能打开 http 更准。 */
    private const val APP_BROWSER_CATEGORY = "android.intent.category.APP_BROWSER"

    /**
     * 系统默认浏览器的图标。没设默认浏览器时 resolveActivity 会返回系统 ResolverActivity，
     * 那时拿到的图标和真实点击结果对不上，这里直接返回 null 让调用方回退到通用图标。
     */
    private fun defaultBrowserIcon(activity: Activity): Drawable? = runCatching {
        val pkg = BrowserResolver.resolve(activity) ?: return@runCatching null
        activity.packageManager.getApplicationIcon(pkg)
    }.getOrNull()

    /**
     * 横排单胶囊选择框：左段宿主应用图标（= 应用内打开），右段系统默认浏览器图标（= 外部打开）。
     *
     * 阴影不靠 elevation —— 窗口尺寸卡死时 elevation 的阴影会被窗口矩形裁掉，只剩底下一道黑边。
     * 这里的处理：View 自己留 10dp padding，在 onDraw 里用 setShadowLayer 画。
     * 圆角取内部高度的一半，所以不论胶囊多高都是正圆端头。
     */
    internal fun showChooser(
        activity: Activity,
        origin: Intent,
        url: String,
        /** 原始网页地址：右半边「用浏览器打开」只能用它，url 可能已被规则换成 app scheme。 */
        browserUrl: String,
        destination: DispatchRule? = null,
        /** WebView 通道专用：左半边「应用内打开」= 放行这次加载，而不是重开那个空 Intent。 */
        openInside: (() -> Unit)? = null,
        /**
         * 勾了勾选框又点了某一格时回调：(命中的规则, 记住的打开方式)。
         *
         * 打开方式只可能是 [ClickAllowEntry.ACTION_RULE] / [ClickAllowEntry.ACTION_INSIDE]；
         * 复制、分享、其他浏览器这三格不看这个回调，本来也不记。
         * null = 这次点击没命中规则，没有可记的东西，勾选框整行不显示。
        */
        remember: ((DispatchRule, String) -> Unit)? = null,
        /** 菜单消失（选完 / 点空白 / 返回键）时回调；系统侧点击接管在透明 Activity 里用。 */
        onDismiss: (() -> Unit)? = null,
        /**
         * 宿主应用的包名（「应用内打开」那格显示它的图标）。
         *
         * 默认就是当前 Activity 自己的包名；系统侧点击接管的菜单跑在 ExLink 自己的透明
         * Activity 里，得把发起方（微信/QQ…）的包名传进来，图标才不会显示成 ExLink 自己。
         */
        hostPackage: String? = null,
    ): ((DispatchRule?, String) -> Unit)? {
        if (activity.isFinishing || activity.isDestroyed) {
            // 宿主页面已经没了：胶囊弹不出来，至少把链接交给浏览器，别吞掉
            openExternalDetached(activity, browserUrl)
            return null
        }
        return runCatching {
            val dark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val density = activity.resources.displayMetrics.density
            fun dp(v: Int) = (v * density + 0.5f).toInt()

            val capsuleFill = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
            val capsuleStroke = if (dark) 0x28FFFFFF else 0x00000000
            val pressFill = if (dark) 0x1AFFFFFF else 0x0F000000
            val shadowColor = if (dark) 0x78000000 else 0x23000000
            val glyphColor = if (dark) 0xFFF5F5F7.toInt() else 0xFF111114.toInt()
            // 分隔线：加宽到 2dp，alpha 相应减半，整体看起来和原来的 1dp 差不多
            val dividerColor = if (dark) 0x0FFFFFFF else 0x09000000

            val iconPx = dp(CHOOSER_ICON_DP)

            // 短链（m.tb.cn 这类）先按命中规则弹胶囊、后台再展开：展开完命中更具体的
            // 规则（闲鱼）时就地换图标和跳转目标，不再重弹一颗。下面两个变量就是
            // 右半边唯一的真相来源，刷新句柄只改它们。
            var resolvedUrl = url
            var resolvedDest = destination
            // 目标确定型短链（先弹胶囊、后台展开补参数）：展开完成前 resolvedUrl 还是
            // 短链原址，此时点「规则目标」会因提取不到 {1} 参数而跳不动。这类点击先挂起，
            // 等 refreshCapsule 拿到真实深链再执行（见下方 pendingRuleClick）。
            // 缓存命中时 url 已是展开好的深链（能提取到参数），不挂起——那条路没有 refresh 回调。
            var expandPending = destination?.resolve302 == true &&
                destination.extract.isNotBlank() &&
                UrlUtil.expandDispatch(url, destination).isBlank()
            var pendingRuleClick = false

            // 把任意 Drawable（含 AdaptiveIcon）压成固定尺寸位图，ImageView 用 CENTER 就不会被放大
            fun rasterize(source: Drawable): android.graphics.Bitmap {
                val bmp = android.graphics.Bitmap.createBitmap(
                    iconPx,
                    iconPx,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = Canvas(bmp)
                source.setBounds(0, 0, iconPx, iconPx)
                source.draw(canvas)
                return bmp
            }

            /** 取图标 + 光栅化，命中缓存直接复用。 */
            fun cachedIcon(pkg: String?, loader: () -> android.graphics.drawable.Drawable?): android.graphics.Bitmap? {
                if (pkg == null) return null
                val key = iconPx.toString() + "|" + pkg
                chooserIconCache.get(key)?.let { return it }
                val bmp = runCatching { loader()?.let { rasterize(it) } }.getOrNull()
                if (bmp != null) chooserIconCache.put(key, bmp)
                return bmp
            }

            fun cachedLabel(pkg: String): String? {
                chooserLabelCache[pkg]?.let { return it }
                val label = runCatching {
                    val info = activity.packageManager.getApplicationInfo(pkg, 0)
                    activity.packageManager.getApplicationLabel(info).toString()
                }.getOrNull()
                if (label != null) chooserLabelCache[pkg] = label
                return label
            }

            val hostPkg = hostPackage?.takeIf { it.isNotBlank() } ?: activity.packageName
            val hostIconBmp = cachedIcon(hostPkg) {
                activity.packageManager.getApplicationIcon(hostPkg)
            } ?: cachedIcon(activity.packageName) {
                // 发起方包名取不到图标（已卸载/被隐藏）时退回 ExLink 自己的图标，不留空格
                activity.packageManager.getApplicationIcon(activity.packageName)
            }

            /** 自绘小图标只在需要时压一次位图（其他浏览器 / 其他应用 / 复制 / 分享 / 无动作）。 */
            fun glyphBitmap(drawable: Drawable): android.graphics.Bitmap? =
                runCatching { rasterize(drawable) }.getOrNull()

            // 动作图标是 HyperOS Symbols 的轮廓（见 ActionIconPaths），
            // 只带 24×24 的 path data，运行期用 PathParser 解析成 Path 再按图标尺寸光栅化。
            // 不用位图也不读模块 assets：hook 跑在宿主进程里拿不到自己的资源，
            // 矢量路径反而更小，且任意 dpi 都锐利。
            //
            // 颜色只有两种：
            // · 真实应用图标（目标应用、宿主应用、系统/指定浏览器）保留它本来的彩色——
            //   认得出是哪个 App 才有意义；
            // · 功能图标（其他浏览器、复制、分享、无动作）一律单色，跟文字同色。
            //   早前给它们分了蓝/绿/橙，整排看着像四五个不同品牌凑在一起，
            //   而且和系统里那些功能图标对不上。
            val iconMono = if (dark) 0xFFEDEDED.toInt() else 0xFF1A1A1A.toInt()
            fun vectorIcon(pathData: String, tint: Int): android.graphics.Bitmap? = runCatching {
                val path = PathParser.createPathFromPathData(pathData)
                    ?: return@runCatching null
                val bmp = android.graphics.Bitmap.createBitmap(
                    iconPx,
                    iconPx,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = Canvas(bmp)
                val scale = iconPx / ActionIconPaths.VIEW_SIZE
                canvas.scale(scale, scale)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = tint
                    style = Paint.Style.FILL
                }
                canvas.drawPath(path, paint)
                bmp
            }.getOrNull()

            val browserGlyphBmp = vectorIcon(ActionIconPaths.BROWSER, iconMono)
            val copyGlyphBmp = vectorIcon(ActionIconPaths.COPY, iconMono)
            val shareGlyphBmp = vectorIcon(ActionIconPaths.SHARE, iconMono)
            val noneGlyphBmp = vectorIcon(ActionIconPaths.NONE, iconMono)

            // 默认浏览器图标按「浏览器包名」缓存；拿不到包名（会走系统选择器）时退回通用图形
            val defaultBrowserBmp: android.graphics.Bitmap? = runCatching {
                val browserPkg = BrowserResolver.resolve(activity)
                cachedIcon(browserPkg) { defaultBrowserIcon(activity) }
            }.getOrNull() ?: browserGlyphBmp

            // 「直达规则目标」用的目标图标：命中去向规则时换成目标应用，没命中仍是系统默认浏览器。
            // 目标没装或图标取不到时安静退回浏览器图标，不能让整个胶囊因为一次取图标失败就不弹。
            val initialTargetPkg = destination?.target?.takeIf { it.isNotBlank() }
            var ruleLabel: String = initialTargetPkg?.let { cachedLabel(it) }
                ?: BrowserResolver.resolve(activity)?.let { cachedLabel(it) }
                ?: Str.t("浏览器")
            var ruleIconBmp: android.graphics.Bitmap? = initialTargetPkg?.let { pkg ->
                cachedIcon(pkg) { activity.packageManager.getApplicationIcon(pkg) }
            } ?: defaultBrowserBmp

            val dialog = Dialog(activity)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            /** 网格还是经典。两套设置互不影响，选哪套就只用哪套。 */
            val useGrid = gestures.style == CapsuleStyle.GRID

            /** 系统侧菜单：窗口模糊是整块窗口矩形，窗口必须 = 卡片本身（不留阴影 padding），
             *  否则模糊会在卡片外多出一圈直角框。 */
            val selfMode = activity.packageName == Constants.SELF_PACKAGE
            val shadowPadDp = if (selfMode) 0 else CHOOSER_SHADOW_DP

            /**
             * 勾选状态：经典是右侧那颗圆，网格是底部那行方框。
             * 两种形态共用这一个变量，[performGesture] 里只认它。
             */
            var allowChecked = false

            // ── 经典：左右两半的横排胶囊 + 右侧圆点 ──────────────────────────
            val classicCard = DragCapsule(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                fillColor = capsuleFill
                strokeColor = capsuleStroke
                shadowColorValue = shadowColor
                darkGlass = dark
            }

            /**
             * 胶囊右侧的圆形勾选框（经典形态）。
             *
             * 勾上再点右半边（直达规则目标）＝ 这一跳照常执行，同时记住「这个应用里的
             * 这条规则」；下次再点命中它的链接就直接跳、不再弹胶囊。不勾则只本次跳转。
             * 没命中规则（右半边其实是「浏览器打开」）时没有可记的东西，整个圆不显示。
             */
            val allowCircle = CapsuleToggle(activity).apply {
                fillColor = capsuleFill
                strokeColor = capsuleStroke
                shadowColorValue = shadowColor
                darkGlass = dark
                accentColor = GRID_ACCENT_BLUE
                contentDescription = Str.t("记住此目标打开方式")
                onToggle = { allowChecked = checked }
            }

            // ── 网格：一排四格 + 底部一行勾选 ────────────────────────────────
            val gridCard = GridCapsule(activity).apply {
                orientation = LinearLayout.VERTICAL
                fillColor = capsuleFill
                strokeColor = capsuleStroke
                shadowColorValue = shadowColor
                darkGlass = dark
            }
            if (selfMode) {
                classicCard.setNoShadowPad()
                allowCircle.setNoShadowPad()
                gridCard.setNoShadowPad()
            }

            val gridCheck = GridCheck(activity).apply {
                accentColor = GRID_ACCENT_BLUE
                darkMode = dark
                contentDescription = Str.t("记住此目标打开方式")
                onToggle = { allowChecked = checked }
            }

            /**
             * 网格里真正会画出来的动作：「无动作」整格不占位置。
             *
             * 最少两格由 [GestureConfig.normalizeGrid] 的 MAX_NONE 保证（正常配置下
             * 只会剩 2~4 格）；这里再兜一层，万一读到脏数据也不让它变成一格或空窗。
             */
            val gridVisible: List<GestureAction> = if (useGrid) {
                val shown = gestures.grid.filter { it != GestureAction.NONE }
                if (shown.size >= GestureConfig.MIN_VISIBLE) {
                    shown
                } else {
                    // 兜底：按默认四格顺序补齐到两格
                    (shown + GestureConfig.DEFAULT_GRID.filter {
                        it != GestureAction.NONE && it !in shown
                    }).take(GestureConfig.MIN_VISIBLE)
                }
            } else {
                emptyList()
            }

            /** 实际挂到窗口上的那张卡：网格只有一张，经典是胶囊 + 圆两颗。 */
            val card: CapsuleCard = if (useGrid) gridCard else classicCard

            /**
             * 外层只负责把内容排成一行（经典是胶囊 + 圆，网格只有一张卡）。
             * 每个 CapsuleCard 各有自己的阴影留白与毛玻璃底，所以不能并成一颗，
             * 负边距把两边的留白叠成正常的间隙。
             */
            val bar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            bar.addView(
                card,
                LinearLayout.LayoutParams(
                    // 网格的宽度**必须给确定值**，不能靠 WRAP_CONTENT 推导：
                    // 卡片底部那行勾选用的是 MATCH_PARENT + 文字 weight=1，父容器宽度
                    // 未定时 weight 子 View 会吃掉可用宽度上限（整屏宽），于是卡片被撑满，
                    // 而四格是固定宽度从左排起，右边就空出一大片。
                    // 钉死 = 四格宽 + 两侧阴影留白，内容区刚好装满四格。
                    if (useGrid) {
                        dp(GRID_CELL_DP * gridVisible.size) + dp(shadowPadDp) * 2
                    } else {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    },
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            if (useGrid) {
                // 网格是单张卡片：内容在下面按四个格子装配（需要 visualFor / performGesture）
            } else if (remember == null) {
                allowCircle.visibility = View.GONE
            }

            // ── 进出场动画 ──────────────────────────────────────────────────
            // Dialog 自身的 windowAnimations 在 dismiss() 时经常来不及播（窗口先被移除），
            // 所以进出场都自己用 alpha 动画，退出时等动画结束再真正 dismiss。
            //
            // 不再有「无人理会一会儿自己消失」：胶囊/网格一直留在屏幕上，直到用户点
            // 某一格、点勾选、点空白处或者按返回。早前是 6 秒自动收走，理由是「别挡着
            // 内容」，但那个行为会在用户正犹豫时把按钮抽走，比挡着更烦。
            var leaving = false
            var fadeOut: () -> Unit = {}
            /** 系统侧菜单当前生效的跨窗口模糊半径：入场淡入时更新，退出从这里收到 0。 */
            var curBlurPx = 0f

            /** 背景遮罩跟着一起淡，否则胶囊是渐变的、变暗却是一下子的事。 */
            fun fadeDim(target: Float, durationMs: Long = CHOOSER_FADE_MS) {
                val w = dialog.window ?: return
                val from = runCatching { w.attributes.dimAmount }.getOrDefault(0f)
                if (kotlin.math.abs(from - target) < 0.001f) return
                ValueAnimator.ofFloat(from, target).apply {
                    duration = durationMs
                    addUpdateListener { anim ->
                        val v = anim.animatedValue as Float
                        runCatching { dialog.window?.setDimAmount(v) }
                    }
                    start()
                }
            }


            fadeOut = {
                if (!leaving) {
                    leaving = true
                    card.animate().cancel()
                    bar.animate().cancel()
                    bar.animate()
                        .alpha(0f)
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .setDuration(CHOOSER_FADE_MS)
                        .withEndAction { runCatching { dialog.dismiss() } }
                        .start()
                    fadeDim(0f)
                    if (selfMode) {
                        // 系统侧菜单的毛玻璃是跨窗口模糊（setBackgroundBlurRadius），画在窗口背后，
                        // 不会跟着内容 alpha 淡出：bar 已经透明、窗口还在的那 160ms 里，屏幕上会
                        // 剩一块模糊的圆角矩形再「啪」地消失。blur 半径跟内容一起收到 0。
                        val fromPx = curBlurPx
                        ValueAnimator.ofFloat(fromPx, 0f).apply {
                            duration = CHOOSER_FADE_MS
                            addUpdateListener { anim ->
                                if (dialog.isShowing) {
                                    val v = anim.animatedValue as Float
                                    curBlurPx = v
                                    runCatching {
                                        dialog.window?.setBackgroundBlurRadius(v.toInt())
                                    }
                                }
                            }
                            start()
                        }
                    }
                }
            }

            /**
             * 半边画什么：图标和无障碍文案都跟着这一边手势真正要做的动作走。
             * 换了动作就换图标，不会再挂着宿主图标；指定浏览器卸了也退回通用浏览器图标。
             */
            fun visualFor(action: GestureAction): Pair<android.graphics.Bitmap?, String> = when (action) {
                GestureAction.INSIDE -> hostIconBmp to Str.t("应用内打开")
                GestureAction.SYSTEM -> defaultBrowserBmp to Str.t("系统默认浏览器")
                GestureAction.BROWSER_PICK -> browserGlyphBmp to Str.t("其他浏览器打开")
                GestureAction.BROWSER_FIXED -> {
                    val pkg = gestures.fixedBrowser
                    val bmp = if (pkg.isNotBlank() && isPackageEnabled(activity, pkg)) {
                        cachedIcon(pkg) { activity.packageManager.getApplicationIcon(pkg) }
                    } else {
                        null
                    }
                    if (bmp != null) bmp to (cachedLabel(pkg) ?: Str.t("指定浏览器打开"))
                    else browserGlyphBmp to Str.t("其他浏览器打开")
                }
                GestureAction.RULE -> ruleIconBmp to ruleLabel
                GestureAction.COPY -> copyGlyphBmp to Str.t("复制链接")
                GestureAction.SHARE -> shareGlyphBmp to Str.t("分享链接")
                GestureAction.NONE -> noneGlyphBmp to Str.t("无动作")
            }

            /**
             * 本次胶囊里「最后点的那个控件」的屏幕中心，弹二级列表时当展开起点与落点锚点。
             *
             * 必须是本胶囊的局部状态、并由 pickBrowser 显式带走：以前用类字段 +
             * 「2 秒内有效」的时间戳，菜单 fadeOut 时宿主 Activity 会收到 ACTION_CANCEL，
             * 时间戳被清成 0，200ms 后列表就以为没触点、退回失效的窗口坐标（0,0），
             * 表现就是永远在左上角展开。
             */
            var tapX = -1
            var tapY = -1
            fun captureTap(v: View) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                tapX = loc[0] + v.width / 2
                tapY = loc[1] + v.height / 2
            }

            /** 胶囊的一半：圆角跟着高度走，只保留朝外两侧，按下时铺一层淡色。 */
            fun segmentIcon(
                bitmap: android.graphics.Bitmap?,
                leftSide: Boolean,
                label: String,
                onClick: () -> Unit,
            ): android.widget.ImageView {
                val bg = HalfCapsuleDrawable(leftSide, 0x00000000, pressFill)
                return android.widget.ImageView(activity).apply {
                    setImageBitmap(bitmap)
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                    contentDescription = label
                    background = bg
                    // 高 = 图标 28 + 上下 7×2 = 42dp，与复制气泡（22 + 10×2）等高；
                    // 左右 17dp：每半 17+28+17 = 62dp，整颗可见宽 125dp；上下仍 7dp 保持 42dp 高。
                    // 按下高亮（HalfCapsuleDrawable）内侧本来就是直角、圆角只跟高度走，改宽后自动贴合。
                    setPadding(dp(17), dp(7), dp(17), dp(7))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        captureTap(this)
                        // 长按已经被父容器处理过，这一下不再算点击。
                        // 淡出交给动作自己决定：「无动作」不该把胶囊关掉。
                        if (classicCard.consumeSuppressedClick()) return@setOnClickListener
                        onClick()
                    }
                }
            }

            /** 「应用内打开」：实现见 [openInsideDirect]，这里只是绑定本次的 origin 与 browserUrl。 */
            fun openInsideNow() = openInsideDirect(activity, origin, browserUrl, openInside)

            /**
             * 胶囊在屏幕上的真实位置（屏幕坐标，含状态栏偏移），弹二级列表时当锚点。
             *
             * 以前用 dialog.window.attributes.x/y：那是**窗口坐标**，既不含状态栏偏移，
             * 又在菜单还没布局 / 已经开始淡出时是 0,0。列表拿到 (0,0) 再夹回屏内，
             * 结果就是永远在左上角展开。改从已布局的 bar 直接取屏幕位置，任何时候都准。
             */
            fun anchorRect(): android.graphics.Rect? {
                if (bar.width <= 0 || bar.height <= 0) return null
                val loc = IntArray(2)
                bar.getLocationOnScreen(loc)
                return android.graphics.Rect(loc[0], loc[1], loc[0] + bar.width, loc[1] + bar.height)
            }

            /**
             * 四个手势的动作集中在这里执行。
             *
             * 调用方负责先 fadeOut（「无动作」除外，它什么都不做、胶囊留着）。
             * 所有出口用的都是原始 http 地址 browserUrl：规则换成 app scheme 之后
             * 的地址交给浏览器不认，系统会转给唯一能处理的应用，看起来像又开了目标应用。
             */
            fun performGesture(action: GestureAction) {
                when (action) {
                    GestureAction.NONE -> Unit
                    GestureAction.INSIDE -> {
                        // 「应用内打开」也能被记住：记的是这条链接命中的规则 + inside 这个出口。
                        // 没命中规则时没有身份可记（勾选行此时也不显示）。
                        if (allowChecked && resolvedDest != null) {
                            remember?.invoke(resolvedDest!!, ClickAllowEntry.ACTION_INSIDE)
                        }
                        openInsideNow()
                    }
                    GestureAction.SYSTEM -> openExternal(activity, browserUrl)
                    GestureAction.BROWSER_PICK -> pickBrowser(activity, browserUrl, anchorRect(), tapX, tapY)
                    GestureAction.BROWSER_FIXED -> {
                        // 指定的浏览器卸了就直接退回列表，别让这个手势变成哑的
                        val pkg = gestures.fixedBrowser
                        if (pkg.isNotBlank() && isPackageEnabled(activity, pkg)) {
                            openExternal(activity, browserUrl, pkg)
                        } else {
                            pickBrowser(activity, browserUrl, anchorRect(), tapX, tapY)
                        }
                    }
                    GestureAction.RULE -> {
                        // 目标确定型短链展开完成前，resolvedUrl 还是短链原址（提取不到 {1}），
                        // 这时跳目标 App 会因为 scheme 缺参数而没反应。挂起这次点击，等
                        // refreshCapsule 拿到真实深链再执行。
                        if (expandPending) {
                            pendingRuleClick = true
                            return
                        }
                        // 命中规则跳目标 App，没命中退成系统默认浏览器（老行为）
                        val current = resolvedDest
                        // 勾了才写白名单：记的是这一跳实际用的规则，
                        // 短链刷新后 resolvedDest 已经换成真实那条，不会错记成短链规则。
                        if (current != null && allowChecked) {
                            remember?.invoke(current, ClickAllowEntry.ACTION_RULE)
                        }
                        if (current != null) openByRule(activity, resolvedUrl, browserUrl, current)
                        else openExternal(activity, browserUrl)
                    }
                    GestureAction.COPY -> {
                        // 不再弹「已复制」Toast：复制直达的右侧气泡已经是提示
                        copyToClipboard(activity, browserUrl)
                    }
                    GestureAction.SHARE -> shareLink(activity, browserUrl)
                }
            }

            val (leftIconBmp, leftIconLabel) = visualFor(gestures.leftClick)
            val insideSeg = segmentIcon(leftIconBmp, true, leftIconLabel) {
                fadeOut()
                performGesture(gestures.leftClick)
            }
            val (rightIconBmp, rightIconLabel) = visualFor(gestures.rightClick)
            val externalSeg = segmentIcon(rightIconBmp, false, rightIconLabel) {
                fadeOut()
                performGesture(gestures.rightClick)
            }
            // 分隔线：把胶囊分成左右两半，各自有独立的点击与长按动作
            val divider = View(activity).apply {
                setBackgroundColor(dividerColor)
                contentDescription = Str.t("分隔")
            }

            if (!useGrid) {
                classicCard.addView(
                    insideSeg,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                // 中间：有可记的规则时放「记住此目标打开方式」的勾选圆（嵌在胶囊本体里，
                // 不再单独一颗带灰底的圆贴在外面），取代原来的竖条分隔线；没规则时仍是竖条。
                if (remember != null) {
                    allowCircle.insideCapsule = true
                    allowCircle.setNoShadowPad()
                    classicCard.addView(
                        allowCircle,
                        LinearLayout.LayoutParams(
                            dp(CLASSIC_DOT_DP + CLASSIC_DOT_IN_EXTRA_DP),
                            dp(CLASSIC_DOT_DP + CLASSIC_DOT_IN_EXTRA_DP),
                        ).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            marginStart = dp(1)
                            marginEnd = dp(1)
                        },
                    )
                    classicCard.exemptTouchChild = allowCircle
                } else {
                    classicCard.addView(
                        divider,
                        LinearLayout.LayoutParams(dp(2), dp(24)).apply {
                            gravity = Gravity.CENTER_VERTICAL
                        },
                    )
                }
                classicCard.addView(
                    externalSeg,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            /**
             * 网格四格：图标在上、名字在下。
             *
             * 只有「目标应用」那格用真实彩色图标（否则认不出是哪个 App），
             * 其余全部单色（浅色黑、深色白）——三种彩色图标并排会显得脏，
             * 而且和系统里那些功能图标对不上。
             */
            val gridCells = ArrayList<android.widget.ImageView>(GestureConfig.GRID_SLOTS)
            val gridLabels = ArrayList<android.widget.TextView>(GestureConfig.GRID_SLOTS)

            /** 网格那一行格子的文字色：用户要求「字别置灰」，所以恒为正文色。 */
            val gridTextColor = if (dark) 0xFFEDEDED.toInt() else 0xFF1A1A1A.toInt()

            /**
             * 网格那一行字。别直接用 [visualFor] 的名字：那是给无障碍和经典胶囊用的
             * 完整名（「其他浏览器打开」），塞进 90dp 的格子会被截成省略号。
             */
            fun gridLabelFor(action: GestureAction): String = when (action) {
                GestureAction.RULE -> ruleLabel
                GestureAction.SYSTEM ->
                    BrowserResolver.resolve(activity)?.let { cachedLabel(it) }
                        ?: Str.t(action.shortLabel)
                GestureAction.BROWSER_FIXED -> {
                    val pkg = gestures.fixedBrowser
                    if (pkg.isNotBlank() && isPackageEnabled(activity, pkg)) {
                        cachedLabel(pkg) ?: Str.t(action.shortLabel)
                    } else {
                        Str.t(action.shortLabel)
                    }
                }
                else -> Str.t(action.shortLabel)
            }

            fun buildGridCells() {
                gridCard.cellRow.removeAllViews()
                gridCells.clear()
                gridLabels.clear()
                gridVisible.forEach { action ->
                    // gridVisible 里不会有「无动作」，所以格子一律可点
                    val (bmp, fullLabel) = visualFor(action)
                    val label = gridLabelFor(action)
                    val cell = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(dp(2), dp(10), dp(2), dp(8))
                        isClickable = true
                        setOnClickListener {
                            captureTap(this)
                            fadeOut()
                            performGesture(action)
                        }
                    }
                    val icon = android.widget.ImageView(activity).apply {
                        setImageBitmap(bmp)
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        contentDescription = fullLabel
                    }
                    val text = android.widget.TextView(activity).apply {
                        this.text = label
                        textSize = 11f
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(gridTextColor)
                    }
                    cell.addView(icon, LinearLayout.LayoutParams(dp(28), dp(28)))
                    cell.addView(
                        text,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(5) },
                    )
                    gridCard.cellRow.addView(
                        cell,
                        LinearLayout.LayoutParams(dp(GRID_CELL_DP), ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                    gridCells.add(icon)
                    gridLabels.add(text)
                }
            }

            if (useGrid) {
                buildGridCells()
                gridCard.addView(
                    gridCard.cellRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                if (remember != null) {
                    // 分隔线 + 勾选行。整行可点，不用瞄准那个 20dp 的小方框。
                    gridCard.addView(
                        View(activity).apply { setBackgroundColor(dividerColor) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
                            .apply { topMargin = dp(2) },
                    )
                    val checkLabel = android.widget.TextView(activity).apply {
                        text = Str.t("记住此目标打开方式")
                        textSize = 12f
                        setTextColor(gridTextColor)
                        maxLines = 1
                    }
                    val checkRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(16), dp(10), dp(16), dp(11))
                        isClickable = true
                        setOnClickListener { gridCheck.performClick() }
                    }
                    checkRow.addView(gridCheck, LinearLayout.LayoutParams(dp(20), dp(20)))
                    checkRow.addView(
                        checkLabel,
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { marginStart = dp(9) },
                    )
                    gridCard.addView(
                        checkRow,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    gridCheck.onToggle = { allowChecked = gridCheck.checked }
                }
            }

            /**
             * 短链展开完成后由 [expandInBackground] 回调，把已弹出的卡片就地刷新。
             *
             * 只换图标和地址，不 dismiss 重弹：用户看到的还是同一颗胶囊，
             * 「淘宝 → 闲鱼」最多一次静默替换，不会整体闪一下。
             */
            val refreshCapsule: (DispatchRule?, String) -> Unit = { rule, newUrl ->
                resolvedDest = rule
                resolvedUrl = newUrl
                expandPending = false
                // 展开完成前用户点过「规则目标」：现在 URL 已带真实参数，补执行那次跳转。
                // 注意此时胶囊可能正在 fadeOut（点击时调用的），不影响 startActivity。
                if (pendingRuleClick) {
                    pendingRuleClick = false
                    // 补执行必须能在宿主 Activity 已销毁的情况下工作：用户点「规则目标」时
                    // 胶囊会 dismiss，而 onDismiss 里 finishAfterMenu 立刻把透明的
                    // ClickMenuActivity finish 掉；等网络展开完成（几百毫秒后）Activity
                    // 早就没了，直接抛 ActivityNotFoundException 或（更糟）被系统静默丢弃，
                    // 表现就是「第一次点没反应、再点一次才跳」。
                    // 所以这里统一用 applicationContext：它不随 Activity 销毁，且
                    // openByRule 内部已全部改成接受 Context + FLAG_ACTIVITY_NEW_TASK。
                    val detached: Context = activity.applicationContext ?: activity
                    if (rule != null) openByRule(detached, newUrl, browserUrl, rule)
                    else openExternal(detached, browserUrl)
                }
                runCatching {
                    val pkg = rule?.target?.takeIf { it.isNotBlank() }
                    ruleLabel = pkg?.let { cachedLabel(it) } ?: Str.t("浏览器打开")
                    ruleIconBmp = pkg?.let { target ->
                        cachedIcon(target) { activity.packageManager.getApplicationIcon(target) }
                    } ?: defaultBrowserBmp
                    activity.runOnUiThread {
                        if (useGrid) {
                            // 网格：只有「目标应用」那格要换图标和名字
                            val at = gridVisible.indexOf(GestureAction.RULE)
                            if (at >= 0 && at < gridCells.size) {
                                val (bmp2, full2) = visualFor(GestureAction.RULE)
                                gridCells[at].setImageBitmap(bmp2)
                                gridCells[at].contentDescription = full2
                                gridLabels[at].text = gridLabelFor(GestureAction.RULE)
                            }
                        } else {
                            // 只要有一边是「直达规则目标」，它的图标和文案就跟着换
                            val (leftBmp2, leftLabel2) = visualFor(gestures.leftClick)
                            insideSeg.setImageBitmap(leftBmp2)
                            insideSeg.contentDescription = leftLabel2
                            val (rightBmp2, rightLabel2) = visualFor(gestures.rightClick)
                            externalSeg.setImageBitmap(rightBmp2)
                            externalSeg.contentDescription = rightLabel2
                        }
                    }
                }.onFailure { XLog.w("refresh capsule failed", it) }
            }

            // 右半边的「这次就想用浏览器」出口：长按 250ms 后不动、直接松手。
            // 以前是挂在 icon 上的 OnLongClickListener（500ms），
            // 按不到 500ms 还会被当成普通点击直接跳目标应用，所以收到父层统一判定。
            // 长按的出口：右半边复制链接，左半边强制走系统浏览器，到点立刻执行、不等松手。
            classicCard.onLongPressIdle = { rightSide ->
                // 长按没有「格子」可测，用被按住那半边的中心当触点：
                // 不记的话 tapX 保持 -1，二级列表只能退回锚点，位置就不跟手了。
                runCatching {
                    val loc = IntArray(2)
                    bar.getLocationOnScreen(loc)
                    tapX = loc[0] + if (rightSide) bar.width * 3 / 4 else bar.width / 4
                    tapY = loc[1] + bar.height / 2
                }
                // 长按的出口按配置走：右半边默认复制链接，左半边默认系统默认浏览器。
                // 「无动作」时什么都不做，也不淡出——胶囊留着，用户还能点左右两边。
                val action = if (rightSide) gestures.rightLong else gestures.leftLong
                if (action != GestureAction.NONE) {
                    fadeOut()
                    performGesture(action)
                }
            }

            dialog.setContentView(bar)
            dialog.setCanceledOnTouchOutside(true)

            val win = dialog.window ?: return@runCatching null
            win.setBackgroundDrawableResource(android.R.color.transparent)
            win.setGravity(Gravity.TOP or Gravity.START)
            if (selfMode) {
                // 系统侧菜单：窗口背景给圆角透明 drawable（跨窗口模糊按它的 outline 圆角裁形状）
                val radius = if (useGrid) 16f * activity.resources.displayMetrics.density
                    else 24f * activity.resources.displayMetrics.density
                win.setBackgroundDrawable(roundedWindowBg(radius))
            }
            // 窗口只有胶囊那么大：默认带 FLAG_NOT_TOUCH_MODAL，点「空白处」的事件会直接落到
            // 宿主页面，Dialog 的 outside-touch 判定永远收不到 → 表现为点一下空白不消失、
            // 还要点第二下。清掉它变成模态窗口，空白处一按就关，顺手挡住误触宿主页面。
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            applyNoImeSteal(win)
            // 遮罩从 0 开始，show 之后再淡到 0.10（下面 fadeDim），进出场才连贯。
            win.attributes = win.attributes.apply { dimAmount = 0f }

            val bounds = activity.windowManager.currentWindowMetrics.bounds
            val bars = activity.window?.decorView?.rootWindowInsets
                ?.getInsets(WindowInsets.Type.systemBars())
            val screenW = bounds.width()
            // Dialog 的坐标原点在状态栏下方，可用高度要扣掉系统栏
            val availH = (bounds.height() - (bars?.top ?: 0) - (bars?.bottom ?: 0)).coerceAtLeast(1)

            // 先离线测量、把位置算好再 show，否则会从屏幕正中闪一下再跳过来
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            win.setLayout(
                bar.measuredWidth.coerceAtLeast(1),
                bar.measuredHeight.coerceAtLeast(1),
            )
            if (selfMode && !useGrid) {
                // 经典胶囊：圆角 = 胶囊高度的一半，量完才知道
                val h = card.capsuleHeight().takeIf { it > 0f } ?: bar.measuredHeight.toFloat()
                win.setBackgroundDrawable(roundedWindowBg(h / 2f))
            }

            val shadowPad = dp(shadowPadDp)
            val overscroll = dp(CHOOSER_OVERSCROLL_DP)
            var maxX = (screenW - (bar.measuredWidth - shadowPad * 2)).coerceAtLeast(0)
            var maxY = (availH - (bar.measuredHeight - shadowPad * 2)).coerceAtLeast(0)

            // 对外一律用胶囊本身的视觉位置，窗口坐标 = 视觉坐标 - shadowPad
            fun applyPos(x: Int, y: Int) {
                val attrs = win.attributes
                attrs.gravity = Gravity.TOP or Gravity.START
                attrs.x = x.coerceIn(-overscroll, maxX + overscroll) - shadowPad
                attrs.y = y.coerceIn(0, maxY) - shadowPad
                win.attributes = attrs
            }

            /**
             * 跟随点击：优先摆在手指下方，摆不下或点在下半屏时翻到上方；
             * 左右居中于手指并夹回屏内。
             *
             * 坐标换算：手指是屏幕坐标；Dialog 的原点在宿主窗口可用区左上，
             * 所以要减窗口位置和它自己的系统栏 inset。
             *
             * 为什么不能只判「下方放不下」：判断用的是卡片顶部是否超出可用高度，
             * 也就是说只要卡片能整个塞进去就不翻——在屏幕底部点一条链接时，
             * 卡片确实塞得下，但会紧贴着导航栏弹出，把刚点的那条消息盖住。
             * 所以再加一条位置规则：手指落在可用区的下半部分就直接往上弹。
             */
            fun followTarget(width: Int, height: Int): Pair<Int, Int>? {
                val age = SystemClock.uptimeMillis() - touchAt
                if (touchAt <= 0L) { i("follow none: no touch"); return null }
                if (age > TOUCH_FRESH_MS) { i("follow none: stale age=${age}ms"); return null }
                val fingerX = touchX - bounds.left
                val fingerY = touchY - bounds.top - (bars?.top ?: 0)
                i("follow tx=$touchX ty=$touchY age=${age}ms bars=${bars?.top ?: 0}/${bars?.bottom ?: 0} bounds=${bounds.width()}x${bounds.height()}")
                val gap = dp(FOLLOW_GAP_DP)
                var vx = fingerX - width / 2

                // 边缘余量：贴着实屏上下沿弹出看着像卡住了，也容易和导航栏/键盘撞上
                val margin = dp(FOLLOW_EDGE_MARGIN_DP)
                val need = height + margin
                val roomBelow = availH - (fingerY + gap)
                val roomAbove = fingerY - gap
                // 点在下半屏优先向上：手指还压着刚点的那条内容，往下展开会盖住它
                val preferAbove = fingerY > availH * FOLLOW_LOWER_PREFER_ABOVE

                var vy = when {
                    preferAbove && roomAbove >= need -> fingerY - gap - height
                    !preferAbove && roomBelow >= need -> fingerY + gap
                    // 首选的方向放不下：能翻就翻，两边都放不下就选宽敞的那侧
                    roomAbove >= roomBelow -> fingerY - gap - height
                    else -> fingerY + gap
                }
                val placed = vx.coerceIn(0, maxX) to vy.coerceIn(0, maxY)
                lastFollowPos = placed
                return placed
            }

            /**
             * 摆位：有新鲜触摸就跟手 → 否则复用上一次落点 → 一次都没记过才用默认比例。
             * 三个出口都过 [applyPos]，越界由它夹回屏内。
             */
            fun placeCapsule(w: Int, h: Int) {
                val placed = followTarget(w, h) ?: lastFollowPos
                i("place w=$w h=$h follow=${placed != null} pos=$placed")
                if (placed != null) {
                    applyPos(placed.first, placed.second)
                } else {
                    applyPos(
                        (DEFAULT_CHOOSER_RATIO.first * maxX).toInt(),
                        (DEFAULT_CHOOSER_RATIO.second * maxY).toInt(),
                    )
                }
            }

            placeCapsule(
                bar.measuredWidth - shadowPad * 2,
                bar.measuredHeight - shadowPad * 2,
            )

            bar.alpha = 0f
            bar.scaleX = CHOOSER_ENTER_SCALE
            bar.scaleY = CHOOSER_ENTER_SCALE
            dialog.show()
            activeChooser = dialog
            lastChooserShownAt = SystemClock.elapsedRealtime()
            // 入场动画不在 show 后立刻启动：位置是在下面 bar.post 里 placeCapsule 才定下来的，
            // 而且玻璃必须在 scale=1 时先录好（否则放大全程是纯色底，落定才变玻璃→闪白）。
            // 不暗化背景（用户要求）：dimAmount 保持 0，菜单之外的画面维持原亮度
            dialog.setOnDismissListener {
                if (activeChooser === dialog) activeChooser = null
                // 用户没点任何一半（点胶囊外面、按返回键、Dialog 被系统收走）＝ 放弃这次跳转。
                // WebView 通道拦下时宿主已经把容器起好了，但那次 loadUrl 被吞掉，里面是空的：
                // 光把容器放回可见就是一个「加载中…」的空白页（网易邮箱就是这样），所以直接关掉。
                // 延迟一点检查：点了左右两边的出口会自行 restore / close 并清掉登记。
                activity.window?.decorView?.postDelayed({
                    val stillTracked = synchronized(containerLock) {
                        containersToClose.containsKey(activity)
                    }
                    // 正在选浏览器时先别关：列表就挂在同一个 Activity 上
                    if (stillTracked && !pickerHold.contains(activity) &&
                        !activity.isFinishing && !activity.isDestroyed
                    ) {
                        i("close after dismiss ${activity.javaClass.name}")
                        closeContainer(activity)
                    }
                }, DISMISS_RESTORE_DELAY_MS)
                runCatching { onDismiss?.invoke() }
            }

            // 真正上屏后按实际尺寸再校正一次边界
            bar.post {
                maxX = (screenW - (bar.width - shadowPad * 2)).coerceAtLeast(0)
                maxY = (availH - (bar.height - shadowPad * 2)).coerceAtLeast(0)
                placeCapsule(bar.width - shadowPad * 2, bar.height - shadowPad * 2)

                // 玻璃必须先在 scale=1 时录好：captureBackdrop 按 getLocationOnScreen 读屏幕
                // 位置，缩放态下读到的是缩小后的位置会错位。若等动画结束才录，整个过程卡片
                // 是纯色底（白），落定瞬间才变玻璃——这正是上次「弹出纯白」的原因。
                bar.scaleX = 1f
                bar.scaleY = 1f
                val enterBlurPx = setupGlass(card, activity, win)

                // 入场：以手指点的那一格为轴心，从 0.86 长大到 1 + 淡入。
                // 只动 bar 自身 transform，不碰窗口几何（位置已在 placeCapsule 定好）。
                runCatching {
                    val loc = IntArray(2)
                    bar.getLocationOnScreen(loc)
                    val fresh = touchAt > 0L && SystemClock.uptimeMillis() - touchAt <= TOUCH_FRESH_MS
                    bar.pivotX = if (fresh) (touchX - loc[0]).toFloat().coerceIn(0f, bar.width.toFloat())
                    else bar.width / 2f
                    bar.pivotY = if (fresh) (touchY - loc[1]).toFloat().coerceIn(0f, bar.height.toFloat())
                    else bar.height / 2f
                }.onFailure { XLog.w("chooser pivot calc failed", it) }
                bar.scaleX = CHOOSER_ENTER_SCALE
                bar.scaleY = CHOOSER_ENTER_SCALE
                bar.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(CHOOSER_ENTER_MS)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
                // 系统侧菜单的跨窗口模糊层跟内容一起淡入（0 → 满半径），否则会先闪出一块
                // 满尺寸的模糊矩形再长出卡片。
                if (enterBlurPx > 0) {
                    ValueAnimator.ofFloat(0f, enterBlurPx.toFloat()).apply {
                        duration = CHOOSER_ENTER_MS
                        interpolator = DecelerateInterpolator(1.5f)
                        addUpdateListener { anim ->
                            if (leaving || !dialog.isShowing) return@addUpdateListener
                            val v = anim.animatedValue as Float
                            curBlurPx = v
                            runCatching { win.setBackgroundBlurRadius(v.toInt()) }
                        }
                        start()
                    }
                }

                if (!useGrid && remember != null) {
                    // 视觉 22dp 太小按不准：用 TouchDelegate 把热区上下撑到胶囊高度。
                    // **只上下扩、左右不动**——圆夹在左右两半中间，往两边扩会抢走
                    // 「应用内打开」「直达规则目标」的点击。
                    runCatching {
                        val hit = android.graphics.Rect()
                        allowCircle.getHitRect(hit)
                        val want = dp(CLASSIC_CAPSULE_HEIGHT_DP)
                        val growV = ((want - hit.height()) / 2).coerceAtLeast(0)
                        hit.set(hit.left, hit.top - growV, hit.right, hit.bottom + growV)
                        bar.touchDelegate = android.view.TouchDelegate(hit, allowCircle)
                    }.onFailure { XLog.w("dot touch delegate failed", it) }
                }
            }

            refreshCapsule
        }.onFailure {
            // release 包里 Log 被 R8 的 assumenosideeffects 删掉了，只能靠 Toast 暴露
            runCatching {
                android.widget.Toast.makeText(
                    activity.applicationContext,
                    "ExLink 胶囊失败: " + it.javaClass.simpleName + " " + (it.message ?: ""),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }.getOrNull()
    }

    /** 胶囊玻璃：按 Miuix 官方「轻透磨砂」装配，然后录制宿主背景。 */
    /**
     * 窗口背景：透明圆角矩形。
     *
     * 跨窗口模糊（Window.setBackgroundBlurRadius）按窗口背景 drawable 的 outline 圆角裁形状，
     * 传透明 resource 会得到圆角 0 的直角矩形——模糊区就会在卡片外多出一圈直角框。
     * 这里给一个与卡片圆角一致的 outline，同时窗口本身不留阴影 padding，模糊区就与卡片重合。
     */
    private fun roundedWindowBg(radiusPx: Float): Drawable =
        GradientDrawable().apply {
            setColor(0x00000000)
            cornerRadius = radiusPx
        }

    /** PhoneWindow.isTranslucent()：跨窗口模糊（ProcessBlur）要求为 true，否则模糊半径被当成 0。 */
    private fun windowTranslucent(win: Window?): Boolean? = runCatching {
        win?.javaClass?.getMethod("isTranslucent")?.invoke(win) as? Boolean
    }.getOrNull()

    private fun setupGlass(card: CapsuleCard, activity: Activity, win: Window? = null): Int {
        try {
            val density = activity.resources.displayMetrics.density
            val cw = card.capsuleWidth()
            val ch = card.capsuleHeight()
            if (cw <= 0f || ch <= 0f) {
                XLog.w("glass setup skipped: capsule not laid out cw=$cw ch=$ch")
                return 0
            }
            CapsuleGlass.setup(density = density, dark = card.darkGlass)
            XLog.i(
                "glass setup cw=${cw.toInt()} ch=${ch.toInt()} dark=${card.darkGlass} " +
                    "blur=18dp eff=${CapsuleGlass.effect() != null}",
            )
            // 系统侧点击接管的菜单跑在 ExLink 自己进程的透明 Activity 里，宿主的窗口在别的进程
            // 录不到（captureBackdrop 只能录到自己那份空 decorView）。改用系统级「窗口背景模糊」：
            // 让 SurfaceFlinger 把窗口后面的内容（微信/QQ…）糊掉，卡片只铺一层同样的半透 tint。
            //
            // 模糊层是系统画在窗口背后的，不会跟着内容 alpha/scale 动画走：进场时如果直接给满
            // 半径，会先闪出一块满尺寸的模糊圆角矩形，卡片再从 0.86 放大淡入（看着像画了两层）。
            // 所以这里只把半径置 0、打开开关，真正的半径由调用方在入场动画里从 0 淡到满值。
            if (activity.packageName == Constants.SELF_PACKAGE) {
                val blurPx = CapsuleGlass.blurRadiusPx(density)
                val crossEnabled = runCatching {
                    activity.windowManager.isCrossWindowBlurEnabled()
                }.getOrDefault(false)
                val applied = win != null && crossEnabled && runCatching {
                    win.setBackgroundBlurRadius(0)
                    true
                }.getOrDefault(false)
                XLog.i(
                    "glass self-mode blurBehind=$applied crossEnabled=$crossEnabled px=$blurPx " +
                        "translucent=${windowTranslucent(win)}",
                )
                if (applied) {
                    card.blurBehind = true
                    card.invalidate()
                    return blurPx
                }
                // 系统没开跨窗口模糊：保持原本的回退（半透 tint 透出背景，只是不糊）
            }
            runCatching { activity.window?.decorView }.getOrNull()?.let { host ->
                card.captureBackdrop(host)
            }
            if (card.glassReady) card.invalidate()
        } catch (t: Throwable) {
            XLog.w("glass setup failed", t)
            CapsuleGlass.clear()
        }
        return 0
    }

    /**
     * 胶囊的底座：自绘阴影 + 毛玻璃底 + 描边。
     *
     * 阴影用 setShadowLayer 自绘（elevation 会被窗口矩形裁成黑边），
     * 外面留 [CHOOSER_SHADOW_DP] 的 padding 当绘制区，圆角取内部高度的一半（两头全圆）。
     *
     * 玻璃链路：宿主背景录进 RenderNode → 套 createBlurEffect → 先画它、再铺一层 tint。
     * 录不到（宿主用 SurfaceView / 视频 / 还没 layout）就静默回退成不透明纯色底，不报错。
     */
    private abstract class CapsuleCard(context: Context) : LinearLayout(context) {

        protected val density = resources.displayMetrics.density
        private val shadowPadPx = (CHOOSER_SHADOW_DP * density + 0.5f).toInt()

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }

        /** 玻璃之上的 tint：决定「透」的程度。 */
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        /** 胶囊（或圆）的绘制路径：子类的勾选框要复用同一份圆角路径。 */
        protected val cardPath = Path()
        protected val cardRect = RectF()

        /** 玻璃背景：宿主内容录制在 RenderNode 里，onDraw 时先画它再画 tint 与描边。 */
        private var backdropNode: RenderNode? = null

        /** 是否已成功录制过背景；失败时回退成纯色底。 */
        var glassReady = false
            private set

        /** 系统侧（ExLink 进程）菜单：背景模糊由系统在窗口后面做（Window.setBackgroundBlurRadius），
         *  这里只铺一层同样透明度的 tint，不再画自录 backdrop。 */
        var blurBehind: Boolean = false

        /** 深浅色模式，玻璃 tint 的配色跟着走。 */
        var darkGlass: Boolean = false

        var fillColor: Int = 0
            set(value) {
                field = value
                bgPaint.color = value
                invalidate()
            }

        var strokeColor: Int = 0
            set(value) {
                field = value
                borderPaint.color = value
                invalidate()
            }

        var shadowColorValue: Int = 0
            set(value) {
                field = value
                // 填充色与阴影同色，避免路径抗锯齿边缘叠出纯黑锯齿
                shadowPaint.color = value
                shadowPaint.setShadowLayer(8 * density, 0f, 2.5f * density, value)
                invalidate()
            }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPadPx, shadowPadPx, shadowPadPx, shadowPadPx)
        }

        /** 系统侧菜单（窗口模糊整块窗口）用：去掉阴影留白，窗口 = 卡片本身，模糊不再外溢。 */
        fun setNoShadowPad() {
            setPadding(0, 0, 0, 0)
        }

        /** 圆角半径：胶囊两头全圆。 */
        protected open fun cornerRadius(height: Float): Float = height / 2f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            cardRect.set(
                paddingLeft.toFloat(),
                paddingTop.toFloat(),
                (w - paddingRight).toFloat(),
                (h - paddingBottom).toFloat(),
            )
            cardPath.reset()
            val radius = cornerRadius(cardRect.height())
            cardPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0 || cardRect.height() <= 0f) return
            // 阴影先画：shadowPaint 的填充是半透明黑，随后会被玻璃盖住内侧，只在外围留一圈投影。
            canvas.drawPath(cardPath, shadowPaint)
            val node = backdropNode
            if (blurBehind) {
                // 背景已由系统在窗口后面糊好（Window.setBackgroundBlurRadius），这里只铺 tint。
                tintPaint.color = CapsuleGlass.tint()
                canvas.drawPath(cardPath, tintPaint)
            } else if (glassReady && node != null && canvas.isHardwareAccelerated) {
                // RenderNode 是按矩形区域画的：必须裁到圆角路径，
                // 否则玻璃会铺成一个直角方块，把两端圆角整个盖掉。
                canvas.save()
                canvas.clipPath(cardPath)
                // 1. 模糊后的宿主背景（真采样，底下的内容会糊成色块）
                canvas.drawRenderNode(node)
                // 2. tint：这一层决定「透」的程度，太实就把模糊盖住了。
                tintPaint.color = CapsuleGlass.tint()
                canvas.drawPath(cardPath, tintPaint)
                canvas.restore()
            } else {
                canvas.drawPath(cardPath, bgPaint)
            }
            if ((strokeColor ushr 24) != 0) canvas.drawPath(cardPath, borderPaint)
        }

        /** 内容区宽（不含 padding）。 */
        fun capsuleWidth(): Float = cardRect.width()

        /** 内容区高（不含 padding）。 */
        fun capsuleHeight(): Float = cardRect.height()

        /**
         * 把宿主窗口里卡片下方的像素录进 [backdropNode]，套上玻璃 RenderEffect。
         *
         * 坐标是最容易错的一环：卡片在 Dialog 窗口里，宿主 decorView 在 Activity 窗口里，
         * 两套窗口坐标系不同，`getLocationInWindow` 拿到的是各自窗口内的坐标，不能直接相减。
         * 所以两端都用 `getLocationOnScreen` 换成屏幕坐标，再求差。
         */
        fun captureBackdrop(hostView: View) {
            if (glassReady) return
            val pad = CapsuleGlass.paddingPx()
            val cw = cardRect.width()
            val ch = cardRect.height()
            if (cw <= 0f || ch <= 0f) {
                XLog.w("glass capture skipped: rect empty cw=$cw ch=$ch")
                return
            }
            val w = (cw + pad * 2).toInt().coerceAtLeast(1)
            val h = (ch + pad * 2).toInt().coerceAtLeast(1)

            val effect = CapsuleGlass.effect()
            if (effect == null) {
                XLog.w("glass capture skipped: no effect")
                return
            }
            val node = RenderNode("capsule-glass").also { backdropNode = it }
            // 节点覆盖「内容区 + 四周 pad」
            node.setPosition(
                (cardRect.left - pad).toInt(),
                (cardRect.top - pad).toInt(),
                (cardRect.right + pad).toInt(),
                (cardRect.bottom + pad).toInt(),
            )
            node.setRenderEffect(effect)

            // 两端都换算成屏幕坐标，再求差才是同一个参考系
            val cardScreen = IntArray(2)
            getLocationOnScreen(cardScreen)
            val hostScreen = IntArray(2)
            hostView.getLocationOnScreen(hostScreen)

            // 节点局部坐标 (pad, pad) 要显示「内容区左上角」处的宿主像素
            val dx = pad - cardScreen[0] - cardRect.left + hostScreen[0]
            val dy = pad - cardScreen[1] - cardRect.top + hostScreen[1]

            val rc = node.beginRecording(w, h) ?: run {
                XLog.w("glass capture skipped: beginRecording null")
                return
            }
            try {
                rc.translate(dx, dy)
                hostView.draw(rc)
                node.endRecording()
                glassReady = true
                XLog.i(
                    "glass ok card=${cardScreen[0]},${cardScreen[1]} host=${hostScreen[0]},${hostScreen[1]} " +
                        "rect=${cardRect.left.toInt()},${cardRect.top.toInt()}," +
                        "${cardRect.width().toInt()}x${cardRect.height().toInt()} " +
                        "rec=${w}x$h pad=${pad.toInt()} d=${dx.toInt()},${dy.toInt()}",
                )
            } catch (t: Throwable) {
                node.setRenderEffect(null)
                glassReady = false
                XLog.w("glass capture failed", t)
            }
        }
    }

    /**
     * 胶囊右侧的圆形勾选框（「始终允许」）。
     *
     * 勾上再点右半边（直达规则目标）＝ 跳转同时记住这条规则，下次直接跳不再弹胶囊；
     * 不勾则只本次跳转，什么都不写。点空白或超时什么都不记。
     *
     * 外观：跟胶囊同一套毛玻璃底（[CapsuleCard]），未勾是灰勾，勾上铺强调色 + 白勾。
     * 直径由布局给定（与胶囊内高一致），圆角取高度一半，所以永远是一颗正圆。
     */
    private class CapsuleToggle(context: Context) : CapsuleCard(context) {

        var checked: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        /** 勾上之后的底色（跟胶囊里的彩色图标同色）。 */
        var accentColor: Int = 0xFF007AFF.toInt()

        /**
         * 嵌在经典胶囊中间（而不是独立一颗圆）。
         *
         * 这时不画自己的阴影/毛玻璃底/描边——底就是胶囊自己的玻璃，这颗只画那圈圆环
         * （勾上时画实心圆 + 白勾），不然会在胶囊中间多出一块灰底。
         */
        var insideCapsule: Boolean = false

        /** 切换后回调：用来重置自动消失的倒计时。 */
        var onToggle: (() -> Unit)? = null

        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        /** 未勾时那圈淡描边：照 HyperOS 多选圈的观感，但保留可见。 */
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val checkPath = Path()

        /** 嵌在经典胶囊中间时用的书签图标：未选中画淡描边轮廓，选中画实心蓝。 */
        private val bookmarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val bookmarkPath = Path()

        private var ringCx = 0f
        private var ringCy = 0f
        private var ringR = 0f
        private var ringStroke = 0f

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                checked = !checked
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                // 选中时轻微放大一下，给点反馈；取消选中缩回原尺寸
                animate().cancel()
                animate().scaleX(if (checked) 1.12f else 1f).scaleY(if (checked) 1.12f else 1f)
                    .setDuration(90L).start()
                onToggle?.invoke()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // 全部按内容区（去掉阴影留白）换算，圆永远居中
            val side = cardRect.width().coerceAtMost(cardRect.height())
            ringCx = cardRect.centerX()
            ringCy = cardRect.centerY()
            // 圆环几乎占满内容区：这颗控件本身就只有一个圆，不再往里面缩
            ringR = side * 0.42f
            ringStroke = (side * 0.09f).coerceAtLeast(density * 1.4f)

            // 勾的折线装在圆环内部，占圆的一半多一点
            val r = ringR * 0.62f
            checkPath.reset()
            checkPath.moveTo(ringCx - r, ringCy + r * 0.12f)
            checkPath.lineTo(ringCx - r * 0.22f, ringCy + r * 0.82f)
            checkPath.lineTo(ringCx + r * 1.02f, ringCy - r * 0.72f)
            checkPaint.strokeWidth = ringStroke

            // 书签（嵌在胶囊中间时用）：竖长条、底边挖一个 V 形缺口
            val cx = ringCx
            val cy = ringCy
            val bw = side * 0.50f
            val bh = side * 0.68f
            val left = cx - bw / 2f
            val right = cx + bw / 2f
            val top = cy - bh / 2f
            val bottom = cy + bh / 2f
            val notch = bh * 0.28f
            bookmarkPath.reset()
            bookmarkPath.moveTo(left, top)
            bookmarkPath.lineTo(right, top)
            bookmarkPath.lineTo(right, bottom)
            bookmarkPath.lineTo(cx, bottom - notch)
            bookmarkPath.lineTo(left, bottom)
            bookmarkPath.close()
            bookmarkPaint.strokeWidth = (side * 0.07f).coerceAtLeast(density * 1.3f)
        }

        override fun onDraw(canvas: Canvas) {
            if (insideCapsule) {
                // 嵌在胶囊中间：画书签（书签 = 记住/收藏，避免圆环在彩色图标中间像个洞）
                if (checked) {
                    bookmarkPaint.style = Paint.Style.FILL
                    bookmarkPaint.color = accentColor
                    canvas.drawPath(bookmarkPath, bookmarkPaint)
                } else {
                    bookmarkPaint.style = Paint.Style.STROKE
                    bookmarkPaint.color = if (darkGlass) 0x66FFFFFF else 0x59000000
                    canvas.drawPath(bookmarkPath, bookmarkPaint)
                }
                return
            }
            super.onDraw(canvas)
            if (checked) {
                // 勾上：实心圆（盖住玻璃）+ 白勾，跟系统多选圈选中态一个观感
                accentPaint.color = accentColor
                canvas.drawCircle(ringCx, ringCy, ringR + ringStroke / 2f, accentPaint)
                checkPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawPath(checkPath, checkPaint)
            } else {
                // 未勾：只留一圈淡描边圆环，不画勾。
                //
                // 先试过「环 + 灰勾」，勾比环深，整体读起来像「已经勾成灰色」，
                // 反而比空着更容易误判成选中态。HyperOS 的多选圈未选中时什么都不画，
                // 那是因为网格里每格都有内容衬着；浮层上什么都没有，全不画就没人知道
                // 这儿能点，所以保留一圈环当唯一的可点提示。
                ringPaint.color = if (darkGlass) 0x50FFFFFF else 0x40000000
                ringPaint.strokeWidth = ringStroke
                canvas.drawCircle(ringCx, ringCy, ringR, ringPaint)
            }
        }
    }

    /**
     * 网格模式里的方框勾选（「记住此目标打开方式」）。
     *
     * 形状照小米笔记那种方框：未选中是圆角空框、灰描边；选中填蓝底 + 白勾。
     * 用户明确要求「字别置灰」——所以勾选只改这个框本身，旁边的文字一直是正文色，
     * 不会像系统列表那样整行变灰（那读起来像禁用）。
     *
     * 尺寸很小（约 20dp），但外层那行整行可点，不用瞄准这个小方框。
     */
    private class GridCheck(context: Context) : View(context) {

        var checked: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        /** 选中时的填充色（HyperOS 蓝）。 */
        var accentColor: Int = 0xFF3482FF.toInt()
        var darkMode: Boolean = false
        var onToggle: (() -> Unit)? = null

        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val boxRect = RectF()
        private val checkPath = Path()
        private val density = resources.displayMetrics.density

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                checked = !checked
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                onToggle?.invoke()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val side = minOf(w, h).toFloat()
            val inset = side * 0.06f
            boxRect.set(inset, inset, w - inset, h - inset)
            val r = side * 0.22f
            checkPath.reset()
            val cr = side * 0.26f
            val cx = w / 2f
            val cy = h / 2f
            checkPath.moveTo(cx - cr, cy + cr * 0.06f)
            checkPath.lineTo(cx - cr * 0.28f, cy + cr * 0.72f)
            checkPath.lineTo(cx + cr, cy - cr * 0.62f)
            checkPaint.strokeWidth = (side * 0.10f).coerceAtLeast(density * 1.4f)
            boxPaint.strokeWidth = (side * 0.075f).coerceAtLeast(density * 1.2f)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val radius = minOf(boxRect.width(), boxRect.height()) * 0.22f
            if (checked) {
                fillPaint.color = accentColor
                canvas.drawRoundRect(boxRect, radius, radius, fillPaint)
                checkPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawPath(checkPath, checkPaint)
            } else {
                // 灰描边：浅色模式用 0x4D 黑（系统那种很淡的框），深色模式用 0x4D 白
                boxPaint.color = if (darkMode) 0x59FFFFFF else 0x4D000000
                canvas.drawRoundRect(boxRect, radius, radius, boxPaint)
            }
        }
    }

    /**
     * 网格模式的外框：一排四格（图标 + 名字），下面一条分隔线，再下面一行勾选。
     *
     * 圆角固定 16dp（两头不再全圆——那是胶囊的语言，网格是矩形卡片）。
     * 玻璃底、阴影、描边全部沿用 [CapsuleCard]：那是这套 UI 的识别点，
     * 也是与微信那套竖直菜单拉开距离的地方。
     */
    private class GridCapsule(context: Context) : CapsuleCard(context) {

        /** 格子按等分排，四格恒定（不足由 normalizeGrid 补「无动作」）。 */
        val cellRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        override fun cornerRadius(height: Float): Float = 16f * density
    }

    /**
     * 横排胶囊：左右两半各自点按，长按到点立刻执行那一半的长按动作。
     *
     * 位置永远跟着点击走（[followTarget]），所以这里没有任何拖动逻辑——
     * 两半的触摸只用来区分「短按走子 View 点击」和「长按由父层执行」。
     */
    private class DragCapsule(context: Context) : CapsuleCard(context) {

        /** 手指按下／抬起（含取消）：胶囊自动消失的倒计时跟着暂停与恢复。 */
        var onTouchHold: ((Boolean) -> Unit)? = null

        /** 移动超过这个距离就取消长按，避免手指滑开还触发。 */
        private val pressSlop = (CHOOSER_SLOP_DP * density + 0.5f).toInt()

        private var downRawX = 0f
        private var downRawY = 0f

        /** 250ms 长按到点：此后这一串手势归本 View 判，子 icon 不能再当点击。 */
        private var longPressed = false

        /** 长按到点的出口：true 表示落点在右半边（复制链接），false 走系统浏览器。 */
        var onLongPressIdle: ((Boolean) -> Unit)? = null

        /**
         * 按下瞬间落在右半边（按屏幕坐标与胶囊中线的位置比，不用按下后可能漂移的当前点）。
         * 之前拿 ACTION_UP 的 ev.x 跟右子 View 的 left 比，坐标系一错就会把左半边判成右边。
         */
        private var downOnRight = false

        /**
         * 父层已经处理过这串手势（长按），子 View 的点击要吞掉。
         * 短按（<250ms）时不会被置位，点击照常走子 View 自己的 OnClickListener。
         */
        private var suppressClick = false

        /**
         * 嵌在胶囊中间的子 View（勾选圆）：落在它上面的按下不参与左右半边的长按判定。
         *
         * 否则按住勾选圆 250ms 会触发胶囊的长按（复制链接 / 选浏览器），跟这颗圆的
         * 点击语义打架。
         */
        var exemptTouchChild: View? = null

        fun consumeSuppressedClick(): Boolean {
            val v = suppressClick
            suppressClick = false
            return v
        }

        private val longPressRunnable = Runnable {
            if (!longPressed) {
                longPressed = true
                suppressClick = true
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                // 到点立刻执行那一半的长按功能，不等松手。
                onLongPressIdle?.invoke(downOnRight)
            }
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            // 在分发前就记下「手指在不在胶囊上」，被拦截后走 onTouchEvent 的那条路也覆盖到。
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> onTouchHold?.invoke(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onTouchHold?.invoke(false)
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    longPressed = false
                    suppressClick = false
                    // 落点只看按下瞬间，并按屏幕横坐标与胶囊中线比较：ev.rawX 是绝对坐标，
                    // 不受「父容器拦截前后坐标系是否被 offset」的影响
                    val loc = IntArray(2)
                    getLocationOnScreen(loc)
                    val midX = loc[0] + width / 2f
                    downOnRight = width > 0 && ev.rawX >= midX
                    removeCallbacks(longPressRunnable)
                    val ex = exemptTouchChild
                    val onExempt = ex != null && ex.visibility == View.VISIBLE &&
                        ev.x >= ex.left && ev.x < ex.right && ev.y >= ex.top && ev.y < ex.bottom
                    if (!onExempt) postDelayed(longPressRunnable, CHOOSER_LONG_PRESS_MS)
                }

                MotionEvent.ACTION_MOVE -> {
                    // 移动超过阈值就取消长按判定，交给点击流程（点一下就跳不该因为手指微动变成长按）。
                    val beyond = kotlin.math.abs(ev.rawX - downRawX) > pressSlop ||
                        kotlin.math.abs(ev.rawY - downRawY) > pressSlop
                    if (beyond && !longPressed) removeCallbacks(longPressRunnable)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    longPressed = false
                }
            }
            // 长按到点时由本 View 接管：子 icon 收到 CANCEL，不会再把这次当点击
            return longPressed
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    // 长按到点那一下已经执行了功能（左＝选浏览器，右＝复制链接），这里只收尾。
                    longPressed = false
                }
            }
            return true
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(longPressRunnable)
            super.onDetachedFromWindow()
        }
    }

    /**
     * 圆角卡片：与胶囊同一套阴影画法（elevation 会被窗口矩形裁掉，只剩底下一道黑边）。
     *
     * 窗口里留 [CHOOSER_SHADOW_DP] 的 padding 当绘制区，圆角固定 16dp，内容按行堆叠；
     * 行自己的按下高亮由 StateListDrawable 画，不走 ripple（宿主可能没有 Material 主题）。
     */
    private class RoundCard(context: Context) : LinearLayout(context) {

        private val density = resources.displayMetrics.density
        private val shadowPadPx = (CHOOSER_SHADOW_DP * density + 0.5f).toInt()
        private val cornerRadius = 16 * density

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }

        private val cardPath = Path()
        private val cardRect = RectF()

        /** 玻璃背景：宿主内容录制在 RenderNode 里。 */
        private var backdropNode: RenderNode? = null

        /** 玻璃之上的 tint。 */
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        /** 是否已成功录制过背景；失败时回退成纯色底。 */
        var glassReady = false
            private set

        /** 系统侧（ExLink 进程）：背景模糊交给系统窗口（Window.setBackgroundBlurRadius），只画 tint。 */
        var blurBehind: Boolean = false

        /** 深浅色，玻璃 tint 跟着走。 */
        var darkGlass: Boolean = false

        var fillColor: Int = 0
            set(value) {
                field = value
                bgPaint.color = value
                invalidate()
            }

        var strokeColor: Int = 0
            set(value) {
                field = value
                borderPaint.color = value
                invalidate()
            }

        var shadowColorValue: Int = 0
            set(value) {
                field = value
                // 填充色与阴影同色，避免路径抗锯齿边缘叠出纯黑锯齿
                shadowPaint.color = value
                shadowPaint.setShadowLayer(8 * density, 0f, 2.5f * density, value)
                invalidate()
            }

        init {
            setWillNotDraw(false)
            orientation = VERTICAL
            setPadding(shadowPadPx, shadowPadPx, shadowPadPx, shadowPadPx)
        }

        /** 系统侧菜单（窗口模糊整块窗口）用：去掉阴影留白，窗口 = 卡片本身，模糊不再外溢。 */
        fun setNoShadowPad() {
            setPadding(0, 0, 0, 0)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            cardRect.set(
                paddingLeft.toFloat(),
                paddingTop.toFloat(),
                (width - paddingRight).toFloat(),
                (height - paddingBottom).toFloat(),
            )
            cardPath.reset()
            cardPath.addRoundRect(cardRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.drawPath(cardPath, shadowPaint)
            val node = backdropNode
            val glass = glassReady && node != null && canvas.isHardwareAccelerated
            if (blurBehind) {
                tintPaint.color = CapsuleGlass.tint()
                canvas.drawPath(cardPath, tintPaint)
            } else if (glass && node != null) {
                // 和胶囊同一套：模糊后的宿主背景 + 白色 tint，裁到卡片圆角内
                canvas.save()
                canvas.clipPath(cardPath)
                canvas.drawRenderNode(node)
                tintPaint.color = CapsuleGlass.tint()
                canvas.drawPath(cardPath, tintPaint)
                canvas.restore()
            } else {
                canvas.drawPath(cardPath, bgPaint)
            }
            if ((strokeColor ushr 24) != 0) canvas.drawPath(cardPath, borderPaint)
        }

        /**
         * 录制宿主背景并套上毛玻璃。
         *
         * 和胶囊一样：卡片在 Dialog 窗口里，宿主 decorView 在 Activity 窗口里，
         * 两套坐标系不同，所以两端都换算成屏幕坐标再求差。
         */
        fun captureBackdrop(hostView: View) {
            if (glassReady) return
            val pad = CapsuleGlass.paddingPx()
            val l = paddingLeft.toFloat()
            val t = paddingTop.toFloat()
            val r = (width - paddingRight).toFloat()
            val b = (height - paddingBottom).toFloat()
            if (r - l <= 0f || b - t <= 0f) {
                XLog.w("card glass skipped: rect empty ${(r - l).toInt()}x${(b - t).toInt()}")
                return
            }
            val w = ((r - l) + pad * 2).toInt().coerceAtLeast(1)
            val h = ((b - t) + pad * 2).toInt().coerceAtLeast(1)
            val effect = CapsuleGlass.effect()
            if (effect == null) {
                XLog.w("card glass skipped: no effect")
                return
            }
            val node = RenderNode("picker-glass").also { backdropNode = it }
            node.setPosition((l - pad).toInt(), (t - pad).toInt(), (r + pad).toInt(), (b + pad).toInt())
            node.setRenderEffect(effect)

            val cardScreen = IntArray(2)
            getLocationOnScreen(cardScreen)
            val hostScreen = IntArray(2)
            hostView.getLocationOnScreen(hostScreen)
            val dx = pad - cardScreen[0] - l + hostScreen[0]
            val dy = pad - cardScreen[1] - t + hostScreen[1]

            val rc = node.beginRecording(w, h) ?: run {
                XLog.w("card glass skipped: beginRecording null")
                return
            }
            try {
                rc.translate(dx, dy)
                hostView.draw(rc)
                node.endRecording()
                glassReady = true
                invalidate()
                XLog.i("card glass ok rect=${(r - l).toInt()}x${(b - t).toInt()} d=${dx.toInt()},${dy.toInt()}")
            } catch (th: Throwable) {
                node.setRenderEffect(null)
                glassReady = false
                XLog.w("card glass capture failed", th)
            }
        }
    }

    /**
     * 胶囊的一半：只保留朝外一侧的全圆角，半径按实际高度算，所以胶囊变高变矮都贴合。
     */
    private class HalfCapsuleDrawable(
        private val leftSide: Boolean,
        private val normalColor: Int,
        private val pressedColor: Int,
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val rect = RectF()
        private var pressed = false
        private var alphaValue = 255

        override fun draw(canvas: Canvas) {
            val h = bounds.height().toFloat()
            if (h <= 0f) return
            val radius = h / 2f
            rect.set(bounds)
            path.reset()
            val radii = if (leftSide) {
                floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
            } else {
                floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
            }
            path.addRoundRect(rect, radii, Path.Direction.CW)
            paint.color = withAlpha(if (pressed) pressedColor else normalColor)
            canvas.drawPath(path, paint)
        }

        private fun withAlpha(color: Int): Int {
            val a = (color ushr 24) * alphaValue / 255
            return (a shl 24) or (color and 0x00FFFFFF)
        }

        override fun isStateful(): Boolean = true

        override fun onStateChange(state: IntArray): Boolean {
            val now = state.contains(android.R.attr.state_pressed)
            if (now != pressed) {
                pressed = now
                invalidateSelf()
            }
            return true
        }

        override fun setAlpha(alpha: Int) {
            if (alphaValue == alpha) return
            alphaValue = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * 渐变动作图标：斜向渐变圆角底 + 白色符号 + 顶部一层很轻的柔光。
     * 走 HyperOS 默认图标那条路——底色本身有颜色和过渡，符号是白的，不再垫白底。
     * 配色刻意避开蓝紫：青蓝＝浏览器、橙＝复制、绿＝分享、灰＝这一边什么都不做。
     * 按 24×24 设计稿缩放：块画在 1.2..22.8、圆角 6.2、符号线宽 2.2。
     */
    private class GradientTileGlyphDrawable(
        private val baseTop: Int,
        private val baseBottom: Int,
        private val symbol: (Canvas, Paint, Float) -> Unit,
    ) : Drawable() {

        private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xFFFFFFFF.toInt()
        }
        private val rect = RectF()
        private val clip = Path()

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val size = minOf(w, h)
            val scale = size / 24f
            canvas.save()
            canvas.translate(bounds.left + (w - size) / 2f, bounds.top + (h - size) / 2f)

            val corner = 6.2f * scale
            val left = 1.2f * scale
            val right = 22.8f * scale
            rect.set(left, left, right, right)

            // 1. 斜向渐变底
            body.shader = LinearGradient(
                left, left, right, right,
                baseTop, baseBottom,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(rect, corner, corner, body)
            body.shader = null

            // 2. 顶部柔光，很轻的一层，别做成玻璃
            clip.reset()
            clip.addRoundRect(rect, corner, corner, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            val sheenBottom = left + (right - left) * 0.48f
            sheen.shader = LinearGradient(
                0f, left, 0f, sheenBottom,
                0x40FFFFFF, 0x00FFFFFF,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(left, left, right, sheenBottom, sheen)
            sheen.shader = null
            canvas.restore()

            ink.strokeWidth = 2.2f * scale
            symbol(canvas, ink, scale)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            body.alpha = alpha
            sheen.alpha = alpha
            ink.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            body.colorFilter = colorFilter
            sheen.colorFilter = colorFilter
            ink.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * 单色描边小图标：胶囊某一半需要自绘图形时用（其他应用 / 复制 / 分享 / 无动作）。
     * 统一按 24×24 的设计稿缩放，线宽固定 1.8，和 [BrowserGlyphDrawable] 的观感保持一致。
     */
    private class StrokeGlyphDrawable(
        private val colorInt: Int,
        private val body: (Canvas, Paint, Float) -> Unit,
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorInt
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val size = minOf(w, h)
            val scale = size / 24f
            canvas.save()
            canvas.translate(bounds.left + (w - size) / 2f, bounds.top + (h - size) / 2f)
            paint.strokeWidth = 1.8f * scale
            body(canvas, paint, scale)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * 兜底用的通用浏览器图标：圆角窗口 + 顶部地址栏，单色描边，按 bounds 等比缩放。
     * 只在识别不到系统默认浏览器（例如用户设成「每次询问」）时才会用到。
     */
    private class BrowserGlyphDrawable(private val colorInt: Int) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorInt
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val size = minOf(w, h)
            val scale = size / 24f
            val offsetX = bounds.left + (w - size) / 2f
            val offsetY = bounds.top + (h - size) / 2f

            canvas.save()
            canvas.translate(offsetX, offsetY)
            paint.strokeWidth = 1.8f * scale
            val inset = 2.6f * scale
            rect.set(inset, inset, size - inset, size - inset)
            val corner = 4.2f * scale
            canvas.drawRoundRect(rect, corner, corner, paint)
            // 地址栏分隔线
            canvas.drawLine(inset + 0.4f * scale, 9.2f * scale, size - inset - 0.4f * scale, 9.2f * scale, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
