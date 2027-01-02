package io.github.sol01st.nobrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleEventObserver
import io.github.sol01st.nobrowser.data.KeepAlive
import io.github.sol01st.nobrowser.data.LauncherIconManager
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.ThemePrefs
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.AppLang
import io.github.sol01st.nobrowser.core.SmallWindowMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference



private fun themeTitle(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> Str.t("跟随系统")
    ThemeMode.LIGHT -> Str.t("浅色模式")
    ThemeMode.DARK -> Str.t("深色模式")
}

private fun langTitle(lang: AppLang): String = when (lang) {
    AppLang.SYSTEM -> Str.t("跟随系统")
    AppLang.ZH -> "简体中文"
    AppLang.ZH_TW -> "繁體中文（台灣）"
    AppLang.ZH_HK -> "繁體中文（香港）"
    AppLang.EN -> "English"
}

@Composable
fun SettingsScreen(
    store: RuleStore,
    listState: LazyListState,
    barState: TopAppBarState,
    onOpenLogs: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenNotice: () -> Unit,
    onOpenCopyBlocklist: () -> Unit,
    onOpenGesture: () -> Unit,
    onOpenClickAllow: () -> Unit,
    onOpenBackgroundRun: () -> Unit,
) {
    val context = LocalContext.current

    fun toast(msg: String) = HintState.show(msg)

    // 桌面图标开关的当前状态直接从 PackageManager 读，不额外存 pref，避免和系统不同步
    var launcherVisible by remember { mutableStateOf(LauncherIconManager.isVisible(context)) }
    var hideRecents by remember { mutableStateOf(UiPrefs.hideRecents(context)) }
    // 每次都读一遍：从备份页回来时数字要跟着变（目录里最多 10 个文件，开销可以忽略）
    val backupCount = store.backups().size
    // 从黑名单页返回时摘要要立刻跟着变，这里不做 remember（读一次 prefs 很便宜）
    val copyBlocklistCount = store.loadCopyBlocklist().size
    val clickAllowCount = remember { store.loadClickAllowlist().size }
    val coroutineScope = rememberCoroutineScope()
    var smallWindowMode by remember { mutableStateOf(store.loadSmallWindowMode()) }
    var customTabs by remember { mutableStateOf(store.loadCustomTabs()) }

    /**
     * 悬浮窗权限状态。
     *
     * 复制气泡是模块进程用 TYPE_APPLICATION_OVERLAY 弹的，没这个权限就不弹，
     * 所以只有「复制直达」需要它；点击接管胶囊挂在宿主 Activity 上是 Dialog、
     * 小窗是目标 App 的 freeform 任务，两者都不走 overlay 通道。
     */
    var overlayAllowed by remember { mutableStateOf(KeepAlive.canDrawOverlays(context)) }

    // 从系统设置页返回时重读：授权页是另一个任务，回来只走 ON_RESUME，不会重组这个 Composable。
    val hostActivity = remember(context) { context.findHostActivity() }
    DisposableEffect(hostActivity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME ||
                event == androidx.lifecycle.Lifecycle.Event.ON_START
            ) {
                overlayAllowed = KeepAlive.canDrawOverlays(context)
            }
        }
        hostActivity?.lifecycle?.addObserver(observer)
        onDispose { hostActivity?.lifecycle?.removeObserver(observer) }
    }

    /** Custom Tabs 开关：落盘 + 下发，理由同小窗（宿主读的是远程配置）。 */
    fun commitCustomTabs(enabled: Boolean) {
        customTabs = enabled
        store.saveCustomTabs(enabled)
        coroutineScope.launch {
            val json = store.exportJson(store.load())
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(json) }
            if (!ok) HintState.show(Str.t("未下发：LSPosed 未连接"))
        }
    }

    /** 小窗范围：落盘 + 下发。宿主进程读的是远程配置，只写 prefs 不会生效。 */
    fun commitSmallWindowMode(mode: SmallWindowMode) {
        smallWindowMode = mode
        store.saveSmallWindowMode(mode)
        coroutineScope.launch {
            val json = store.exportJson(store.load())
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(json) }
            if (!ok) HintState.show(Str.t("未下发：LSPosed 未连接"))
        }
    }

    // 和首页一致：官方 TopAppBar + MiuixScrollBehavior，大标题上滑折叠成中间小标题
    // state 由 AppRoot 持有，进出二级页返回时折叠比例跟着列表位置一起恢复
    val scrollBehavior = MiuixScrollBehavior(state = barState)

    NxbPageScaffold(
        title = Str.t("设置"),
        largeTitle = Str.t("设置"),
        scrollBehavior = scrollBehavior,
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
                // 底栏是浮层，不参与 Scaffold padding：这里显式让开底栏高度
                bottom = listBottomPadding(100.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // ===== 外观 =====
            item { SmallTitle(Str.t("外观")) }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = Str.t("主题模式"),
                        items = ThemeMode.entries.map { themeTitle(it) },
                        selectedIndex = ThemeMode.entries.indexOf(ThemeState.mode),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            val mode = ThemeMode.entries[index]
                            ThemeState.mode = mode
                            ThemePrefs.save(context, mode)
                        },
                    )
                    GroupDivider()
                    GlassDropdownPreference(
                        title = Str.t("语言"),
                        items = AppLang.entries.map { langTitle(it) },
                        // 显示的是「用户选的那一档」：跟随系统时也要显示「跟随系统」，
                        // 不能显示成解析出来的中文或英文。
                        selectedIndex = AppLang.entries.indexOf(LangState.pref),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            val choice = AppLang.entries[index]
                            // 跟随系统会被解析成具体的 zh / en，
                            // 下发给宿主进程的是解析后的那一个。
                            LangState.set(context, choice)
                            // 宿主进程读的是远程配置里的 lang：只存偏好它看不到，
                            // 胶囊/通知/日志的文案就还停在旧语言。
                            store.syncConfig()
                            coroutineScope.launch {
                                val json = store.exportJson(store.load())
                                withContext(Dispatchers.IO) { ScopeManager.publishConfig(json) }
                            }
                        },
                    )
                }
            }

            // ===== 点击接管 =====
            item { SmallTitle(Str.t("点击接管")) }
            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("菜单手势"),
                        summary = Str.t("仅对开启「每次询问」的应用生效"),
                        endActions = { NxbArrow() },
                        onClick = onOpenGesture,
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("点击跳转白名单"),
                        summary = if (clickAllowCount == 0) {
                            Str.t("记住的规则下次直接跳转，不再询问")
                        } else {
                            Str.t("已记住 %d 条规则", clickAllowCount)
                        },
                        endActions = { NxbArrow() },
                        onClick = onOpenClickAllow,
                    )
                }
            }

            // ===== 复制直达 =====
            item { SmallTitle(Str.t("复制直达")) }
            item {
                GroupCard {
                    BasicComponent(
                        endActions = {
                            StatusPill(overlayAllowed, badText = Str.t("未授权"))
                            NxbArrow()
                        },
                        onClick = {
                            context.startActivity(KeepAlive.overlayPermissionIntent(context))
                        },
                    ) {
                        Text(
                            text = Str.t("显示在其他应用上层"),
                            fontSize = MiuixTheme.textStyles.headline1.fontSize,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onBackground,
                        )
                        if (overlayAllowed) {
                            Text(
                                text = Str.t("复制后可在其他应用上弹出气泡"),
                                fontSize = MiuixTheme.textStyles.body2.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        } else {
                            Text(
                                text = Str.t("授权后复制链接会在右侧弹出气泡"),
                                fontSize = MiuixTheme.textStyles.body2.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("通知"),
                        summary = Str.t("复制直达通知与气泡设置"),
                        endActions = { NxbArrow() },
                        onClick = onOpenNotice,
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("黑名单"),
                        summary = if (copyBlocklistCount == 0) {
                            Str.t("未添加时复制直达对所有应用生效")
                        } else {
                            Str.t("这 %d 个应用的复制不弹出提示", copyBlocklistCount)
                        },
                        endActions = { NxbArrow() },
                        onClick = onOpenCopyBlocklist,
                    )
                }
            }

            // ===== 应用 =====
            item { SmallTitle(Str.t("应用")) }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = Str.t("使用小窗打开"),
                        items = SmallWindowMode.entries.map { Str.t(it.title) },
                        selectedIndex = SmallWindowMode.entries.indexOf(smallWindowMode),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            commitSmallWindowMode(SmallWindowMode.entries[index])
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("用 Custom Tabs 打开"),
                        summary = if (customTabs) {
                            Str.t("交给浏览器的链接以 Custom Tabs 呈现；小窗打开时优先小窗")
                        } else {
                            Str.t("开启后交给浏览器的链接以 Custom Tabs 呈现，不支持时自动普通打开")
                        },
                        endActions = {
                            Switch(
                                checked = customTabs,
                                onCheckedChange = { commitCustomTabs(it) },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("隐藏后台卡片"),
                        summary = if (hideRecents) {
                            Str.t("多任务界面不显示本应用")
                        } else {
                            Str.t("开启后多任务界面不显示本应用")
                        },
                        endActions = {
                            Switch(
                                checked = hideRecents,
                                onCheckedChange = { hide ->
                                    hideRecents = hide
                                    UiPrefs.setHideRecents(context, hide)
                                    // 立刻作用到当前任务，不用重开应用。appTasks 只包含本应用的，
                                    // 改别人的任务需要系统权限，这里也没必要。
                                    runCatching {
                                        val am = context.getSystemService(android.app.ActivityManager::class.java)
                                        am?.appTasks?.forEach { it.setExcludeFromRecents(hide) }
                                    }
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("隐藏桌面图标"),
                        summary = if (launcherVisible) {
                            Str.t("开启后桌面不再显示图标")
                        } else {
                            Str.t("已隐藏 · 请从 LSPosed 模块设置右下角「打开」进入本应用")
                        },
                        endActions = {
                            Switch(
                                checked = !launcherVisible,
                                onCheckedChange = { hide ->
                                    val ok = LauncherIconManager.setVisible(context, !hide)
                                    launcherVisible = LauncherIconManager.isVisible(context)
                                    // 成功不打扰，只在切换失败时提示
                                    if (!ok) toast(Str.t("切换失败"))
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("后台运行建议"),
                        summary = Str.t("电池优化与自启动设置"),
                        endActions = { NxbArrow() },
                        onClick = onOpenBackgroundRun,
                    )
                }
            }

            // ===== 备份与恢复 =====
            item { SmallTitle(Str.t("数据")) }
            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("备份与恢复"),
                        summary = if (backupCount == 0) {
                            Str.t("本地备份、云端 WebDAV、导入导出")
                        } else {
                            Str.t("本地 %d 份 · 云端 WebDAV · 导入导出", backupCount)
                        },
                        endActions = { NxbArrow() },
                        onClick = onOpenBackup,
                    )
                }
            }

            // ===== 诊断 =====
            item { SmallTitle(Str.t("诊断")) }
            item {
                GroupCard {
                    BasicComponent(
                        title = Str.t("运行日志"),
                        summary = Str.t("规则自检 · 拦截 / 放行日志"),
                        endActions = { NxbArrow() },
                        onClick = onOpenLogs,
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
