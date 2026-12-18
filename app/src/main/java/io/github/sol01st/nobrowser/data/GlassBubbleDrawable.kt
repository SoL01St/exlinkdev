package io.github.sol01st.nobrowser.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * 复制气泡的「伪液态玻璃」背景。
 *
 * 真折射做不到：气泡跑在模块自己的进程里，它浮在别的应用上面，
 * Android 不允许跨应用读窗口像素（要真折射只能 root 截屏，代价太大）。
 * 所以这里用纯 Canvas 画一层「玻璃膜」来还原那种观感：
 *
 * - 半透明底：整体偏实，底下内容只隐约透出
 * - 竖向受光渐变：只保留上亮，不做下沉的暗部
 * - 左上角斜向柔光：模拟环境反射
 * - 顶部内高光：光从上方来的感觉
 * - 边缘描边：实色细线，不再用渐变 rim light
 *
 * 描边为什么是实色：原来那版用竖向渐变 rim light（上白下灰），
 * 浅色模式下上半段是纯白，压在 #E6FFFFFF 的浅底上等于没有边。
 * 改成实色细线，浅色 15% 黑、深色 15% 白，两头都看得见。
 */
class GlassBubbleDrawable(
    private val dark: Boolean,
    cornerRadiusPx: Float,
    density: Float,
) : Drawable() {

    private val corner = cornerRadiusPx
    private val boundsRect = RectF()
    private val path = Path()

    /** 半透明底。 */
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 竖向受光渐变的三段色：上亮 → 透明 → 透明。bounds 变了才重建 shader。 */
    private val fillGradientColors: IntArray

    /** 竖向受光渐变（只上亮）。 */
    private val fillGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 顶部内高光。 */
    private val topGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 左上角斜向柔光。 */
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 边缘描边：实色细线。 */
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val d = density

    /**
     * 玻璃膜的整体缓存。
     *
     * 那 5 层（半透底、竖向渐变、斜向柔光、顶部高光、描边）全宽叠加，每帧都要对
     * 「气泡宽度 × 高度」这一整块做 5 次混合。入场动画里 scale 从 0.86 涨到 1，
     * 面积越来越大，恰好在落位前那几帧顶到最贵（实测 GPU 一帧 10.6ms，
     * 120Hz 屏只有 8.3ms 预算）。这 5 层内容是纯静态的、只跟尺寸有关，
     * 所以画一次到 Bitmap 缓存起来，之后每帧只 drawBitmap 一次。
     */
    private var cache: Bitmap? = null

    /** 描边在半透明缓存里也要预乘好，见 [rebuildCache]。 */
    private val cachePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    init {
        if (dark) {
            // 更实的底：深色 #B0，几乎不透，靠高光撑玻璃感
            fillPaint.color = Color.parseColor("#B01B1B1E")
            topGlowPaint.shader = LinearGradient(
                0f, 0f, 0f, 2.4f * d,
                intArrayOf(
                    Color.parseColor("#4AFFFFFF"),
                    Color.parseColor("#1AFFFFFF"),
                    Color.TRANSPARENT,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
            specPaint.shader = LinearGradient(
                0f, 0f, 72f * d, 32f * d,
                intArrayOf(Color.parseColor("#22FFFFFF"), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP,
            )
            strokePaint.color = Color.parseColor("#26FFFFFF")
        } else {
            fillPaint.color = Color.parseColor("#E6FFFFFF")
            topGlowPaint.shader = LinearGradient(
                0f, 0f, 0f, 2.4f * d,
                intArrayOf(
                    Color.parseColor("#D2FFFFFF"),
                    Color.parseColor("#9AFFFFFF"),
                    Color.TRANSPARENT,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
            specPaint.shader = LinearGradient(
                0f, 0f, 72f * d, 32f * d,
                intArrayOf(Color.parseColor("#99FFFFFF"), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP,
            )
            strokePaint.color = Color.parseColor("#26000000")
        }
        // 0.5dp 取整并保底 1px：3x 屏上 0.5*3=1.5，直接 toInt 会截成 1
        strokePaint.strokeWidth = (0.5f * d).roundToInt().coerceAtLeast(1).toFloat()

        // 渐变颜色在这里就解析好：draw 里不能再 parseColor，那是每帧一次字符串解析
        fillGradientColors = if (dark) {
            intArrayOf(Color.parseColor("#2CFFFFFF"), Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            intArrayOf(Color.parseColor("#5CFFFFFF"), Color.TRANSPARENT, Color.TRANSPARENT)
        }
    }

    /**
     * bounds 一变就重建圆角路径、竖向渐变 shader 和整张玻璃膜缓存，draw 里只负责贴图。
     *
     * 以前这些都在 draw 里做：每帧 new 一个 `LinearGradient`、每帧 `parseColor` 解析字符串、
     * 每帧 `addRoundRect`，再对整块做 5 次全尺寸混合。入场动画 760ms 里 alpha/scale 一直在变，
     * 面积最大的那几帧（落位前）直接顶破 120Hz 的 8.3ms 预算。
     */
    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.isEmpty) {
            fillGradientPaint.shader = null
            path.reset()
            recycleCache()
            return
        }
        boundsRect.set(bounds)
        path.reset()
        path.addRoundRect(boundsRect, corner, corner, Path.Direction.CW)
        fillGradientPaint.shader = LinearGradient(
            0f, boundsRect.top, 0f, boundsRect.bottom,
            fillGradientColors,
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP,
        )
        rebuildCache()
    }

    /** 把 5 层玻璃膜一次性画进 Bitmap；之后 draw 只贴这一张。 */
    private fun rebuildCache() {
        val b = bounds
        recycleCache()
        if (b.width() <= 0 || b.height() <= 0) return
        val bmp = runCatching {
            Bitmap.createBitmap(b.width(), b.height(), Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return
        val c = Canvas(bmp)
        // 缓存用局部坐标（0,0 起点），贴图时再平移回 bounds 的位置
        c.translate(-b.left.toFloat(), -b.top.toFloat())

        c.save()
        c.clipPath(path)

        // 1. 半透明底
        c.drawPath(path, fillPaint)

        // 2. 竖向受光渐变：只保留上亮，不要下沉的暗部
        c.drawPath(path, fillGradientPaint)

        // 3. 左上角斜向柔光（环境反射）
        c.drawPath(path, specPaint)

        // 4. 顶部内高光：贴着上边缘往下淡出
        c.save()
        c.translate(0f, boundsRect.top)
        c.drawRect(0f, 0f, boundsRect.width(), 2.4f * d, topGlowPaint)
        c.restore()

        c.restore()

        // 5. 边缘描边：实色细线，描在形状内沿
        val half = strokePaint.strokeWidth / 2f
        c.drawRoundRect(
            boundsRect.left + half,
            boundsRect.top + half,
            boundsRect.right - half,
            boundsRect.bottom - half,
            (corner - half).coerceAtLeast(0f),
            (corner - half).coerceAtLeast(0f),
            strokePaint,
        )

        cache = bmp
    }

    private fun recycleCache() {
        cache?.let { if (!it.isRecycled) it.recycle() }
        cache = null
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val bmp = cache
        if (bmp == null || bmp.isRecycled) {
            // 缓存没建起来（极少数分配失败）：退回一次性绘制，至少画得出来
            canvas.save()
            canvas.clipPath(path)
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, fillGradientPaint)
            canvas.drawPath(path, specPaint)
            canvas.restore()
            return
        }
        canvas.drawBitmap(bmp, b.left.toFloat(), b.top.toFloat(), cachePaint)
    }

    override fun setAlpha(alpha: Int) {
        cachePaint.alpha = alpha
        fillPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
