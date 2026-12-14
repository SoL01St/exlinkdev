package io.github.sol01st.nobrowser.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// 从 Material Icons（Apache-2.0，google/material-design-icons）搬来的两个图标，
// Round 字重 24px 版，路径串与官方 SVG 逐字节一致：
//   check_circle_outline —— 状态卡「已激活」用
//   error_outline        —— 状态卡「未生效/未激活」用
// 不引 material-icons-extended（体积），交给 Compose 自带 PathParser 解析 pathData。

private const val CheckCircleOutlinePath =
    "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 " +
        "18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8zm3.88-11.71L10 " +
        "14.17l-1.88-1.88c-.39-.39-1.02-.39-1.41 0-.39.39-.39 1.02 0 1.41l2.59 " +
        "2.59c.39.39 1.02.39 1.41 0L17.3 9.7c.39-.39.39-1.02 0-1.41-.39-.39-1.03-.39-1.42 0z"

private const val ErrorOutlinePath =
    "M12 7c.55 0 1 .45 1 1v4c0 .55-.45 1-1 1s-1-.45-1-1V8c0-.55.45-1 1-1zm-.01-5C6.47 " +
        "2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 " +
        "2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm1-3h-2v-2h2v2z"

val CheckCircleOutlineIcon: ImageVector by lazy { buildIcon("CheckCircleOutline", CheckCircleOutlinePath) }
val ErrorOutlineIcon: ImageVector by lazy { buildIcon("ErrorOutline", ErrorOutlinePath) }

/** 24×24 官方坐标系 → ImageVector。填黑色，实际颜色靠 Icon(tint=…) 的 ColorFilter 替换。 */
private fun buildIcon(name: String, pathData: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            pathFillType = PathFillType.NonZero,
        )
    }.build()
