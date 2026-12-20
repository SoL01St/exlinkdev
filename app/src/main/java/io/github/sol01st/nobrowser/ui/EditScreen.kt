package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.LinkRule
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.RuleStore
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun EditScreen(app: TargetApp, onBack: () -> Unit, onSave: (TargetApp) -> Unit) {
    BackHandler(onBack = onBack)
    val tap = rememberTapHaptics()

    var enabled by remember(app.packageName) { mutableStateOf(app.enabled) }
    var askEachTime by remember(app.packageName) { mutableStateOf(app.askEachTime) }
    var directWhenNoMatch by remember(app.packageName) { mutableStateOf(app.directWhenNoMatch) }
    var rules by remember(app.packageName) { mutableStateOf(app.rules.toList()) }
    var white by remember(app.packageName) { mutableStateOf(app.whiteUrls.toList()) }
    var editingRule by remember { mutableStateOf<LinkRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var showWhiteDialog by remember { mutableStateOf(false) }
    var editingHost by remember { mutableStateOf<String?>(null) }
    var showTip by remember { mutableStateOf(false) }
    var pendingDeleteRule by remember { mutableStateOf<LinkRule?>(null) }
    var pendingDeleteHost by remember { mutableStateOf<String?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    // 被关掉的白名单条目（字符串列表保持不变，单独存一份禁用集合）
    var whiteDisabled by remember(app.packageName) { mutableStateOf(app.disabledWhiteUrls.toSet()) }
    // 规则多的时候整段可以收起，折叠状态跟着页面一起保存
    var rulesExpanded by rememberSaveable(app.packageName) { mutableStateOf(true) }
    var whiteExpanded by rememberSaveable(app.packageName) { mutableStateOf(true) }
    val context = LocalContext.current
    val store = remember { RuleStore(context) }

    fun commit(
        rulesNew: List<LinkRule> = rules,
        whiteNew: List<String> = white,
        enabledNew: Boolean = enabled,
        whiteDisabledNew: Set<String> = whiteDisabled,
        askNew: Boolean = askEachTime,
        directNew: Boolean = directWhenNoMatch,
    ) {
        rules = rulesNew
        white = whiteNew
        enabled = enabledNew
        whiteDisabled = whiteDisabledNew
        askEachTime = askNew
        directWhenNoMatch = directNew
        onSave(
            app.copy(
                enabled = enabledNew,
                rules = rulesNew.toMutableList(),
                whiteUrls = whiteNew.toMutableList(),
                disabledWhiteUrls = whiteDisabledNew.toMutableSet(),
                askEachTime = askNew,
                directWhenNoMatch = directNew,
            ),
        )
    }


    val listState = rememberLazyListState()

    // 和首页一致：大标题上滑折叠成中间小标题
    val scrollBehavior = MiuixScrollBehavior()
    NxbPageScaffold(
        title = app.appName,
        largeTitle = app.appName,
        scrollBehavior = scrollBehavior,
        imeAware = true,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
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
                // 二级页没有底栏，底部只需要导航栏高度 + 一点呼吸空间
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SectionHeader(Str.t("总开关"), topPadding = 2.dp) }
            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("接管此应用"),
                        summary = Str.t("开启后需重启该应用才生效"),
                        endActions = {
                            Switch(
                                checked = enabled,
                                onCheckedChange = {
                                    tap()
                                    commit(enabledNew = it)
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("点击链接时先询问"),
                        summary = Str.t("开启：弹出菜单选择；关闭：直接跳转"),
                        endActions = {
                            Switch(
                                checked = askEachTime,
                                onCheckedChange = {
                                    tap()
                                    commit(askNew = it)
                                },
                            )
                        },
                    )
                    // 「先询问」关掉时未命中本来就直接交浏览器，这个开关只在询问模式下才有意义
                    if (askEachTime) {
                        GroupDivider()
                        BasicComponent(
                            title = Str.t("未命中规则时直接跳转"),
                            summary = Str.t("开启：直接交给浏览器打开；关闭：照常弹出菜单"),
                            endActions = {
                                Switch(
                                    checked = directWhenNoMatch,
                                    onCheckedChange = {
                                        tap()
                                        commit(directNew = it)
                                    },
                                )
                            },
                        )
                    }
                }
            }

            // ===== 拦截规则 =====
            item {
                SectionHeader(
                    title = Str.t("拦截规则（%d）", rules.size),
                    expanded = rulesExpanded,
                    onToggle = { rulesExpanded = !rulesExpanded },
                )
            }
            if (rulesExpanded) {
                item {
                    // 折叠 / 展开时让整块卡片自己做淡入淡出 + 位置补间，别再硬切
                    GroupCard(modifier = Modifier.animateItem()) {
                        if (rules.isEmpty()) {
                            AppText(
                                Str.t("还没有规则。点下面的「添加规则」，填入该应用的网页 Activity 即可。"),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                ),
                            )
                            GroupDivider()
                        }
                        rules.forEachIndexed { index, rule ->
                            if (index > 0) GroupDivider()
                            // 拨开关时整行从 100% 淡到 45%：补间一下，别让它「闪」地变灰
                            val ruleAlpha by animateFloatAsState(
                                targetValue = if (rule.enabled) 1f else 0.45f,
                                animationSpec = Motion.Fade,
                                label = "ruleEnabledAlpha",
                            )
                            BasicComponent(
                                modifier = Modifier.alpha(ruleAlpha),
                                title = rule.activityName,
                                summary = (if (rule.isCaller()) Str.t("入口 · ") else Str.t("目标 · ")) +
                                    Str.t("取值方式：") + describeKey(rule.extrasKey),
                                endActions = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(
                                            checked = rule.enabled,
                                            onCheckedChange = { on ->
                                                commit(
                                                    rulesNew = rules.map {
                                                        if (it === rule) it.copy(enabled = on) else it
                                                    },
                                                )
                                            },
                                        )
                                        IconButton(onClick = { pendingDeleteRule = rule }) {
                                            Icon(
                                                NxbIcons.delete,
                                                contentDescription = Str.t("删除"),
                                            )
                                        }
                                    }
                                },
                                onClick = { editingRule = rule },
                            )
                        }
                        GroupDivider()
                        BasicComponent(
                            title = Str.t("添加规则"),
                            summary = Str.t("Activity 支持 * 通配，例如 *Browser*"),
                            onClick = { showRuleDialog = true },
                        )
                    }
                }
            }

            // ===== 白名单 =====
            item {
                SectionHeader(
                    title = Str.t("白名单（%d）", white.size),
                    expanded = whiteExpanded,
                    onToggle = { whiteExpanded = !whiteExpanded },
                )
            }
            if (whiteExpanded) {
                item {
                    // 折叠 / 展开时让整块卡片自己做淡入淡出 + 位置补间，别再硬切
                    GroupCard(modifier = Modifier.animateItem()) {
                        if (white.isEmpty()) {
                            AppText(
                                Str.t("还没有白名单。白名单里的域名会保持在应用内打开；写成 =mail.qq.com 表示只精确匹配这个域名（不含子域）。"),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                ),
                            )
                            GroupDivider()
                        }
                        white.forEachIndexed { index, host ->
                            if (index > 0) GroupDivider()
                            val whiteOn = host !in whiteDisabled
                            val hostAlpha by animateFloatAsState(
                                targetValue = if (whiteOn) 1f else 0.45f,
                                animationSpec = Motion.Fade,
                                label = "whiteHostAlpha",
                            )
                            BasicComponent(
                                modifier = Modifier.alpha(hostAlpha),
                                title = host,
                                endActions = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(
                                            checked = whiteOn,
                                            onCheckedChange = { on ->
                                                commit(
                                                    whiteDisabledNew = if (on) {
                                                        whiteDisabled - host
                                                    } else {
                                                        whiteDisabled + host
                                                    },
                                                )
                                            },
                                        )
                                        IconButton(onClick = { pendingDeleteHost = host }) {
                                            Icon(
                                                NxbIcons.delete,
                                                contentDescription = Str.t("删除"),
                                            )
                                        }
                                    }
                                },
                                onClick = { editingHost = host },
                            )
                        }
                        GroupDivider()
                        BasicComponent(
                            title = Str.t("添加白名单域名"),
                            summary = Str.t("命中白名单的链接保持应用内打开"),
                            onClick = { showWhiteDialog = true },
                        )
                    }
                }
            }

            item {
                GroupCard(modifier = Modifier.padding(top = 10.dp)) {
                    BasicComponent(
                        title = Str.t("按模板重置规则"),
                        summary = Str.t("恢复此应用的默认规则与白名单，保留开关设置"),
                        onClick = { showResetConfirm = true },
                    )
                }
            }

            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("规则说明"),
                        summary = Str.t("取值方式、通配与生效规则"),
                        onClick = { showTip = true },
                    )
                }
            }
        }
    }

    // show 交给弹窗组件：外层 let 会让组件当场被摘掉，退场动画播不出来
    val editRule = rememberLastNonNull(editingRule)
    RuleEditDialog(
        show = editingRule != null,
        initialActivity = editRule?.activityName ?: "",
        initialKey = editRule?.extrasKey ?: "ExAuto",
        initialScope = editRule?.scope ?: LinkRule.SCOPE_TARGET,
        onDismiss = { editingRule = null },
        onConfirm = { activity, key, scope ->
            val rule = editRule
            if (rule != null) {
                commit(
                    rulesNew = rules.map {
                        if (it === rule) it.copy(activityName = activity, extrasKey = key, scope = scope) else it
                    },
                )
            }
            editingRule = null
        },
    )

    RuleEditDialog(
        show = showRuleDialog,
        initialActivity = "",
        initialKey = "ExAuto",
        initialScope = LinkRule.SCOPE_CALLER,
        onDismiss = { showRuleDialog = false },
        onConfirm = { activity, key, scope ->
            commit(rulesNew = rules + LinkRule(activity, key, scope = scope))
            showRuleDialog = false
        },
    )
    InputDialog(
        show = showWhiteDialog,
        title = Str.t("添加白名单"),
        placeholder = Str.t("qq.com 或 =mail.qq.com"),
        onDismiss = { showWhiteDialog = false },
        onConfirm = { value ->
            showWhiteDialog = false
            commit(whiteNew = white + value)
        },
    )
    val editHost = rememberLastNonNull(editingHost)
    InputDialog(
        show = editingHost != null,
        title = Str.t("编辑白名单域名"),
        placeholder = Str.t("qq.com 或 =mail.qq.com"),
        initial = editHost ?: "",
        onDismiss = { editingHost = null },
        onConfirm = { value ->
            val host = editHost
            if (host != null) {
                commit(
                    whiteNew = white.map { if (it == host) value else it },
                    whiteDisabledNew = if (host in whiteDisabled) (whiteDisabled - host) + value else whiteDisabled,
                )
            }
            editingHost = null
        },
    )
    SimpleDialog(
        show = showResetConfirm,
        title = Str.t("重置规则"),
        text = Str.t("将把「%s」的规则与白名单恢复为内置模板，当前自定义内容会被覆盖。", app.appName),
        confirmText = Str.t("重置"),
        onDismiss = { showResetConfirm = false },
        onConfirm = {
            showResetConfirm = false
            val tpl = store.templateFor(app.packageName)
            if (tpl == null) {
                HintState.show(Str.t("该应用没有内置模板"))
            } else {
                commit(
                    rulesNew = tpl.rules.toList(),
                    whiteNew = tpl.whiteUrls.toList(),
                    whiteDisabledNew = emptySet(),
                )
            }
        },
    )
    SimpleDialog(
        show = showTip,
        title = Str.t("规则说明"),
        text = Str.t("匹配对象") + "\n" +
            Str.t("· 入口：只有这些页面发起的链接参与判定。未登记的入口（扫码、钱包、服务栏、小程序）一律放行。") + "\n" +
            Str.t("· 目标：按 Intent 指向的 Activity 匹配。有入口规则时，目标规则作为附加限制，需同时命中。") + "\n" +
            Str.t("支持 * 和 ? 通配，不区分大小写。") + "\n\n" +
            Str.t("取值方式") + "\n" +
            Str.t("· ExDat：只读取 Intent.data") + "\n" +
            Str.t("· ExAuto：优先 Intent.data；取不到时在网页容器里嗅探") + "\n" +
            Str.t("· 其它：按对应 key 读取 extras 或 Bundle，取不到再退回 Intent.data") + "\n\n" +
            Str.t("白名单") + "\n" +
            Str.t("· 写 qq.com：自身与子域都放行（wx.qq.com 也算命中）") + "\n" +
            Str.t("· 写 =mail.qq.com：只放行这个域名本身，不含子域") + "\n" +
            Str.t("· 钉钉、贴吧、QQ 邮箱会把外链包在自家域名下，此类域名勿用后缀匹配") + "\n\n" +
            Str.t("单条开关") + "\n" +
            Str.t("规则与白名单右侧均有独立开关，关闭后立即不参与匹配。"),
        onDismiss = { showTip = false },
    )

    DeleteConfirmDialogs(
        pendingRule = pendingDeleteRule,
        pendingHost = pendingDeleteHost,
        onDismissRule = { pendingDeleteRule = null },
        onConfirmRule = {
            pendingDeleteRule?.let { commit(rulesNew = rules - it) }
            pendingDeleteRule = null
        },
        onDismissHost = { pendingDeleteHost = null },
        onConfirmHost = {
            pendingDeleteHost?.let { host ->
                commit(whiteNew = white - host, whiteDisabledNew = whiteDisabled - host)
            }
            pendingDeleteHost = null
        },
    )
}

