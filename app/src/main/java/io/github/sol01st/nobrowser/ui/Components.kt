package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.core.animateFloatAsState
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import androidx.compose.foundation.Image
import top.yukonga.miuix.kmp.basic.Scaffold
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import io.github.sol01st.nobrowser.core.LinkRule
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle

import android.util.LruCache
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.Backdrop
import androidx.compose.runtime.staticCompositionLocalOf
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole

/**
 * 页面玻璃采样源：玻璃对话框 / 玻璃弹层用它采样背后那层内容。
 *
 * 由 AppRoot 提供（录制整页、不含浮层自身）；不在录制层里时为 null，
 * glass 组件会自动退回不透明材质，避免"把自己录进去"的自采样。
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** 统一文本组件，显式行高避免大字号下被裁切。 */
@Composable
fun AppText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 15.sp,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    textAlign: TextAlign? = null,
    /** 导出预览这类需要对齐的场合用等宽字体。 */
    fontFamily: FontFamily? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = if (color == Color.Unspecified) MiuixTheme.colorScheme.onSurface else color,
            fontSize = fontSize,
            lineHeight = fontSize * 1.45f,
            fontWeight = fontWeight,
            textAlign = textAlign ?: TextAlign.Start,
            fontFamily = fontFamily,
        ),
        overflow = overflow,
        maxLines = maxLines,
    )
}

/** 点击类操作的统一触感反馈。 */
@Composable
fun rememberTapHaptics(): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(haptics) {
        {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
}

/** 二级页列表的底部留白：只留系统导航栏高度 + 一点呼吸空间，不再叠加底栏占位。 */
@Composable
fun listBottomPadding(extra: Dp = 12.dp): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + extra

/**
 * 统一搜索框：Miuix 官方 [SearchBar] + [InputField]。
 *
 * 胶囊底 + 放大镜 + 输入后自带清除钮（SearchCleanup），和系统搜索框一致。
 * 应用自己拼 TextField 会到处不一致（有的有放大镜、有的没有、有的清不掉），
 * 全项目搜索框都走这里。
 */
@Composable
fun AppSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String = "应用名或包名",
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        SearchBar(
            inputField = {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = { },
                    expanded = false,
                    onExpandedChange = { },
                    label = placeholder,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            expanded = false,
            onExpandedChange = { },
        ) { }
    }
}


/** 卡片描边透明度：深色下必须更明显，否则卡片和背景分不开。 */
@Composable
fun cardOutlineColor() = MiuixTheme.colorScheme.onSurface.copy(
    alpha = if (LocalDarkTheme.current) 0.10f else 0.04f,
)

/** 统一卡片容器：Miuix Card + 外层描边（Card 会裁掉自己的描边，所以套一层 Box）。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NxbCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    insideMargin: PaddingValues = PaddingValues(0.dp),
    /** 传 Unspecified 时用主题默认卡片色；状态卡这类需要整块换色的地方传具体颜色。 */
    containerColor: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val interactive = onClick != null || onLongClick != null
    // HyperExtreme 观感：卡片靠「白卡 vs 浅灰底 + 圆角」区分，不画投影、浅色不描边。
    // 深色下卡片与纯黑背景同色系，留一道极淡描边才分得开（HyperExtreme 深色同理）。
    val outline = if (LocalDarkTheme.current) Modifier.border(0.5.dp, cardOutlineColor(), shape) else Modifier
    Box(
        modifier
            .clip(shape)
            .then(outline)
            .then(
                if (interactive) {
                    Modifier.combinedClickable(
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = if (containerColor == Color.Unspecified) {
                CardDefaults.defaultColors()
            } else {
                CardDefaults.defaultColors(
                    color = containerColor,
                    contentColor = MiuixTheme.colorScheme.onSurfaceContainer,
                )
            },
            content = content,
        )
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    NxbCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        onClick = onClick,
        content = content,
    )
}

/** HyperOS 风格分组卡片：一张卡片内放多行，行间用 GroupDivider 分隔。 */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    NxbCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(vertical = 4.dp),
        containerColor = containerColor,
        content = content,
    )
}

