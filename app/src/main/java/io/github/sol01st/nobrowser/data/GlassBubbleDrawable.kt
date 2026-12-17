package io.github.sol01st.nobrowser.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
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

    /** 竖向受光渐变（只上亮）。 */
    private val fillGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 顶部内高光。 */
    private val topGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 左上角斜向柔光。 */
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 边缘描边：实色细线。 */
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val d = density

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
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        boundsRect.set(b)
        path.reset()
        path.addRoundRect(boundsRect, corner, corner, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(path)

        // 1. 半透明底
        canvas.drawPath(path, fillPaint)

        // 2. 竖向受光渐变：只保留上亮，不要下沉的暗部
        fillGradientPaint.shader = LinearGradient(
            0f, boundsRect.top, 0f, boundsRect.bottom,
            if (dark) intArrayOf(
                Color.parseColor("#2CFFFFFF"),
                Color.TRANSPARENT,
                Color.TRANSPARENT,
            ) else intArrayOf(
                Color.parseColor("#5CFFFFFF"),
                Color.TRANSPARENT,
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillGradientPaint)

        // 3. 左上角斜向柔光（环境反射）
        canvas.drawPath(path, specPaint)

        // 4. 顶部内高光：贴着上边缘往下淡出
        canvas.save()
        canvas.translate(0f, boundsRect.top)
        canvas.drawRect(0f, 0f, boundsRect.width(), 2.4f * d, topGlowPaint)
        canvas.restore()

        canvas.restore()

        // 5. 边缘描边：实色细线，描在形状内沿
        val half = strokePaint.strokeWidth / 2f
        canvas.drawRoundRect(
            boundsRect.left + half,
            boundsRect.top + half,
            boundsRect.right - half,
            boundsRect.bottom - half,
            (corner - half).coerceAtLeast(0f),
            (corner - half).coerceAtLeast(0f),
            strokePaint,
        )
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
