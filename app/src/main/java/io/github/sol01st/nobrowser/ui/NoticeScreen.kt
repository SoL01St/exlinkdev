package io.github.sol01st.nobrowser.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import io.github.sol01st.nobrowser.data.NoticePrefs
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.data.notice.IslandSupport
import io.github.sol01st.nobrowser.data.notice.LiveNotice
import io.github.sol01st.nobrowser.data.notice.NoticePresenter
import io.github.sol01st.nobrowser.data.notice.NoticeStyle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val HYPERCEILER_PKG = "com.sevtinge.hyperceiler"

/**
 * 通知与气泡设置二级页：状态栏通知（样式 \/ 自动清除 \/ 超级岛白名单 \/ 外发光 \/ 常驻通知 \/ 发送测试）
 * 与气泡设置（复制气泡消失时间）。
 *
 * 这一组原来放在设置页一级列表里，条目太多会把设置页拉得很长，单独拆成二级页。
 */
@Composable
fun NoticeScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    fun toast(msg: String) = HintState.show(msg)

    var noticeStyle by remember { mutableStateOf(NoticePrefs.style(context)) }
    var pendingStyle by remember { mutableStateOf(NoticeStyle.STANDARD) }
    var islandGlow by remember { mutableStateOf(NoticePrefs.islandGlow(context)) }
    // 三个通知样式共用一个自动清除时长
    var autoClearSec by remember { mutableStateOf(NoticePrefs.autoClearSeconds(context)) }
    // 复制气泡自动消失时间（秒），拖动滑块时实时更新，松手时落盘
    var bubbleSec by remember { mutableStateOf(UiPrefs.bubbleShowSeconds(context)) }
    val autoClearOptions = remember {
        listOf(3 to Str.t("3 秒"), 5 to Str.t("5 秒"), 10 to Str.t("10 秒"), 30 to Str.t("30 秒"), 0 to Str.t("不自动清除"))
    }
    // 设备能力：非小米、没声明超级岛、协议太低时，这一项直接不出现
    val islandAvailable = remember { IslandSupport.isAvailable(context) }
    val noticeOptions = remember(islandAvailable) {
        buildList {
            add(NoticeStyle.NONE to Str.t("无"))
            add(NoticeStyle.STANDARD to Str.t("标准通知"))
            // Android 16 才有 Live Updates，低版本上这一档和标准通知完全一样，索性不列
            if (LiveNotice.supported()) add(NoticeStyle.LIVE to Str.t("实时通知"))
            if (islandAvailable) add(NoticeStyle.MI_ISLAND to Str.t("小米超级岛"))
        }
    }
    // 大卡片能不能显示，取决于系统界面里的焦点通知白名单有没有被放开。
    // 我们自己的 hook 走不通（类在 MIUSystemUIPlugin.apk 的独立 ClassLoader 里），
    // 只能靠 HyperCeiler 这类工具。这里仅检测装没装——它的开关值在私有 prefs 里读不到。
    val hyperCeilerInstalled = remember {
        runCatching {
            context.packageManager.getApplicationInfo(HYPERCEILER_PKG, 0)
        }.isSuccess
    }

    fun hasNoticePermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED

    fun applyNoticeStyle(style: NoticeStyle) {
        noticeStyle = style
        NoticePrefs.setStyle(context, style)
    }

    // 用户选了非「无」才去要权限：一进页面就弹框太粗暴
    val noticePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            applyNoticeStyle(pendingStyle)
        } else {
            // 被系统标成 USER_FIXED 时再调一次 requestPermission 也不会弹框，只能去设置页开。
            // 判断依据：Activity 明确表示「不该再问了」。
            val activity = context as? android.app.Activity
            val canAskAgain = activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.POST_NOTIFICATIONS,
            ) == true
            if (canAskAgain) {
                toast(Str.t("没有通知权限，保持关闭"))
            } else {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
                toast(Str.t("请先在通知设置中开启本应用通知"))
            }
        }
    }

    NxbPageScaffold(
        title = Str.t("通知"),
        largeTitle = Str.t("通知"),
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
            item { SmallTitle(Str.t("状态栏通知")) }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = Str.t("复制直达通知样式"),
                        items = noticeOptions.map { it.second },
                        selectedIndex = noticeOptions.indexOfFirst { it.first == noticeStyle }
                            .coerceAtLeast(0),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            val picked = noticeOptions[index].first
                            if (picked == NoticeStyle.NONE) {
                                applyNoticeStyle(picked)
                            } else if (hasNoticePermission()) {
                                applyNoticeStyle(picked)
                            } else {
                                // 先记下来，授权回来再落盘：没权限却存成「标准通知」的话，
                                // 之后的复制会静默失败，用户会以为功能坏了。
                                pendingStyle = picked
                                noticePermissionLauncher.launch(
                                    Manifest.permission.POST_NOTIFICATIONS,
                                )
                            }
                        },
                    )
                    if (noticeStyle != NoticeStyle.NONE) {
                        GroupDivider()
                        GlassDropdownPreference(
                            title = Str.t("自动清除通知"),
                            items = autoClearOptions.map { it.second },
                            selectedIndex = autoClearOptions.indexOfFirst { it.first == autoClearSec }
                                .coerceAtLeast(0),
                            backdrop = LocalGlassBackdrop.current,
                            onSelectedIndexChange = { index ->
                                val seconds = autoClearOptions[index].first
                                autoClearSec = seconds
                                NoticePrefs.setAutoClearSeconds(context, seconds)
                            },
                        )
                    }
                    if (noticeStyle == NoticeStyle.MI_ISLAND) {
                        GroupDivider()
                        BasicComponent(
                            title = Str.t("需要移除焦点通知白名单"),
                            summary = Str.t("系统只放行自家应用，需在 HyperCeiler 开启「移除焦点通知白名单」。") +
                                (
                                    if (hyperCeilerInstalled) {
                                        Str.t("已检测到 HyperCeiler")
                                    } else {
                                        Str.t("未检测到 HyperCeiler，需先安装")
                                    }
                                    ),
                        )
                        GroupDivider()
                        BasicComponent(
                            title = Str.t("外发光效果"),
                            summary = if (islandGlow) Str.t("岛边缘带一圈光晕") else Str.t("默认不发光"),
                            endActions = {
                                Switch(
                                    checked = islandGlow,
                                    onCheckedChange = { on ->
                                        islandGlow = on
                                        NoticePrefs.setIslandGlow(context, on)
                                    },
                                )
                            },
                        )
                    }

                    GroupDivider()
                    BasicComponent(
                        title = Str.t("发送测试通知"),
                        summary = if (noticeStyle == NoticeStyle.NONE) {
                            Str.t("请选择通知样式")
                        } else {
                            Str.t("用一条示例链接验证通知能否显示")
                        },
                        onClick = {
                            when {
                                noticeStyle == NoticeStyle.NONE -> toast(Str.t("请选择通知样式"))
                                !hasNoticePermission() -> toast(Str.t("没有通知权限"))
                                else -> {
                                    NoticePresenter.push(context, "", "https://example.com/test")
                                    toast(Str.t("已发送，请查看通知栏"))
                                }
                            }
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("常驻通知"),
                        summary = Str.t("复制气泡依赖前台服务，系统要求保留一条通知。点此行可关闭，关闭后气泡照常工作"),
                        endActions = { NxbArrow() },
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        .putExtra(Settings.EXTRA_CHANNEL_ID, "bubble_overlay")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure { toast(Str.t("无法打开通知设置，请手动关闭")) }
                        },
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }

            // ===== 气泡设置 =====
            item { SmallTitle(Str.t("气泡设置")) }
            item {
                GroupCard {
                    Text(
                        text = Str.t("复制气泡消失时间"),
                        fontSize = MiuixTheme.textStyles.headline1.fontSize,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    Text(
                        text = Str.t("%d 秒", bubbleSec),
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Slider(
                        value = bubbleSec.toFloat(),
                        onValueChange = { bubbleSec = it.roundToInt() },
                        valueRange = 2f..10f,
                        steps = 7,
                        onValueChangeFinished = {
                            UiPrefs.setBubbleShowSeconds(context, bubbleSec)
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
