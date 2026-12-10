package io.github.sol01st.nobrowser.core

import android.content.Context
import android.app.ActivityOptions
import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import io.github.sol01st.nobrowser.hook.XLog

/**
 * 「以小窗打开」的出口。
 *
 * 几何直接照 HyperOS 4 系统小窗，不是估的：
 *
 * - freeform 任务先按 launchBounds 分配 configuration，再把整个任务按 mFreeformScale=0.7
 *   缩放显示。所以「窗口看起来多大」由 bounds × 0.7 决定，而「内容排版多大」只由 bounds 决定。
 * - 实测 bounds 宽 564（48.8% 屏宽）时 App 收到 sw188dp，界面按半屏重排，H5 整页放大；
 *   bounds 宽 1156（整屏宽，右侧溢出屏幕）时 App 收到 sw385dp，与全屏完全一致。
 * - 系统自己给微信 / Via 的小窗就是 Rect(285,617)-(1441,2467)：宽 100%、高 73.7%，
 *   缩放 0.7 后视觉 809 × 1295 —— 和微信小窗截图按像素量出来的 809 × 1297 对得上。
 *
 * 现在在那组实测数据上再放大一档（宽 1.05、高 0.78，视觉 73.5% × 54.6%），
 * 用户嫌 73.7% 那版偏小。宽度允许大于 1.0 屏宽（右侧溢出），只是布局 dp 变宽；
 * 千万别降到 1.0 以下，那会让 App 拿到半屏的 sw、界面整页重排放大。
 */
object SmallWindow {

    /** 总开关（代码级）。用户开关走配置项 `smallWindow`，见 [bundle] 的 enabled 参数。 */
    const val ENABLED = true

    /** freeform。小米把它显示成系统小窗。 */
    private const val WINDOWING_MODE_FREEFORM = 5

    /**
     * 尺寸比屏幕略大一点，视觉窗口从 70% 屏宽提到 73.5%：
     * 视觉尺寸 = bounds × mFreeformScale(0.7)，所以想更大只能加 bounds。
     *
     * 宽度允许 > 1.0 —— bounds 右侧溢出屏幕时 App 拿到的是更宽的 dp 布局
     * （内容排得下更多，元素本身视觉大小不变），不会再出现「按半屏重排放大」；
     * 那件事只发生在 bounds 宽 < 整屏宽的时候。别降到 1.0 以下。
     */
    private const val PORTRAIT_WIDTH = 1.05f
    private const val PORTRAIT_HEIGHT = 0.78f

    /**
     * 水平居中。视觉位置 = bounds 左上角（不缩放），视觉宽 = 屏宽 × 0.7 × 宽比，
     * 所以居中的 left = 屏宽 × (1 - 0.7 × [PORTRAIT_WIDTH]) / 2。
     */
    private const val PORTRAIT_X = 0.1325f

    /** 靠上：视觉顶 ≈ 11% 屏高，状态栏下方留一点余量。 */
    private const val PORTRAIT_Y = 0.11f

    private const val LANDSCAPE_WIDTH = 1.05f
    private const val LANDSCAPE_HEIGHT = 0.78f

    /** 横屏同样水平居中：left = 屏宽 × (1 - 0.7 × 宽比) / 2 = 13.25%。 */
    private const val LANDSCAPE_X = 0.1325f

    /** 横屏高度本来就紧，垂直方向居中：top = 屏高 × (1 - 0.78 × 0.7) / 2 ≈ 0.227。 */
    private const val LANDSCAPE_Y = 0.227f

    @Volatile
    private var bypassed = false

    /** 进程内解除隐藏 API 限制；成功过一次就不再重复。 */
    private fun bypassHiddenApi() {
        if (bypassed) return
        bypassed = runCatching {
            org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/app/ActivityOptions",
            )
            true
        }.onFailure { XLog.w("small window: hidden api bypass failed", it) }.getOrDefault(false)
    }

    /**
     * 构造小窗启动参数；关掉或任何一步失败都返回 null，调用方按原来的全屏方式启动。
     *
     * 返回 Bundle 而不是 ActivityOptions：它要同时能进 ATM 直调的 opAttrs 参数、
     * Context.startActivity 的 options、以及 PendingIntent 的 options。
     *
     * [context] 可以是 Activity，也可以是 Service 的 context —— 尺寸走 DisplayManager，
     * 不依赖 UI context。
     */
    fun bundle(context: Context, enabled: Boolean = ENABLED): Bundle? {
        if (!ENABLED || !enabled) return null
        bypassHiddenApi()
        return runCatching {
            val opts = ActivityOptions.makeBasic()
            val method = ActivityOptions::class.java
                .getDeclaredMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
            method.isAccessible = true
            method.invoke(opts, WINDOWING_MODE_FREEFORM)
            rect(context)?.let { opts.setLaunchBounds(it) }
            // PendingIntent 路径要用同一个包：「气泡可见时放行」这一条必须一起带上，
            // 否则后台服务发起的启动会被系统直接吞掉。普通 startActivity 带它也无害。
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                opts.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
            }
            opts.toBundle()
        }.onFailure { XLog.w("small window: build options failed", it) }.getOrNull()
    }

    /** 按屏幕比例算小窗矩形；拿不到屏幕尺寸就不设 bounds（交给系统定尺寸）。 */
    private fun rect(context: Context): Rect? = runCatching {
        val size = Point()
        val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealSize(size)
        } else {
            size.x = context.resources.displayMetrics.widthPixels
            size.y = context.resources.displayMetrics.heightPixels
        }
        rectFor(size.x, size.y)
    }.getOrNull()

    /**
     * 纯几何：给定屏幕像素宽高，算出目标 bounds。
     *
     * system_server 侧的 FreeformNormalizer 也调这个函数，保证「我们传给系统的 bounds」
     * 和「事后校正用的 bounds」永远是同一组数字，改比例不需要改两处。
     */
    fun rectFor(width: Int, height: Int): Rect? {
        if (width <= 0 || height <= 0) return null
        val portrait = height >= width
        val widthRatio = if (portrait) PORTRAIT_WIDTH else LANDSCAPE_WIDTH
        val heightRatio = if (portrait) PORTRAIT_HEIGHT else LANDSCAPE_HEIGHT
        val xRatio = if (portrait) PORTRAIT_X else LANDSCAPE_X
        val yRatio = if (portrait) PORTRAIT_Y else LANDSCAPE_Y
        val left = (width * xRatio).toInt()
        val top = (height * yRatio).toInt()
        val pw = (width * widthRatio).toInt().coerceAtLeast(100)
        val ph = (height * heightRatio).toInt().coerceAtLeast(100)
        return Rect(left, top, left + pw, top + ph)
    }
}
