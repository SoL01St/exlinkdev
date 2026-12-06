package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.CopyBlockEntry
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 复制直达黑名单。
 *
 * 语义只有一条：**表里的应用复制内容时什么都不弹**（气泡、标准/实时通知、超级岛一起）。
 * 空表 = 不限制，所以这个功能默认是「关」的，不配就和以前一模一样。
 *
 * 界面只放**已经在黑名单里**的应用，加应用走右下角的 +：那里是独立的一页
 * （[CopyBlockPickerScreen]），所以进出走的是和别的二级页一样的横向推入/推出动画。
 *
 * 每条记录都带着**保存那一刻的应用名**（[CopyBlockEntry.label]）：应用还在时界面用实时名字，
 * 卸载后就用这份快照，于是「已卸载」那一栏也不会只剩一串包名。
 * 打开页面时会顺手把已安装应用的当前名字补录进去，保证快照不会太旧。
 *
 * 判定在 App 进程做，改完下一次复制就生效，不用重启宿主。
 * 只影响复制直达，和点击链接的接管（HookEngine 那套）没有任何关系。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CopyBlocklistScreen(store: RuleStore, onAddApps: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    // 本机应用列表读一次就够：页面开着的时候不会变，真变了退出再进
    val installed = remember { InstalledApps.load(context) }
    val liveLabels = remember(installed) { installed.associate { it.pkg to it.label } }
    var blocked by remember { mutableStateOf(store.loadCopyBlocklist().associateBy { it.pkg }) }

    fun persist(next: Map<String, CopyBlockEntry>) {
        blocked = next
        store.saveCopyBlocklist(next.values.toList())
    }

    // 名字快照：已安装的应用每次进页面都刷新一遍名字，卸载后才不会显示成旧名字
    LaunchedEffect(installed) {
        var changed = false
        val next = blocked.mapValues { (pkg, entry) ->
            val name = liveLabels[pkg]
            if (name != null && name != entry.label) {
                changed = true
                entry.copy(label = name)
            } else {
                entry
            }
        }
        if (changed) persist(next)
    }

    fun unblock(pkg: String) {
        persist(blocked - pkg)
        HintState.show("已移出黑名单")
    }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    // 正红：提示「这个应用已经不在了」，深色底上用稍亮一档，否则会发闷
    val uninstalledColor = if (LocalDarkTheme.current) Color(0xFFEF5350) else Color(0xFFD93A32)

    // 装了的应用按实时名字排，卸载的按快照名字，混在一起也不难看
    val shown = remember(blocked, liveLabels) {
        blocked.values.sortedBy { liveLabels[it.pkg] ?: it.label.ifBlank { it.pkg } }
    }

    NxbPageScaffold(
        title = "黑名单",
        largeTitle = "黑名单",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
    ) { barHeight ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 0.dp,
                    end = 0.dp,
                    top = barHeight + 10.dp,
                    // 给右下角的 + 让出位置，最后一条不会被按钮压住
                    bottom = listBottomPadding(extra = 88.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        AppText(
                            if (shown.isEmpty()) {
                                "黑名单为空，所有应用的复制都会触发复制直达"
                            } else {
                                "已拉黑 ${shown.size} 个应用，这些应用复制内容时不再弹出提示"
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(6.dp))
                        AppText(
                            if (shown.isEmpty()) {
                                "点右下角的 + 选择要拉黑的应用。" +
                                    "只影响复制直达（气泡与通知），点击链接的接管不受影响。"
                            } else {
                                "点右侧「移出」即可放开。" +
                                    "来源应用识别不到时按放行处理。"
                            },
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                items(shown, key = { it.pkg }) { entry ->
                    val name = liveLabels[entry.pkg]
                    NxbCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .animateItem(),
                        cornerRadius = 18.dp,
                    ) {
                        BlockedRow(
                            label = name ?: entry.label.ifBlank { entry.pkg },
                            pkg = entry.pkg,
                            uninstalled = name == null,
                            uninstalledColor = uninstalledColor,
                            onUnblock = { unblock(entry.pkg) },
                        )
                    }
                }
            }

            AddFab(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = listBottomPadding(extra = 8.dp)),
                onClick = onAddApps,
            )
        }
    }
}

/**
 * 添加应用页：候选 = 还没拉黑的已安装应用，勾完点右上角「拉黑」才写盘。
 *
 * 单独一个路由（[Route.CopyBlockPicker]），进出用 AppRoot 那套横滑转场，
 * 和设置里的其它二级页一致。
 */
