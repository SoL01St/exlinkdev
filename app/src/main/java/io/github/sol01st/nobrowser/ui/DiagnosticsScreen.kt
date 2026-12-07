package io.github.sol01st.nobrowser.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.RuleAudit
import io.github.sol01st.nobrowser.data.RuleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 日志文件（[io.github.sol01st.nobrowser.data.HookLogFile] 写的那份），诊断页按行读。 */
private fun hookLogFile(context: Context) = File(context.filesDir, "hook.log")

/** 最近异常：hook.log 里带 `[W]` / `[E]` 的行（release 包里 Log 会被删，只有这份文件留着）。 */
private fun recentIssues(context: Context, limit: Int): List<String> {
    val f = hookLogFile(context)
    if (!f.exists() || f.length() == 0L) return emptyList()
    return runCatching {
        f.readLines().asReversed()
            .filter { it.contains("[W] ") || it.contains("[E] ") }
            .take(limit)
            .reversed()
    }.getOrDefault(emptyList())
}

/**
 * 运行诊断：规则类名核对 + 最近异常 + 导出。
 *
 * 存在的理由：内置规则里的类名是从具体版本的应用包里抓出来的，应用一次大版本改名，
 * 规则就静默失效 —— 不崩溃、不报错，只是「又拦不住了」。以前只能靠 Toast 猜，
 * 现在把「哪条规则断了」直接摆出来，并把 release 包里唯一还留着的日志导出出去。
 */
