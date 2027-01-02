package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 页面内的按钮体系。
 *
 * 交互底座统一走 Miuix 官方 [Button] / [IconButton]：squircle 连续圆角 + 官方遮罩按压，
 * 不再自绘 Box + pressScale。这里只保留「三档尺寸 + 四种语义」的薄包装，
 * 让各页面继续用同一组语义名，不必每处重复配 colors / cornerRadius。
 *
 * 尺寸档：
 * · [NxbButtonSize.S] 32dp，行内动作（移出、清除、复制）
 * · [NxbButtonSize.M] 40dp，卡片内与顶栏动作（全选、拉黑、测试）
 * · [NxbButtonSize.L] 48dp，页面级提交（保存、导入、恢复），小圆角
 */
enum class NxbButtonSize { S, M, L }

/** 语义：主色实心 / 反差实心 / 无底文字 / 危险操作。 */
enum class NxbButtonVariant { Primary, Secondary, Ghost, Danger }

private class ButtonSpec(
    val minHeight: Dp,
    val cornerRadius: Dp,
    val horizontalPad: Dp,
    val fontSize: TextUnit,
)

private fun specOf(size: NxbButtonSize) = when (size) {
    NxbButtonSize.S -> ButtonSpec(32.dp, 16.dp, 12.dp, 13.sp)
    NxbButtonSize.M -> ButtonSpec(40.dp, 20.dp, 14.dp, 14.sp)
    NxbButtonSize.L -> ButtonSpec(48.dp, 12.dp, 18.dp, 16.sp)
}

@Composable
fun NxbButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: NxbButtonVariant = NxbButtonVariant.Secondary,
    size: NxbButtonSize = NxbButtonSize.M,
    enabled: Boolean = true,
) {
    val tap = rememberTapHaptics()
    val dark = LocalDarkTheme.current
    val spec = specOf(size)

    // 官方 Button 默认底是 secondaryVariant，四种语义在这里显式映射。
    val colors = when (variant) {
        NxbButtonVariant.Primary -> ButtonDefaults.buttonColorsPrimary()
        NxbButtonVariant.Secondary -> ButtonDefaults.buttonColors()
        NxbButtonVariant.Ghost -> ButtonDefaults.buttonColors(
            color = Color.Transparent,
            disabledColor = Color.Transparent,
            contentColor = MiuixTheme.colorScheme.primary,
            disabledContentColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        NxbButtonVariant.Danger -> ButtonDefaults.buttonColors(
            color = if (dark) Color(0xFFC0392B) else Color(0xFFD93A32),
            disabledColor = (if (dark) Color(0xFFC0392B) else Color(0xFFD93A32)).copy(alpha = 0.4f),
            contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = 0.6f),
        )
    }

    Button(
        onClick = {
            tap()
            onClick()
        },
        modifier = modifier.height(spec.minHeight),
        enabled = enabled,
        minWidth = 0.dp,
        minHeight = spec.minHeight,
        cornerRadius = spec.cornerRadius,
        colors = colors,
        insideMargin = PaddingValues(horizontal = spec.horizontalPad, vertical = 0.dp),
    ) {
        Text(
            text,
            fontSize = spec.fontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * 行内图标动作：40dp 触控区，无底色，走官方 [IconButton] 的按压反馈。
 * 顶栏那两个角落仍用 [top.yukonga.miuix.kmp.glass.GlassIconButton]（玻璃材质由它提供），
 * 这里只服务页面内部。
 *
 * 当前项目里这个函数没有调用点，保留是为了给页面内部图标动作一个统一入口，
 * 免得以后又有人各写一个 Box + clickable。
 */
@Composable
fun NxbIconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    enabled: Boolean = true,
) {
    val tap = rememberTapHaptics()
    IconButton(
        onClick = {
            tap()
            onClick()
        },
        modifier = modifier.size(size),
        enabled = enabled,
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (enabled) {
                MiuixTheme.colorScheme.onSurface
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
            modifier = Modifier.size(size * 0.55f),
        )
    }
}

/**
 * 筛选胶囊组：全部 / 用户 / 系统这类「选一个筛选条件」的小按钮。
 *
 * 黑名单选择页与「选择目标应用」弹窗原来各写了一份一模一样的自绘，
 * 高度与底色靠互相抄；现在统一成 32dp 一档，选中主色、未选反差灰。
 * Miuix 没有 Chip 组件，这一组仍保留自绘。
 */
@Composable
fun NxbFilterChips(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tap = rememberTapHaptics()
    val dark = LocalDarkTheme.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            val bg by animateColorAsState(
                targetValue = if (on) {
                    MiuixTheme.colorScheme.primary
                } else if (dark) {
                    Color.White.copy(alpha = 0.08f)
                } else {
                    Color.Black.copy(alpha = 0.06f)
                },
                animationSpec = Motion.color(),
                label = "chipBg$index",
            )
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .pressScale()
                    .clickable {
                        tap()
                        onSelect(index)
                    }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (on) Color.White else MiuixTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