/** 官方 chevron：不带开关、只是「点进去看看」的行用这个，视觉上不抢戏。 */
@Composable
fun NxbArrow() {
    Icon(
        imageVector = NxbIcons.chevronForward,
        contentDescription = null,
        modifier = Modifier
            .padding(start = 8.dp)
            .size(16.dp),
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

/**
 * 带开关、并且能手动点进下一级的行（应用行 / 规则行）用的箭头。
 *
 * 这类行右侧同时有开关和箭头，灰色 chevron 会被开关压住看不清「还能进去」，
 * 所以换成主色 12% 的圆底 + 主色箭头；设置页那种「点了自动跳系统页」的行不用它。
 */
@Composable
fun NxbArrowStrong() {
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .size(20.dp)
            .clip(CircleShape)
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = NxbIcons.chevronForward,
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
    }
}

/**
 * 分组标题：字体、颜色、内边距都与 [SmallTitle] 一致，只在右侧多一个折叠按钮。
 *
 * [onToggle] 为 null 时退化成普通 SmallTitle（不给按钮留位置）。
 * [topPadding] 用来拉开与上一组卡片的距离，组内标题传 0.dp。
 */
@Composable
fun SectionHeader(
    title: String,
    expanded: Boolean = true,
    onToggle: (() -> Unit)? = null,
    topPadding: Dp = 12.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 12.dp, top = topPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallTitle(title, modifier = Modifier.weight(1f))
        if (onToggle != null) {
            // 折叠箭头只留一个图标：收起 0°，展开转到 180°。
            // 原来是在 KeyboardArrowUp / Down 之间直接换 imageVector，换的那一帧没有中间态，
            // 紧接着列表高度又是一次跳变，合起来就是「箭头闪一下、列表抖一下」。
            val arrowAngle by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = Motion.Expand,
                label = "sectionArrow",
            )
            IconButton(onClick = onToggle) {
                Icon(
                    imageVector = NxbIcons.expandMore,
                    contentDescription = if (expanded) "折叠" else "展开",
                    tint = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = arrowAngle },
                )
            }
        }
    }
}

/**
 * 列表行的按压反馈：按下轻微缩到 [scaleDown]，抬手弹回原位。
 *
 * 只「看」指针、不消费事件（走 [PointerEventPass.Initial]），所以行本身的
 * clickable / combinedClickable / 长按拖动都还照常工作；手指位移超过 6dp 就当作
 * 在滚列表，立刻复位，避免一边滑一边整行缩着。
 *
 * 只在成行的卡片上用：缩放走 graphicsLayer，不改变布局，所以行高、点击区域都不动。
 */
@Composable
fun Modifier.pressScale(scaleDown: Float = 0.97f): Modifier {
    var pressed by remember { mutableStateOf(false) }
    var dragged by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed && !dragged) scaleDown else 1f,
        animationSpec = Motion.Press,
        label = "rowPressScale",
    )
    val slop = with(LocalDensity.current) { 6.dp.toPx() }
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(slop) {
            var travelled = 0f
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.isEmpty()) continue
                    if (event.changes.none { it.pressed }) {
                        pressed = false
                        dragged = false
                        travelled = 0f
                        continue
                    }
                    if (!pressed && !dragged) {
                        pressed = true
                        travelled = 0f
                    }
                    event.changes.forEach { travelled += it.positionChange().getDistance() }
                    if (pressed && travelled > slop) {
                        pressed = false
                        dragged = true
                    }
                }
            }
        }
}

@Composable
fun GroupDivider(startIndent: Dp = 16.dp) {
    // KSU 风格：栏目内多行之间用留白分隔，不画可见分隔线。
    // startIndent 参数保留以兼容现有调用点（AboutScreen 传过 16.dp）。
    Spacer(Modifier.height(8.dp))
}

/** 进程内图标缓存：LazyColumn 反复回收时不再重复走 PackageManager。 */
private val IconCache = object : LruCache<String, ImageBitmap>(128) {}

