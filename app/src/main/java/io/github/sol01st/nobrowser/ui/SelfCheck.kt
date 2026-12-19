package io.github.sol01st.nobrowser.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.RuleAudit
import io.github.sol01st.nobrowser.core.Str
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 规则失效这类「要人管」的提示色。 */
internal val WarnColorStrong = Color(0xFFE5484D)

/** hook.log：宿主进程推回来的那份日志。 */
internal fun hookLogFile(context: Context): File = File(context.filesDir, "hook.log")

/**
 * 最近异常：hook.log 里带 `[W]` / `[E]` 的行。
 *
 * release 包里 Log.v/d/i/w/e 都被 R8 删掉了，只剩这份文件还留着异常痕迹。
 */
internal fun readRecentIssues(context: Context, limit: Int): List<String> {
    val f = hookLogFile(context)
    if (!f.exists() || f.length() == 0L) return emptyList()
    return runCatching {
        f.readLines().asReversed()
            .filter { it.contains("[W] ") || it.contains("[E] ") }
            // 已知无害的旧记录：system-only 菜单跑在 ExLink 进程时 ATM 直连必然失败、
            // 已改成直接跳过（不再产生新行），历史里留着的这几条不再当异常显示。
            .filterNot { it.contains("ATM start failed, fallback to context") }
            .take(limit)
            .reversed()
    }.getOrDefault(emptyList())
}

/** 自检汇总：状态条和展开明细共用同一份数字。 */
internal data class SelfCheckSummary(
    val audits: List<RuleAudit.AuditApp>,
    val issues: List<String>,
) {
    val installed: List<RuleAudit.AuditApp> get() = audits.filter { it.installed }
    val okApps: Int get() = installed.count { it.ok }
    val brokenTotal: Int get() = audits.sumOf { it.broken.size }
}

/**
 * 自检导出的报告：自检明细 + hook.log 尾部。
 *
 * 和日志页的「导出为 txt」分工：这里带的是「规则为什么失效」，那边是「刚才那条为什么没跳」。
 */
