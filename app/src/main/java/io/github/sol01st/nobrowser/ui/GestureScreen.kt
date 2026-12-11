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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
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
import io.github.sol01st.nobrowser.core.GestureAction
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
 * 四个手势各有九个动作可选，默认值就是 5.1.0 的老手势：
 * 左单击＝应用内打开、左长按＝系统默认浏览器、右单击＝直达规则目标、右长按＝复制链接。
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
            if (!ok) HintState.show("未下发：LSPosed 未连接，本机无 root")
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
        title = "胶囊手势",
        largeTitle = "胶囊手势",
        floatingSubtitle = "仅对开启「每次询问」的应用生效",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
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
            item { SmallTitle("左侧") }
            item {
                GroupCard {
                    GestureDropdown(
                        title = "点击",
                        action = config.leftClick,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { c, a -> c.copy(leftClick = a) } },
                    )
                    GroupDivider()
                    GestureDropdown(
                        title = "长按",
                        action = config.leftLong,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { c, a -> c.copy(leftLong = a) } },
                    )
                }
            }

            item { SmallTitle("右侧") }
            item {
                GroupCard {
                    GestureDropdown(
                        title = "点击",
                        action = config.rightClick,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { c, a -> c.copy(rightClick = a) } },
                    )
                    GroupDivider()
                    GestureDropdown(
                        title = "长按",
                        action = config.rightLong,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { c, a -> c.copy(rightLong = a) } },
                    )
                }
            }

            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    AppText(
                        "左半边默认是宿主应用内打开，右半边默认跳分发规则；长按左半边默认用系统浏览器，" +
                            "长按右半边复制链接。所有这些都可以换成上面的任意动作。",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        "「无动作」= 该手势什么都不做，胶囊不会消失，还能点另一边。",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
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
            AppText("指定浏览器", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            AppText(
                "这个手势以后固定用它打开；那个浏览器卸载后自动退回「其他浏览器打开」。",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            if (browsers.isEmpty()) {
                BasicComponent(title = "没有找到可用的浏览器", onClick = { pickingFixed = false })
            } else {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(browsers) { item ->
                        val current = item.packageName == config.fixedBrowser
                        BasicComponent(
                            title = if (current) "${item.label}（当前）" else item.label,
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

/** 一行「点击/长按」下拉：九个动作平铺，选中项右侧显示文案。 */
@Composable
private fun GestureDropdown(
    title: String,
    action: GestureAction,
    fixedLabel: String?,
    onPick: (GestureAction) -> Unit,
) {
    val entries = GestureAction.entries
    val items = entries.map { entry ->
        if (entry == GestureAction.BROWSER_FIXED && fixedLabel != null) {
            "${entry.label} · $fixedLabel"
        } else {
            entry.label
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
