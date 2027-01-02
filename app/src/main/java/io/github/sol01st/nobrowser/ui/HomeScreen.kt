package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.ModuleState
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.core.Str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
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

/** 首页：模块状态卡与使用说明；后台运行建议已移至设置二级页。 */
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
    onOpenAboutApp: () -> Unit,
    onOpenVersion: () -> Unit,
    /** 有新版本时的顶部提示卡；null 表示没有可提示的新版本。 */
    updateVersion: String?,
    onUpdateClick: (String) -> Unit,
    onUpdateDismiss: (String) -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior(state = barState)
    val context = LocalContext.current
    val deviceName = remember {
        runCatching { Settings.Global.getString(context.contentResolver, "device_name") }
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: Build.MODEL
    }
    val androidLine = "Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")"
    // 完整系统版本号（HyperOS 上是 OSx.x.x.x.xxx 那一串），标准 API 读 ro.build.version.incremental
    val systemVersion = remember {
        Build.VERSION.INCREMENTAL?.takeIf { it.isNotBlank() }
            ?: Build.DISPLAY?.takeIf { it.isNotBlank() }
            ?: Build.ID
    }
    // 框架信息要问 binder：binder 可能比界面晚到（moduleEnabled 从 null 变为 true/false），
    // 那时 AppRoot 的 listener 会更新 moduleEnabled，这里跟着重查一次，避免一直停在「未连接」。
    // LaunchedEffect 里写好的文案是快照：切语言不会自动重算，
    // 所以把 LangState.lang 也列为 key，语言一变就重新查一次框架信息。
    var deviceFrameworkLine by remember { mutableStateOf(Str.t("读取中…")) }
    LaunchedEffect(moduleEnabled, LangState.lang) {
        val info = withContext(Dispatchers.IO) { ModuleState.query() }
        deviceFrameworkLine = if (!info.connected) {
            Str.t("未连接")
        } else {
            val name = listOfNotNull(info.framework, info.version)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { Str.t("框架") }
            if (info.apiVersion > 0) Str.t("已连接 · %s · API %d", name, info.apiVersion) else Str.t("已连接 · %s", name)
        }
    }
    NxbPageScaffold(
        title = Str.t("首页"),
        largeTitle = Str.t("不用内置浏览器打开"),
        subtitle = Str.t("点链接、复制链接，按规则分发"),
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
            // 新版本提示卡：放在状态卡上方，用户打开 App 一定看得到。
            // 系统通知可能被用户在系统里关掉，这里是兜底 —— 通知只是补充手段。
            if (updateVersion != null) {
                item(key = "updateBanner") {
                    UpdateBannerCard(
                        version = updateVersion,
                        onClick = { onUpdateClick(updateVersion) },
                        onDismiss = { onUpdateDismiss(updateVersion) },
                    )
                }
            }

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

            item {
                GroupCard {
                    BasicComponent(title = Str.t("设备名称"), summary = deviceName)
                    GroupDivider()
                    BasicComponent(title = Str.t("系统版本"), summary = systemVersion)
                    GroupDivider()
                    BasicComponent(title = Str.t("Android 版本"), summary = androidLine)
                    GroupDivider()
                    BasicComponent(title = Str.t("框架服务"), summary = deviceFrameworkLine)
                }
            }

            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("版本信息"),
                        endActions = { NxbArrow() },
                        onClick = onOpenVersion,
                    )
                }
            }

            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("关于应用"),
                        endActions = { NxbArrow() },
                        onClick = onOpenAboutApp,
                    )
                }
            }
        }
    }
}

/**
 * 新版本提示卡：首页顶部的一条醒目卡片。
 *
 * 为什么不用系统通知当主要手段：很多 ROM 的「通知管理」默认把这个 App 关掉，
 * 通知发了也看不见。用户主动打开模块 App 是最可靠的时机，这里常驻一张卡，
 * 通知只是多发一条的补充。
 *
 * 右上角 × 记住「已忽略这个版本」，以后出更新版本还会再出现。
 */
@Composable
private fun UpdateBannerCard(
    version: String,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dark = LocalDarkTheme.current
    // 橙色系（状态卡里的「未生效」档同源），一眼看出这是要处理的提示而不是普通信息
    val accent = Color(0xFFF59E0B)
    val cardBg = if (dark) Color(0xFF2A2113) else Color(0xFFFFF6E5)
    val onSurface = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    NxbCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(0.dp),
        containerColor = cardBg,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusTag(Str.t("新版本"), accent, true)
                    Spacer(Modifier.width(6.dp))
                    AppText(
                        Str.t("发现新版本 %s", version),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = onSurface,
                    )
                }
                Spacer(Modifier.height(6.dp))
                AppText(
                    Str.t("点击前往下载，当前版本 %s", BuildConfig.VERSION_NAME),
                    fontSize = 13.sp,
                    color = summaryColor,
                )
            }
            // 关闭：只忽略这一个版本，出下一个版本还会重新提示
            IconButton(onClick = onDismiss) {
                Icon(
                    NxbIcons.close,
                    contentDescription = Str.t("忽略该版本"),
                    modifier = Modifier.size(18.dp),
                    tint = summaryColor,
                )
            }
            NxbArrow()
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
        true -> Str.t("已激活")
        false -> Str.t("未生效")
        else -> Str.t("未激活")
    }
    val clickLine = if (enabledApps > 0) Str.t("%d 个应用接管中", enabledApps) else Str.t("还没有应用接管")
    val copyLine = when {
        rulesCount == 0 -> Str.t("暂无规则")
        rulesOn -> Str.t("%d 条规则启用中", rulesEnabled)
        else -> Str.t("%d 条规则已暂停", rulesCount)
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
                            StatusTag(Str.t("点击接管"), tone.accent, enabledApps > 0)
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
                            StatusTag(Str.t("复制直达"), tone.accent, rulesOn && rulesEnabled > 0)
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
                            frameworkLine ?: Str.t("等待版本信息"),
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
 *
 * 这两个刻意不跟 NxbIcons 走：Symbol 体系里没有「圆圈套对勾」这一件
 * （Ok 是裸勾、Error1 是裸感叹号），硬套进来就丢了外圈，110dp 下变成一坨
 * 悬在卡片外的粗勾。而且它是装饰性徽章、不是操作图标，本来也不参与
 * 「所有图标同一套」的统一。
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
internal fun StatusPill(ok: Boolean, okText: String = Str.t("已允许"), badText: String = Str.t("未开启")) {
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