@Composable
fun DiagnosticsScreen(
    listState: LazyListState,
    barState: TopAppBarState,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val store = remember { RuleStore(context) }
    val scope = rememberCoroutineScope()

    var loaded by remember { mutableStateOf(false) }
    var audits by remember { mutableStateOf<List<RuleAudit.AuditApp>>(emptyList()) }
    var issues by remember { mutableStateOf<List<String>>(emptyList()) }
    /** 展开明细的应用包名。 */
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    /** 右上角「更多」菜单：导出 / 清空 / 重新核对都收在这里，列表底部不再放操作区。 */
    var menuShow by remember { mutableStateOf(false) }
    var menuBounds by remember { mutableStateOf(Rect.Zero) }

    fun reload() {
        scope.launch {
            val (result, log) = withContext(Dispatchers.IO) {
                RuleAudit.audit(context, store.load()) to recentIssues(context, 8)
            }
            audits = result
            issues = log
            loaded = true
        }
    }

    LaunchedEffect(Unit) { reload() }

    val brokenTotal = audits.sumOf { it.broken.size }
    val installedAudits = audits.filter { it.installed }
    val okApps = installedAudits.count { it.ok }

    /** 导出内容：自检报告 + hook.log 尾部原文。 */
    fun buildReport(): String = buildString {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        appendLine("# ExLink 运行诊断")
        appendLine("# 生成时间 $stamp")
        appendLine("# 模块版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine()
        appendLine("## 规则自检")
        appendLine("# OK = 宿主 APK 里能找到这个类名；FAIL = 找不到，该条规则当前失效")
        audits.forEach { app ->
            val ver = app.versionName?.let { " v$it" } ?: ""
            val state = when {
                !app.installed -> "未安装"
                app.rules.isEmpty() -> "无规则"
                app.ok -> "${app.valid}/${app.total} 有效"
                else -> "${app.valid}/${app.total} 有效，${app.broken.size} 条失效"
            }
            appendLine("${app.appName} ${app.packageName}$ver · $state")
            app.rules.forEach { rule ->
                val flag = when (rule.found) {
                    true -> "OK  "
                    false -> "FAIL"
                    null -> "??  "
                }
                val toggle = if (rule.ruleEnabled) "" else " (已关闭)"
                appendLine("  $flag ${rule.scope.padEnd(6)} ${rule.activityName}$toggle")
            }
            appendLine()
        }
        appendLine("## 最近日志（hook.log 尾部）")
        val tail = runCatching {
            val f = hookLogFile(context)
            if (f.exists()) f.readLines().takeLast(1500) else emptyList()
        }.getOrDefault(emptyList())
        if (tail.isEmpty()) {
            appendLine("#（hook.log 为空：还没有被接管应用里点过链接，或日志开关关着）")
        } else {
            tail.forEach { appendLine(it) }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(buildReport().toByteArray())
            } ?: error("no stream")
        }.isSuccess
        HintState.show(if (ok) "诊断报告已导出" else "导出失败")
    }

    fun clearLog() {
        val ok = runCatching { hookLogFile(context).delete() }.getOrDefault(false)
        issues = emptyList()
        HintState.show(if (ok) "日志已清空" else "没有日志可清空")
    }

    val scrollBehavior = MiuixScrollBehavior(state = barState)
    NxbPageScaffold(
        title = "运行诊断",
        largeTitle = "运行诊断",
        subtitle = when {
            !loaded -> "正在核对规则…"
            brokenTotal == 0 -> "$okApps 个应用规则全部有效"
            else -> "$brokenTotal 条规则已失效"
        },
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
        actions = {
            GlassIconButton(
                onClick = { menuShow = true },
                modifier = Modifier.onGloballyPositioned { menuBounds = it.boundsInWindow() },
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "更多")
            }
        },
        overlay = { bd ->
            if (menuShow) {
                GlassPopup(
                    show = true,
                    onDismissRequest = { menuShow = false },
                    anchorBounds = menuBounds,
                    backdrop = bd,
                ) {
                    GlassPopupItem(
                        text = "导出诊断报告",
                        summary = "自检结果 + 日志尾部",
                        onClick = {
                            menuShow = false
                            exportLauncher.launch(defaultReportName())
                        },
                    )
                    GlassPopupItem(
                        text = "清空日志",
                        summary = "删除 hook.log，不影响规则",
                        onClick = {
                            menuShow = false
                            clearLog()
                        },
                    )
                    GlassPopupItem(
                        text = "重新核对",
                        summary = "应用刚更新过时用这个",
                        onClick = {
                            menuShow = false
                            loaded = false
                            reload()
                        },
                    )
                }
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
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // ===== 概览 =====
            item { SmallTitle("规则自检") }
            item {
                GroupCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppText(
                            when {
                                !loaded -> "正在读取本机应用清单…"
                                brokenTotal == 0 -> "内置规则的类名在当前版本的应用里都能找到"
                                else -> "有 $brokenTotal 条规则在当前版本的应用里找不到对应页面，" +
                                    "这些规则不会再生效（链接会照常交给浏览器）"
                            },
                            fontSize = 13.sp,
                            color = if (brokenTotal == 0) {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            } else {
                                WarnColorStrong
                            },
                        )
                        AppText(
                            "共 ${audits.size} 个接管应用，其中 ${installedAudits.size} 个已安装；" +
                                "$okApps 个规则全部有效",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            // ===== 每个应用的明细 =====
            items(audits, key = { it.packageName }) { app ->
                val open = app.packageName in expanded
                GroupCard(modifier = Modifier.padding(vertical = 2.dp)) {
                    BasicComponent(
                        title = app.appName,
                        summary = when {
                            !app.installed -> "未安装"
                            app.rules.isEmpty() -> "没有配置规则"
                            app.ok -> "${app.total} 条规则 · 全部有效"
                            else -> "${app.total} 条规则 · ${app.broken.size} 条已失效"
                        },
                        startAction = { AppIcon(app.packageName, size = 36.dp) },
                        endActions = {
                            Icon(
                                if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = if (open) "收起" else "展开",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        },
                        onClick = {
                            expanded = if (open) {
                                expanded - app.packageName
                            } else {
                                expanded + app.packageName
                            }
                        },
                    )
                    if (open) {
                        app.rules.forEach { rule ->
                            GroupDivider()
                            RuleAuditLine(rule)
                        }
                    }
                }
            }

            // ===== 最近异常 =====
            item { SmallTitle("最近异常") }
            item {
                GroupCard {
                    if (issues.isEmpty()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            AppText(
                                "没有异常记录。\n\n打开日志开关后，宿主进程里拦截链路抛过的异常会记在这里；" +
                                    "正常拦截不写这一栏。",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    } else {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            issues.forEach { line ->
                                AppText(
                                    line.trim(),
                                    fontSize = 11.sp,
                                    color = WarnColorStrong,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

private val WarnColorStrong = androidx.compose.ui.graphics.Color(0xFFE5484D)

private fun defaultReportName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    return "exlink-diagnose-$stamp.txt"
}

/** 单条规则的核对结果。 */
@Composable
private fun RuleAuditLine(rule: RuleAudit.AuditRule) {
    val color = when (rule.found) {
        true -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        false -> WarnColorStrong
        null -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val flag = when (rule.found) {
        true -> "有效"
        false -> "失效"
        null -> "未知"
    }
    val scopeText = if (rule.scope == "caller") "发起方" else "目标页"
    Column(Modifier.padding(start = 52.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        AppText(
            "${rule.activityName}${if (rule.ruleEnabled) "" else "（已关闭）"}",
            fontSize = 12.sp,
            color = color,
        )
        AppText(
            "$scopeText · $flag",
            fontSize = 11.sp,
            color = color,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
