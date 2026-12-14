package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleEventObserver
import io.github.sol01st.nobrowser.data.KeepAlive
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 三种状态各自的配色，数值直接取自 cardface-miuix 的「SukiSU 同款绿卡」：
 * 浅绿底 #DFFAE4 / 深色 #1A3825，圆环与勾 #36D167；橙红两档沿用它的 #F59E0B / #F72727。
 */
private data class StatusTone(
    val bgLight: Color,
    val bgDark: Color,
    val accent: Color,
)

private val ToneOk = StatusTone(
    bgLight = Color(0xFFDFFAE4),
    bgDark = Color(0xFF1A3825),
    accent = Color(0xFF36D167),
)

/** 连上了框架但还没有进程注入：模块没错，只是应用没重启。 */
private val TonePartial = StatusTone(
    bgLight = Color(0xFFFFF6E5),
    bgDark = Color(0xFF2A2113),
    accent = Color(0xFFF59E0B),
)

private val ToneBad = StatusTone(
    bgLight = Color(0xFFFDECEC),
    bgDark = Color(0xFF2A1618),
    accent = Color(0xFFF72727),
)

/**
 * 首页：状态大卡 + 系统权限开关，下拉刷新。
 *
 * 状态卡整块照 cardface-miuix 的 `HomeScreen` 绿卡搬过来：16dp 圆角、20/18 内边距、
 * 24sp 粗体标题、13sp 两行说明，右下角一颗 84dp 的对勾圆环（溢出卡片一角被裁掉）。
 */
