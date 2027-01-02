package io.github.sol01st.nobrowser.data

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.sol01st.nobrowser.R
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.BrowserResolver
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.CustomTabs
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.SmallWindow
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.hook.CopyDirectHook

/**
 * 自绘的「打开 XX」悬浮气泡（不走系统 cue、自己绘制 UI 的方案）。
 *
 * 为什么不复用 aicr 的气泡：那条 cue 由系统渲染，触摸事件在 aicr 的容器里就被消费掉了，
 * 没法可靠地做拖动。自己加一个 overlay 窗口，手势、位置、样式全部可控。
 *
 * 触发来自 Xposed 侧（系统剪贴板写入，或 aicr 读取剪贴板兜底），通过
 * ChooserPosProvider 的 show 方法进来。服务常驻（前台通知），这样跨进程调用时
 * 不会撞上 Android 12+ 的后台启动前台服务限制。
 */
class BubbleOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var bubble: View? = null
    /** 入场扩窗用的外层容器（窗口 root）。气泡本体是 [bubble]，贴在容器左侧。 */
    private var bubbleRoot: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var hideRunnable: Runnable? = null
    /** 入场动画的三条 animator：用户在动画没跑完时就按下，得先把它们收尾再给按压反馈。 */
    private var introAnims: List<android.animation.Animator> = emptyList()
    /** 入场动画的落点 x（窗口终态位置）。动画中途被打断时要靠它把窗口拉回来。 */
    private var introBaseX = Int.MIN_VALUE
    /** 正在淡出的旧气泡：给下一次 show 兜底，避免它没来得及 removeView 就漏在窗口上。 */
    private var fading: View? = null
    /** 点击后正在发启动请求：期间气泡保持可见（系统据此放行），同时挡住重复点击。 */
    private var opening = false

    /** 用户记住的目标 y。键盘避让只在气泡存活期间临时夹住，不改这个值，收起键盘能回原位。 */
    private var desiredY = 0
    private var imeWatch: Runnable? = null
    /** 推迟启动键盘轮询的定时器：入场滑入期间不查，见 [scheduleImeWatch]。 */
    private var imeStart: Runnable? = null
    /** 气泡出现的时间点：头 1 秒内加密查询键盘位置。 */
    private var watchStartAt = 0L

    /** 键盘顶边在屏幕上的 y（0 = 没有键盘）；悬浮窗自己拿不到 ime inset，只能靠 root 查 WMS。 */
    private var lastIme = 0
    @Volatile
    private var imeBusy = false
    /**
     * root 通道读成功过一次就只用它。
     *
     * 两条通道必须互斥：反射读不到时会给出 0，root 又给出真实值，两边各写一次
     * 就是键盘弹起时气泡上下闪。root 能明确区分「键盘不在」和「没读到」，比反射可靠。
     */
    @Volatile
    private var rootImeOk = false
    /** 反射连续读不到的次数：攒够 3 次才认定键盘真的收起了，避免单次抖动把气泡拉回原位。 */
    private var zeroStreak = 0
    private val imeIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "bubble-ime").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        // 气泡服务是独立进程：语言要自己读一份，否则这里拼出来的文案永远是中文
        LangState.load(this)
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 这个服务是常驻的：语言在 onCreate 读的那份会过期。
        // 每次弹气泡前重读一次，用户切了语言不用等服务重启。
        LangState.load(this)
        // 关闭「规则总开关」时用来收掉已经浮在屏幕上的气泡
        if (intent?.getBooleanExtra(EXTRA_HIDE, false) == true) {
            removeBubble()
            return START_STICKY
        }
        val pkg = intent?.getStringExtra(EXTRA_PKG)
        val url = intent?.getStringExtra(EXTRA_URL)
        // pkg 允许为空：没命中规则时就是空包名，气泡改显示默认浏览器
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) ?: false
        if (!url.isNullOrBlank()) {
            handler.post {
                display(pkg.orEmpty(), url)
                // 诊断入口：显示后直接走点击那条路，方便在 shell 里核对真正拉起了什么
                if (auto) handler.postDelayed({ open(pkg.orEmpty(), url) }, 300)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        removeBubble()
        // 正在淡出的那份不等动画了：服务都要销毁，留着就是漏在窗口上
        fading?.let { runCatching { windowManager.removeView(it) } }
        fading = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- 气泡

    private fun display(pkg: String, url: String) {
        if (!Settings.canDrawOverlays(this)) {
            android.util.Log.w(TAG, "no overlay permission")
            return
        }
        removeBubble()

        val pm = packageManager
        // 气泡的 pkg 是 Xposed 侧传进来的，它用的是那份可能还没刷新的规则缓存：
        // 规则刚被关掉时缓存里仍是旧目标（迅雷/夸克），图标就会和实际跳转对不上
        // （显示迅雷、点开却跳星海，或者反过来）。这里以磁盘上的配置为准再匹配一次，
        // 保证「气泡上显示的是谁」就是「点下去要打开谁」。
        val store = RuleStore(this)
        val rules = if (store.loadRulesEnabled()) store.loadDispatch() else emptyList()
        val fresh = UrlUtil.matchDispatch(url, rules, DispatchRule.FROM_COPY)
        val uiPkg = fresh?.target.orEmpty()
        if (uiPkg != pkg) dbg("display pkg=${pkg.ifBlank { "-" }} -> ${uiPkg.ifBlank { "browser" }}")
        // uiPkg 为空 = 没命中任何规则，改弹「用浏览器打开」：图标用系统默认浏览器
        // 目标应用被卸载时同样降级成浏览器：否则 label 只能退回包名（「打开 com.chat.xxx」），
        // 配默认安卓机器人图标，根本看不出是应用没了，点下去才回退浏览器，两层不一致。
        val uiInstalled = uiPkg.isNotBlank() &&
            runCatching { pm.getApplicationInfo(uiPkg, 0) }.isSuccess
        val targetPkg = if (uiInstalled) uiPkg else resolveBrowserPkg(UrlUtil.findUri(url) ?: url)
        val appInfo = runCatching { pm.getApplicationInfo(targetPkg, 0) }.getOrNull()
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?: Str.t("浏览器")

        val density = resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        val icon = ImageView(this).apply {
            val drawable = appInfo?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
                ?: runCatching { pm.defaultActivityIcon }.getOrNull()
            drawable?.let { setImageDrawable(it) }
            layoutParams = LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt())
        }
        val text = TextView(this).apply {
            // 应用名和「打开」保持同一颜色，不再用原来的蓝色区分。
            // 试过按图标主色取色：一堆应用图标主色都是红，气泡里一片红，反而难看；
            // 固定蓝也没必要——两层同色更干净，浅色底黑字、深色底白字都可读。
            val dark = isDark()
            val base = if (dark) Color.WHITE else Color.parseColor("#1A1A1A")
            val openWord = Str.t("打开")
            val span = android.text.SpannableStringBuilder(openWord + label)
            this.text = span
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            // 中等偏粗，和官方气泡的字重接近（纯 BOLD 在小字号上会糊）
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(base)
            setPadding((8 * density).toInt(), 0, 0, 0)
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GlassBubbleDrawable(isDark(), 26f * density, density)
            // 不再设 elevation：透明悬浮窗里的 elevation 阴影每帧都要离屏重算，而动画收尾
            // （scale 回到 1、阴影面积最大）正好压在落位那一帧上。边缘交给玻璃膜自己的描边。
            addView(icon)
            addView(text)
            setOnClickListener { open(pkg, url) }
            setOnTouchListener(dragListener())
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            // 贴右边：gravity=END 时 x 是「距右边界」的偏移，尽量对齐官方气泡
            gravity = Gravity.TOP or Gravity.END
            x = (6 * resources.displayMetrics.density).toInt()
            val savedY = UiPrefs.bubbleY(this@BubbleOverlayService)
            desiredY = if (savedY >= 0) {
                savedY
            } else {
                (resources.displayMetrics.heightPixels * 0.62f).toInt()
            }
            y = desiredY
            // 让窗口参与 ime inset 的分发，这样 view 上的 onApplyWindowInsets 才可能拿到键盘高度
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { fitInsetsTypes = WindowInsets.Type.ime() }
            }
        }

        // 悬浮窗能不能收到 ime inset 因机型而异（本机实测恒为 0），能收到才接管位置
        row.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                // 统一换算成「键盘顶边在屏幕上的 y」，0 表示没有键盘
                val top = if (ime > 0) {
                    screenRealHeight() - ime
                } else {
                    0
                }
                // 只有真的读到高度时才接管位置：多数机型这里恒为 0，
                // 让它每次布局都写 0 会把反射算出来的位置反复冲掉。
                if (ime > 0 && top != lastIme) {
                    lastIme = top
                    clampAboveIme()
                }
            }
            insets
        }

        // 入场：位移交给气泡本体的 translationX（跑在渲染线程，不会像每帧 updateViewLayout
        // 那样掉帧）。做法：窗口(root)换成一层容器并加宽 enterSlide、右缘伸出屏幕外，气泡
        // 贴容器左侧；气泡 translationX 从 +enterSlide（屏外）滑到 0（贴右），全程在窗口内
        // 不被裁。加宽的那截在屏幕右外侧，不挡点击；窗口稳态就保持这个尺寸，拖动/飞出照旧。
        val enterSlide = (ENTER_SLIDE_DP * density).toInt()
        // 容器 = 窗口 root，气泡本体贴它左侧；lp.width 设具体值时容器不会被背景拉宽。
        // 必须给 row 明确的 FrameLayout.LayoutParams(WRAP_CONTENT, 贴左上)：
        // 否则 row 带着原来的 WindowManager.LayoutParams 加进来，类型不匹配会被 FrameLayout
        // 换成默认 MATCH_PARENT → 气泡背景拉满容器宽（880px），右半伸出屏幕被裁成一半。
        val host = android.widget.FrameLayout(this).apply {
            addView(
                row,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START,
                ),
            )
        }
        // introBaseX = 扩窗后窗口的稳态 x（比贴右基准左移 enterSlide）。
        // 打断时 settleIntroX 会把 lp.x 拉回这里，气泡 translationX 归零后正好贴右。
        introBaseX = lp.x - enterSlide
        // 先铺透明最小态：addView 那一帧不可见，post 里扩窗+起动画，不会闪一下。
        row.alpha = 0f
        row.scaleX = ENTER_SCALE_START
        row.scaleY = ENTER_SCALE_START

        runCatching { windowManager.addView(host, lp) }.onSuccess {
            bubble = row
            bubbleRoot = host
            params = lp
            // 等 row 量出真实宽度后一次性扩窗（只改一次窗口，不是每帧）。
            row.post {
                if (bubble !== row) return@post
                val bubbleW = row.width.coerceAtLeast(1)
                lp.width = bubbleW + enterSlide
                lp.x = introBaseX
                runCatching { windowManager.updateViewLayout(host, lp) }
                // 容器贴左时 bubble 的左缘 = 窗口左缘；让 bubble 视觉贴右需右移：
                // 容器宽 = bubbleW + enterSlide，bubble 贴左 → 它右缘 = 窗口左 + bubbleW；
                // 窗口右缘 = 窗口左 + bubbleW + enterSlide（在屏外），故 bubble 初始贴左即
                // 位于稳态贴右位置左侧 enterSlide 处。要让它从屏外滑入，起始 translationX
                // 反而应把它推到窗口右缘 → +enterSlide，滑到 0 落在贴右位置。
                row.translationX = enterSlide.toFloat()
                // 动画全程用硬件层：alpha/scale 变化时 View 不再每次自建离屏层，
                // 也不用在 alpha 到 1.0 那一帧销毁它。实测 alpha 到 1.0 发生在 565ms，
                // 恰好是位移早已归零、画面本来静止的时刻，销毁离屏层要重新提交一次纹理，
                // 这一帧就是「最后一下顿」。硬件层全程在位，合成路径一条到底。
                runCatching { row.setLayerType(View.LAYER_TYPE_HARDWARE, null) }
                // 位移走渲染线程；淡入、缩放与位移同步收尾。
                // 三条动画的时长和插值器完全一致：这样 alpha/scale 不会在位移还没走完时
                // 提前到终值（那会让视图丢掉带 alpha 的离屏层，合成路径中途换挡＝落位顿一下）。
                introAnims = listOf(
                    android.animation.ObjectAnimator.ofFloat(
                        row, View.TRANSLATION_X, enterSlide.toFloat(), 0f,
                    ).apply {
                        duration = ENTER_MS
                        // 长距离滑入：开头快、末段慢，落位不生硬
                        interpolator = DecelerateInterpolator(ENTER_FACTOR)
                        start()
                    },
                    android.animation.ObjectAnimator.ofFloat(row, View.ALPHA, 0f, 1f).apply {
                        duration = ENTER_MS
                        interpolator = DecelerateInterpolator(ENTER_FACTOR)
                        start()
                    },
                    android.animation.ObjectAnimator.ofPropertyValuesHolder(
                        row,
                        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, ENTER_SCALE_START, 1f),
                        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, ENTER_SCALE_START, 1f),
                    ).apply {
                        duration = ENTER_MS
                        interpolator = DecelerateInterpolator(ENTER_FACTOR)
                        // 关层必须在动画结束的下一帧：本帧画面已经静止，此时把硬件层退回
                        // 普通绘制不会被看见。直接在 onAnimationEnd 里关会在当前帧内触发重绘。
                        addListener(object : android.animation.AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: android.animation.Animator) {
                                row.post { runCatching { row.setLayerType(View.LAYER_TYPE_NONE, null) } }
                            }
                        })
                        start()
                    },
                )
            }
            // 先按当前输入法高度夹一次（纯本地计算，不 fork），保证键盘开着时气泡不会出现在
            // 键盘底下；随后气泡存活期间持续跟随键盘的弹出 / 收起。
            row.post { clampAboveIme() }
            // 但**入场滑入期间不轮询**：有 root 时每一轮都要 fork 一次 `su -c dumpsys`，
            // 760ms 的动画里要塞下 5～6 次，落位那一帧正好被抢 CPU，观感就是滑到右边停住时
            // 掉一下帧。这里只用反射读一次（主线程、几微秒、不起进程）兜住键盘已打开的情况，
            // 周期轮询推迟到落位之后（见 scheduleImeWatch）。
            runCatching { refreshImeFromReflect() }
            scheduleImeWatch()
            hideRunnable = Runnable { removeBubble(animated = true) }.also {
                handler.postDelayed(it, UiPrefs.bubbleShowSeconds(this@BubbleOverlayService) * 1000L)
            }
            // 复制一次就能在「日志」里看到完整判定：命中哪条规则、识别出什么链接、
            // 302 展开后是什么、最终要启动什么。用户报「不跳转」时让他把这几行发过来即可。
            dbg("show pkg=$pkg label=$label y=${lp.y} w=${row.width} text=${url.take(100)}")
            preExpand(url)
        }.onFailure {
            android.util.Log.w(TAG, "addView failed", it)
        }
    }

    /**
     * 找「默认浏览器」的包名。
     *
     * 具体探法统一放在 [BrowserResolver]，气泡、通知、hook 共用一份，
     * 免得同一份链接在气泡上显示 Via、在超级岛上显示「浏览器」。
     */
    private fun resolveBrowserPkg(url: String): String =
        BrowserResolver.resolve(this, url) ?: ""

    /**
     * 反射 InputMethodManager#getInputMethodWindowVisibleHeight()。
     *
     * 这是悬浮窗不靠 root 唯一有可能读到键盘高度的口子（隐藏 API，可能被 hiddenapi 限制拦掉）。
     * 拿不到就返回 0，不影响气泡正常显示。
     */
    private fun imeHeightReflect(): Int = runCatching {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val method = imm.javaClass.getDeclaredMethod("getInputMethodWindowVisibleHeight")
        method.isAccessible = true
        (method.invoke(imm) as? Int) ?: 0
    }.getOrDefault(0)

    /** 屏幕物理高度（含状态栏）。displayMetrics 会少掉状态栏那一截，拿它算键盘顶边会偏上。 */
    private fun screenRealHeight(): Int = runCatching {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        dm.heightPixels
    }.getOrDefault(resources.displayMetrics.heightPixels)

    /**
     * 主线程问一次键盘高度，读到就更新 lastIme（键盘顶边）。
     *
     * @return true 表示这次读到了有效高度。
     *
     * 读不到时**不能**直接把 lastIme 写成 0：root 通道在同一轮里可能已经写进了真实值，
     * 两边一来一回就是「键盘弹起时气泡上下闪」。这里改成连续 [IME_ZERO_CONFIRM] 次都读不到
     * 才认定键盘收起，过滤掉键盘动画期间的空窗。
     */
    private fun refreshImeFromReflect(): Boolean {
        if (bubble == null) return false
        val height = imeHeightReflect()
        val realH = screenRealHeight()
        if (height in 1..realH) {
            zeroStreak = 0
            val top = realH - height
            if (top != lastIme) {
                lastIme = top
                clampAboveIme()
            }
            return true
        }
        if (lastIme != 0 && ++zeroStreak >= IME_ZERO_CONFIRM) {
            zeroStreak = 0
            lastIme = 0
            clampAboveIme()
        }
        return false
    }

    /**
     * 从 dumpsys 里读输入法窗口顶边（需要 root）。
     *
     * 悬浮窗在 Android 上拿不到 ime inset（实测 view inset 和 currentWindowMetrics 都是 0），
     * 只有 WMS 的 InsetsSource 里有真实 frame，所以退一步用 root 读。
     * 返回 -1 表示没读到（没 root / 命令失败），0 表示键盘不在。
     */
    private fun imeTopFromRoot(): Int {
        val out = RootShell.capture(
            "dumpsys window displays 2>/dev/null | grep -m1 'type=ime'",
        ) ?: return -1
        if (!out.contains("visible=true")) return 0
        // 取 visibleFrame 而不是 frame：dumpsys 里 ime 的 frame=[0,0][0,0] 是空框，
        // 真实位置在 visibleFrame=[0,1688][1156,2510]。用 frame= 的正则永远匹配到空框、
        // 拿到 y=0，等于一直上报「没有键盘」，和反射通道一冲就是键盘弹起时气泡上下闪。
        val m = Regex("visibleFrame=\\s*\\[\\d+,(\\d+)\\]").find(out) ?: return -1
        return m.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: -1
    }

    /** 后台线程查一次键盘顶边，结果回主线程应用（su 会阻塞，不能在主线程跑）。 */
    private fun refreshImeFromRoot() {
        if (imeBusy) return
        imeBusy = true
        imeIo.execute {
            val hasRoot = runCatching { RootShell.hasRoot() }.getOrDefault(false)
            val top = if (hasRoot) runCatching { imeTopFromRoot() }.getOrDefault(-1) else -1
            handler.post {
                imeBusy = false
                if (bubble == null) return@post
                // root 能明确区分「键盘不在(0)」和「没读到(-1)」：没读到就保持上一次的值。
                // 以前把 -1 一律归成 0，等于每轮把气泡按回原位一次，正是闪光的一半来源。
                if (hasRoot && top >= 0) rootImeOk = true
                if (top < 0) return@post
                if (top != lastIme) {
                    lastIme = top
                    clampAboveIme()
                }
            }
        }
    }

    /** 键盘弹起时把气泡抬到键盘上方；不动 desiredY，所以键盘收起能回到用户记的位置。 */
    /** 窗口操作的 root：入场扩窗后是容器 [bubbleRoot]，否则就是气泡本体 [bubble]。 */
    private fun winRoot(): View? = bubbleRoot ?: bubble

    private fun clampAboveIme() {
        val view = bubble ?: return
        val lp = params ?: return
        val screenH = screenRealHeight()
        val height = if (view.height > 0) view.height else (44 * resources.displayMetrics.density).toInt()
        val margin = (10 * resources.displayMetrics.density).toInt()
        // lastIme 存的是「键盘顶边 y」，0 = 没有键盘
        val hasIme = lastIme in 1 until screenH
        val limit = (if (hasIme) lastIme else screenH) - height - margin
        val target = if (hasIme) minOf(desiredY, limit) else desiredY
        if (target != lp.y) {
            lp.y = target.coerceAtLeast(0)
            winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
        }
    }

    /**
     * 气泡存活期间定时查键盘顶边，随键盘弹出 / 收起跟随。
     *
     * 两条通道**互斥**：root 读成功过（[rootImeOk]）就只用 root，不再调反射。
     * 否则反射读不到时写 0、root 写真实值，一来一回气泡就在两个位置之间闪。
     */
    private fun startImeWatch() {
        stopImeWatch()
        val runnable = object : Runnable {
            override fun run() {
                if (bubble == null) return
                if (rootImeOk) {
                    refreshImeFromRoot()
                } else if (!refreshImeFromReflect()) {
                    refreshImeFromRoot()
                }
                // 键盘刚弹起时查得密一点，跟着动画走；之后两级退避。
                // 每轮 root 查询要 fork 一个 su + dumpsys，气泡挂 5 秒的话这样能省掉一多半。
                val elapsed = android.os.SystemClock.elapsedRealtime() - watchStartAt
                val next = when {
                    elapsed < 1200L -> 150L
                    elapsed < 3000L -> 500L
                    else -> 1000L
                }
                handler.postDelayed(this, next)
            }
        }
        imeWatch = runnable
        watchStartAt = android.os.SystemClock.elapsedRealtime()
        // 立刻查一次，别让用户先看到 400ms 的错位
        handler.post(runnable)
    }

    /**
     * 推迟启动键盘轮询：入场滑入结束之后，再等一个稳定期才第一次查。
     *
     * 有 root 时每轮轮询都要 fork 一次 `su -c "dumpsys window displays"`（实测 16～20ms 的重活）。
     * 早前把它推到「动画结束后 40ms」，正好落在用户刚看到气泡显示完整的那一刻：
     * 进程 fork 抢 CPU 与内存带宽，紧接着 `clampAboveIme` 还可能触发一次 updateViewLayout，
     * 观感就是落位那一下顿住。这里留 [IME_WATCH_SETTLE_MS] 的静默期，落位彻底稳定后再开始查。
     * 代价只是键盘若刚好在这半秒内弹起，气泡会晚半秒抬起来，比落位卡顿划算。
     */
    private fun scheduleImeWatch(delayMs: Long = ENTER_MS + IME_WATCH_SETTLE_MS) {
        imeStart?.let { handler.removeCallbacks(it) }
        val start = object : Runnable {
            override fun run() {
                imeStart = null
                if (bubble != null) startImeWatch()
            }
        }
        imeStart = start
        handler.postDelayed(start, delayMs)
    }

    private fun stopImeWatch() {
        imeWatch?.let { handler.removeCallbacks(it) }
        imeWatch = null
        imeStart?.let { handler.removeCallbacks(it) }
        imeStart = null
        lastIme = 0
        zeroStreak = 0
    }

    /** 入场动画没跑完就被按住：立刻落到终态，否则 ObjectAnimator 每帧把缩放写回去，按压看不出。 */
    private fun settleIntro(view: View) {
        if (introAnims.isEmpty()) return
        introAnims.forEach { runCatching { it.cancel() } }
        introAnims = emptyList()
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationY = 0f
        view.translationX = 0f  // 入场位移走 translationX，打断必须归零，否则气泡停在屏外
        settleIntroX(view)
    }

    /** 入场位移中途被打断：把窗口挪回终态 x，否则气泡会停在偏屏幕外的位置。 */
    private fun settleIntroX(@Suppress("UNUSED_PARAMETER") view: View) {
        val lp = params ?: return
        if (introBaseX == Int.MIN_VALUE || lp.x == introBaseX) return
        lp.x = introBaseX
        winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
    }

    /**
     * 收起气泡。
     *
     * [animated] = true 时先做 130ms 的淡出 + 微缩 + 上浮，再真正 removeView；超时、被新一次复制
     * 顶替、点击跳转后的收尾都走这条，避免「啪一下没了」。滑走（flyOut）与 service 销毁仍用
     * 瞬间移除：前者动画里已经把 alpha 打到 0，后者不能等动画。
     */
    private fun removeBubble(animated: Boolean = false) {
        stopImeWatch()
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        introAnims.forEach { runCatching { it.cancel() } }
        introAnims = emptyList()
        // 入场没跑完就被收掉：先把窗口 x 拉回终态，别让下一次 show 从半路起步
        bubble?.let { settleIntroX(it) }
        val view = bubble          // 气泡本体：淡出动画作用在它上面
        val root = bubbleRoot ?: view  // 窗口 root：addView/removeView 必须用容器
        bubble = null
        bubbleRoot = null
        params = null
        if (view == null || root == null) return
        if (!animated) {
            runCatching { windowManager.removeView(root) }
            return
        }
        // 上一次的淡出还没走完就来了新的：直接把它清掉，别在窗口上留两份
        fading?.let { runCatching { windowManager.removeView(it) } }
        fading = root
        val density = resources.displayMetrics.density
        android.animation.ObjectAnimator.ofPropertyValuesHolder(
            view,
            android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, view.alpha, 0f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, view.scaleX, view.scaleX * 0.94f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, view.scaleY, view.scaleY * 0.94f),
            android.animation.PropertyValuesHolder.ofFloat(
                View.TRANSLATION_Y,
                view.translationY,
                view.translationY - 6 * density,
            ),
        ).apply {
            duration = 180L
            interpolator = DecelerateInterpolator(1.3f)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    runCatching { windowManager.removeView(root) }
                    if (fading === root) fading = null
                }
            })
            start()
        }
    }

    /**
     * 手势分三种：
     * - 轻点：打开链接
     * - 没长按就横向滑：跟着手指走、越滑越淡，松手超过阈值就飞出去消失
     * - 长按 250ms 后拖动：上下挪位置，松手写回（和官方气泡一致）
     */
    private fun dragListener(): View.OnTouchListener {
        val density = resources.displayMetrics.density
        val slop = 10 * density
        // 划走阈值：26% 屏宽（≈300px）太远，手指根本划不到，改成 14%（≈160px/53dp）
        val dismissPx = (resources.displayMetrics.widthPixels * 0.14f).toInt()
        val margin = (10 * density).toInt()
        var downRawX = 0f
        var downRawY = 0f
        var baseX = 0
        var baseY = 0
        var armed = false
        var dragging = false
        var swiping = false
        var arm: Runnable? = null
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    baseY = params?.y ?: 0
                    armed = false
                    dragging = false
                    swiping = false
                    // 按下去给一点回缩，松手弹回：官方气泡按下也有同样的反馈。
                    // 注意只动 scaleX/scaleY，别碰 isPressed —— dispatchTouchEvent 先跑
                    // OnTouchListener、再跑 onTouchEvent，提前清掉 PFLAG_PRESSED 会吃掉 onClick。
                    settleIntro(view)
                    // 入场位移可能还没跑完：复位之后才记基准 x，否则回弹会停在屏幕外一截
                    baseX = params?.x ?: 0
                    view.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(110)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    val runnable = Runnable {
                        armed = true
                        // 进入拖动状态给一次长按反馈，免得用户不知道抓住了
                        runCatching {
                            view.performHapticFeedback(
                                android.view.HapticFeedbackConstants.LONG_PRESS,
                            )
                        }
                    }
                    arm = runnable
                    view.postDelayed(runnable, 250)
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val adx = kotlin.math.abs(dx)
                    val ady = kotlin.math.abs(dy)
                    if (!swiping) {
                        // 横向意图优先：横向位移压过纵向 1.5 倍、且超过 20dp，就判定为「要划走」。
                        // 以前只在「第一次超过 slop」那一刻判一次，人手指几乎不可能纯横向，
                        // 稍微带点纵向就永远进不了滑走分支；长按到点之后更是被强制当成拖动。
                        val grab = if (dragging) {
                            // 已经在拖动：只有明确的大幅横甩才改判，免得手抖把记下的位置弄丢
                            adx > slop * 6 && adx > ady * 2.5f
                        } else {
                            adx > slop * 2 && adx > ady * 1.5f
                        }
                        if (grab) {
                            arm?.let { view.removeCallbacks(it) }
                            armed = false
                            dragging = false
                            swiping = true
                        } else if (!armed &&
                            kotlin.math.hypot(dx.toDouble(), dy.toDouble()) > slop
                        ) {
                            // 纵向为主：取消长按，交回点击流程
                            arm?.let { view.removeCallbacks(it) }
                        }
                    }
                    if (swiping) {
                        params?.let { lp ->
                            // 气泡贴右（gravity=END），右滑把 x 推向更负。原来这里
                            // coerceAtLeast(-view.width) 只允许滑出一个气泡宽，再扣掉入场
                            // 伸出屏幕的 enterSlide，右滑可用位移不足阈值，永远差一点弹回。
                            // 放宽限制，允许滑出屏幕，左右滑对称。
                            lp.x = baseX - dx.toInt()
                            winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
                        }
                        // 越滑越淡，滑到阈值附近基本透明
                        val solid = 1f - (adx / (dismissPx * 1.4f)).coerceIn(0f, 1f)
                        view.alpha = solid.coerceAtLeast(0.12f)
                        return@OnTouchListener true
                    }
                    if (armed) {
                        dragging = true
                        val screenH = screenRealHeight()
                        val bubbleH = if (view.height > 0) view.height else (44 * density).toInt()
                        // 键盘弹着的时候拖不进键盘区，上限正好卡在键盘上沿
                        val upper = if (lastIme in 1 until screenH) lastIme - bubbleH - margin else screenH - 40
                        params?.let { lp ->
                            lp.y = (baseY + dy.toInt()).coerceIn(0, upper.coerceAtLeast(0))
                            winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
                        }
                        return@OnTouchListener true
                    }
                    false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    arm?.let { view.removeCallbacks(it) }
                    armed = false
                    // 松开就弹回原大小（滑走分支里随后会把 alpha 打到 0，这里不影响）
                    view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    when {
                        swiping -> {
                            swiping = false
                            val moved = (params?.x ?: baseX) - baseX
                            // 出屏判定：气泡贴右，右滑把它推出右边界、左滑推出左边界，
                            // 越过边界一小截（气泡宽 1/4）就算滑走，不必滑满固定像素。
                            // 保留位移阈值兜底，左滑/快速甩动行为不变。
                            val loc = IntArray(2)
                            view.getLocationOnScreen(loc)
                            val screenW = resources.displayMetrics.widthPixels
                            val outRight = (loc[0] + view.width - screenW).coerceAtLeast(0)
                            val outLeft = (-loc[0]).coerceAtLeast(0)
                            val out = maxOf(outRight, outLeft)
                            if (out > view.width * 0.25f || kotlin.math.abs(moved) > dismissPx) {
                                flyOut(moved.toFloat())
                            } else {
                                // 没滑够就平滑弹回原位；直接跳回看着像卡了一下
                                val from = params?.x ?: baseX
                                android.animation.ValueAnimator.ofInt(from, baseX).apply {
                                    duration = 160
                                    interpolator = DecelerateInterpolator(1.6f)
                                    addUpdateListener { a ->
                                        params?.let { lp ->
                                            lp.x = a.animatedValue as Int
                                            winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
                                        }
                                    }
                                    start()
                                }
                                view.animate().alpha(1f).setDuration(140).start()
                            }
                            true
                        }

                        dragging -> {
                            dragging = false
                            params?.let {
                                desiredY = it.y
                                UiPrefs.setBubbleY(this, it.y)
                            }
                            // 松手再确认一次，保证不会停在键盘下面
                            clampAboveIme()
                            true
                        }

                        else -> false
                    }
                }

                else -> false
            }
        }
    }

    /** 滑走：继续朝滑动方向甩出屏幕，同时淡出，结束后移除气泡。 */
    private fun flyOut(movedX: Float) {
        val view = bubble ?: return
        val lp = params ?: return
        stopImeWatch()
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        val dir = if (movedX > 0) 1 else -1
        @Suppress("DEPRECATION")
        val targetX = lp.x + dir * (resources.displayMetrics.widthPixels + view.width)
        val startX = lp.x
        val anim = android.animation.ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { a ->
                lp.x = a.animatedValue as Int
                winRoot()?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    removeBubble()
                }
            })
        }
        view.animate().alpha(0f).setDuration(180).start()
        anim.start()
    }

    /**
     * 落盘诊断。
     *
     * release 包里 R8 会删掉所有 android.util.Log 调用，出问题时一行日志都看不到；
     * 这里直接写 filesDir/hook.log（和设置页「日志」读的是同一个文件），
     * 用户把日志贴出来就能定位卡在哪一步。
     */
    /** 显示气泡时顺手把「命中 → 展开 → 最终地址」算一遍写进日志，不点气泡也能排查。 */
    private fun preExpand(text: String) {
        try {
            dbg("preExpand step1")
            val rules = RuleStore(this).loadDispatch()
            dbg("preExpand step2 rules=${rules.size}")
            val rule = UrlUtil.matchDispatch(text, rules, DispatchRule.FROM_COPY)
            val uri = UrlUtil.findUri(text) ?: text
            dbg("match rules=${rules.size} rule=${rule?.name ?: "(none)"} uri=$uri")
            if (rule != null && rule.resolve302 && uri.startsWith("http", true)) {
                Thread {
                    val expanded = UrlUtil.followRedirects(uri)
                    // 和真正点击时的 open() 走同一条计算路径：先按展开后的地址重新匹配，
                    // 命中别的规则就用新规则展开。只按原规则展开会把「淘宝短链 → 闲鱼」
                    // 打成 taobao://…h5Url=闲鱼地址，日志看着对、点下去不对。
                    val next = if (rule.redistribute && expanded != uri) {
                        UrlUtil.matchDispatch(expanded, rules, DispatchRule.FROM_COPY) ?: rule
                    } else {
                        rule
                    }
                    val finalUrl = UrlUtil.expandDispatch(expanded, next, text)
                    dbg(
                        "expand $uri -> $expanded -> ${next.name}/" +
                            (finalUrl.ifBlank { "(捕获组为空，会回退当前链接)" }),
                    )
                }.apply { isDaemon = true }.start()
            } else if (rule != null) {
                dbg("final ${UrlUtil.expandDispatch(uri, rule, text).ifBlank { "(捕获组为空，回退原链接)" }}")
            }
        } catch (t: Throwable) {
            val c = t.cause
            dbg("preExpand failed: ${t.javaClass.simpleName}/${t.message} cause=${c?.javaClass?.simpleName}/${c?.message}")
        }
    }

    private fun dbg(line: String) = appendLog("bubble", line)

    /**
     * 直达记录：日志页「复制」那一栏读的就是这些行。
     *
     * system_server 侧的复制触发拿不到宿主 context（provider 会按 uid 拒掉），
     * 所以「检测到复制」这一步写不了；这里记的是气泡真正经手的那次点击：
     * 命中哪条规则、准备交给谁、最后成没成。
     * */
    private fun logDirect(
        targetPkg: String?,
        rule: DispatchRule?,
        action: String,
        url: String,
        result: String,
        via: String? = null,
    ) {
        if (!UiPrefs.logging(this)) return
        val line = directHead(targetPkg, rule, action, url) +
            " result=" + result +
            (via?.let { " via=$it" } ?: "")
        appendLog("direct", line)
    }

    /**
     * 记录行的前半段（不含 result / via）。
     *
     * 走跳板启动时，这半段由这里拼好交给 [ForwardActivity]：跳板在真正
     * startActivity 之后再补上真实结果。否则外层只能写个「已发起」，
     * 日志里看着是 ok，实际什么都没打开。
     */
    private fun directHead(
        targetPkg: String?,
        rule: DispatchRule?,
        action: String,
        url: String,
    ): String = buildString {
        append("pkg=").append(targetPkg?.ifBlank { null } ?: "-")
        append(" rule=").append(rule?.name?.ifBlank { null } ?: "-")
        append(" action=").append(action)
        append(" url=").append(url)
    }

    private fun appendLog(tag: String, line: String) = HookLogFile.append(this, tag, line)

    private fun open(pkg: String, text: String) {
        // 不要在这里就 removeBubble：气泡是 ExLink 唯一「屏幕上还看得见」的东西，
        // 系统只在发起方有可见窗口时才放行跨应用启动。先删气泡的话，等 302 展开
        // （0.4~1 秒）结束再发启动请求时 ExLink 已经算纯后台，请求会被直接取消
        // （logcat: Abort background activity starts / result code=102）。隐藏改到 launch 之后。
        if (opening) return
        opening = true
        // 点击已经生效的提示：淡到 55%（原来是直接赋值，视觉上是一跳）
        bubble?.let { view -> view.animate().alpha(0.55f).setDuration(160).start() }
        // 顺手停掉「到点自动消失」的计时：这次点击可能要先联网展开短链（0.4~1 秒，网络差时更久），
        // 计时器要是中途把气泡收了，展开完再发启动请求时就又变成「纯后台」，前功尽弃。
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        val store = RuleStore(this)
        // 总开关关掉时按空规则表处理：直接交给浏览器，和「规则全部失效」的语义保持一致
        val rules = if (store.loadRulesEnabled()) store.loadDispatch() else emptyList()
        // 气泡拿到的是复制时的原文（口令/磁力/地址都可能夹着一堆别的内容），
        // 真正要打开的是里面识别出来的那一条链接。
        val uri = UrlUtil.findUri(text) ?: text
        val rule = UrlUtil.matchDispatch(text, rules, DispatchRule.FROM_COPY)
        dbg("open uri=$uri rule=${rule?.name ?: "none"}/${rule?.action ?: "-"}")
        // 短链先展开：得物那种 dw4.co 目标应用根本不认，要换成 302 之后的真实地址。
        // followRedirects 是阻塞网络调用，必须离开主线程。
        if (rule != null && rule.resolve302 && uri.startsWith("http", true)) {
            Thread {
                val expanded = runCatching { UrlUtil.followRedirects(uri) }.getOrDefault(uri)
                dbg("expand $uri -> $expanded")
                // 展开后重新匹配：短链本身看不出目标（m.tb.cn 既可能是淘宝商品、
                // 也可能是闲鱼口令），沿用原规则套模板会张冠李戴。
                val next = if (rule.redistribute && expanded != uri) {
                    UrlUtil.matchDispatch(expanded, rules, DispatchRule.FROM_COPY) ?: rule
                } else {
                    rule
                }
                if (next.name != rule.name) dbg("redistribute ${rule.name} -> ${next.name}")
                handler.post { launch(pkg, text, expanded, next) }
            }.apply { isDaemon = true }.start()
            return
        }
        launch(pkg, text, uri, rule)
    }

    /**
     * 起步的外层包装：**启动请求发出去之后**才隐藏气泡。
     *
     * 气泡在屏幕上的这段时间就是 ExLink 的「可见窗口」，系统据此放行跨应用启动；
     * 发完再延迟 400ms 收掉，既不给系统「纯后台」的口子，也让用户在展开期间看到
     * 气泡变半透明，知道点击已经生效了。
     */
    private fun launch(pkg: String, text: String, openUrl: String, rule: DispatchRule?) {
        try {
            doLaunch(pkg, text, openUrl, rule)
        } finally {
            handler.postDelayed({
                opening = false
                removeBubble(animated = true)
            }, 400L)
        }
    }

    /** 真正的起步；[openUrl] 可能是短链展开后的地址。 */
    private fun doLaunch(pkg: String, text: String, openUrl: String, rule: DispatchRule?) {
        // 仅当命中规则显式启用时，才请求 system_server 清空剪贴板并读回确认；失败则取消启动。
        if (rule?.clearClipboardBeforeJump == true) {
            val cleared = CopyDirectHook.clearClipboardViaSystem(this)
            dbg("system clipboard clear before Taobao: $cleared")
            if (!cleared) {
                logDirect(rule.target, rule, rule.action, openUrl, "clipboard_clear_failed", "cancelled")
                return
            }
        }
        val store = RuleStore(this)
        // 小窗几何（设置页「使用小窗打开」关掉时为 null）：目标应用、跳板、浏览器兜底共用一份。
        // 包名给系统算几何（MiuiMultiWindowUtils 按目标 App 定方向/尺寸/缩放）；没规则时取浏览器。
        val smallPkg = rule?.target ?: runCatching { resolveBrowserPkg(openUrl) }.getOrNull()
        val small = SmallWindow.bundle(this, store.loadSmallWindowMode().forCopy, smallPkg)
        // Custom Tabs 只在没走小窗时用（小窗优先，理由同 HookEngine.openExternal）。
        // 气泡是服务、没有宿主 Activity，启动必然带 NEW_TASK，
        // Custom Tabs 在这里只剩界面形态，返回落点和普通打开一致。
        val customTabs = small == null && store.loadCustomTabs()
        val actionName = rule?.action ?: "browser"
        // 每个出口都留一条直达记录，日志页的「复制」那一栏才有内容
        fun record(result: String, via: String? = null, targetPkg: String? = rule?.target) {
            logDirect(targetPkg, rule, actionName, openUrl, result, via)
        }
        // 目标应用已经卸载：气泡上显示的已经是浏览器，这里也必须直接交给浏览器，
        // 别再 setPackage 之后让系统回一句「找不到应用」再兜底。
        if (rule != null &&
            runCatching { packageManager.getApplicationInfo(rule.target, 0) }.isFailure
        ) {
            record("fallback", "browser", targetPkg = null)
            dbg("target not installed -> browser")
            openBrowser(openUrl, small, customTabs)
            return
        }
        // 规则要用捕获组拼深链，但这段文本给不出参数（微信常把分享链接截成
        // `…/api/web/share` 这种只剩接口基地址的残片）：以前是把原始地址塞给目标
        // 应用，应用判无效后自己转浏览器或干脆不响应，看起来就是「点了没反应」。
        // 直接交浏览器，行为可预期。口令类（OPEN_COPY）不涉及模板，跳过。
        if (rule != null && rule.action != DispatchRule.OPEN_COPY &&
            UrlUtil.expandOrNull(openUrl, rule, text) == null
        ) {
            record("expand-fail", "browser")
            dbg("expand-fail pkg=${rule.target} rule=${rule.name} -> browser")
            openBrowser(openUrl, small, customTabs)
            return
        }
        val intent = if (rule != null) {
            val intent = when (rule.action) {
                DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, openUrl)
                }

                DispatchRule.OPEN_COPY -> {
                    // 口令、验证码这类纯文本：剪贴板里本来就是原文，这里只把目标应用带到前台，
                    // 它会自己读剪贴板（支付宝口令就是这么工作的）。故意不再写一次剪贴板，
                    // 否则又会触发一轮复制监听、再弹一个气泡。
                    // 必须用 getLaunchIntentForPackage 拿带 component 的启动意图：
                    // 支付宝的 LAUNCHER 没声明 DEFAULT，用 MAIN + LAUNCHER + 包名去解析会失败。
                    val launch = packageManager.getLaunchIntentForPackage(rule.target)
                    if (launch == null) {
                        record("fallback", "browser")
                        openBrowser(openUrl, small, customTabs)
                        return
                    }
                    launch
                }

                DispatchRule.OPEN_SCHEME -> {
                    // 捕获组没取到时 expandDispatch 返回空串：这时不能把残废地址发出去
                    // （得物收到空的 spuId 会自己再跳一次浏览器，看起来就是「点了没反应」），
                    // 直接回退到当前链接，让目标应用自己决定收不收。
                    val expanded = UrlUtil.expandDispatch(openUrl, rule, text).ifBlank { openUrl }
                    dbg("scheme $openUrl -> $expanded")
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(expanded.ifBlank { rule.scheme })).apply {
                        // http(s) 深链（得物 m.dewu.com 那类）要求 BROWSABLE 才能命中
                        if (expanded.startsWith("http", true)) addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                }

                else -> {
                    // 「直接启动」也要走链接重写：百度网盘那种规则是 action=view + 模板，
                    // 以前这里直接用原始 http 链接，模板被忽略，网盘自然收不到、最后退回浏览器。
                    val expanded = UrlUtil.expandDispatch(openUrl, rule, text).ifBlank { openUrl }
                    dbg("view $openUrl -> $expanded")
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(expanded)).apply {
                        if (expanded.startsWith("http", true)) addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                }
            }
            // OPEN_COPY 用的是系统给的启动意图（自带 component），再 setPackage 会把 component 清掉，
            // 变成「按包名解析 LAUNCHER」，支付宝这类没声明 DEFAULT 的应用会直接解析失败。
            if (rule.action != DispatchRule.OPEN_COPY) {
                if (rule.activity.isNotBlank() && rule.action != DispatchRule.OPEN_SEND) {
                    intent.setClassName(rule.target, rule.activity)
                } else {
                    intent.setPackage(rule.target)
                }
            }
            intent
        } else {
            // 没命中规则：只交给「真的能当浏览器」的应用。
            // 不能拿气泡传进来的 pkg —— 那是 Xposed 侧的旧缓存目标（可能是迅雷/夸克），
            // 规则已经关掉时它会被当成浏览器直接用，表现就是「规则关了还跳迅雷」。
            val browser = resolveBrowserPkg(openUrl)
            // 没命中规则落到浏览器：开了 Custom Tabs 且这个浏览器支持就换形态，
            // 不支持（intent 返回 null）照旧普通打开，浏览器还是同一个。
            (if (customTabs) CustomTabs.intent(this, openUrl, browser) else null)
                ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse(openUrl)).apply {
                    if (browser.isNotBlank()) setPackage(browser)
                }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // 给 system_server 侧认领：同包已有小窗就复用（adopt），新建的做几何看护。
        if (small != null) intent.putExtra(Constants.EXTRA_FREEFORM, true)

        // 不碰 root：悬浮窗权限本身就是后台启动的合法豁免项，system_server 侧还有放行 hook；
        // 而 am start 带不了小窗几何（launchBounds），小窗会退回系统默认的窄尺寸、内容被放大。
        // 这里原本挂着「用 root 加速」开关，开关已经从界面删掉，残留的两条 am start 分支一并清掉。
        dbg("small=$small ${intent.dataString}")

        // 后台服务直接 startActivity 会被系统拦掉（logcat: Abort background activity starts from <uid>）。
        // PendingIntent 带着「可见窗口时允许启动」的声明，系统的 ALLOW_IF_VISIBLE 判定
        // 对气泡这种可见悬浮窗通常放行，这一条通道就够用。
        //
        // 注意：不要再套一层自己的透明跳板 Activity 转发——跳板 finish 掉会把刚拉起来的目标
        // 一起带走，表现就是「跳到一半又退回」。跳板只在 PendingIntent 真的失败时兜底。
        // 首选：气泡自己用 PendingIntent 直接发目标。
        // options 里带着小窗几何和 android.pendingIntent.backgroundActivityAllowed=1，
        // 加上气泡本身就是可见悬浮窗、system_server 侧还有我们的后台启动放行 hook，
        // 这一步通常就能落地——全程不经过 ExLink 自己的 Activity，主界面不会被拉到前台。
        // 以前这段排在跳板后面，等于从来没机会执行，所有复制跳转都得先让 ExLink 露脸。
        if (pendingStart(intent, small)) {
            record("ok", "pending")
            dbg("launch via pendingIntent")
            return
        }

        // 没有 root：临时跳板先让自己处于前台，再启动目标。
        // HyperOS 的 wakepath 只在「调用方没有可见窗口」时才弹确认框，
        // 跳板在前台时它直接放行（百度网盘那条已经验证过）。
        // 实测：HyperOS 对「后台服务直接启动目标」一律吞掉（send 不报错、Activity 不出现），
        // 但允许自己先把一个 Activity 拉到前台，再由它启动目标——此时调用方有可见窗口，
        // wakepath 直接放行。所以跳板不是兜底，而是没有 root 时的唯一可行路径。
        val jump = ForwardActivity.wrap(
            this,
            intent,
            openUrl,
            directHead(rule?.target, rule, actionName, openUrl),
            small,
        )
        if (pendingStart(jump)) {
            // 这里只记「已发起」：真实结果由跳板在 startActivity 之后补一行。
            // 以前这里直接写 result=ok，启动失败时日志会骗人。
            record("queued", "forward")
            dbg("launch via forward")
            return
        }

        val handler = intent.resolveActivity(packageManager)
        if (handler == null) {
            record("fallback", "browser", targetPkg = null)
            dbg("unresolved -> browser ${intent.dataString}")
            toast(Str.t("目标应用不接受此链接，改用浏览器"))
            openBrowser(openUrl, small, customTabs)
            return
        }
        runCatching {
            if (small != null) startActivity(intent, small) else startActivity(intent)
        }.onSuccess {
            record("ok", "start")
        }.onFailure {
            record("failed", "start")
            dbg("startActivity failed ${it.javaClass.simpleName}")
            toast(Str.t("启动失败：%s", it.javaClass.simpleName))
            openBrowser(openUrl, small, customTabs)
        }
    }

    /**
     * 用 PendingIntent 启动目标。
     *
     * 后台应用直接 startActivity 会被 ActivityTaskManager 拒绝（日志 Abort background activity
     * starts from <uid>），用户看到的就是点了没反应。PendingIntent 默认按 ALLOW_IF_VISIBLE 判定：
     * 发起时本应用有可见窗口（我们的气泡正好可见）就放行，比走 root 或依赖系统 hook 都稳。
     */
    private fun pendingStart(intent: Intent, small: android.os.Bundle? = null): Boolean = runCatching {
        // requestCode 每次都不同：固定 0 会复用上一次的 PendingIntent token，
        // 第一次能起、第二次 send 到一个已结束的记录，表现成「时好时坏」。
        val requestCode = (android.os.SystemClock.uptimeMillis() % Int.MAX_VALUE).toInt()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        // 小窗几何和「后台启动豁免」都在同一个 options 里：SmallWindow 生成时已经带上
        // setPendingIntentBackgroundActivityStartMode，这里直接复用，不再二次合并
        // （ActivityOptions.fromBundle 是隐藏 API，进程里解不掉）。
        val opts = small ?: runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic()
                o.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
                o.toBundle()
            } else {
                null
            }
        }.getOrNull()
        val pi = if (opts != null) {
            PendingIntent.getActivity(this, requestCode, intent, flags, opts)
        } else {
            PendingIntent.getActivity(this, requestCode, intent, flags)
        }
        pi.send()
        true
    }.getOrElse {
        dbg("pendingIntent failed " + it.javaClass.simpleName + " " + it.message)
        false
    }

    /** 兜底：规则目标起不来时至少让用户看到浏览器打开了网页。 */
    private fun openBrowser(
        url: String,
        small: android.os.Bundle? = null,
        customTabs: Boolean = false,
    ) {
        val intent = ((if (customTabs) CustomTabs.intent(this, url) else null)
            ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (small != null) intent.putExtra(Constants.EXTRA_FREEFORM, true)
        // 小窗：root 的 am start 带不了 launchBounds，会退回系统默认的窄小窗（内容放大）；
        // 走 PendingIntent（气泡可见时放行）才能把几何一起带过去。
        if (small != null) {
            if (pendingStart(intent, small)) return
            runCatching { startActivity(intent, small) }
            return
        }
        runCatching { startActivity(intent) }
    }

    private fun toast(msg: String) {
        runCatching {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun isDark(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, Str.t("复制气泡"), NotificationManager.IMPORTANCE_MIN),
            )
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pi = intent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return Notification.Builder(this, CHANNEL_ID)
            // 透明小图标：前台服务的通知去不掉，但状态栏那一格可以留空
            .setSmallIcon(R.drawable.ic_stat_blank)
            .setContentTitle(Str.t("复制气泡"))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(true)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
    }

    companion object {
        private const val TAG = "ExLinkBubble"
        private const val CHANNEL_ID = "bubble_overlay"
        private const val NOTIFICATION_ID = 1001
        /** 入场：从贴边侧滑回来 + 淡入，位移距离与时长。 */
        private const val ENTER_SLIDE_DP = 170

        /**
         * 入场时长：位移、淡入、缩放**必须同时结束**。
         *
         * 早前是位移 760ms、淡入与缩放 620ms。620/760≈82%，动画进行到八成时 alpha 和 scale
         * 就到终值，视图丢掉带 alpha 的离屏层，合成路径中途换挡。
         * 现在三条一起收尾，配合全程硬件层，落位只有一次状态变化。
         */
        private const val ENTER_MS = 480L

        /**
         * 三路共用的减速曲线。
         *
         * 这个值决定「末段还有没有在动」。埋点实测 1.8 时：位移在 469ms 就归零，
         * 而 alpha 还要从 0.9984 爬到 1.0 直到 561ms —— 最后 90ms 里画面是静止的，
         * 只有透明度在不可见地微调，手感上就是「快到了却停住不动」。
         * 1.15 让末段保留约七成速度（1.8 只剩三成），一路滑进去而不是蹭着停。
         */
        private const val ENTER_FACTOR = 1.15f

        private const val ENTER_SCALE_START = 0.86f

        /** 落位后的静默期：这段时间内不做任何 fork / 窗口更新，让落位这一下干净收尾。 */
        private const val IME_WATCH_SETTLE_MS = 900L

        /** 反射连续读不到几次才认定键盘真的收起（约 3 × 400ms），过滤键盘动画期间的空窗。 */
        private const val IME_ZERO_CONFIRM = 3

        @Volatile
        private var instance: BubbleOverlayService? = null

        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_URL = "url"
        private const val EXTRA_AUTO = "auto"
        private const val EXTRA_HIDE = "hide"

        /** 收掉当前气泡：关闭规则总开关时调用，避免它挂到自动消失才没。 */
        fun hide(context: Context) {
            if (instance == null) return
            val intent = Intent(context, BubbleOverlayService::class.java).putExtra(EXTRA_HIDE, true)
            runCatching { context.startService(intent) }
        }

        /**
         * 跨进程调用的入口。
         *
         * 不依赖静态实例：直接把内容塞进 Intent 让服务自己处理，
         * 这样即使 app 进程刚被回收、服务刚重建也不会丢（之前 show 用静态 instance
         * 判断，进程一换就永远是 null，气泡一次都不显示）。
         */
        fun show(context: Context, pkg: String, url: String, autoOpen: Boolean = false): Boolean {
            val intent = Intent(context, BubbleOverlayService::class.java)
                .putExtra(EXTRA_PKG, pkg)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_AUTO, autoOpen)
            return runCatching {
                if (instance == null) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            }.getOrDefault(false)
        }

        fun isRunning(): Boolean = instance != null
    }
}