@Composable
private fun DeleteConfirmDialogs(
    pendingRule: LinkRule?,
    pendingHost: String?,
    onDismissRule: () -> Unit,
    onConfirmRule: () -> Unit,
    onDismissHost: () -> Unit,
    onConfirmHost: () -> Unit,
) {
    // 退场期间 pending 已被置空，用 rememberLastNonNull 留住最后一份
    val rule = rememberLastNonNull(pendingRule)
    SimpleDialog(
        show = pendingRule != null,
        title = Str.t("删除规则"),
        text = rule?.let {
            Str.t("确定删除这条规则？\n\n%s\n取值方式：%s", it.activityName, describeKey(it.extrasKey))
        } ?: "",
        confirmText = Str.t("删除"),
        onDismiss = onDismissRule,
        onConfirm = onConfirmRule,
    )
    val host = rememberLastNonNull(pendingHost)
    SimpleDialog(
        show = pendingHost != null,
        title = Str.t("删除白名单"),
        text = host?.let { Str.t("确定删除白名单域名「%s」？", it) } ?: "",
        confirmText = Str.t("删除"),
        onDismiss = onDismissHost,
        onConfirm = onConfirmHost,
    )
}

private fun describeKey(key: String): String = when (key) {
    "ExAuto" -> Str.t("自动嗅探链接")
    "ExDat" -> "Intent.data"
    else -> key
}