internal fun buildSelfCheckReport(context: Context, audits: List<RuleAudit.AuditApp>): String = buildString {
    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    appendLine(Str.t("# ExLink 运行诊断"))
    appendLine(Str.t("# 生成时间 %s", stamp))
    appendLine(Str.t("# 模块版本 %s (%s)", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
    appendLine()
    appendLine(Str.t("## 规则自检"))
    appendLine(Str.t("# OK = 宿主 APK 里能找到这个类名；FAIL = 找不到，该条规则当前失效"))
    audits.forEach { app ->
        val ver = app.versionName?.let { " v$it" } ?: ""
        val state = when {
            !app.installed -> Str.t("未安装")
            app.rules.isEmpty() -> Str.t("无规则")
            app.ok -> Str.t("%d/%d 有效", app.valid, app.total)
            else -> Str.t("%d/%d 有效，%d 条失效", app.valid, app.total, app.broken.size)
        }
        appendLine("${app.appName} ${app.packageName}$ver · $state")
        app.rules.forEach { rule ->
            val flag = when {
                rule.external -> "SKIP"
                rule.found == true -> "OK  "
                rule.found == false -> "FAIL"
                else -> "??  "
            }
            val toggle = if (rule.ruleEnabled) "" else Str.t(" (已关闭)")
            appendLine("  $flag ${rule.scope.padEnd(6)} ${rule.activityName}$toggle")
        }
        appendLine()
    }
    appendLine(Str.t("## 最近日志（hook.log 尾部）"))
    val tail = runCatching {
        val f = hookLogFile(context)
        if (f.exists()) f.readLines().takeLast(1500) else emptyList()
    }.getOrDefault(emptyList())
    if (tail.isEmpty()) {
        appendLine(Str.t("#（hook.log 为空：还没有被接管应用里点过链接，或日志开关关着）"))
    } else {
        tail.forEach { appendLine(it) }
    }
}

/**
 * 日志页顶部那一行自检状态。
 *
 * 正常时只是一行灰字（不占地方）；有规则失效时整条变警示色，逼着人点开。
 */
@Composable
internal fun SelfCheckBar(
    loaded: Boolean,
    summary: SelfCheckSummary,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val broken = summary.brokenTotal
    val accent = if (broken == 0) MiuixTheme.colorScheme.primary else WarnColorStrong
    NxbCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        cornerRadius = 16.dp,
        onClick = onToggle,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .background(accent.copy(alpha = if (loaded) 1f else 0.35f), CircleShape),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AppText(
                    when {
                        !loaded -> Str.t("正在核对规则…")
                        broken == 0 -> Str.t("规则自检") + " · ${summary.okApps}/${summary.installed.size} " + Str.t("个应用全部有效")
                        else -> Str.t("规则自检") + " · " + Str.t("%d 条规则已失效", broken)
                    },
                    fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    maxLines = 1,
                )
                AppText(
                    when {
                        !loaded -> Str.t("读取本机应用清单")
                        broken == 0 -> Str.t("共 %d 个接管应用", summary.audits.size) + if (summary.issues.isEmpty()) "" else " · " + Str.t("%d 条异常", summary.issues.size)
                        else -> Str.t("这些规则不会再生效，点开看是哪几条")
                    },
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Icon(
                if (expanded) NxbIcons.expandLess else NxbIcons.expandMore,
                contentDescription = if (expanded) Str.t("收起") else Str.t("展开"),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/**
 * 状态条展开后的内容：每个接管应用的规则明细 + 最近异常。
 *
 * 只在展开时由调用方放进 LazyColumn，收起后不占任何位置。
 */
@Composable
internal fun SelfCheckDetails(summary: SelfCheckSummary) {
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }

    if (summary.audits.isEmpty()) {
        GroupCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                AppText(
                    Str.t("没有可核对的规则。"),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        return
    }

    summary.audits.forEach { app ->
        val open = app.packageName in expanded
        GroupCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp)) {
            BasicComponent(
                title = app.appName,
                summary = when {
                    !app.installed -> Str.t("未安装")
                    app.rules.isEmpty() -> Str.t("没有配置规则")
                    app.total == 0 && app.rules.isNotEmpty() -> Str.t("%d 条规则", app.rules.size)
                    app.ok -> Str.t("%d 条规则 · 全部有效", app.total)
                    else -> Str.t("%d 条规则 · %d 条已失效", app.total, app.broken.size)
                },
                startAction = { AppIcon(app.packageName, size = 36.dp) },
                endActions = {
                    Icon(
                        if (open) NxbIcons.expandLess else NxbIcons.expandMore,
                        contentDescription = if (open) Str.t("收起") else Str.t("展开"),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                },
                onClick = {
                    expanded = if (open) expanded - app.packageName else expanded + app.packageName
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

    SmallTitle(Str.t("最近异常"))
    GroupCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp)) {
        if (summary.issues.isEmpty()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                AppText(
                    Str.t("没有异常记录。\n\n宿主进程里拦截链路抛过的异常会记在这里；正常拦截不写这一栏。"),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                summary.issues.forEach { line ->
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

/** 单条规则的核对结果。 */
@Composable
private fun RuleAuditLine(rule: RuleAudit.AuditRule) {
    val color = when {
        rule.external -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        rule.found == true -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        rule.found == false -> WarnColorStrong
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val flag = when {
        rule.external -> Str.t("外部目标 · 不核对")
        rule.found == true -> Str.t("有效")
        rule.found == false -> Str.t("失效")
        else -> Str.t("未知")
    }
    val scopeText = if (rule.scope == "caller") Str.t("发起方") else Str.t("目标页")
    Column(Modifier.padding(start = 52.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        AppText(
            "${rule.activityName}${if (rule.ruleEnabled) "" else " (" + Str.t("已关闭") + ")"}",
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