@Composable
fun AppIcon(pkg: String, size: Dp = 44.dp) {
    val ctx = LocalContext.current
    var bitmap by remember(pkg) { mutableStateOf(IconCache.get(pkg)) }
    LaunchedEffect(pkg) {
        if (bitmap == null) {
            bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.packageManager.getApplicationIcon(pkg).toBitmap(128, 128).asImageBitmap()
                }.getOrNull()?.also { IconCache.put(pkg, it) }
            }
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier.size(size).clip(RoundedCornerShape(size / 4)),
        )
    } else {
        Box(
            Modifier
                .size(size)
                .clip(RoundedCornerShape(size / 4))
                .background(MiuixTheme.colorScheme.secondaryVariant),
        )
    }
}

/** 统一的对话框容器：交给 Miuix GlassDialog，玻璃材质、遮罩、动画、返回手势都由组件处理。

退场动画：以前这里写死 show = true，点「取消」直接把外部状态置 null，
弹窗当场从 composition 里被摘掉，官方的缩回 + 淡出退场动画根本没机会播，
看起来就是「点了闪一下没了」。现在自己管 visible：
点关闭只是把 visible 置 false，GlassDialog 播完退场动画再回调 onDismissFinished，
那时才通知外部卸载。

调用方式：不要再用 `if (xxxOpen) { AppDialog(...) }` 包一层——那样外部状态一变
组件还是会当场被摘掉，退场动画照样播不出来。正确写法是把条件交给 show 参数：

    AppDialog(show = xxxOpen, onDismiss = { xxxOpen = false }) { ... }

内容里如果要引用 show 为 true 时才有的数据，用 `xxx?.let { v -> ... }` 在块内自己解包。 */
@Composable
fun AppDialog(
    show: Boolean = true,
    onDismiss: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    // everShown 与 visible 分开：
    // · everShown=false → 从来没显示过，整个组件不渲染，省一次玻璃采样
    // · everShown=true 且 visible=false → 正在播退场动画，组件必须留在 composition 里
    var everShown by remember { mutableStateOf(show) }
    var visible by remember { mutableStateOf(show) }
    LaunchedEffect(show) {
        if (show) {
            everShown = true
            visible = true
        } else if (everShown) {
            // 只把 visible 拉下，交给 GlassDialog 播退场；播完它回调 onDismissFinished，
            // 那时才通知外部真正卸载
            visible = false
        }
    }
    if (!everShown) return
    GlassDialog(
        onDismissRequest = { visible = false },
        show = visible,
        onDismissFinished = onDismiss,
        backdrop = LocalGlassBackdrop.current,
    ) {
        Column(content = content)
    }
}

/**
 * 记住最后一次非 null 的值。
 *
 * 弹窗改成用 show 参数控制显示后，退场动画播的那一瞬间状态已经被置空了
 * （否则外部状态一变组件当场被摘掉，退场动画根本播不出来）。
 * 弹窗内容要用的数据在退场期间也得留住，所以在这里留一份最后的非空值。
 */
@Composable
fun <T : Any> rememberLastNonNull(value: T?): T? {
    var last by remember { mutableStateOf<T?>(null) }
    if (value != null) last = value
    return last
}

@Composable
fun DialogAction(
    text: String,
    primary: Boolean = false,
    /** 会覆盖本机数据的操作（整包恢复）用它：底色走警示色，和普通主按钮区分开。 */
    destructive: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    // 对话框按钮走 Miuix 官方的 GlassDialogButton：squircle 超椭圆（不是胶囊），
    // 按下是盖一层遮罩而不是缩放，普通按钮半透明底、主按钮实心主色、
    // 危险操作半透明底 + 红字——和 HyperOS 系统弹窗完全一致。
    GlassDialogButton(
        onClick = onClick,
        modifier = modifier,
        role = when {
            destructive -> GlassDialogButtonRole.Destructive
            primary -> GlassDialogButtonRole.Primary
            else -> GlassDialogButtonRole.Normal
        },
        minWidth = 0.dp,
        minHeight = 40.dp,
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        AppText(
            text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = LocalContentColor.current,
            maxLines = 1,
        )
    }
}

/**
 * 对话框按钮行：Miuix 不提供按钮行容器，排布交给调用方。这里统一成「右对齐 + 20dp 间隔」，
 * 避免各处手写 Spacer 造成间距不一；按钮本身用原生 [Button]，保持 HyperOS 外观。
 */
