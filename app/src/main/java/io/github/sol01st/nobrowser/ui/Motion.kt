package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * 全项目统一的动效规格。
 *
 * 之前每个调用点各写 tween(110 / 140 / 220 / 260)：同样是「展开一下」，
 * 应用页比规则页快一档，观感像两个人做的。这里收成三档，新代码一律走这里：
 *
 * - [Press]  高频按压反馈（按下、抬起）：时间短、带一点回弹，手感接近 HyperOS；
 * - [Expand] 展开 / 收起 / 尺寸变化：阻尼给足，收尾不回弹，否则列表会「抖一下」；
 * - [Fade]   透明度、颜色：这两类属性用弹簧会出现过冲（先变没再回来），只能补间。
 */
object Motion {

    /** 按压反馈。 */
    val Press: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.55f,
        stiffness = Spring.StiffnessHigh,
    )

    /** 展开 / 收起。 */
    val Expand: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 透明度、颜色。 */
    val Fade: FiniteAnimationSpec<Float> = tween(durationMillis = 160)

    /**
     * 颜色补间：颜色不能走弹簧（中途会经过不该出现的灰），
     * 时长与 [Fade] 对齐。
     */
    fun <T> color(): FiniteAnimationSpec<T> = tween(durationMillis = 160)

    /**
     * 泛型版展开规格：`animateContentSize` / `animateDpAsState` 这类非 Float 属性用，
     * 参数与 [Expand] 保持一致。
     */
    fun <T> expand(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessMediumLow,
    )
}