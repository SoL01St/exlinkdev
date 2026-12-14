package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleEventObserver
import io.github.sol01st.nobrowser.data.KeepAlive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** PullToRefresh 默认文案是英文，这里给出简体中文四态。 */
private val HomeRefreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成")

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
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var ignoringBattery by remember { mutableStateOf(KeepAlive.ignoringBatteryOptimizations(context)) }
    var autoStart by remember { mutableStateOf(KeepAlive.autoStartEnabled(context)) }
    var overlayAllowed by remember { mutableStateOf(KeepAlive.canDrawOverlays(context)) }
    var refreshing by remember { mutableStateOf(false) }

    /** 三项都是系统状态，只能重读，不能在这里写。 */
    fun readPermissions() {
        ignoringBattery = KeepAlive.ignoringBatteryOptimizations(context)
        autoStart = KeepAlive.autoStartEnabled(context)
        overlayAllowed = KeepAlive.canDrawOverlays(context)
    }

    fun refreshAll() {
        if (refreshing) return
        refreshing = true
        onRefresh()
        readPermissions()
        // onRefresh 是「发射后不管」的异步刷新（要去 binder 问框架），这里按经验时长收动画。
        // 下拉回弹会把顶栏带成折叠态，刷新完若列表还在顶部就顺手展开，否则页面会留下
        // 「大标题没了、上面空一截」的样子。
        scope.launch {
            delay(900)
            refreshing = false
            if (listState.firstVisibleItemIndex == 0) {
                barState.heightOffset = 0f
                barState.contentOffset = 0f
            }
        }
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
        // 顶栏折叠由 PullToRefresh 统一驱动，不要再给 LazyColumn 挂 nestedScroll。
        // contentPadding.top 交给它：刷新指示器会从顶栏下沿开始出现，而不是贴着屏幕顶端
        // 被顶栏盖住（大标题与第一张卡之间那块空档）。
        PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = { refreshAll() },
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = barHeight),
            topAppBarScrollBehavior = scrollBehavior,
            refreshTexts = HomeRefreshTexts,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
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
                        GroupDivider()
                        BasicComponent(
                            title = "显示在其他应用上层",
                            summary = if (overlayAllowed) {
                                "复制气泡可浮在其他应用上"
                            } else {
                                "点此行授权，否则复制后不弹气泡"
                            },
                            onClick = {
                                context.startActivity(KeepAlive.overlayPermissionIntent(context))
                            },
                            endActions = {
                                StatusPill(overlayAllowed)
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
        true -> "模块已激活"
        false -> "已连接 · 未生效"
        else -> "模块未激活"
    }
    val clickLine = if (enabledApps > 0) "$enabledApps 个应用点击接管中" else "还没有应用点击接管"
    val copyLine = when {
        rulesCount == 0 -> "暂无规则"
        rulesOn -> "$rulesEnabled 条规则启用中 · 复制对所有应用生效"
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
                    .offset(x = 18.dp, y = 14.dp)
                    .size(110.dp),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 112.dp)
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    // KSU 状态卡：标题后跟彩色小徽章，概括两条通道的运行态（明细仍在下方文字行）。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppText(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = onSurface)
                        Spacer(Modifier.width(8.dp))
                        StatusTag("点击接管", tone.accent, enabledApps > 0)
                        Spacer(Modifier.width(4.dp))
                        StatusTag("复制直达", tone.accent, rulesOn && rulesEnabled > 0)
                    }
                    // 点击接管和复制直达的作用范围完全不同：前者只在这几个应用里生效，
                    // 后者对所有应用都生效。合成一行用户会误以为只有这 7 个应用能用。
                    // 应用数 / 规则数变化时文案淡换，而不是瞬间改写：数字一动视线会跟着跳
                    // 大勾溢出到右下角，右侧文字留出空间，避免被圆环盖住（KSU 原版文字更短不会碰到）。
                    Column(modifier = Modifier.padding(end = 96.dp)) {
                    Crossfade(
                        targetState = clickLine,
                        animationSpec = Motion.Fade,
                        label = "clickLine",
                    ) { line ->
                        AppText(line, fontSize = 13.sp, color = summaryColor)
                    }
                    Crossfade(
                        targetState = copyLine,
                        animationSpec = Motion.Fade,
                        label = "copyLine",
                    ) { line ->
                        AppText(line, fontSize = 13.sp, color = summaryColor)
                    }
                    AppText(
                        frameworkLine ?: "等待框架信息",
                        fontSize = 13.sp,
                        color = summaryColor,
                    )
                    }
                }
            }
        }
    }
}

/**
 * 描边圆环 + 勾/叉，照抄 cardface 的 `BigCheckCircle`：
 * 线宽取边长的 6.5%，勾是 0.305/0.52 → 0.45/0.665 → 0.72/0.385 的三段折线。
 */
@Composable
private fun StatusCircle(ok: Boolean, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sw = size.minDimension * 0.065f
        val radius = size.minDimension / 2f - sw / 2f
        drawCircle(color = color, radius = radius, style = Stroke(width = sw))

        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (ok) {
                moveTo(w * 0.305f, h * 0.52f)
                lineTo(w * 0.45f, h * 0.665f)
                lineTo(w * 0.72f, h * 0.385f)
            } else {
                moveTo(w * 0.34f, h * 0.34f)
                lineTo(w * 0.66f, h * 0.66f)
                moveTo(w * 0.66f, h * 0.34f)
                lineTo(w * 0.34f, h * 0.66f)
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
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
private fun StatusPill(ok: Boolean, okText: String = "已允许", badText: String = "未开启") {
    val dark = LocalDarkTheme.current
    val fg = when {
        ok && dark -> Color(0xFF4ADE80)
        ok -> Color(0xFF1E9B4B)
        dark -> Color(0xFFFBBF24)
        else -> Color(0xFFB26A00)
    }
    val bg = when {
        ok && dark -> Color(0xFF17381F)
        ok -> Color(0xFFE9F8EE)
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
private fun Context.findHostActivity(): androidx.activity.ComponentActivity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is androidx.activity.ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