@Composable
fun DialogActions(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun FieldBox(value: String, placeholder: String, onValueChange: (String) -> Unit) {
    // 弹窗面是一层浅色玻璃，TextField 默认的 secondaryContainer(#F0F0F0) 贴上去几乎同色，
    // 而且只有聚焦才出边；这里按主题叠一层反差色 + 一圈 0.5dp 细边，未聚焦也看得出是个输入框。
    val fill = if (LocalDarkTheme.current) {
        Color.White.copy(alpha = 0.07f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    TextField(
        value = value,
        onValueChange = onValueChange,
        label = placeholder,
        useLabelAsPlaceholder = true,
        singleLine = true,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = fill,
            labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 0.5.dp,
                color = MiuixTheme.colorScheme.outline,
                shape = RoundedCornerShape(TextFieldDefaults.CornerRadius),
            ),
    )
}

@Composable
fun InputDialog(
    show: Boolean = true,
    title: String,
    placeholder: String = "",
    initial: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AppDialog(show = show, onDismiss = onDismiss) {
        AppText(title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        FieldBox(text, placeholder) { text = it }
        Spacer(Modifier.height(14.dp))
        DialogActions {
            DialogAction("取消", onClick = onDismiss)
            DialogAction(
                "确定",
                primary = true,
                onClick = { if (text.isNotBlank()) onConfirm(text.trim()) },
            )
        }
    }
}

/** 规则的完整编辑对话框：匹配对象 + Activity 通配 + 取值方式。 */
@Composable
fun RuleEditDialog(
    show: Boolean = true,
    initialActivity: String,
    initialKey: String,
    initialScope: String = LinkRule.SCOPE_TARGET,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String) -> Unit,
) {
    var activity by remember { mutableStateOf(initialActivity) }
    var key by remember { mutableStateOf(initialKey) }
    var scope by remember { mutableStateOf(initialScope) }
    AppDialog(show = show, onDismiss = onDismiss) {
        AppText("编辑规则", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        AppText(
            "匹配对象",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        ScopeSelector(
            caller = scope == LinkRule.SCOPE_CALLER,
            onSelect = { caller ->
                scope = if (caller) LinkRule.SCOPE_CALLER else LinkRule.SCOPE_TARGET
            },
        )
        Spacer(Modifier.height(6.dp))
        AppText(
            "入口 = 只有这些页面里点出去的链接才拦（推荐）；目标 = 按打开的网页 Activity 拦。",
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        AppText(
            "Activity（支持 * 通配）",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        FieldBox(activity, "Activity 类名") { activity = it }
        Spacer(Modifier.height(12.dp))
        AppText(
            "取值方式（ExAuto / ExDat / extras key）",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        FieldBox(key, "ExAuto 或 extras key") { key = it }
        Spacer(Modifier.height(14.dp))
        DialogActions {
            DialogAction("取消", onClick = onDismiss)
            DialogAction(
                "保存",
                primary = true,
                onClick = {
                    if (activity.isNotBlank() && key.isNotBlank()) {
                        onConfirm(activity.trim(), key.trim(), scope)
                    }
                },
            )
        }
    }
}

/** 规则作用域的单选项：RadioButton + 文字，整行可点。 */
@Composable
private fun ScopeSelector(caller: Boolean, onSelect: (Boolean) -> Unit) {
    // 整条一个浅底轨道：单选组原本没有任何底色，直接铺在弹窗面上会和背景连成一片。
    val track = if (LocalDarkTheme.current) {
        Color.White.copy(alpha = 0.06f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(track)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ScopeChoice("入口", caller, Modifier.weight(1f)) { onSelect(true) }
        ScopeChoice("目标", !caller, Modifier.weight(1f)) { onSelect(false) }
    }
}

@Composable
private fun ScopeChoice(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    // 选中那块要比轨道亮一档，浅色用纯白、深色用 #3C3C3C，靠亮度差代替描边
    val thumb = if (LocalDarkTheme.current) Color(0xFF3C3C3C) else Color.White
    Row(
        modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier
                        .background(thumb)
                        .border(0.5.dp, MiuixTheme.colorScheme.outline, shape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(6.dp))
        AppText(
            text,
            fontSize = 14.sp,
            color = if (selected) {
                MiuixTheme.colorScheme.onSurface
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
            maxLines = 1,
        )
    }
}

/** 紧凑确认框：一行说明 + 一个确认按钮，不占屏。 */
@Composable
fun CompactConfirmDialog(
    show: Boolean = true,
    message: String,
    confirmText: String = "删除",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppDialog(show = show, onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            AppText(message, fontSize = 15.sp, maxLines = 2)
            DialogActions {
                DialogAction(confirmText, primary = true, onClick = onConfirm)
            }
        }
    }
}

/**
 * 单栏说明 + 按钮。
 *
 * [cancelText] 不为空时是「取消 / 确认」双按钮：给删除、清空这类不可撤销的操作用，
 * 单按钮的提示框误点一下就直接执行了，没有退路。
 */
@Composable
fun SimpleDialog(
    show: Boolean = true,
    title: String,
    text: String,
    confirmText: String = "知道了",
    cancelText: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit = onDismiss,
) {
    AppDialog(show = show, onDismiss = onDismiss) {
        AppText(title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            text.split("\n\n").forEach { block ->
                AppText(
                    block,
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        DialogActions {
            if (cancelText != null) {
                DialogAction(cancelText, onClick = onDismiss)
            }
            // 有取消时确认走普通样式：破坏性操作不该是最醒目的那个蓝按钮
            DialogAction(confirmText, primary = cancelText == null, onClick = onConfirm)
        }
    }
}

@Composable
fun LabelValue(label: String, value: String, valueColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AppText(label, fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        AppText(value, fontSize = 13.sp, color = valueColor)
    }
}

/**
 * 顶栏：内容区左侧大标题，上滑后折叠成中间小标题。
 *
 * 用的是 Miuix 官方 [TopAppBar]（KernelSU 的顶栏也是这套：TopAppBar + MiuixScrollBehavior），
 * 折叠比例、标题切换、弹簧动画全在组件内部，调用方只负责把 scrollBehavior 接到滚动容器上。
 *
 * 结构上顶栏**不在布局流里**：调用方把它当浮层叠在内容之上（见各页的 `Box` 叠层），
 * 内容从屏幕顶端开始画、靠实测的 `barHeight` 留白。这样滚动时内容会从顶栏底下穿过去 ——
 * 后面换成 `GlassTopAppBar` + `progressiveBlur` 时才有东西可采样。
 */
@Composable
fun NxbPageScaffold(
    title: String,
    scrollBehavior: ScrollBehavior,
    largeTitle: String = title,
    /** 副标题：交给 GlassTopAppBar，折叠态会和紧凑标题组成两行一起显示（首页、设置页用这个）。 */
    subtitle: String = "",
    /**
     * 只在展开态出现的副标题：不交给 [GlassTopAppBar]，由本组件画在展开层。
     *
     * 组件里只要 subtitle 非空就会同时画一份小副标题（TopAppBarLayout 的 `smallSubtitle`），
     * 折叠态必然和紧凑标题挤在 52dp 里。要「折叠态只有页面名」就用这个参数：副标题跟着
     * 大标题一起上移、在同一时刻淡出，折叠后什么都不剩。
     */
    floatingSubtitle: String = "",
    /**
     * 顶栏文字（紧凑标题）的额外透明度系数，供调用方做「淡入」。
     *
     * miuix 自带的紧凑标题是**突然出现**（折叠进度过 1/3 就弹出来）。
     * 想让它跟着自己的滚动进度渐现，就传一个随进度变化的 lambda：
     * 返回 0 完全透明、返回 1 完全不透明。
     *
     * 读取发生在绘制阶段，不会触发重组。
     */
    titleAlpha: () -> Float = { 1f },
    fallbackBarHeight: Dp = 186.dp,
    /** 页面里有输入框就传 true：给键盘让出底部空间，聚焦的输入框才滚得进可见区 */
    imeAware: Boolean = false,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    /** 玻璃弹层槽位：画在采样层**外面**，否则弹层会把自己录进背景（自采样发白）。参数是页面采样源。 */
    overlay: (@Composable BoxScope.(Backdrop?) -> Unit)? = null,
    content: @Composable (Dp) -> Unit,
) {
    // 顶栏自己的采样源：只录内容层（不含顶栏自身，否则玻璃会把自己录进去成鬼影）
    val backdrop = rememberPageBlurBackdrop()
    var barHeightPx by remember { mutableIntStateOf(0) }
    val measured = with(LocalDensity.current) { barHeightPx.toDp() }
    val barHeight = if (barHeightPx > 0) measured else fallbackBarHeight
    // 自绘副标题的高度：实测优先，首帧还没量到时用估算值，避免内容留白跳一下
    var floatingSubtitlePx by remember { mutableIntStateOf(0) }
    val floatingSubtitleHeight = if (floatingSubtitlePx > 0) {
        with(LocalDensity.current) { floatingSubtitlePx.toDp() }
    } else {
        24.dp
    }
    val contentTop = if (floatingSubtitle.isEmpty()) barHeight else barHeight + floatingSubtitleHeight

    Scaffold(
        containerColor = MiuixTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { _ ->
        Box(Modifier.fillMaxSize()) {
            // 内容全屏：滚动时从顶栏底下穿过，玻璃才有东西可采样
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) {
                // edge-to-edge 下窗口不会自己缩，键盘只能靠 imePadding 让出来；
                // 缩的是内容视口，滚动范围跟着变长，TextField 的自动滚动才有意义
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (imeAware) Modifier.imePadding() else Modifier),
                ) {
                    content(contentTop)
                }
            }
            // 展开态副标题：放在采样层外面（避免把自己录进模糊背景）、顶栏下面，
            // 用 heightOffset 跟大标题同一层上移，折叠进度 1/3 处与大标题一起淡完。
            if (floatingSubtitle.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = barHeight)
                        .onSizeChanged { floatingSubtitlePx = it.height }
                        .graphicsLayer {
                            translationY = scrollBehavior.state.heightOffset
                            alpha = (1f - scrollBehavior.state.collapsedFraction * 3f)
                                .coerceIn(0f, 1f)
                        }
                        .padding(horizontal = 26.dp, vertical = 2.dp),
                ) {
                    AppText(
                        text = floatingSubtitle,
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
            // 这里不要垫实色底：GlassTopAppBar 的前景高度比内容留白小，多出来的那条会压在
            // 内容首行上（展开态整块被切掉）。背景带由折叠进度自己画，
            // heightOffsetLimit 由 TopAppBarLayout 按大标题实测高度写入。
            GlassTopAppBar(
                title = title,
                largeTitle = largeTitle,
                // 自绘模式把副标题从组件里摘掉：组件只要收到非空 subtitle，
                // 折叠态就会画一份 smallSubtitle 挤在紧凑标题下面。
                subtitle = if (floatingSubtitle.isEmpty()) subtitle else "",
                backdrop = backdrop,
                progressiveBlur = true,
                scrollBehavior = scrollBehavior,
                titleAlpha = titleAlpha,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
                // 测**前景**高度（不含背景带向外延伸的 bandOverhang），内容留白靠它
                contentModifier = Modifier.onSizeChanged { barHeightPx = it.height },
                navigationIcon = { navigationIcon?.invoke() },
                actions = { actions?.invoke(this) },
            )
            // 弹层在 layerBackdrop 之外：采样的是页面内容，不是它自己
            overlay?.invoke(this, backdrop)
        }
    }
}

/**
 * 页面级模糊采样层：只录不透明底色 + 内容。
 *
 * `drawRect(surface)` 先铺不透明底：录制内容若有透明区域，模糊会把颜色扩散到透明像素、
 * 出现色块（官方指南要求）。运行时不支持着色器时返回 null，玻璃顶栏自动退回不透明底色。
 */
@Composable
private fun rememberPageBlurBackdrop(): LayerBackdrop? {
    if (!isRuntimeShaderSupported()) return null
    val surface = MiuixTheme.colorScheme.surface
    // rc03 起 rememberLayerBackdrop 底色走 backgroundColor 参数，内容由组件自己录
    return rememberLayerBackdrop(backgroundColor = surface)
}
