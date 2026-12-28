package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.core.Str
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.theme.MiuixTheme


private val WarnColor = Color(0xFFE5484D)

/** PullToRefresh 默认文案：随语言切换重建，不能用 const（Str.t 是函数调用）。 */
private val refreshTexts: List<String>
    get() = listOf(Str.t("下拉刷新"), Str.t("松开刷新"), Str.t("正在刷新…"), Str.t("刷新完成"))

private val screenTitle: String
    get() = Str.t("接管应用内点击")

@Composable
fun AppsScreen(
    apps: List<TargetApp>,
    installed: List<InstalledApps.Item>,
    defaultPkgs: Set<String>,
    defaultOrder: List<String>,
    installedLoaded: Boolean,
    listState: LazyListState,
    barState: TopAppBarState,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpen: (String) -> Unit,
    onRemoveApp: (String) -> Unit,
    onBuiltInLongPress: () -> Unit,
    onAdd: () -> Unit,
    /** 排序模式状态由 AppRoot 持有：返回键 / 切 tab 离开时统一重置，切回来不会残留。 */
    sorting: Boolean,
    onSortingChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val installedMap = installed.associateBy { it.pkg }
    val collator = remember { java.text.Collator.getInstance(java.util.Locale.CHINA) }

    fun labelOf(app: TargetApp): String = installedMap[app.packageName]?.label ?: app.appName

    /**
     * 默认排序的组：0 = 已安装且接管中，1 = 已安装但关着接管，2 = 未安装。
     * 「关掉接管的」和「没装的」都不参与判定，压在下面省得一排死条目占着首屏。
     */
    fun rankOf(app: TargetApp): Int = when {
        app.packageName !in installedMap -> 2
        !app.enabled -> 1
        else -> 0
    }

    /**
     * 内置应用的默认顺序（qq、微信、酷安、闲鱼、钉钉、TIM、贴吧、QQ邮箱）。
     * 同一分组内按它排，用户自己添加的应用排在它们后面、组内按名称排。
     */
    val orderIndex = remember(defaultOrder) {
        defaultOrder.withIndex().associate { it.value to it.index }
    }

    // 内置应用始终显示；用户添加的应用即使关闭接管也保留
    val visible = apps.filter { it.packageName in defaultPkgs || it.enabled || it.addedByUser }

    /** 手动排过的顺序（排序模式拖出来的）；空表示按默认规则排。 */
    var customOrder by remember { mutableStateOf(UiPrefs.appsOrder(context)) }
    /** 拖动期间的临时顺序（包名）。点「完成排序」才落盘。 */
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // 排序模式被关掉（按返回只退出排序 / 切 tab 离开）时，丢弃未完成的拖动顺序：
    // dragOrder 是临时顺序，不落盘；清掉后列表回到已保存的 customOrder。
    LaunchedEffect(sorting) {
        if (!sorting) {
            dragOrder = null
            dragKey = null
            dragOffset = 0f
        }
    }
    /** 实测行高：交换判定用半行高，写死 dp 会在不同字号下失准。 */
    var rowHeightPx by remember { mutableIntStateOf(0) }

    val sorted = remember(apps, installed, customOrder) {
        val defaultSorted = visible.sortedWith { a, b ->
            val d = rankOf(a) - rankOf(b)
            if (d != 0) {
                d
            } else {
                // 同组内先按内置应用的既定顺序；用户自己加的应用（不在表里）排在后面按名称
                val ia = orderIndex[a.packageName] ?: Int.MAX_VALUE
                val ib = orderIndex[b.packageName] ?: Int.MAX_VALUE
                if (ia != ib) ia.compareTo(ib) else collator.compare(labelOf(a), labelOf(b))
            }
        }
        if (customOrder.isEmpty()) {
            defaultSorted
        } else {
            // 手动顺序优先；新出现的应用（刚添加、刚装上）按默认规则追加到末尾
            val known = customOrder.mapNotNull { pkg -> visible.firstOrNull { it.packageName == pkg } }
            val rest = defaultSorted.filter { it.packageName !in customOrder }
            known + rest
        }
    }

    val shown = dragOrder?.let { order ->
        order.mapNotNull { pkg -> sorted.firstOrNull { it.packageName == pkg } }
    } ?: sorted
    // 拖动开始时要用「当前显示的」顺序当快照：上一轮拖完只改了 dragOrder（还没点完成、
    // 没落盘），若这里还从 sorted 取，第二轮会把第一轮的结果整个盖掉（排好又弹回原位）。
    val shownNow = rememberUpdatedState(shown)

    fun saveOrder(order: List<String>) {
        customOrder = order
        UiPrefs.setAppsOrder(context, order)
    }

    // 拖动排序换位的轻震动反馈（可组合作用域取一次，供 pointerInput 闭包捕获）
    val dragHaptics = LocalHapticFeedback.current

    /**
     * 排序模式下的行拖动手势。
     *
     * 要点（和规则页拖动同一套经验）：
     * - 位移只走 graphicsLayer，不改布局，指针相对坐标才不会被自己带偏；
     * - 位移量用「屏幕坐标的差值」，不能用本地坐标差值（行跟着手走会互相抵消，表现为抖）；
     * - pointerInput 的 key 不含顺序，拖动中读最新的显示顺序（shownNow）当快照，
     *   否则松手写回旧快照、或者第二轮把第一轮的临时顺序盖掉。
     */
    fun dragModifier(pkg: String, coords: Array<LayoutCoordinates?>): Modifier = Modifier.pointerInput(pkg, shown.size) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            var aborted = false
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    val c = event.changes.firstOrNull { it.id == down.id }
                        ?: event.changes.firstOrNull()
                    if (c == null || !c.pressed ||
                        (c.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) {
                        aborted = true
                        break
                    }
                }
            }
            if (aborted) return@awaitEachGesture

            val snapshot = shownNow.value.map { it.packageName }
            dragOrder = snapshot
            dragKey = pkg
            dragOffset = 0f

            fun screenY(p: Offset): Float = coords[0]?.localToWindow(p)?.y ?: p.y
            var lastY = screenY(down.position)
            try {
                while (true) {
                    // 带超时：没有新事件时也走一轮，保证松手能被及时处理
                    val event = withTimeoutOrNull(24) { awaitPointerEvent() } ?: continue
                    val c = event.changes.firstOrNull { it.id == down.id }
                        ?: event.changes.firstOrNull() ?: break
                    if (!c.pressed) break
                    c.consume()
                    val sy = screenY(c.position)
                    dragOffset += sy - lastY
                    lastY = sy

                    val list = dragOrder?.toMutableList() ?: break
                    var from = list.indexOf(pkg)
                    val h = if (rowHeightPx > 0) rowHeightPx.toFloat() else 200f
                    if (from >= 0) {
                        var swapped = false
                        // 手快时一帧能跨好几行：循环一次把该换的都换完
                        while (dragOffset > h / 2f && from < list.lastIndex) {
                            val tmp = list[from]
                            list[from] = list[from + 1]
                            list[from + 1] = tmp
                            from += 1
                            dragOffset -= h
                            swapped = true
                        }
                        while (dragOffset < -h / 2f && from > 0) {
                            val tmp = list[from]
                            list[from] = list[from - 1]
                            list[from - 1] = tmp
                            from -= 1
                            dragOffset += h
                            swapped = true
                        }
                        if (swapped) {
                            dragOrder = list
                            dragHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
            } finally {
                // 松手只留临时顺序在 dragOrder，不落盘：只有点右上角「完成排序」才保存。
                // 这样排序模式里按返回 / 切 tab 放弃时，顺序不会被拖到一半的改动污染。
                dragKey = null
                dragOffset = 0f
            }
        }
    }

    // 长按菜单：锚定到被长按的那一行
    var menuPkg by remember { mutableStateOf<String?>(null) }
    var menuBounds by remember { mutableStateOf(Rect.Zero) }
    val scrollBehavior = MiuixScrollBehavior(state = barState)
    NxbPageScaffold(
        title = Str.t("应用"),
        largeTitle = screenTitle,
        // 副标题只在展开态显示：折叠态只留「应用」两个字
        floatingSubtitle = if (sorting) Str.t("拖动调整顺序，完成后点右上角") else Str.t("点击链接时选择用浏览器或应用打开"),
        fallbackBarHeight = 196.dp,
        scrollBehavior = scrollBehavior,
        actions = {
            GlassIconButton(
                onClick = {
                    if (sorting) {
                        // 完成排序：把临时顺序落盘
                        dragOrder?.let { saveOrder(it) }
                        dragOrder = null
                        dragKey = null
                        dragOffset = 0f
                        onSortingChange(false)
                    } else {
                        onSortingChange(true)
                    }
                },
            ) {
                Icon(
                    if (sorting) NxbIcons.check else NxbIcons.sort,
                    contentDescription = if (sorting) Str.t("完成排序") else Str.t("排序"),
                )
            }
        },
        overlay = { bd ->
            // 组件常驻、只把 show 喂进去：官方 GlassPopup 的退场动画要靠组件留在
            // composition 里才播得完。以前这里写成 `if (pkg != null) { GlassPopup(show = true) }`，
            // 状态一变组件当场被摘掉，整块玻璃面板凭空消失、没有收回动画。
            val pkg = menuPkg
            GlassPopup(
                show = pkg != null,
                onDismissRequest = { menuPkg = null },
                anchorBounds = menuBounds,
                backdrop = bd,
            ) {
                if (pkg != null) {
                    GlassPopupItem(
                        text = Str.t("从首页移除"),
                        onClick = {
                            menuPkg = null
                            onRemoveApp(pkg)
                        },
                    )
                }
            }
        },
    ) { barHeight ->
        PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize(),
            // 折叠由 PullToRefresh 统一驱动，不要再给 LazyColumn 挂 nestedScroll。
            contentPadding = PaddingValues(top = barHeight),
            topAppBarScrollBehavior = scrollBehavior,
            refreshTexts = refreshTexts,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 0.dp,
                    end = 0.dp,
                    top = barHeight + 4.dp,
                    bottom = listBottomPadding(180.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item { SmallTitle(Str.t("已接管的应用")) }
                if (!installedLoaded) {
                    item {
                        AppText(
                            Str.t("正在读取应用列表…"),
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(start = 20.dp, top = 12.dp),
                        )
                    }
                }
                if (sorting) {
                    item {
                        AppText(
                            Str.t("长按任意一行后拖动调整顺序；顺序只影响本页显示，不影响拦截判定。"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 2.dp),
                        )
                    }
                }
                items(shown, key = { it.packageName }) { app ->
                    val pkg = app.packageName
                    val inst = installedMap[pkg]
                    val isInstalled = inst != null
                    // 只有「用户手动添加」且「不在内置默认清单里」的应用才允许删除
                    val removable = app.addedByUser && pkg !in defaultPkgs
                    val rowBounds = remember { mutableStateOf(Rect.Zero) }
                    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
                    val dragging = dragKey == pkg
                    Box(
                        Modifier
                            .then(if (sorting) Modifier.zIndex(if (dragging) 1f else 0f) else Modifier.animateItem())
                            // 普通态补一个按下回缩；排序模式已经有拖动位移，别再叠一层缩放
                            .then(if (sorting) Modifier else Modifier.pressScale())
                            .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                            .onGloballyPositioned { co ->
                                coords[0] = co
                                rowBounds.value = co.boundsInWindow()
                                if (rowHeightPx == 0 && co.size.height > 0) rowHeightPx = co.size.height
                            }
                            .then(if (sorting) dragModifier(pkg, coords) else Modifier),
                    ) {
                        NxbCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            cornerRadius = 18.dp,
                            onClick = if (sorting) null else ({ if (isInstalled) onOpen(pkg) }),
                            onLongClick = if (sorting) {
                                null
                            } else {
                                ({
                                    if (removable) {
                                        menuBounds = rowBounds.value
                                        menuPkg = pkg
                                    } else {
                                        onBuiltInLongPress()
                                    }
                                })
                            },
                        ) {
                            // 未安装 / 已关闭接管的行内容压暗到 45%，补间一下：
                            // 拨开关时行不会「闪」地变灰，关掉的应用也能一眼看出来
                            val rowAlpha by animateFloatAsState(
                                targetValue = if (isInstalled && app.enabled) 1f else 0.45f,
                                animationSpec = Motion.Fade,
                                label = "appRowAlpha",
                            )
                            BasicComponent(
                                modifier = Modifier.alpha(rowAlpha),
                                title = labelOf(app),
                                // 应用页只表达「接不接管」；规则细节在规则页看，这里不再堆摘要
                                summary = when {
                                    !isInstalled -> Str.t("未安装")
                                    !app.enabled -> Str.t("已关闭接管")
                                    else -> null
                                },
                                startAction = { AppIcon(pkg, size = 36.dp) },
                                endActions = {
                                    if (sorting) {
                                        // 排序模式里只留把手，避免误触开关或误入编辑页
                                        Icon(
                                            NxbIcons.drag,
                                            contentDescription = Str.t("拖动排序"),
                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                    } else {
                                        Switch(
                                            checked = isInstalled && app.enabled,
                                            enabled = isInstalled,
                                            onCheckedChange = { if (isInstalled) onToggle(pkg, it) },
                                        )
                                        // 带开关又能点进编辑页的行：开关左边，右边留一个蓝底箭头
                                        NxbArrowStrong()
                                    }
                                },
                            )
                        }
                    }
                }

                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}

/** 顶部横幅：只显示 LSPosed 里本模块的启用状态。 */
@Composable
private fun ModuleBanner(enabled: Boolean?) {
    val ok = enabled == true
    val accent = if (ok) MiuixTheme.colorScheme.primary else WarnColor
    val title = when (enabled) {
        null -> Str.t("模块状态未知")
        true -> Str.t("模块已激活")
        false -> Str.t("模块未激活")
    }
    val desc = when (enabled) {
        null -> Str.t("没连上 LSPosed 框架：请在 LSPosed 里启用本模块，然后重新打开本应用")
        true -> Str.t("系统框架已注入，点击接管与复制直达生效中")
        false -> Str.t("框架已连接，但系统框架尚未注入：请在 LSPosed 勾选「系统框架」后重启手机")
    }
    GroupCard(modifier = Modifier.padding(bottom = 2.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Spacer(Modifier.width(8.dp))
                AppText(title, fontSize = 15.sp, color = accent)
            }
            AppText(
                desc,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
