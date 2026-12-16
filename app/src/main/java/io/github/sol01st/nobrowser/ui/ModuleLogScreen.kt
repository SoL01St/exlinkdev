package io.github.sol01st.nobrowser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.ModuleLog
import io.github.sol01st.nobrowser.data.ModuleLogEntry
import io.github.sol01st.nobrowser.data.RuleAudit
import io.github.sol01st.nobrowser.data.RuleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 日志页每项最多显示多少条（新的在前）。 */
private const val MAX_SHOWN = 50

/** 单条日志的详情浮层：列表只放摘要，完整链接、通道、取值字段都在这里。 */
@Composable
private fun LogDetailContent(
    entry: ModuleLogEntry,
    label: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppText(
        label + (entry.time?.let { " · $it" } ?: ""),
        fontSize = 18.sp,
        fontWeight = FontWeight.Medium,
    )
    Spacer(Modifier.height(4.dp))
    AppText(
        Str.t(entry.reason),
        fontSize = 12.sp,
        color = if (entry.intercepted || entry.isDirectOk) {
            MiuixTheme.colorScheme.primary
        } else {
            MiuixTheme.colorScheme.onSurfaceVariantSummary
        },
    )
    if (entry.detailHint.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        AppText(
            Str.t(entry.detailHint),
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
    Spacer(Modifier.height(12.dp))

    entry.packageName?.let { DetailRow(Str.t("应用"), it) }
    if (entry.isDirect) {
        DetailRow(Str.t("规则"), entry.rule ?: Str.t("未命中规则"))
        if (entry.actionLabel.isNotBlank()) DetailRow(Str.t("动作"), Str.t(entry.actionLabel))
        entry.via?.let { DetailRow(Str.t("通道"), it) }
        entry.result?.let { DetailRow(Str.t("结果"), it) }
    } else if (entry.isDispatch) {
        DetailRow(Str.t("交给"), label)
        if (entry.actionLabel.isNotBlank()) DetailRow(Str.t("动作"), Str.t(entry.actionLabel))
    } else {
        entry.caller?.let { DetailRow(Str.t("发起方"), it) }
        entry.target?.let { DetailRow(Str.t("目标页"), it) }
    }
    entry.keys?.let { DetailRow(Str.t("取值字段"), it) }
    entry.url?.let { DetailRow(Str.t("链接"), it) }
    entry.derived?.let { DetailRow(Str.t("真实地址"), it) }

    Spacer(Modifier.height(16.dp))
    DialogActions {
        DialogAction(Str.t("关闭"), onClick = onDismiss)
        DialogAction(Str.t("复制"), primary = true, onClick = onCopy)
    }
}

@Composable
private fun DetailRow(title: String, value: String) {
    Column(Modifier.padding(vertical = 5.dp)) {
        AppText(
            title,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AppText(
            value,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 列表里的一行：同一次操作被应用重复触发时会合并成一条，[count] 是实际次数。 */
private data class LogRow(val entry: ModuleLogEntry, val count: Int)

/**
 * 相邻相同记录合并。
 *
 * QQ 扫一次码、点一次卡片，宿主会反复创建同一个 Activity，日志里就是连着好几条
 * 一模一样的记录。合并只在展示层做，不碰写入，导出仍是原始记录。
 */
private fun foldSame(list: List<ModuleLogEntry>): List<LogRow> {
    val out = ArrayList<LogRow>()
    for (e in list) {
        val last = out.lastOrNull()
        if (last != null && sameLog(last.entry, e)) {
            out[out.size - 1] = last.copy(count = last.count + 1)
        } else {
            out.add(LogRow(e, 1))
        }
    }
    return out
}

private fun sameLog(a: ModuleLogEntry, b: ModuleLogEntry): Boolean =
    a.kind == b.kind && a.packageName == b.packageName && a.caller == b.caller &&
        a.target == b.target && a.url == b.url && a.result == b.result && a.rule == b.rule

/**
 * 模块日志页：把 HookEngine 的判定日志（拦截 / 各种放行原因）列出来，只读，不改规则。
 *
 * 日志恒定开启（不再提供开关），页面每 3 秒自动拉一次；⋮ 里是次要操作。
 * 数据来自宿主进程推回来的 hook.log，不需要 root；有 root 时会额外读 logcat 补历史。
 */
@Composable
fun ModuleLogScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pm = remember { context.packageManager }

    var loading by remember { mutableStateOf(false) }
    var rootOk by remember { mutableStateOf(true) }
    var entries by remember { mutableStateOf<List<ModuleLogEntry>>(emptyList()) }
    // 0 = 点击（被接管应用里的拦截/放行），1 = 复制（气泡直达）
    var tab by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }

    // ===== 自检：原来「运行诊断」整页，现在收进顶部一行状态条，展开才占地方 =====
    val store = remember { RuleStore(context) }
    var auditLoaded by remember { mutableStateOf(false) }
    var audits by remember { mutableStateOf<List<RuleAudit.AuditApp>>(emptyList()) }
    var issues by remember { mutableStateOf<List<String>>(emptyList()) }
    var selfCheckOpen by remember { mutableStateOf(false) }
    /** 点开的那一条日志；不为空时显示详情浮层。 */
    var detail by remember { mutableStateOf<ModuleLogEntry?>(null) }

    val selfCheck = remember(audits, issues) { SelfCheckSummary(audits, issues) }

    fun reloadAudit() {
        auditLoaded = false
        scope.launch {
            val (result, log) = withContext(Dispatchers.IO) {
                RuleAudit.audit(context, store.load()) to readRecentIssues(context, 8)
            }
            audits = result
            issues = log
            auditLoaded = true
        }
    }

    // 包名 → 应用名缓存，避免每条记录都去问 PackageManager
    val appLabels = remember { mutableStateMapOf<String, String>() }
    fun labelOf(pkg: String?): String {
        if (pkg.isNullOrBlank()) return Str.t("未知应用")
        appLabels[pkg]?.let { return it }
        val label = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        appLabels[pkg] = label
        return label
    }

    fun copyText(text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("module-log", text))
        }.onSuccess { HintState.show(Str.t("已复制到剪贴板")) }
            .onFailure { HintState.show(Str.t("复制失败")) }
    }

    val clickLogs = remember(entries) { entries.filter { !it.isDirect } }
    val directLogs = remember(entries) { entries.filter { it.isDirect } }

    // 只显示最近 50 条：日志页是「刚才那条为什么没跳」的现场，不是归档；
    // 上百条一路滑不到底反而找不到重点，要留档走「导出为 txt」。
    val shown = remember(clickLogs, directLogs, tab) {
        val list = if (tab == 0) clickLogs else directLogs
        foldSame(list).take(MAX_SHOWN)
    }

    fun copyAll() {
        if (shown.isEmpty()) {
            HintState.show(Str.t("没有可复制内容"))
            return
        }
        copyText(ModuleLog.toText(shown.map { it.entry }))
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(ModuleLog.toText(shown.map { row -> row.entry }).toByteArray())
            } ?: error("no stream")
        }.isSuccess
        HintState.show(if (ok) Str.t("已导出 %d 条", shown.size) else Str.t("导出失败"))
    }

    /** 诊断报告：自检明细 + hook.log 尾部，和「日志 txt」不是一个东西。 */
    val reportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(buildSelfCheckReport(context, audits).toByteArray())
            } ?: error("no stream")
        }.isSuccess
        HintState.show(if (ok) Str.t("诊断报告已导出") else Str.t("导出失败"))
    }

    fun clearLog() {
        val ok = runCatching { hookLogFile(context).delete() }.getOrDefault(false)
        issues = emptyList()
        HintState.show(if (ok) Str.t("日志已清空") else Str.t("没有日志可清空"))
    }

    fun refresh() {
        if (loading) return
        loading = true
        scope.launch {
            val (ok, list) = withContext(Dispatchers.IO) { ModuleLog.fetch(context) }
            rootOk = ok
            entries = list
            loaded = true
            loading = false
        }
    }

    // 每 3 秒拉一次：点完链接切回这个页面就能直接看到新记录
    LaunchedEffect(Unit) {
        reloadAudit()
        while (true) {
            refresh()
            kotlinx.coroutines.delay(3000)
        }
    }

    // 两项各自记滚动位置：点击那栏动辄上百条，切到复制再切回来不能跳回顶部
    val clickListState = rememberLazyListState()
    val directListState = rememberLazyListState()
    val listState = if (tab == 0) clickListState else directListState
    var menuShow by remember { mutableStateOf(false) }
    // 玻璃级联菜单的锚点：菜单从右上角「更多」长出来
    // 玻璃弹层用窗口坐标定位：记住「更多」按钮的 bounds
    var menuBounds by remember { mutableStateOf(Rect.Zero) }

    // 和首页一致：大标题上滑折叠成中间小标题
    val scrollBehavior = MiuixScrollBehavior()
    NxbPageScaffold(
        title = Str.t("日志"),
        largeTitle = Str.t("日志"),
        subtitle = when {
            !loaded -> Str.t("正在读取…")
            selfCheck.brokenTotal > 0 -> Str.t("%d 条规则失效", selfCheck.brokenTotal)
            tab == 0 -> Str.t("最近 %d 条 · 拦截 %d 条", shown.size, shown.count { it.entry.intercepted })
            else -> Str.t("最近 %d 条 · 直达 %d 条", shown.size, shown.count { it.entry.result == "ok" })
        },
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
        actions = {
            // 手动刷新去掉了：开着自动刷新时每 3 秒自己拉，关掉自动刷新时进页面也会拉一次，
            // 留个按钮只会让人以为点了能看到更多（列表本来就只显示最近 50 条）。
            GlassIconButton(
                onClick = { menuShow = true },
                modifier = Modifier.onGloballyPositioned { menuBounds = it.boundsInWindow() },
            ) {
                Icon(NxbIcons.more, contentDescription = Str.t("更多"))
            }
        },
        overlay = { bd ->
            // 组件常驻、只喂 show：退场动画要靠组件留在 composition 里才播得完
            GlassPopup(
                show = menuShow,
                onDismissRequest = { menuShow = false },
                anchorBounds = menuBounds,
                backdrop = bd,
            ) {
                    GlassPopupItem(
                        text = Str.t("复制到剪贴板"),
                        summary = Str.t("当前 %d 条", shown.size),
                        onClick = { copyAll() },
                    )
                    GlassPopupItem(
                        text = Str.t("导出日志 txt"),
                        summary = Str.t("当前 %d 条", shown.size),
                        onClick = {
                            if (shown.isEmpty()) {
                                HintState.show(Str.t("没有可导出内容"))
                            } else {
                                exportLauncher.launch(ModuleLog.defaultFileName())
                            }
                        },
                    )
                    GlassPopupItem(
                        text = Str.t("导出诊断报告"),
                        summary = Str.t("自检明细 + 日志尾部"),
                        onClick = {
                            menuShow = false
                            reportLauncher.launch("exlink-diagnose-" + System.currentTimeMillis() + ".txt")
                        },
                    )
                    GlassPopupItem(
                        text = Str.t("清空日志"),
                        summary = Str.t("删除 hook.log，不影响规则"),
                        onClick = {
                            menuShow = false
                            clearLog()
                        },
                    )
            }
            detail?.let { entry ->
                GlassDialog(
                    onDismissRequest = { detail = null },
                    show = true,
                    backdrop = bd,
                ) {
                    LogDetailContent(
                        entry = entry,
                        label = labelOf(entry.packageName),
                        onCopy = { copyText(entry.toLine()) },
                        onDismiss = { detail = null },
                    )
                }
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
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // ===== 自检状态条：正常时只有一行，异常时整条变红并提示点开 =====
            item {
                SelfCheckBar(
                    loaded = auditLoaded,
                    summary = selfCheck,
                    expanded = selfCheckOpen,
                    onToggle = { selfCheckOpen = !selfCheckOpen },
                )
            }
            if (selfCheckOpen) {
                item { Column { SelfCheckDetails(selfCheck) } }
            }

            item {
                // 两项分段：点击（被接管应用里拦了什么）、复制（气泡直达成没成）。
                // 放列表里跟着滚，不跟顶栏折叠抢位置。
                TabRowWithContour(
                    tabs = listOf(Str.t("点击"), Str.t("复制")),
                    selectedTabIndex = tab,
                    onTabSelected = { tab = it },
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                )
            }

            if (loaded && shown.isEmpty()) {
                item {
                    AppText(
                        when {
                            tab == 1 ->
                                Str.t("还没有直达记录。\n\n复制一条链接、等气泡弹出来点一下，再回到这一页就会出现；") +
                                    Str.t("只有经手过气泡的复制才会记在这里。")

                            !rootOk ->
                                Str.t("还没有记录。\n\n到微信等被接管的应用里点一次链接，再回到这一页就会出现。")

                            clickLogs.isEmpty() ->
                                Str.t("还没有判定记录。\n\n到任一被接管的应用里点一次链接，再回到这一页会自动出现。")

                            else ->
                                Str.t("暂时没有可显示的记录。")
                        },
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
                    )
                }
            }

            if (shown.isNotEmpty()) {
                items(shown) { row ->
                    val entry = row.entry
                    NxbCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        cornerRadius = 16.dp,
                        onClick = { detail = entry },
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // 第一行：应用名 + 结果标签 + 时间。标签做成小药丸，扫一眼就能分清拦截/放行
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AppText(
                                    labelOf(entry.packageName),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(8.dp))
                                val accent = if (entry.intercepted || entry.isDirectOk) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                                }
                                AppText(
                                    Str.t(entry.reason),
                                    fontSize = 11.sp,
                                    color = accent,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .background(accent.copy(alpha = 0.12f), RoundedCornerShape(50))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                                // 同一次操作被应用重复触发时合并显示，避免几行只差毫秒的重复记录
                                if (row.count > 1) {
                                    Spacer(Modifier.width(6.dp))
                                    AppText(
                                        "×${row.count}",
                                        fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                if (entry.time != null) {
                                    AppText(
                                        entry.time,
                                        fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                            when {
                                entry.isDirect -> AppText(
                                    (entry.rule ?: Str.t("未命中规则")) +
                                        if (entry.actionLabel.isNotBlank()) " · ${Str.t(entry.actionLabel)}" else "",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )

                                entry.isDispatch -> AppText(
                                    Str.t("交给 %s", labelOf(entry.packageName)) +
                                        if (entry.actionLabel.isNotBlank()) " · ${Str.t(entry.actionLabel)}" else "",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )

                                /**
                                 * 只有 url、没有 caller 的放行记录（relay-bare / client-only / mail-detail / dup-click）。
                                 *
                                 * 原来这类记录落在 [entry.caller] 为空的分支里，列表上什么都不显示，
                                 * 看起来像「点了一次完全没反应」。这里补一行说明。
                                 */
                                entry.caller == null && entry.url != null -> AppText(
                                    when {
                                        entry.derived != null ->
                                            Str.t("中转 → %s", entry.host ?: "")
                                        else -> entry.host ?: ""
                                    },
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )

                                entry.samePage -> {
                                    AppText(Str.t("%s（页面内跳转）", entry.shortCaller), fontSize = 13.sp, maxLines = 1)
                                    AppText(
                                        entry.caller ?: "",
                                        fontSize = 10.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 2,
                                    )
                                }

                                entry.caller != null -> {
                                    AppText(
                                        "${entry.shortCaller} → ${entry.shortTarget}",
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                    )
                                    AppText(
                                        buildString {
                                            append(entry.caller)
                                            entry.target?.let { append("  →  ").append(it) }
                                        },
                                        fontSize = 10.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 3,
                                    )
                                }
                            }
                            entry.shortUrl?.let {
                                AppText(it, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            entry.keys?.let {
                                AppText(
                                    Str.t("取值字段：%s", it),
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }

            item { SmallTitle(Str.t("说明")) }
            item {
                GroupCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppText(
                            if (tab == 0) {
                                Str.t("· 已拦截 = 命中了规则，改交给规则里指定的应用\n") +
                                    Str.t("· 已分发 = 拦截后真正把链接交出去了，显示交给谁、怎么打开\n") +
                                    Str.t("· 页面未登记 = 这个发起页面不在任何规则里，照原样打开\n") +
                                    Str.t("· 目标页不匹配 = 发起页面登记了，但打开的目标页不在登记范围\n") +
                                    Str.t("· 没取到链接 = 两端都对上了，只是那个字段里没有链接\n") +
                                    Str.t("· 中转页挖不出真链接 = 链接裹了一层中转地址，真实地址没挖出来\n") +
                                    Str.t("· 只能在客户端打开 = 服务通知、会员页这类页面交给浏览器会打不开\n") +
                                    Str.t("· 已解包中转链接 = 外层中转地址已经拆出里面的真实地址\n") +
                                    Str.t("· 扫码 / 白名单 = 故意放行，不参与拦截")
                            } else {
                                Str.t("· 已打开 = 点了气泡，目标应用被正常拉起\n") +
                                    Str.t("· 正在打开 = 已发起，结果等系统回调\n") +
                                    Str.t("· 退回浏览器 = 目标不收这条链接，改用浏览器打开\n") +
                                    Str.t("· 打开失败 = 系统拒绝了这次启动\n") +
                                    Str.t("· 通道 = 实际走的启动方式（root / 前台跳板 / PendingIntent / 直接启动）")
                            },
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        AppText(
                            Str.t("列表只显示最近 %d 条（新的在前），同一次操作被应用重复触发时会", MAX_SHOWN) +
                                Str.t("合并成一条并标 ×N。点一条看完整链接、通道和原因；") +
                                Str.t("文件本身保留更多，要留档请用右上角「导出日志 txt」。"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        }
    }
}
