package io.github.sol01st.nobrowser.hook

import android.graphics.RenderEffect
import android.graphics.Shader

/**
 * 胶囊毛玻璃（frosted glass）：真背景采样 + 模糊 + 单层半透明白。
 *
 * 观感参照微信长按菜单在 LiquidTab 里的样子：菜单原本是纯黑实心，
 * 换成毛玻璃后能透出底下聊天内容被糊开的颜色（绿色气泡透上来就是绿的）。
 *
 * 参数来自 LiquidTab 的 WeChatMenuMaterial：
 *   lightAlpha = 0.77（单层白的透明度）
 * 也就是「强模糊 + 一层 77% 白」，没有 Miuix 那套三层色，也没有折射。
 *
 * 之前几版为什么不对味：
 * - 底色 #E6（90%）太实，把模糊后的背景整个盖住了，只剩一片白
 * - 叠了 Miuix 的三层色（给低对比底栏设计的），在聊天内容上糊成一团
 *
 * 管线：宿主背景（RenderNode 录制）→ createBlurEffect → 绘制 + 白色 tint
 * tint 不在 shader 里做，直接由调用方在玻璃之上铺一层半透明白。
 */
object CapsuleGlass {

    /**
     * 白色 tint 的不透明度。
     *
     * 0.50：只有一半是白，背景的颜色能实实在在地透上来。
     * 判据是「跟着背景变色」——微信菜单在绿色气泡上是浅绿、在白卡片上是浅白。
     * 早前用 0.86 时几乎恒定发白，绿背景上看不出绿，方向是反的。
     */
    private const val TINT_ALPHA_LIGHT = 0.60f

    /** 深色模式下的 tint：用深灰压底，配白字。同样只留一半。 */
    private const val TINT_ALPHA_DARK = 0.60f

    /**
     * 模糊半径（dp）。
     *
     * 18dp：LiquidTab 的微信菜单背后几乎看不出内容，只剩均匀色块。
     * 12dp 时还能分辨背景的深浅变化，不够「毛玻璃」。
     */
    private const val BLUR_DP = 18f

    private var renderEffect: RenderEffect? = null
    private var paddingPxValue = 0f
    private var tintColor = 0xFFC4C4C4.toInt()

    /**
     * 构建毛玻璃 RenderEffect。
     *
     * @param dark 深色模式用深灰 tint，浅色用白 tint
     */
    fun setup(density: Float, dark: Boolean) {
        val blurPx = BLUR_DP * density

        // 浅色：#FFFFFF @ 77% → 0xC4FFFFFF
        // 深色：#1A1A1C @ 77% → 0xC4 1A1A1C
        tintColor = if (dark) {
            val a = (TINT_ALPHA_DARK * 255).toInt()
            (a shl 24) or 0x1A1A1C
        } else {
            val a = (TINT_ALPHA_LIGHT * 255).toInt()
            (a shl 24) or 0xFFFFFF
        }

        renderEffect = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)

        // 录制区域要盖住模糊的外扩范围（3 倍半径）再加一点余量
        paddingPxValue = blurPx * 3f + density
    }

    fun effect(): RenderEffect? = renderEffect

    /** 模糊半径（像素）。系统侧「窗口背景模糊」用同一个值。 */
    fun blurRadiusPx(density: Float): Int = (BLUR_DP * density + 0.5f).toInt()

    fun paddingPx(): Float = paddingPxValue

    /** 玻璃上覆盖的 tint 颜色（含 alpha）。 */
    fun tint(): Int = tintColor

    fun clear() {
        renderEffect = null
    }
}
