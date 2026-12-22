package io.github.sol01st.nobrowser.core

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import io.github.sol01st.nobrowser.hook.XLog

/**
 * 「以小窗打开」的出口。
 *
 * 几何不再按屏幕比例自己猜，而是调系统自己的小窗算法（miui-framework.jar 的
 * `android.util.MiuiMultiWindowUtils`，2026-12-22 反编译本机 dex 核对过签名）：
 *
 * - `getActivityScreenOrientation(ctx, pkg)` + `isOrientationLandscape` 决定这次小窗
 *   按哪个方向算 —— 系统看的是「App 自己的方向」（launcher activity 的 screenOrientation），
 *   不是屏幕方向。横屏下开竖版 App，系统给的仍是竖版小窗（1156x1734 那类），
 *   而按屏幕方向硬算就是 2510x852 的扁条（横屏小窗「压扁」的由来）。
 * - `getCustomFreeformRect(ctx, MIN, MIN, land, pkg, true, false)` 给 bounds（系统默认
 *   位置 + 尺寸，含边距、可显示区、已有小窗避让）；拿不到再用 [rectFor] 手算。
 * - `getOriFreeformScale(ctx, land, true, false, pkg)` 给图层缩放（竖屏 0.7，横屏是
 *   (竖版宽 x 0.7)/横屏宽 的补偿值）；「大小」的真身其实是这个 scale，拖边角改的也是它，
 *   不是 bounds（memoryFreeform / HyperCeiler 都已实证）。
 * - 再补 `setMiuiConfigFlag(2)` 与 `getActivityOptionsInjector().setFreeformScale(scale)`
 *   `setNormalFreeForm(true)`，与系统 `MiuiMultiWindowUtils.makeActivityOptions()` 一致。
 *
 * 为什么不直接调 `getActivityOptions()`：那条入口有 `checkAuthority()`，第三方 App 的
 * 包名必须在小米的授权名单里，否则直接返回 null（HyperCeiler 能调是因为它在 system_server
 * 里、uid 1000 不算第三方）。所以我们只调上面这些不设权限闸的公开静态方法自己拼 options。
 *
 * 为什么必须带 freeformScale：不设时系统按默认/上次记忆，横屏几何配竖屏 scale 就变形。
 *
 * 回退路径（[rectFor]）的教训保留：宽高别超过系统默认（曾经 1.05 / 0.78），复用已有小窗时
 * resize 只改 task bounds、显示层不重排，多出来的部分会被裁（issue #17：右侧头像、右下角按钮、
 * 底部输入栏显示不全）；也别低于 1.0 屏宽，App 会拿到半屏的 sw、界面整页重排放大。
 */
object SmallWindow {

    /** 总开关（代码级）。用户开关走配置项 `smallWindow`，见 [bundle] 的 enabled 参数。 */
    const val ENABLED = true

    /** freeform。小米把它显示成系统小窗。 */
    private const val WINDOWING_MODE_FREEFORM = 5

    /** ActivityOptions.setMiuiConfigFlag(2)：小窗启动用的系统标记 */
    private const val MIUI_CONFIG_FLAG = 2

    private const val MIUI_WINDOW_UTILS = "android.util.MiuiMultiWindowUtils"

    /**
     * 回退几何：系统默认小窗（系统给微信/Via 的默认 bounds 是
     * Rect(174,273)-(1330,2123)：宽 1156 = 整屏宽、高 1850 ≈ 0.737 屏高）。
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
                "Landroid/util/MiuiMultiWindowUtils",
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
     * [targetPkg] 是这次要打开的目标 App 包名：系统的小窗几何按目标 App 算（方向、尺寸、
     * 缩放的参数选择都看它）。拿不到就退回手算比例 [rectFor]。
     */
    fun bundle(context: Context, enabled: Boolean = ENABLED, targetPkg: String? = null): Bundle? {
        if (!ENABLED || !enabled) return null
        bypassHiddenApi()
        return runCatching {
            val opts = systemOptions(context, targetPkg) ?: manualOptions(context, targetPkg)
            // PendingIntent 路径要用同一个包：「气泡可见时放行」这一条必须一起带上，
            // 否则后台服务发起的启动会被系统直接吞掉。普通 startActivity 带它也无害。
            if (Build.VERSION.SDK_INT >= 34) {
                opts.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
            }
            opts.toBundle()
        }.onFailure { XLog.w("small window: build options failed", it) }.getOrNull()
    }

    /**
     * 用系统自己的算法构造小窗 options：位置、大小、方向、缩放全由系统定。
     *
     * 返回 null 表示这条通路不可用（包名为空 / 反射失败 / 拿不到屏幕），调用方走 [manualOptions]。
     */
    private fun systemOptions(context: Context, targetPkg: String?): ActivityOptions? {
        if (targetPkg.isNullOrBlank()) return null
        return runCatching {
            val cls = Class.forName(MIUI_WINDOW_UTILS)
            val displayCtx = displayAware(context)
            val landscape = isAppLandscape(cls, displayCtx, targetPkg)
            val rect = systemRectWith(cls, displayCtx, targetPkg, landscape) ?: return null
            val scale = systemScaleWith(cls, displayCtx, targetPkg, landscape)
            val opts = ActivityOptions.makeBasic()
            setFreeformMode(opts)
            opts.setLaunchBounds(rect)
            applyFreeformExtras(opts, scale)
            XLog.i("small window: system options pkg=$targetPkg land=$landscape rect=$rect scale=$scale")
            opts
        }.onFailure { XLog.w("small window: system options failed pkg=$targetPkg", it) }.getOrNull()
    }

