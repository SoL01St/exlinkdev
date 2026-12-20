package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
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
import io.github.sol01st.nobrowser.data.UiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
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
    /** 折叠起来的宿主包名：存 UiPrefs，退出再进来保持原样。 */
    var collapsed by remember { mutableStateOf(UiPrefs.clickAllowCollapsed(context)) }
    val rules = remember(entries) { store.loadDispatch() }
    /** 当前规则表里还存活的规则身份，用来判断条目是否已经失效。 */
    val aliveKeys = remember(rules) { rules.map { RuleMerge.dispatchKey(it) }.toSet() }

    /**
     * 按宿主应用分组，组间按应用名排序（认不出名字的用包名）。
     *
     * 白名单的身份本来就是「哪个应用里的哪条规则」，平铺一列时同一应用会连成好几行，
     * 看不出归属；分组之后一个应用一段，折起来也不占地方。
     *
     * 排序走 Collator：直接比字符串是按 Unicode 码点，中文会排成「微信 → 百度贴吧 →
     * 钉钉」这种谁也看不懂的顺序；Collator 按拼音，就是「百度贴吧 → 钉钉 → 微信」。
     */
    val groups = remember(entries, liveLabels) {
        val collator = java.text.Collator.getInstance(java.util.Locale.getDefault()).apply {
            strength = java.text.Collator.PRIMARY
        }
        entries.groupBy { it.pkg }
            .toList()
            .sortedWith(compareBy(collator) { (pkg, _) -> liveLabels[pkg] ?: pkg })
    }

    fun toggleGroup(pkg: String) {
        val next = if (pkg in collapsed) collapsed - pkg else collapsed + pkg
        collapsed = next
        UiPrefs.setClickAllowCollapsed(context, next)
    }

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
                            Str.t("仅对开启「每次询问」的应用生效。菜单里勾选并选一种打开方式即可记住，只在该应用内生效。"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(2.dp))
                        AppText(
                            Str.t("只有命中「链接去向」规则的链接，弹出菜单里才会出现「记住」选项。"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                groups.forEach { (pkg, list) ->
                    item(key = "header:$pkg") {
                        ClickAllowGroupHeader(
                            hostPkg = pkg,
                            hostLabel = liveLabels[pkg] ?: pkg,
                            count = list.size,
                            expanded = pkg !in collapsed,
                            onToggle = { toggleGroup(pkg) },
                        )
                    }
                    if (pkg !in collapsed) {
                        items(list, key = { it.pkg + "|" + it.ruleKey }) { entry ->
                            val dead = entry.ruleKey !in aliveKeys
                            NxbCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                cornerRadius = 18.dp,
                            ) {
                                ClickAllowRow(
                                    // 图标跟着「点下去会发生什么」走：直接打开就显示目标应用，
                                    // 应用内打开时目标就是宿主自己。宿主图标已经在组头上了，
                                    // 行里再放一遍全是重复。
                                    iconPkg = if (entry.inside) entry.pkg else entry.target,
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
    }
}

/**
 * 一个宿主应用的分组头：应用图标 + 名字 + 条数 + 折叠箭头。
 *
 * 整行可点，不用瞄准那个 24dp 的箭头；箭头带补间旋转，避免直接换图标时闪一下。
 */
@Composable
private fun ClickAllowGroupHeader(
    hostPkg: String,
    hostLabel: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    // 用行尾那个 chevron 转向，而不是 ExpandMore1：后者在这套符号里画出来是一小截
    // 残缺的折角（实测），而 ChevronForward 在设置页每行右侧已经验证过渲染正常。
    // 折叠时朝下（90°）、展开时朝上（-90°）。
    val arrowAngle by animateFloatAsState(
        targetValue = if (expanded) -90f else 90f,
        animationSpec = Motion.Expand,
        label = "allowGroupArrow",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 2.dp)
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(hostPkg, size = 22.dp)
        Spacer(Modifier.width(8.dp))
        AppText(
            hostLabel,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        AppText(
            Str.t("%d 条", count),
            fontSize = 12.sp,
            maxLines = 1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        // 与规则页的 SectionHeader 一样用 IconButton 包一层：Miuix 的 Symbol 图标
        // 需要一个确定尺寸的父容器，直接放进 Row 会被画成一小块残片。
        IconButton(onClick = onToggle) {
            Icon(
                imageVector = NxbIcons.chevronForward,
                contentDescription = if (expanded) Str.t("折叠") else Str.t("展开"),
                tint = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.graphicsLayer { rotationZ = arrowAngle },
            )
        }
    }
}

/**
 * 一条白名单：目标图标 + 规则名 + 打开方式，右侧「移出」。
 *
 * 宿主应用已经在分组头上标明了，这里不再重复；图标画的是「点下去会去哪」，
 * 规则已经改了（[dead]）时标一行红字，提示这条其实已经不管用了。
 */
@Composable
private fun ClickAllowRow(
    /** 图标用哪个应用：直接打开是目标应用，应用内打开是宿主自己。 */
    iconPkg: String,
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
        AppIcon(iconPkg, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AppText(ruleName, fontSize = 15.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            AppText(
                method,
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
