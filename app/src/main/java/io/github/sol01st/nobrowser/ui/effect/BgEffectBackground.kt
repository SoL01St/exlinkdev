// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package io.github.sol01st.nobrowser.ui.effect

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.floor

/**
 * Miuix demo 的动态渐变背景（compose-miuix-ui contributors, Apache-2.0），
 * 移植自 HyperExtreme 的 ui/effect。保留 OS2/OS3 × 手机/平板 × 亮/暗 全部预设。
 * 不支持 RuntimeShader 时退回纯色底。
 */
@Composable
fun BgEffectBackground(
    dynamicBackground: Boolean,
    modifier: Modifier = Modifier,
    bgModifier: Modifier = Modifier,
    isFullSize: Boolean = false,
    effectBackground: Boolean = true,
    isOs3: Boolean = true,
    alpha: () -> Float = { 1f },
    /**
     * 是否跑着色器的逐帧动画循环。
     *
     * `playing` 为 false 时着色器仍然绘制（画面保留当前状态），只是不再每帧 invalidateDraw。
     * 这和 [dynamicBackground] 不同：后者管的是颜色插值协程（每 colorInterpPeriod 一跳），
     * 切换它会重启协程；这个只停逐帧循环，切换代价小，适合「滑动时降负载」用。
     */
    animate: Boolean = dynamicBackground,
    content: @Composable (BoxScope.() -> Unit),
) {
    val shaderSupported = remember { isRuntimeShaderSupported() }
    if (!shaderSupported) {
        Box(modifier = modifier, content = content)
        return
    }
    Box(
        modifier = modifier,
    ) {
        val surface = MiuixTheme.colorScheme.surface
        val deviceType = if (LocalConfiguration.current.screenWidthDp >= 600) DeviceType.PAD else DeviceType.PHONE
        val isDarkTheme = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        val painter = remember(isOs3) { BgEffectPainter(isOs3) }

        val preset = remember(deviceType, isDarkTheme, isOs3) {
            BgEffectConfig.get(deviceType, isDarkTheme, isOs3)
        }

        val colorStage = remember { Animatable(0f) }

        LaunchedEffect(dynamicBackground, preset) {
            if (!dynamicBackground) return@LaunchedEffect
            val animatesColors = preset.colors1 !== preset.colors2 || preset.colors2 !== preset.colors3
            if (!animatesColors) return@LaunchedEffect

            var targetStage = floor(colorStage.value) + 1f
            while (isActive) {
                delay((preset.colorInterpPeriod * 500).toLong())
                colorStage.animateTo(
                    targetValue = targetStage,
                    animationSpec = spring(dampingRatio = 0.9f, stiffness = 35f),
                )
                targetStage += 1f
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .then(bgModifier)
                .bgEffectDraw(
                    painter = painter,
                    preset = preset,
                    deviceType = deviceType,
                    isDarkTheme = isDarkTheme,
                    surface = surface,
                    effectBackground = effectBackground,
                    isFullSize = isFullSize,
                    playing = animate,
                    colorStage = { colorStage.value },
                    alpha = alpha,
                ),
        )
        content()
    }
}