    /** 回退路径：按屏幕比例手算 bounds，但同样补上系统同款的 config flag 与缩放。 */
    private fun manualOptions(context: Context, targetPkg: String?): ActivityOptions {
        val opts = ActivityOptions.makeBasic()
        setFreeformMode(opts)
        rect(context)?.let { opts.setLaunchBounds(it) }
        // 缩放：能问系统就问（同一份 getOriFreeformScale），问不到就传 null（不设）。
        val scale = runCatching {
            val pkg = targetPkg?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val cls = Class.forName(MIUI_WINDOW_UTILS)
            val displayCtx = displayAware(context)
            val land = isAppLandscape(cls, displayCtx, pkg)
            systemScaleWith(cls, displayCtx, pkg, land)
        }.getOrNull()
        applyFreeformExtras(opts, scale)
        return opts
    }

    /**
     * 给 system_server 侧的 FreeformNormalizer 用：系统自己算的小窗矩形（校正目标）。
     *
     * 与 [bundle] 的系统 options 走同一份 [systemRectWith]，保证「启动时传给系统的几何」
     * 与「事后校正用的几何」是同一来源。拿不到返回 null（调用方退回 [rectFor]）。
     *
     * 注意：这里不打日志（不碰 XLog / HookLog，system_server 进程里没它们的环境）。
     */
    fun systemRect(context: Context, targetPkg: String): Rect? = runCatching {
        if (targetPkg.isBlank()) return@runCatching null
        val cls = Class.forName(MIUI_WINDOW_UTILS)
        val displayCtx = displayAware(context)
        val landscape = isAppLandscape(cls, displayCtx, targetPkg)
        systemRectWith(cls, displayCtx, targetPkg, landscape)
    }.getOrNull()

    private fun setFreeformMode(opts: ActivityOptions) {
        val m = ActivityOptions::class.java
            .getDeclaredMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
        m.isAccessible = true
        m.invoke(opts, WINDOWING_MODE_FREEFORM)
    }

    /** 系统 makeActivityOptions 的附加项：setMiuiConfigFlag(2) + injector 的 scale / normalFreeForm。 */
    private fun applyFreeformExtras(opts: ActivityOptions, scale: Float?) {
        runCatching {
            opts.javaClass.getDeclaredMethod("setMiuiConfigFlag", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(opts, MIUI_CONFIG_FLAG)
        }
        runCatching {
            val inj = opts.javaClass.getDeclaredMethod("getActivityOptionsInjector")
                .apply { isAccessible = true }.invoke(opts)
            if (scale != null && scale > 0f) {
                inj.javaClass.getDeclaredMethod("setFreeformScale", Float::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(inj, scale)
            }
            runCatching {
                inj.javaClass.getDeclaredMethod("setNormalFreeForm", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(inj, true)
            }
        }
    }

    // ---------------------------------------------------------------- 系统小窗算法（反射）

    /** 系统按「App 自己的方向」决定小窗方向：launcher activity 的 screenOrientation。 */
    private fun isAppLandscape(cls: Class<*>, context: Context, pkg: String): Boolean =
        runCatching {
            val orientation = cls
                .getMethod("getActivityScreenOrientation", Context::class.java, String::class.java)
                .invoke(null, context, pkg) as? Int ?: return@runCatching false
            if (orientation < 0) return@runCatching false
            cls.getMethod("isOrientationLandscape", Int::class.javaPrimitiveType)
                .invoke(null, orientation) as? Boolean ?: false
        }.getOrDefault(false)

    /**
     * MiuiMultiWindowUtils.getCustomFreeformRect(ctx, left, top, isFreeformLandscape, pkg,
     * isNormalFreeForm, desktopActive)。left / top 传 Int.MIN_VALUE = 用系统默认位置。
     */
    private fun systemRectWith(
        cls: Class<*>,
        context: Context,
        pkg: String,
        landscape: Boolean,
    ): Rect? = runCatching {
        cls.getMethod(
            "getCustomFreeformRect",
            Context::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).invoke(null, context, Int.MIN_VALUE, Int.MIN_VALUE, landscape, pkg, true, false) as? Rect
    }.getOrNull()

    /** MiuiMultiWindowUtils.getOriFreeformScale(ctx, isFreeformLandscape, isNormalFreeForm, desktop, pkg)。 */
    private fun systemScaleWith(
        cls: Class<*>,
        context: Context,
        pkg: String,
        landscape: Boolean,
    ): Float? = runCatching {
        cls.getMethod(
            "getOriFreeformScale",
            Context::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            String::class.java,
        ).invoke(null, context, landscape, true, false, pkg) as? Float
    }.getOrNull()

    /**
     * MiuiMultiWindowUtils 的 getFreeFormAccessibleArea() 内部要 `context.getDisplay()`；
     * Service / Application context 上这个调用会抛 UnsupportedOperationException。
     * 用 DisplayManager 拿默认 display，再造一个 display context 给它用。
     */
    private fun displayAware(context: Context): Context {
        val has = runCatching { context.display != null }.getOrDefault(false)
        if (has) return context
        if (Build.VERSION.SDK_INT < 30) return context
        val display = runCatching {
            context.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        }.getOrNull() ?: return context
        return runCatching { context.createDisplayContext(display) }.getOrDefault(context)
    }

    // ---------------------------------------------------------------- 回退手算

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
     * 系统小窗算法拿不到时的回退目标；system_server 侧的 FreeformNormalizer 也用它兜底，
     * 保证「我们传给系统的 bounds」和「事后校正用的 bounds」不会两套数字打架。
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
