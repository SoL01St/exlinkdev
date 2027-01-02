package io.github.sol01st.nobrowser.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.RuleStore
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 导出规则：接管应用规则与直达规则分组勾选，导出成一份 JSON（就是备份恢复认的旧格式）。
 *
 * 以前设置里点「导出规则」直接弹文件选择器，导出的永远是全量；
 * 想把某几条挑出来发给别人根本没门路，所以这里单独开一页。
 */
@Composable
fun ExportRulesScreen(
    store: RuleStore,
    apps: List<TargetApp>,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    BackHandler(onBack = onBack)

    val dispatch = remember { store.loadDispatch().toList() }
    val labels = remember(apps, dispatch) { labelsOf(context, apps, dispatch) }

    var appSel by remember(apps) { mutableStateOf(apps.map { true }) }
    var ruleSel by remember(dispatch) { mutableStateOf(dispatch.map { true }) }

    val pickedApps = apps.filterIndexed { i, _ -> appSel.getOrElse(i) { false } }
    val pickedRules = dispatch.filterIndexed { i, _ -> ruleSel.getOrElse(i) { false } }
    val allOn = (appSel + ruleSel).isNotEmpty() && (appSel + ruleSel).all { it }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = store.exportJson(pickedApps, pickedRules)
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                ?: error("no stream")
        }.onSuccess {
            HintState.show(Str.t("已导出 %d 个应用、%d 条规则", pickedApps.size, pickedRules.size))
        }.onFailure {
            HintState.show(Str.t("导出失败：%s", it.message ?: it.javaClass.simpleName))
        }
    }

    val scrollBehavior = MiuixScrollBehavior()

    NxbPageScaffold(
        title = Str.t("导出规则"),
        largeTitle = Str.t("导出规则"),
        subtitle = Str.t("勾选内容，导出为 JSON"),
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
                    .clickable {
                        appSel = apps.map { !allOn }
                        ruleSel = dispatch.map { !allOn }
                    }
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
                item { SmallTitle(Str.t("接管应用规则（%d/%d）", pickedApps.size, apps.size)) }
                item {
                    GroupCard {
                        if (apps.isEmpty()) {
                            BasicComponent(title = Str.t("还没有接管任何应用"), summary = Str.t("在「应用」页添加"))
                        }
                        apps.forEachIndexed { i, app ->
                            if (i > 0) GroupDivider()
                            val on = appSel.getOrElse(i) { false }
                            PickRow(
                                checked = on,
                                pkg = app.packageName,
                                title = app.appName.ifBlank {
                                    labels[app.packageName] ?: app.packageName
                                },
                                summary = Str.t("%s · 拦截规则 %d 条", app.packageName, app.rules.size),
                                onToggle = {
                                    appSel = appSel.toMutableList().also {
                                        it[i] = !it.getOrElse(i) { false }
                                    }
                                },
                            )
                        }
                    }
                }

                item { SmallTitle(Str.t("直达规则（%d/%d）", pickedRules.size, dispatch.size)) }
                item {
                    GroupCard {
                        if (dispatch.isEmpty()) {
                            BasicComponent(title = Str.t("还没有规则"), summary = Str.t("在「规则」页添加"))
                        }
                        dispatch.forEachIndexed { i, rule ->
                            if (i > 0) GroupDivider()
                            val on = ruleSel.getOrElse(i) { false }
                            PickRow(
                                checked = on,
                                pkg = rule.target,
                                title = rule.name.ifBlank {
                                    labels[rule.target] ?: rule.target
                                },
                                summary = "${matchLabel(rule.matchMode)} " +
                                    "${matchSummary(rule.match)} · ${actionLabel(rule.action)}",
                                onToggle = {
                                    ruleSel = ruleSel.toMutableList().also {
                                        it[i] = !it.getOrElse(i) { false }
                                    }
                                },
                            )
                        }
                    }
                }

                item {
                    AppText(
                        Str.t("导出的 JSON 里带着当前的行为开关，导入时只认规则，开关不会互相覆盖。") +
                            Str.t("重复的规则会覆盖，不重复的新增。"),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            if (pickedApps.isNotEmpty() || pickedRules.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = listBottomPadding(14.dp)),
                ) {
                    PrimaryButton(
                        Str.t("导出 %d 个应用 · %d 条规则", pickedApps.size, pickedRules.size),
                    ) {
                        saveLauncher.launch("exlink-rules.json")
                    }
                }
            }
        }
    }
}

/** 一行：勾选框 + 图标 + 名字 + 摘要，点哪里都能切换。 */
@Composable
private fun PickRow(
    checked: Boolean,
    pkg: String,
    title: String,
    summary: String,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 14.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            state = if (checked) ToggleableState.On else ToggleableState.Off,
            onClick = onToggle,
        )
        Spacer(Modifier.width(12.dp))
        AppIcon(pkg, size = 28.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            AppText(title, fontSize = 15.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            AppText(
                summary,
                fontSize = 11.sp,
                maxLines = 1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

/** 包名 → 应用名，只查这次要展示的那些，别去全量扫一遍 PackageManager。 */
private fun labelsOf(
    context: Context,
    apps: List<TargetApp>,
    dispatch: List<DispatchRule>,
): Map<String, String> {
    val pm = context.packageManager
    val out = HashMap<String, String>()
    (apps.map { it.packageName } + dispatch.map { it.target }).distinct().forEach { pkg ->
        if (pkg.isBlank() || pkg in out) return@forEach
        runCatching {
            out[pkg] = pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        }
    }
    return out
}
