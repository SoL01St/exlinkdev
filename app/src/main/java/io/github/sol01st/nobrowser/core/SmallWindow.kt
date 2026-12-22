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
 * 现在宽高都与系统默认小窗一致（宽 1.0 屏宽、高 0.737 屏高），横竖屏共用一组。
 * 曾经放大到 1.05 / 0.78 想让视觉更大，但复用已有小窗时 resize 只改 task bounds、
 * 显示层不重排，比系统默认多出的部分会被裁（issue #17：微信聊天框→相册右侧头像、
 * 右下角按钮、底部输入栏显示不全）。别降到 1.0 以下，那会让 App 拿到半屏的 sw、
 * 界面整页重排放大。
 */
object SmallWindow {

    /** 总开关（代码级）。用户开关走配置项 `smallWindow`，见 [bundle] 的 enabled 参数。 */
    const val ENABLED = true

    /** freeform。小米把它显示成系统小窗。 */
    private const val WINDOWING_MODE_FREEFORM = 5

    /**
     * 宽高都取系统默认小窗几何（系统给微信/Via 的默认 bounds 是
     * Rect(174,273)-(1330,2123)：宽 1156 = 整屏宽、高 1850 ≈ 0.737 屏高）。
     *
     * 曾用 1.05 / 0.78（视觉更大一档），但比系统默认多出来的部分在「复用已有小窗」时
     * 会被裁：显示层已按旧 bounds 建好，resize 只改 task bounds、不重排显示层。
     * 宽多 5% → 右侧内容被裁；高多 0.043 → 底栏被裁（issue #17）。
     *
     * 视觉尺寸 = bounds × mFreeformScale(0.7)，别降到 1.0 以下——那会让 App 拿到
     * 半屏的 sw、界面整页重排放大。横竖屏共用同一组宽高比，只有垂直位置不同。
     */
    private const val WIDTH = 1.0f
    private const val HEIGHT = 0.737f

    /**
     * 水平位置。视觉位置 = bounds 左上角（不缩放），视觉宽 = 屏宽 × 0.7 × 宽比，
     * 所以居中的 left = 屏宽 × (1 - 0.7 × [WIDTH]) / 2；宽比 1.0 时为 15%。
     */
    private const val X = 0.15f

    /** 竖屏靠上：系统默认 top 273 / 屏高 2510 ≈ 0.109，状态栏下方留一点余量。 */
    private const val PORTRAIT_Y = 0.109f

    /** 横屏对齐系统默认：系统横屏给的小窗 top = 95 / 屏高 1156 ≈ 0.082。 */
    private const val LANDSCAPE_Y = 0.082f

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
            // getRealSize() 本机实测**已经带旋转**（横屏 2510x1156、竖屏 1156x2510），
            // 直接可用。曾经加了「rotation 90/270 就交换」，反而把对的换错，
            // 导致横屏小窗按竖屏几何打开（字巨大 + 下半屏空白）。
            // 只在「宽高方向与 rotation 矛盾」时才交换，给不感知旋转的 ROM 兜底。
            val rotated = display.rotation == android.view.Surface.ROTATION_90 ||
                display.rotation == android.view.Surface.ROTATION_270
            val needSwap = rotated != (size.x > size.y)
            if (needSwap) {
                val swap = size.x
                size.x = size.y
                size.y = swap
            }
            XLog.i("small window: rot=${display.rotation} real=${size.x}x${size.y} swapped=$needSwap")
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
     *
     * 宽高比横竖屏共用（都等于系统默认小窗），只有垂直位置不同：竖屏靠上、横屏也靠上。
     */
    fun rectFor(width: Int, height: Int): Rect? {
        if (width <= 0 || height <= 0) return null
        val yRatio = if (height >= width) PORTRAIT_Y else LANDSCAPE_Y
        val left = (width * X).toInt()
        val top = (height * yRatio).toInt()
        val pw = (width * WIDTH).toInt().coerceAtLeast(100)
        val ph = (height * HEIGHT).toInt().coerceAtLeast(100)
        return Rect(left, top, left + pw, top + ph)
    }
}
