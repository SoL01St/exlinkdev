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
 * 「指定浏览器打开」需要额外记住一个包名：选中它时立刻弹一次浏览器列表，
 * 之后这一行会显示成「指定浏览器打开 · Chrome」；那个浏览器卸载了会退回「其他浏览器打开」。
 */
@Composable
fun GestureScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { RuleStore(context) }
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(store.loadGestures()) }
    /** 正在为「指定浏览器打开」挑浏览器 */
    var pickingFixed by remember { mutableStateOf(false) }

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

    /** 选中「指定浏览器打开」而还没挑过浏览器时，立刻把选择弹出来。 */
    fun pick(action: GestureAction, apply: (GestureAction) -> Unit) {
        if (action == GestureAction.BROWSER_FIXED && config.fixedBrowser.isBlank()) {
            pickingFixed = true
        }
        apply(action)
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
                        onPick = { action -> pick(action) { a -> commit(config.copy(leftClick = a)) } },
                    )
                    GroupDivider()
                    GestureDropdown(
                        title = "长按",
                        action = config.leftLong,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { a -> commit(config.copy(leftLong = a)) } },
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
                        onPick = { action -> pick(action) { a -> commit(config.copy(rightClick = a)) } },
                    )
                    GroupDivider()
                    GestureDropdown(
                        title = "长按",
                        action = config.rightLong,
                        fixedLabel = fixedLabel,
                        onPick = { action -> pick(action) { a -> commit(config.copy(rightLong = a)) } },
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
        val browsers = remember { BrowserApps.load(context).filter { it.browser } }
        AppDialog(onDismiss = { pickingFixed = false }) {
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
                        BasicComponent(
                            title = item.label,
                            onClick = {
                                commit(config.copy(fixedBrowser = item.packageName))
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
