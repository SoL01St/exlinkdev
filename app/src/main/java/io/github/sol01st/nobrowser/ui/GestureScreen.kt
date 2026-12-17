package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.CapsuleStyle
import io.github.sol01st.nobrowser.core.GestureAction
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.GestureConfig
import io.github.sol01st.nobrowser.data.BrowserApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 胶囊手势（设置 › 点击接管 › 胶囊手势）。
 *
 * 四个手势各有八个动作可选，页面底部逐条说明每个动作做什么。
 *
 * 胶囊位置固定跟随点击，不提供切换：固定位置要靠各应用的窗口位置才能摆对，
 * 应用一多就各自为政，反而不如跟着手指稳定。
 *
 * 「指定浏览器打开」需要额外记住一个包名：每次选中它都会弹一次浏览器列表（当前那个置顶），
 * 这一行会显示成「指定浏览器打开 · Chrome」；那个浏览器卸载了会退回「其他浏览器打开」。
 */
@Composable
fun GestureScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { RuleStore(context) }
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(store.loadGestures()) }
    /** 正在为「指定浏览器打开」挑浏览器 */
    var pickingFixed by remember { mutableStateOf(false) }
    /** 这一轮挑浏览器是给哪个手势选的；取消时用它把动作回退成「其他浏览器打开」。 */
    var pendingSetter by remember { mutableStateOf<((GestureConfig, GestureAction) -> GestureConfig)?>(null) }

    val scrollBehavior = MiuixScrollBehavior(state = rememberTopAppBarState())

    /** 指定浏览器当前的显示名；没设置或已经卸载就是 null。 */
    val fixedLabel: String? = remember(config.fixedBrowser) {
        if (config.fixedBrowser.isBlank()) {
            null
        } else {
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(config.fixedBrowser, 0)).toString()
            }.getOrNull()
        }
    }

    /** 落盘 + 下发。hook 读的是远程配置，只写 prefs 不会生效。 */
    fun commit(next: GestureConfig) {
        config = next
        store.saveGestures(next)
        scope.launch {
            val json = store.exportJson(store.load())
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
            if (!ok) HintState.show(Str.t("未下发：LSPosed 未连接，本机无 root"))
        }
    }

    /**
     * 选中某个动作。「指定浏览器打开」每次都弹列表——已经指定过就把当前那个置顶并标「（当前）」，
     * 随时能换人；之前只允许在没指定过时弹一次，选完就再也改不了了。
     */
    fun pick(action: GestureAction, set: (GestureConfig, GestureAction) -> GestureConfig) {
        if (action == GestureAction.BROWSER_FIXED) {
            pendingSetter = set
            pickingFixed = true
        }
        commit(set(config, action))
    }

    BackHandler { onBack() }

    NxbPageScaffold(
        title = Str.t("胶囊手势"),
        largeTitle = Str.t("胶囊手势"),
        floatingSubtitle = Str.t("仅对开启「每次询问」的应用生效"),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
    ) { barHeight ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = 0.dp,
                end = 0.dp,
                top = barHeight + 10.dp,
                bottom = listBottomPadding(100.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SmallTitle(Str.t("外观")) }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = Str.t("胶囊样式"),
                        items = CapsuleStyle.entries.map { Str.t(it.label) },
                        selectedIndex = CapsuleStyle.entries.indexOf(config.style).coerceAtLeast(0),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            commit(config.copy(style = CapsuleStyle.entries[index]))
                        },
                    )
                }
            }

            // 两套配置互不影响：选哪一套就只显示哪一套，另一套原样留在配置里。
            if (config.style == CapsuleStyle.GRID) {
                item { SmallTitle(Str.t("网格四格")) }
                item {
                    GroupCard {
                        config.grid.forEachIndexed { index, action ->
                            if (index > 0) GroupDivider()
                            GridSlotRow(
                                index = index,
                                action = action,
                                fixedLabel = fixedLabel,
                                onPick = { picked ->
                                    // 「无动作」的格子不显示，所以要限制个数：最多两个，
                                    // 保证弹出来至少有两格能点。已经有两个时再选它就不接受。
                                    val noneCount = config.grid.count { it == GestureAction.NONE }
                                    if (picked == GestureAction.NONE &&
                                        config.grid[index] != GestureAction.NONE &&
                                        noneCount >= GestureConfig.MAX_NONE
                                    ) {
                                        HintState.show(
                                            Str.t("最多两个无动作：再多就不够两格可点了")
                                        )
                                    } else {
                                        // 一个动作只占一格。选了别处已经用掉的动作就**交换**：
                                        // 「把复制挪到第 2 格」＝ 第 2 格原来那个动作挪到复制原来的位置，
                                        // 这就是「排列」，不用再加一排上下移按钮。
                                        val list = config.grid.toMutableList()
                                        val existing = list.indexOf(picked)
                                        if (picked != GestureAction.NONE && existing >= 0 && existing != index) {
                                            list[existing] = list[index]
                                        }
                                        list[index] = picked
                                        val next = list.toList()
                                        if (picked == GestureAction.BROWSER_FIXED) {
                                            pendingSetter = { c, _ -> c.copy(grid = next) }
                                            pickingFixed = true
                                        }
                                        commit(config.copy(grid = next))
                                    }
                                },
                            )
                        }
                    }
                }
            } else {
                item { SmallTitle(Str.t("左侧")) }
                item {
                    GroupCard {
                        GestureDropdown(
                            title = Str.t("点击"),
                            action = config.leftClick,
                            fixedLabel = fixedLabel,
                            onPick = { action -> pick(action) { c, a -> c.copy(leftClick = a) } },
                        )
                        GroupDivider()
                        GestureDropdown(
                            title = Str.t("长按"),
                            action = config.leftLong,
                            fixedLabel = fixedLabel,
                            onPick = { action -> pick(action) { c, a -> c.copy(leftLong = a) } },
                        )
                    }
                }

                item { SmallTitle(Str.t("右侧")) }
                item {
                    GroupCard {
                        GestureDropdown(
                            title = Str.t("点击"),
                            action = config.rightClick,
                            fixedLabel = fixedLabel,
                            onPick = { action -> pick(action) { c, a -> c.copy(rightClick = a) } },
                        )
                        GroupDivider()
                        GestureDropdown(
                            title = Str.t("长按"),
                            action = config.rightLong,
                            fixedLabel = fixedLabel,
                            onPick = { action -> pick(action) { c, a -> c.copy(rightLong = a) } },
                        )
                    }
                }
            }

            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("恢复默认手势"),
                        summary = if (config.style == CapsuleStyle.GRID) {
                            Str.t("四格回到「目标 / 应用内 / 复制 / 其他」")
                        } else {
                            Str.t("四个手势回到初始状态，指定的浏览器一起清掉")
                        },
                        onClick = {
                            pickingFixed = false
                            pendingSetter = null
                            // 只重置当前这一套，另一套的选择与样式保持不变
                            commit(
                                if (config.style == CapsuleStyle.GRID) {
                                    config.copy(grid = GestureConfig.DEFAULT_GRID)
                                } else {
                                    config.copy(
                                        leftClick = GestureAction.INSIDE,
                                        leftLong = GestureAction.SYSTEM,
                                        rightClick = GestureAction.RULE,
                                        rightLong = GestureAction.COPY,
                                        fixedBrowser = "",
                                    )
                                },
                            )
                            HintState.show(Str.t("已恢复默认手势"))
                        },
                    )
                }
            }

            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    gestureHints().forEachIndexed { index, line ->
                        if (index > 0) Spacer(Modifier.height(7.dp))
                        AppText(
                            line,
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }

    if (pickingFixed) {
        // 当前指定的那个排在最前面，方便确认现在用的是谁
        val browsers = remember {
            BrowserApps.load(context).filter { it.browser }
                .sortedByDescending { it.packageName == config.fixedBrowser }
        }
        AppDialog(onDismiss = {
            pickingFixed = false
            // 取消时如果这个手势还没指定过浏览器，就退回「其他浏览器打开」，别留个空白动作
            if (config.fixedBrowser.isBlank()) {
                pendingSetter?.let { set -> commit(set(config, GestureAction.BROWSER_PICK)) }
            }
            pendingSetter = null
        }) {
            AppText(Str.t("指定浏览器"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            AppText(
                Str.t("这个手势以后固定用它打开；那个浏览器卸载后自动退回「其他浏览器打开」。"),
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            if (browsers.isEmpty()) {
                BasicComponent(title = Str.t("没有找到可用的浏览器"), onClick = { pickingFixed = false })
            } else {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(browsers) { item ->
                        val current = item.packageName == config.fixedBrowser
                        BasicComponent(
                            title = if (current) Str.t("%s（当前）", item.label) else item.label,
                            startAction = { AppIcon(item.packageName, size = 34.dp) },
                            onClick = {
                                val next = (pendingSetter?.invoke(config, GestureAction.BROWSER_FIXED) ?: config)
                                    .copy(fixedBrowser = item.packageName)
                                commit(next)
                                pendingSetter = null
                                pickingFixed = false
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 一行「点击/长按」下拉：八个动作平铺，选中项右侧显示文案。 */
@Composable
private fun GestureDropdown(
    title: String,
    action: GestureAction,
    fixedLabel: String?,
    onPick: (GestureAction) -> Unit,
) {
    val entries = GestureAction.entries
    val items = entries.map { entry ->
        val label = Str.t(entry.label)
        if (entry == GestureAction.BROWSER_FIXED && fixedLabel != null) {
            "$label · $fixedLabel"
        } else {
            label
        }
    }
    GlassDropdownPreference(
        title = title,
        items = items,
        selectedIndex = entries.indexOf(action).coerceAtLeast(0),
        backdrop = LocalGlassBackdrop.current,
        onSelectedIndexChange = { index -> onPick(entries[index]) },
    )
}

/**
 * 网格的一个格子（第 N 格）。
 *
 * 排序不是靠拖动或上下移按钮：选了别处已经用掉的动作就两边交换，
 * 「把复制挪到第 2 格」和「把第 2 格改成复制」是同一个操作。
 */
@Composable
private fun GridSlotRow(
    index: Int,
    action: GestureAction,
    fixedLabel: String?,
    onPick: (GestureAction) -> Unit,
) {
    val entries = GestureAction.entries
    val items = entries.map { entry ->
        val label = Str.t(entry.label)
        if (entry == GestureAction.BROWSER_FIXED && fixedLabel != null) {
            "$label · $fixedLabel"
        } else {
            label
        }
    }
    GlassDropdownPreference(
        title = Str.t("第 %d 格", index + 1),
        items = items,
        selectedIndex = entries.indexOf(action).coerceAtLeast(0),
        backdrop = LocalGlassBackdrop.current,
        onSelectedIndexChange = { i -> onPick(entries[i]) },
    )
}

/**
 * 页面底部的动作说明：一行一条，八个动作按下拉里的顺序排。
 * 只讲「选这个会怎样」，不描述任何默认手势。
 */
private fun gestureHints(): List<String> = listOf(
    Str.t("应用内打开：用原应用自己的浏览器打开，等于这次没被接管。"),
    Str.t("系统默认浏览器：交给系统默认浏览器。"),
    Str.t("其他浏览器打开：弹列表，这次自己挑一个。"),
    Str.t("指定浏览器打开：固定用选好的那个浏览器。"),
    Str.t("直达规则目标：按规则跳目标应用，没命中用默认浏览器。"),
    Str.t("复制链接：把链接复制到剪贴板。"),
    Str.t("分享链接：调用系统分享面板。"),
    Str.t("无动作：这一格不显示，最多两个，保证至少两格可点。"),
    Str.t("胶囊总是跟在你点击的位置弹出，上方放不下就翻到下方。"),
)
