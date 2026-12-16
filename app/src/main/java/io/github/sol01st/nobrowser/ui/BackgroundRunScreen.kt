package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.sol01st.nobrowser.data.KeepAlive
import io.github.sol01st.nobrowser.core.Str
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.glass.GlassIconButton

@Composable
fun BackgroundRunScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var ignoringBattery by remember {
        mutableStateOf(KeepAlive.ignoringBatteryOptimizations(context))
    }
    var autoStart by remember { mutableStateOf(KeepAlive.autoStartEnabled(context)) }

    val hostActivity = remember(context) { context.findHostActivity() }
    DisposableEffect(hostActivity) {
        val refresh = {
            ignoringBattery = KeepAlive.ignoringBatteryOptimizations(context)
            autoStart = KeepAlive.autoStartEnabled(context)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_START) refresh()
        }
        hostActivity?.lifecycle?.addObserver(observer)
        onDispose { hostActivity?.lifecycle?.removeObserver(observer) }
    }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior(state = rememberTopAppBarState())
    NxbPageScaffold(
        title = Str.t("后台运行建议"),
        largeTitle = Str.t("后台运行建议"),
        scrollBehavior = scrollBehavior,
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
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SmallTitle(Str.t("建议设置")) }
            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("忽略电池优化"),
                        summary = if (ignoringBattery) {
                            Str.t("省电策略不再限制复制气泡")
                        } else {
                            Str.t("点此行在系统设置中选择「无限制」")
                        },
                        onClick = {
                            context.startActivity(KeepAlive.batteryOptimizationIntent(context))
                        },
                        endActions = {
                            StatusPill(ignoringBattery)
                            NxbArrow()
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("允许自启动"),
                        summary = if (autoStart) {
                            Str.t("进程被清理后自动恢复，气泡与位置记忆保留")
                        } else {
                            Str.t("进程可能被系统清理，重新打开即可恢复")
                        },
                        onClick = {
                            context.startActivity(KeepAlive.appDetailsIntent(context))
                        },
                        endActions = {
                            StatusPill(autoStart)
                            NxbArrow()
                        },
                    )
                }
            }
        }
    }
}
