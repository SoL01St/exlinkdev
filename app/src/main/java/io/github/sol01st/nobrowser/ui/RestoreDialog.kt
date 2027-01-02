package io.github.sol01st.nobrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.RestoreGroup
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 恢复前的预览：列出能恢复的四块数据，默认全勾，可只恢复其中几块。
 *
 * 用开关行而不是勾选框：和模块里其它设置页长得一样（HyperOS 的开关语义），
 * 也不至于像一份「清单表格」。
 */
@Composable
fun RestoreDialog(
    show: Boolean = true,
    title: String,
    detail: String,
    entryCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Set<RestoreGroup>) -> Unit,
) {
    // 初始化必须写在 remember 的工厂里。放在组合体中会因为下面读取 checked（算 allChecked、
    // 渲染开关）而在每次重组时被重新赋成 true —— 表现就是「开关点了没反应、立刻弹回去」。
    val checked = remember {
        mutableStateMapOf<RestoreGroup, Boolean>().apply {
            RestoreGroup.entries.forEach { put(it, true) }
        }
    }
    /** 全勾＝整包覆盖：这不是「只补几块」，而是把本机现有配置整体换掉，文案必须点明。 */
    val allChecked = checked.values.all { it }
    val warnColor = if (LocalDarkTheme.current) Color(0xFFFF6B60) else Color(0xFFD93A32)

    AppDialog(show = show, onDismiss = onDismiss) {
        AppText(title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        AppText(
            detail,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        Column {
            RestoreGroup.entries.forEach { group ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        AppText(Str.t(group.label), fontSize = 14.sp)
                        AppText(
                            Str.t(group.hint),
                            fontSize = 11.sp,
                            maxLines = 1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Switch(
                        checked = checked[group] == true,
                        onCheckedChange = { checked[group] = it },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        AppText(
            if (allChecked) {
                Str.t("全部勾选＝整包覆盖：本机现有的应用规则、开关、主题偏好都会被备份内容替换（共 %d 项数据）", entryCount)
            } else {
                Str.t("只覆盖勾选的部分，其余保持本机现状")
            },
            fontSize = 11.sp,
            color = if (allChecked) warnColor else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(14.dp))
        DialogActions {
            DialogAction(Str.t("取消"), onClick = onDismiss)
            DialogAction(
                if (allChecked) Str.t("覆盖恢复") else Str.t("恢复"),
                primary = !allChecked,
                destructive = allChecked,
                onClick = {
                    val selected = checked.filterValues { it }.keys.toSet()
                    if (selected.isEmpty()) {
                        HintState.show(Str.t("请至少选择一项"))
                    } else {
                        onConfirm(selected)
                    }
                },
            )
        }
    }
}
