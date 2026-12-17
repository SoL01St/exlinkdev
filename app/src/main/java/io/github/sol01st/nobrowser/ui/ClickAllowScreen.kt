package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.ClickAllowEntry
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 点击跳转白名单。
 *
 * 语义只有一条：**在这个应用里点了这条规则命中的链接，直接跳、不再弹胶囊**。
 *
 * 分应用分规则——同一条直达规则在别的应用里照样会问。跨应用共享等于把那些应用的
 * 「点击链接先询问」彻底废掉，它们里面其它链接就再没有兜底的机会了。
 *
 * 条目只由胶囊右侧的「始终允许」写入（勾上再点右半边），这里负责查看与移出；
 * 移出之后下次点同样的链接就恢复成弹胶囊。
 *
 * 规则被改过（目标或匹配条件变了）时 [ClickAllowEntry.ruleKey] 对不上，
 * 条目自动失效——这里标成「规则已变更」，点移出可以清掉。
 */
@Composable
fun ClickAllowScreen(store: RuleStore, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val installed = remember { InstalledApps.load(context) }
    val liveLabels = remember(installed) { installed.associate { it.pkg to it.label } }

    var entries by remember { mutableStateOf(store.loadClickAllowlist()) }
    val scope = rememberCoroutineScope()
    val rules = remember(entries) { store.loadDispatch() }
    /** 当前规则表里还存活的规则身份，用来判断条目是否已经失效。 */
    val aliveKeys = remember(rules) { rules.map { RuleMerge.dispatchKey(it) }.toSet() }

    fun remove(entry: ClickAllowEntry) {
        // 先在界面上就地消掉，落盘与下发放后台：saveClickAllowlist 末尾会推一次
        // 框架远程配置（binder 调用），放主线程会卡一帧。
        entries = entries.filterNot { it.pkg == entry.pkg && it.ruleKey == entry.ruleKey }.toMutableList()
        scope.launch(Dispatchers.IO) { store.removeClickAllow(entry.pkg, entry.ruleKey) }
    }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    NxbPageScaffold(
        title = Str.t("点击跳转白名单"),
        largeTitle = Str.t("点击跳转白名单"),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
    ) { barHeight ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(top = barHeight + 10.dp, bottom = listBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        AppText(
                            if (entries.isEmpty()) {
                                Str.t("白名单为空，每条命中的链接都会弹菜单")
                            } else {
                                Str.t("已记住 %d 条规则，这些链接点开直接跳转", entries.size)
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(6.dp))
                        AppText(
                            Str.t("弹菜单时点亮勾选，再点「目标」或「应用内」，就会记住这个打开方式。") +
                                Str.t("分应用记录，同一个应用里生效，别的应用照样会问。"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                items(entries, key = { it.pkg + "|" + it.ruleKey }) { entry ->
                    val hostLabel = liveLabels[entry.pkg] ?: entry.pkg
                    val dead = entry.ruleKey !in aliveKeys
                    NxbCard(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        cornerRadius = 18.dp,
                    ) {
                        ClickAllowRow(
                            hostPkg = entry.pkg,
                            hostLabel = hostLabel,
                            ruleName = entry.ruleName.ifBlank { entry.target },
                            method = if (entry.inside) {
                                Str.t("应用内打开")
                            } else {
                                Str.t("直接打开 %s", liveLabels[entry.target] ?: entry.target)
                            },
                            dead = dead,
                            onRemove = { remove(entry) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 一条白名单：宿主应用 → 规则名 → 目标应用，右侧「移出」。
 *
 * 宿主图标在上，因为「在哪个应用里不再问」才是这条记录的身份；规则名与目标应用
 * 是它的说明。规则已经改了（[dead]）时标一行红字，提示这条其实已经不管用了。
 */
@Composable
private fun ClickAllowRow(
    hostPkg: String,
    hostLabel: String,
    ruleName: String,
    /** 记住的打开方式：跳目标应用，还是留在应用内。 */
    method: String,
    dead: Boolean,
    onRemove: () -> Unit,
) {
    val uninstalledColor = if (LocalDarkTheme.current) {
        androidx.compose.ui.graphics.Color(0xFFEF5350)
    } else {
        androidx.compose.ui.graphics.Color(0xFFD93A32)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 图标用宿主应用的：一条记录的归属就是「在哪个应用里点」
        AppIcon(hostPkg, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AppText(ruleName, fontSize = 15.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            AppText(
                "$hostLabel · $method",
                fontSize = 12.sp,
                maxLines = 1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (dead) {
                Spacer(Modifier.height(2.dp))
                AppText(
                    Str.t("规则已变更，这条不再生效"),
                    fontSize = 12.sp,
                    color = uninstalledColor,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        NxbButton(
            text = Str.t("移出"),
            onClick = onRemove,
            variant = NxbButtonVariant.Ghost,
            size = NxbButtonSize.S,
        )
    }
}