@Composable
fun CopyBlockPickerScreen(store: RuleStore, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val installed = remember { InstalledApps.load(context) }
    val liveLabels = remember(installed) { installed.associate { it.pkg to it.label } }
    // 已拉黑的不作候选：在表里的再勾一次没有意义
    val blocked = remember { store.loadCopyBlocklist().map { it.pkg }.toSet() }
    val candidates = remember(installed, blocked) { installed.filter { it.pkg !in blocked } }

    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    // 0=全部 1=用户 2=系统：系统应用混在几百条里根本翻不到，分开列才找得到
    var category by remember { mutableStateOf(0) }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    val pool = remember(candidates, category) {
        when (category) {
            1 -> candidates.filter { !it.system }
            2 -> candidates.filter { it.system }
            else -> candidates
        }
    }

    val shown = remember(pool, query) {
        pool
            .filter {
                query.isBlank() ||
                    it.label.contains(query, true) ||
                    it.pkg.contains(query, true)
            }
            .sortedBy { it.label }
    }

    fun confirm() {
        if (picked.isEmpty()) {
            HintState.show("先勾选要拉黑的应用")
            return
        }
        val next = store.loadCopyBlocklist().associateBy { it.pkg }.toMutableMap()
        picked.forEach { pkg ->
            if (pkg !in next) next[pkg] = CopyBlockEntry(pkg, liveLabels[pkg] ?: "")
        }
        val count = picked.size
        store.saveCopyBlocklist(next.values.toList())
        HintState.show("已拉黑 $count 个应用")
        onBack()
    }

    NxbPageScaffold(
        title = "选择应用",
        largeTitle = "选择应用",
        subtitle = "勾选后点右上角「拉黑」",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
        actions = {
            val keys = shown.map { it.pkg }.toSet()
            val allPicked = keys.isNotEmpty() && picked.containsAll(keys)
            // 两个都用文字：这里出现的图标都得靠猜
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarChip(if (allPicked) "取消全选" else "全选") {
                    picked = if (allPicked) picked - keys else picked + keys
                }
                BarChip("拉黑", primary = true) { confirm() }
            }
        },
    ) { barHeight ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = 0.dp,
                end = 0.dp,
                top = barHeight + 10.dp,
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    AppText(
                        if (picked.isEmpty()) {
                            "选中的应用拉黑后，复制内容不再弹出提示"
                        } else {
                            "已选 ${picked.size} 个应用"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        "已在黑名单里的应用不会出现在这里。",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            item {
                // 全部 / 用户 / 系统：与「选择目标应用」弹窗里的分档一致
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("全部应用", "用户", "系统").forEachIndexed { index, label ->
                        val on = category == index
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (on) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        MiuixTheme.colorScheme.surfaceContainer
                                    },
                                )
                                .clickable { category = index }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            AppText(
                                label,
                                fontSize = 13.sp,
                                color = if (on) Color.White else MiuixTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            item {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                    // 与规则页、添加应用页共用同一个搜索框
                    AppSearchBar(query = query, onQueryChange = { query = it })
                }
            }

            if (shown.isEmpty()) {
                item {
                    AppText(
                        when {
                            query.isNotBlank() -> "没有匹配的应用"
                            category == 2 -> "所有系统应用都已在黑名单里"
                            category == 1 -> "所有用户应用都已在黑名单里"
                            else -> "所有应用都已在黑名单里"
                        },
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            items(shown, key = { it.pkg }) { item ->
                val on = item.pkg in picked
                NxbCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 18.dp,
                    onClick = {
                        picked = if (on) picked - item.pkg else picked + item.pkg
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (on) {
                                    MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
                                } else {
                                    Color.Transparent
                                },
                            )
                            .padding(start = 14.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PickCircle(on)
                        Spacer(Modifier.width(12.dp))
                        AppIcon(item.pkg, size = 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            AppText(item.label, fontSize = 15.sp, maxLines = 1)
                            Spacer(Modifier.height(2.dp))
                            AppText(
                                item.pkg,
                                fontSize = 12.sp,
                                maxLines = 1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 黑名单里的一行：图标 + 名字 + 包名，右侧一颗「移出」。 */
@Composable
private fun BlockedRow(
    label: String,
    pkg: String,
    uninstalled: Boolean,
    uninstalledColor: Color,
    onUnblock: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(pkg, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AppText(label, fontSize = 15.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            if (uninstalled) {
                Row {
                    AppText("已卸载", fontSize = 12.sp, color = uninstalledColor)
                    AppText(
                        " · $pkg",
                        fontSize = 12.sp,
                        maxLines = 1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                AppText(
                    pkg,
                    fontSize = 12.sp,
                    maxLines = 1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(50))
                .background(MiuixTheme.colorScheme.surface)
                .clickable(onClick = onUnblock)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            AppText(
                "移出",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

/** 右下角的加号：自绘圆钮，不用官方 FAB（它的 Surface 会盖掉描边）。 */
@Composable
private fun AddFab(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(60.dp)
            .shadow(
                elevation = 6.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = Color.Black,
            )
            .clip(CircleShape)
            .background(MiuixTheme.colorScheme.primary)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.Add,
            contentDescription = "添加应用",
            tint = Color.White,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** 顶栏里的文字操作胶囊：出现多个动作时统一这个形状，避免图标要靠猜。 */
@Composable
private fun BarChip(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .background(
                if (primary) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surface,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (primary) Color.White else MiuixTheme.colorScheme.onSurface,
        )
    }
}

/** 选择模式的勾选圈：20dp 圆、1.5dp 描边、选中后反白对勾。 */
@Composable
private fun PickCircle(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(
                if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
            )
            .border(
                1.5.dp,
                if (selected) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f)
                },
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = Color.White,
            )
        }
    }
}
