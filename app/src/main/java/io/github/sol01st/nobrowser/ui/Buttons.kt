package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 页面内的按钮体系。
 *
 * 之前同一个「小动作」在三个页面是三种高度（32 / 44 / 48dp）、三种圆角（圆形 / 12dp / 10dp），
 * 按压动效只有列表行有、触感只有主按钮有。这里把规格收敛成三档尺寸 + 四种语义，
 * 页面只允许调本文件的组件，不再各写一套 Box。
 *
 * 尺寸档：
 * · [NxbButtonSize.S] 32dp，行内动作（移出、清除、复制）
 * · [NxbButtonSize.M] 40dp，卡片内与顶栏动作（全选、拉黑、测试）
 * · [NxbButtonSize.L] 48dp，页面级提交（保存、导入、恢复），圆角 12dp
 */
enum class NxbButtonSize { S, M, L }

/** 语义：主色实心 / 反差实心 / 无底文字 / 危险操作。 */
enum class NxbButtonVariant { Primary, Secondary, Ghost, Danger }

private class ButtonSpec(
    val height: Dp,
    val padH: Dp,
    val fontSize: TextUnit,
    val pill: Boolean,
)

private fun specOf(size: NxbButtonSize) = when (size) {
    NxbButtonSize.S -> ButtonSpec(32.dp, 12.dp, 13.sp, true)
    NxbButtonSize.M -> ButtonSpec(40.dp, 14.dp, 14.sp, true)
    NxbButtonSize.L -> ButtonSpec(48.dp, 18.dp, 16.sp, false)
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
    val shape = if (spec.pill) RoundedCornerShape(50) else RoundedCornerShape(12.dp)

    val fill = when {
        !enabled -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        variant == NxbButtonVariant.Primary -> MiuixTheme.colorScheme.primary
        variant == NxbButtonVariant.Danger -> if (dark) Color(0xFFC0392B) else Color(0xFFD93A32)
        variant == NxbButtonVariant.Secondary ->
            if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        variant == NxbButtonVariant.Primary || variant == NxbButtonVariant.Danger -> Color.White
        variant == NxbButtonVariant.Ghost -> MiuixTheme.colorScheme.primary
        else -> MiuixTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .height(spec.height)
            .clip(shape)
            .background(fill)
            .then(if (enabled) Modifier.pressScale() else Modifier)
            .clickable(enabled = enabled) {
                tap()
                onClick()
            }
            .padding(horizontal = spec.padH),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text,
            fontSize = spec.fontSize,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * 行内图标动作：40dp 触控区 + 22dp 图标，无底色、按下回缩，和文字动作同一套触感与动效。
 * 顶栏那两个角落仍用官方 [top.yukonga.miuix.kmp.glass.GlassIconButton]（玻璃材质由它提供），
 * 这里只服务页面内部。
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
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .then(if (enabled) Modifier.pressScale() else Modifier)
            .clickable(enabled = enabled) {
                tap()
                onClick()
            },
        contentAlignment = Alignment.Center,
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
 * 分段切换：胶囊轨道 + 选中块，选中底色补间。
 *
 * 备份记录页原来自己画了一套，日志页用的是官方 TabRow（页面级切换，语义不同，保留）。
 */@Composable
fun NxbSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDarkTheme.current
    val track = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
    val thumb = if (dark) Color(0xFF3C3C3C) else Color.White
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(track)
            .padding(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val on = index == selected
            val bg by animateColorAsState(
                targetValue = if (on) thumb else Color.Transparent,
                animationSpec = Motion.color(),
                label = "segThumb",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    color = if (on) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                )
            }
        }
    }
}

/**
 * 筛选胶囊组：全部 / 用户 / 系统这类「选一个筛选条件」的小按钮。
 *
 * 黑名单选择页与「选择目标应用」弹窗原来各写了一份一模一样的自绘，
 * 高度与底色靠互相抄；现在统一成 32dp 一档，选中主色、未选反差灰，
 * 与 [NxbButton] 的 S 档同一套触感与按压反馈。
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
