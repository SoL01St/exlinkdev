package io.github.sol01st.nobrowser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.TextRules
import io.github.sol01st.nobrowser.data.RuleInstaller
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 粘贴导入。
 *
 * 三种输入都认：整段 JSON（含单条对象）、`{"dispatch":[…]}`、以及一行一条的纯文本。
 * 解析完先给预览，写清楚哪条是新增、哪条本地已经有了会被跳过、哪条目标应用没装，
 * 确认后才真正落盘，避免粘错一段把规则搞乱。
 */
@Composable
internal fun DispatchPasteDialog(
    rules: List<DispatchRule>,
    names: Map<String, String>,
    labels: Map<String, List<String>>,
    onDismiss: () -> Unit,
    /** 回调：最终列表、本次真正新增的规则、因已存在而跳过的条数。 */
    onApply: (List<DispatchRule>, List<DispatchRule>, Int) -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<TextRules.Parsed?>(null) }
    var chosen by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var picking by remember { mutableStateOf<TextRules.Line?>(null) }

    val effective = parsed?.lines?.mapNotNull { line ->
        val base = line.rule ?: return@mapNotNull null
        if (line.candidates.isEmpty()) {
            base.takeIf { it.target.isNotBlank() }
        } else {
            chosen[line.lineNo]?.let { base.copy(target = it) }
        }
    }.orEmpty()

    val localKeys = remember(rules) { rules.map { RuleMerge.dispatchKey(it) }.toSet() }
    val merged = remember(effective, rules) {
        RuleMerge.mergeDispatch(rules, effective, appendOnly = true)
    }

    fun apply() {
        // 只按安装情况校正「这次导入的」条目，本地已有规则不动
        val adjusted = RuleInstaller.adjust(context, effective)
        val result = RuleMerge.mergeDispatch(rules, adjusted, appendOnly = true)
        val named = uniqueImportNames(rules, result.list, names)
        onApply(named, result.addedRules, result.skipped)
    }

    /** 重名时按编辑页那套规则补（1）（2），只动这次新增的条目。 */

    val pick = picking
    AppDialog(onDismiss = onDismiss) {
        if (pick != null) {
            // ---------- 同名应用：让用户挑一个 ----------
            AppText(Str.t("选择应用"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                Str.t("「%s」对应多个应用，选一个", pick.rawTarget),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(pick.candidates) { pkg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                chosen = chosen + (pick.lineNo to pkg)
                                picking = null
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIcon(pkg, size = 32.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            AppText(names[pkg] ?: pkg, fontSize = 15.sp, maxLines = 1)
                            AppText(
                                pkg,
                                fontSize = 11.sp,
                                maxLines = 1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            DialogActions {
                DialogAction(Str.t("取消"), onClick = { picking = null })
            }
            return@AppDialog
        }

        val result = parsed
        if (result == null) {
            // ---------- 输入 ----------
            AppText(Str.t("粘贴导入"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                Str.t("一行一条：匹配内容 | 目标 | 模板 | 附加项；也认 JSON（单条或整份配置）"),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                value = text,
                onValueChange = {
                    text = it
                    parsed = null
                    chosen = emptyMap()
                },
                label = "m.tb.cn | 淘宝 | taobao://m.taobao.com/?url={url_enc} | 302",
                useLabelAsPlaceholder = true,
                singleLine = false,
                // 必须给上限：以前只有 min，粘一段长 JSON 会把输入框一路撑高，
                // 把下面的「取消 / 解析」挤出弹窗。封顶后超长内容在框内自己滚。
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 112.dp, max = 220.dp),
            )
            Spacer(Modifier.height(10.dp))
            DialogActions {
                DialogAction(Str.t("取消"), onClick = onDismiss)
                DialogAction(
                    Str.t("解析"),
                    primary = true,
                    onClick = { parsed = TextRules.parse(text, labels) },
                )
            }
            return@AppDialog
        }

        // ---------- 预览 ----------
        AppText(Str.t("导入预览"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        val badLines = result.errors.size
        val waiting = result.ambiguous.count { chosen[it.lineNo] == null }
        AppText(
            Str.t("识别到 %d 条 · 新增 %d、跳过 %d", effective.size, merged.added, merged.skipped) +
                when {
                    badLines > 0 -> Str.t(" · %d 行有问题", badLines)
                    waiting > 0 -> Str.t(" · %d 条待选应用", waiting)
                    else -> ""
                },
            fontSize = 12.sp,
            color = if (badLines > 0) Color(0xFFD9534F) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(8.dp))

        val showList = result.lines.filter { it.rule != null || it.error != null }
        LazyColumn(Modifier.heightIn(max = 300.dp)) {
            items(showList) { line ->
                val rule = line.rule
                val pkg = when {
                    rule == null -> ""
                    line.candidates.isNotEmpty() -> chosen[line.lineNo] ?: ""
                    else -> rule.target
                }
                val tag = when {
                    line.error != null -> Str.t("第 %d 行：%s", line.lineNo, line.error)
                    line.candidates.isNotEmpty() && pkg.isBlank() -> Str.t("选择应用")
                    pkg.isNotBlank() && names[pkg] == null -> Str.t("未安装")
                    pkg.isNotBlank() &&
                        RuleMerge.dispatchKey(rule!!.copy(target = pkg)) in localKeys -> Str.t("已存在")
                    else -> Str.t("新增")
                }
                val tone = when (tag) {
                    Str.t("未安装"), Str.t("选择应用") -> Color(0xFFE0A030)
                    else -> MiuixTheme.colorScheme.primary
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (line.candidates.isNotEmpty() && pkg.isBlank()) {
                                Modifier.clickable { picking = line }
                            } else {
                                Modifier
                            },
                        )
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (rule == null) {
                        Column(Modifier.weight(1f)) {
                            AppText(tag, fontSize = 12.sp, color = Color(0xFFD9534F))
                        }
                    } else {
                        AppIcon(pkg.ifBlank { rule.target }, size = 28.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            AppText(
                                names[pkg.ifBlank { rule.target }]
                                    ?: line.rawTarget.ifBlank { rule.target },
                                fontSize = 14.sp,
                                maxLines = 1,
                            )
                            AppText(
                                "${matchLabel(rule.matchMode)} ${matchSummary(rule.match)} · " +
                                    actionLabel(rule.action) +
                                    if (rule.clearClipboardBeforeJump) " · " + Str.t("跳转前清空系统剪贴板") else "",
                                fontSize = 11.sp,
                                maxLines = 2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        AppText(tag, fontSize = 11.sp, color = tone, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        DialogActions {
            DialogAction(
                Str.t("重新粘贴"),
                onClick = {
                    parsed = null
                    chosen = emptyMap()
                },
            )
            DialogAction(
                if (effective.isEmpty()) Str.t("无可导入") else Str.t("导入 %d 条", effective.size),
                primary = true,
                onClick = { if (effective.isNotEmpty()) apply() },
            )
        }
    }
}

/**
 * 导出为文本：勾选要导出的规则 → 生成文本 → 预览（复制 / 存文件）。
 */
@Composable
internal fun DispatchExportScreen(
    rules: List<DispatchRule>,
    names: Map<String, String>,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // 这一页是整页的，必须自己接管返回，否则手势返回会直接退到桌面
    BackHandler(onBack = onBack)
    var selected by remember(rules) { mutableStateOf(rules.map { true }) }
    var preview by remember { mutableStateOf<String?>(null) }

    val picked = rules.filterIndexed { i, _ -> selected.getOrElse(i) { false } }
    val allOn = selected.isNotEmpty() && selected.all { it }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val body = preview
        if (body == null) {
            HintState.show(Str.t("没有可保存内容"))
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray()) }
                ?: error("no stream")
        }.onSuccess {
            HintState.show(Str.t("已保存到文件"))
        }.onFailure {
            HintState.show(Str.t("保存失败：%s", it.message ?: it.javaClass.simpleName))
        }
    }

    val scrollBehavior = MiuixScrollBehavior()

    NxbPageScaffold(
        title = Str.t("导出为文本"),
        largeTitle = Str.t("导出为文本"),
        subtitle = Str.t("勾选规则，预览后复制或存文件"),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
        actions = {
            AppText(
                if (allOn) Str.t("取消全选") else Str.t("全选"),
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable { selected = rules.map { !allOn } }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    ) { barHeight ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 0.dp,
                    end = 0.dp,
                    top = barHeight + 10.dp,
                    bottom = listBottomPadding(96.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { SmallTitle(Str.t("规则（%d/%d）", picked.size, rules.size)) }
                if (rules.isEmpty()) {
                    item {
                        GroupCard {
                            BasicComponent(
                                title = Str.t("还没有直达规则"),
                                summary = Str.t("先加一条规则再来导出"),
                            )
                        }
                    }
                } else {
                    item {
                        GroupCard {
                            rules.forEachIndexed { i, rule ->
                                if (i > 0) GroupDivider()
                                val on = selected.getOrElse(i) { false }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selected = selected.toMutableList().also {
                                                it[i] = !it.getOrElse(i) { false }
                                            }
                                        }
                                        .padding(start = 14.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        state = if (on) ToggleableState.On else ToggleableState.Off,
                                        onClick = {
                                            selected = selected.toMutableList().also {
                                                it[i] = !it.getOrElse(i) { false }
                                            }
                                        },
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    AppIcon(rule.target, size = 28.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        AppText(
                                            rule.name.ifBlank { names[rule.target] ?: rule.target },
                                            fontSize = 15.sp,
                                            maxLines = 1,
                                        )
                                        AppText(
                                            "${matchLabel(rule.matchMode)} " +
                                                "${matchSummary(rule.match)} · ${actionLabel(rule.action)}",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    AppText(
                        Str.t("文本格式：一行一条，目标写包名或应用名都行；值里带竖线、匹配内容是正则多行，或开了「跳转前清空剪贴板」的规则会自动写成单行 JSON，导入端同样认。"),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            if (picked.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = listBottomPadding(14.dp)),
                ) {
                    PrimaryButton(Str.t("预览并导出 %d 条", picked.size)) {
                        preview = TextRules.encode(picked)
                    }
                }
            }
        }
    }

    AppDialog(show = preview != null, onDismiss = { preview = null }) {
        val body = preview ?: ""
        if (preview != null) {
            AppText(Str.t("导出预览"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                Str.t("%d 条 · %d 字", picked.size, body.length),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            SelectionContainer {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(body.split('\n')) { line ->
                        AppText(
                            line,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            DialogActions {
                DialogAction(Str.t("关闭"), onClick = { preview = null })
                DialogAction(
                    Str.t("存文件"),
                    onClick = { saveLauncher.launch("exlink-dispatch.txt") },
                )
                DialogAction(
                    Str.t("复制"),
                    primary = true,
                    onClick = {
                        copyText(context, body)
                        HintState.show(Str.t("已复制 %d 条", picked.size))
                        preview = null
                    },
                )
            }
        }
        }
    }

private fun copyText(context: Context, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("exlink-rules", text))
    }
}

/**
 * 导入时的名称去重：重名就在后面补 ①②③…⑩（和 [RuleMerge.uniqueName] 同一套规则）
 *
 * 只处理「新增」的条目（合并结果里排在本地规则后面那一段），
 * 覆盖的条目保持原样，免得一次导入把用户自己分清的名字改掉。
 */
internal fun uniqueImportNames(
    local: List<DispatchRule>,
    merged: MutableList<DispatchRule>,
    names: Map<String, String>,
): MutableList<DispatchRule> {
    val taken = merged.take(local.size).map { it.name.trim() }.filter { it.isNotEmpty() }.toMutableSet()
    for (i in local.size until merged.size) {
        val rule = merged[i]
        val base = rule.name.trim().ifBlank { names[rule.target] ?: rule.target }
        val finalName = RuleMerge.uniqueName(base, taken)
        taken += finalName
        merged[i] = rule.copy(name = finalName)
    }
    return merged
}