@Composable
fun HomeScreen(
    moduleEnabled: Boolean?,
    enabledApps: Int,
    rulesCount: Int,
    rulesEnabled: Int,
    rulesOn: Boolean,
    frameworkLine: String?,
    listState: LazyListState,
    barState: TopAppBarState,
) {
    val context = LocalContext.current

    var ignoringBattery by remember { mutableStateOf(KeepAlive.ignoringBatteryOptimizations(context)) }
    var autoStart by remember { mutableStateOf(KeepAlive.autoStartEnabled(context)) }

    /** 两项都是系统状态，只能重读，不能在这里写。 */
    fun readPermissions() {
        ignoringBattery = KeepAlive.ignoringBatteryOptimizations(context)
        autoStart = KeepAlive.autoStartEnabled(context)
    }

    // 从系统设置页返回时重读。HyperOS 写 doze 白名单是异步的，刚 resume 读到的往往还是旧值，
    // 所以补一次 600ms 后的读取；分屏/多窗口只走 ON_START，两个事件都接。
    val hostActivity = remember(context) { context.findHostActivity() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(hostActivity) {
        val refresh = Runnable { readPermissions() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME ||
                event == androidx.lifecycle.Lifecycle.Event.ON_START
            ) {
                refresh.run()
                mainHandler.removeCallbacksAndMessages(null)
                mainHandler.postDelayed(refresh, 600)
            }
        }
        hostActivity?.lifecycle?.addObserver(observer)
        onDispose {
            hostActivity?.lifecycle?.removeObserver(observer)
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    val scrollBehavior = MiuixScrollBehavior(state = barState)
    NxbPageScaffold(
        title = "首页",
        largeTitle = "不用内置浏览器打开",
        subtitle = "点链接、复制链接，按规则分发",
        fallbackBarHeight = 196.dp,
        scrollBehavior = scrollBehavior,
    ) { barHeight ->
        // 顶栏折叠由 LazyColumn 自己驱动：去掉下拉刷新后不再有 PullToRefresh 帮忙转发，
        // 必须显式挂 nestedScroll，否则上滑时大标题不会折叠。
        LazyColumn(
            state = listState,
            modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
            start = 0.dp,
            end = 0.dp,
            top = barHeight + 10.dp,
            bottom = listBottomPadding(110.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                StatusHeroCard(
                    state = moduleEnabled,
                    enabledApps = enabledApps,
                    rulesCount = rulesCount,
                    rulesEnabled = rulesEnabled,
                    rulesOn = rulesOn,
                    frameworkLine = frameworkLine,
                )
            }

            item { SmallTitle("权限") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "忽略电池优化",
                        summary = if (ignoringBattery) {
                            "省电策略不再限制复制气泡"
                        } else {
                            "点此行在系统设置中选择「无限制」"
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
                        title = "允许自启动",
                        summary = if (autoStart) {
                            "进程被清理后自动恢复，气泡与位置记忆保留"
                        } else {
                            "进程被清理后气泡不再弹出，胶囊位置也不再保留"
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

            item { SmallTitle("说明") }
            item {
            GroupCard {
                BasicComponent(
                    title = "未命中的链接不受影响",
                    summary = "按原方式打开，通常是系统浏览器",
                )
                GroupDivider()
                BasicComponent(
                    title = "规则与接管相互独立",
                    summary = "「应用」页管拦截，「规则」页管去向",
                )
                GroupDivider()
                BasicComponent(
                    title = "点击与复制相互独立",
                    summary = "接管决定点击时是否弹胶囊，复制黑名单决定复制后是否弹气泡，两者独立。",
                )
            }
        }
    }
}
}

/**
 * 状态大卡：KSU 风格（大勾溢出右下角 + 标题后彩色小徽章），三档配色沿用 cardface 的绿/橙/红。
 */
@Composable
private fun StatusHeroCard(
    state: Boolean?,
    enabledApps: Int,
    rulesCount: Int,
    rulesEnabled: Int,
    rulesOn: Boolean,
    frameworkLine: String?,
) {
    val tone = when (state) {
        true -> ToneOk
        false -> TonePartial
        else -> ToneBad
    }
    // 用卡片底色的亮度判断深浅，而不是跟随系统深色开关：cardface 也是这么判的
    // 模块状态切换（激活 / 未生效 / 未激活）时卡片底色渐变过去，别整张卡「跳」一下换色
    val cardColor by animateColorAsState(
        targetValue = if (LocalDarkTheme.current) tone.bgDark else tone.bgLight,
        animationSpec = Motion.color(),
        label = "homeCardColor",
    )
    val title = when (state) {
        true -> "已激活"
        false -> "未生效"
        else -> "未激活"
    }
    val clickLine = if (enabledApps > 0) "$enabledApps 个应用接管中" else "还没有应用接管"
    val copyLine = when {
        rulesCount == 0 -> "暂无规则"
        rulesOn -> "$rulesEnabled 条规则启用中"
        else -> "$rulesCount 条规则已暂停"
    }
    val onSurface = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    NxbCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(0.dp),
        containerColor = cardColor,
    ) {
        Box(Modifier.fillMaxWidth()) {
            // KSU 状态卡：110dp 大勾，右下角溢出被卡片裁掉一角（不再是内缩的完整小勾）。
            StatusCircle(
                ok = state == true,
                color = tone.accent,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 27.dp, y = 31.dp)
                    .size(110.dp),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 112.dp)
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppText(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = onSurface)
                    // 两条通道各占一行：徽章在前、数据在后，一眼看清各自覆盖范围。
                    // 应用数 / 规则数变化时文案淡换，而不是瞬间改写：数字一动视线会跟着跳。
                    // 大勾溢出到右下角，右侧文字留出空间，避免被圆环盖住。
                    Column(modifier = Modifier.padding(end = 96.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusTag("点击接管", tone.accent, enabledApps > 0)
                            Spacer(Modifier.width(6.dp))
                            Crossfade(
                                targetState = clickLine,
                                animationSpec = Motion.Fade,
                                label = "clickLine",
                            ) { line ->
                                AppText(line, fontSize = 13.sp, color = summaryColor)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusTag("复制直达", tone.accent, rulesOn && rulesEnabled > 0)
                            Spacer(Modifier.width(6.dp))
                            Crossfade(
                                targetState = copyLine,
                                animationSpec = Motion.Fade,
                                label = "copyLine",
                            ) { line ->
                                AppText(line, fontSize = 13.sp, color = summaryColor)
                            }
                        }
                        AppText(
                            frameworkLine ?: "等待版本信息",
                            modifier = Modifier.padding(top = 8.dp),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = summaryColor,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 状态卡大图标：Material Icons 矢量（check_circle_outline / error_outline），
 * 24px 官方坐标缩到 110dp，右下角溢出被卡片裁掉一角。不再 Canvas 自绘粗圆环。
 */
@Composable
private fun StatusCircle(ok: Boolean, color: Color, modifier: Modifier = Modifier) {
    top.yukonga.miuix.kmp.basic.Icon(
        imageVector = if (ok) CheckCircleOutlineIcon else ErrorOutlineIcon,
        contentDescription = null,
        tint = color,
        modifier = modifier,
    )
}

/**
 * KSU 风格状态小徽章：低透明实底 + 加粗小字。
 * enabled=false（通道未开启）时退化成中性灰，不抢主标题。
 */
@Composable
private fun StatusTag(label: String, color: Color, enabled: Boolean) {
    val dark = LocalDarkTheme.current
    val bg = if (enabled) {
        color.copy(alpha = if (dark) 0.24f else 0.13f)
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.10f else 0.06f)
    }
    val fg = if (enabled) color else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        AppText(label, fontSize = 10.sp, color = fg, fontWeight = FontWeight(700), maxLines = 1)
    }
}

/**
 * 权限行的状态徽章。
 *
 * 这三项权限应用自己改不了，只能跳系统设置，用开关样式等于承诺了一个做不到的动作，
 * 所以改成「状态文字 + 箭头」，整行点击即入口。
 */
@Composable
internal fun StatusPill(ok: Boolean, okText: String = "已允许", badText: String = "未开启") {
    val dark = LocalDarkTheme.current
    // 对齐状态卡的绿：字色用同一颗 #36D167，底用状态卡浅绿压淡（深色下加透明避免过艳）。
    val accent = ToneOk.accent
    val fg = when {
        ok -> accent
        dark -> Color(0xFFFBBF24)
        else -> Color(0xFFB26A00)
    }
    val bg = when {
        ok && dark -> accent.copy(alpha = 0.20f)
        ok -> accent.copy(alpha = 0.13f)
        dark -> Color(0xFF3A2A10)
        else -> Color(0xFFFFF2DA)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        AppText(if (ok) okText else badText, fontSize = 12.sp, color = fg, fontWeight = FontWeight.Medium)
    }
}

/** 沿 ContextWrapper 逐层解包到 Activity：主题会包一层，`as? Activity` 拿不到。 */
internal fun Context.findHostActivity(): androidx.activity.ComponentActivity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is androidx.activity.ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
