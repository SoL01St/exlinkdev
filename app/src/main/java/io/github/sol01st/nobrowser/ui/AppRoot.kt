package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.alpha
import io.github.sol01st.nobrowser.BuildConfig
import androidx.compose.animation.core.animateFloatAsState
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Settings
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.AnimatedContent
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.AutoBackup
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.FrameworkInfo
import io.github.sol01st.nobrowser.data.ModuleState
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.XposedConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon

import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.Backdrop
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable

enum class Tab { Home, Apps, Rules, Settings }

/** SaveableStateProvider 的 key：每个路由一个稳定字符串，返回时才能恢复页面状态。 */
private fun Route.saveKey(): String = when (this) {
    Route.Root -> "root"
    Route.Add -> "add"
    Route.About -> "about"
    Route.Logs -> "logs"
    Route.Diagnostics -> "diagnostics"
    Route.Backup -> "backup"
    Route.BackupRecords -> "backupRecords"
    Route.ExportRules -> "exportRules"
    Route.Notice -> "notice"
    Route.CopyBlocklist -> "copyBlocklist"
    Route.CopyBlockPicker -> "copyBlockPicker"
    is Route.Edit -> "edit:" + pkg
}

/** 路由深度：决定转场方向（深的一定从右侧推入，浅的一定反向推出）。 */
private fun Route.depth(): Int = when (this) {
    Route.Root -> 0
    // 黑名单里的「添加应用」是三级页，从黑名单页进入也要算前进
    Route.CopyBlockPicker -> 2
    else -> 1
}

sealed interface Route {
    data object Root : Route
    data object Add : Route
    data object About : Route
    data class Edit(val pkg: String) : Route

    /** 模块日志页：只读展示 HookEngine 的判定日志。 */
    data object Logs : Route

    /** 运行诊断页：内置规则类名与本机应用清单的核对 + 导出诊断报告。 */
    data object Diagnostics : Route

    /** 备份与恢复页：创建快照 / 打开记录 / 云端配置 / 导入导出。 */
    data object Backup : Route

    /** 快照记录页：本地与云端列表，恢复 / 分享 / 删除。 */
    data object BackupRecords : Route

    /** 通知设置页：样式 / 自动清除 / 超级岛 / 常驻通知。 */
    data object Notice : Route

    /** 复制直达黑名单：这些应用复制内容时不弹气泡与通知。 */
    data object CopyBlocklist : Route

    /** 黑名单的「添加应用」页：勾选若干应用后批量拉黑。 */
    data object CopyBlockPicker : Route

    /** 导出规则页：勾选接管应用与直达规则，导出一份 JSON。 */
    data object ExportRules : Route
}

/** 路由层级，用于决定转场方向（进栈从右滑入，出栈从左滑入）。 */
@Composable
fun AppRoot() {
    val context = LocalContext.current
    val store = remember { RuleStore(context) }
    val scope = rememberCoroutineScope()

    var apps by remember { mutableStateOf(store.load().toList()) }
    var tab by remember { mutableStateOf(Tab.Home) }
    /** 规则页进入编辑态时收起底栏，编辑页要给表单留出整屏。 */
    var dispatchEditing by remember { mutableStateOf(false) }
    // 共用加号的计数：应用页直接跳 Route.Add，规则页靠这个值通知 DispatchScreen 进入新建态
    var ruleAddTick by remember { mutableStateOf(0) }
    var route by remember { mutableStateOf<Route>(Route.Root) }

    // 底栏四页用 Pager 横向切换：手指拖动可切页，选中态跟手；点击底栏则滑过去。
    // tab 仍是唯一"已落定"的真相（返回键、FAB、底栏隐藏都读它），Pager 只负责表现。
    val tabPagerState = rememberPagerState(
        initialPage = tab.ordinal,
        pageCount = { Tab.entries.size },
    )
    // tab -> Pager：点底栏时滑到目标页
    LaunchedEffect(tab) {
        if (tabPagerState.currentPage != tab.ordinal) {
            tabPagerState.animateScrollToPage(tab.ordinal)
        }
    }
    // Pager -> tab：手拖稳定下来后同步选中态
    LaunchedEffect(tabPagerState) {
        snapshotFlow { tabPagerState.settledPage }.collect { page ->
            val settled = Tab.entries[page]
            if (settled != tab) tab = settled
        }
    }

    var installed by remember { mutableStateOf<List<InstalledApps.Item>>(emptyList()) }
    /** 未安装的应用仍留在配置里（enabled 可能是 true），统计和同步都必须把它排掉。 */
    val installedPkgSet = remember(installed) { installed.mapTo(HashSet()) { it.pkg } }
    var moduleEnabled by remember { mutableStateOf<Boolean?>(null) }
    /** 卡片第三行：版本 + 框架名与版本，取不到框架时只留版本。 */
    var frameworkLine by remember { mutableStateOf("v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")") }
    var installedLoaded by remember { mutableStateOf(false) }
    // 提到这一层：进出二级页后返回时保留滚动位置
    val homeListState = rememberLazyListState()
    val appsListState = rememberLazyListState()
    val rulesListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    // 诊断页是二级页，但重新核对/展开会改变内容高度，滚动位置跟着它走
    val diagnosticsListState = rememberLazyListState()
    // 备份页自己的列表位置：它下面还有「导出规则」「备份记录」两级子页，
    // 子页返回时如果 state 跟着页一起重建，列表就会弹回顶部。
    val backupListState = rememberLazyListState()
    // 顶栏折叠状态提到这一层，和上面的列表位置同生共死：
    // 否则进出二级页返回时列表位置恢复了、折叠量却被重置成展开，大标题会压在列表上。
    val homeBarState = rememberTopAppBarState()
    val appsBarState = rememberTopAppBarState()
    val rulesBarState = rememberTopAppBarState()
    val settingsBarState = rememberTopAppBarState()
    val diagnosticsBarState = rememberTopAppBarState()
    val backupBarState = rememberTopAppBarState()

    // 首页概览用：规则条数、各开关的当前值
    var ruleCount by remember { mutableStateOf(0) }
    var rulesOn by remember { mutableStateOf(store.loadRulesEnabled()) }
    // 路由切换时把每个页面的可保存状态（顶栏折叠量、列表位置、滚动位置…）存起来，
    // 返回时原样恢复。AnimatedContent 默认会直接销毁旧页面，rememberSaveable 也就没了。
    val routeStates = rememberSaveableStateHolder()

    // 切到首页时刷新统计数字。列表位置和顶栏折叠量这里不再复位：
    // Pager 的四页常驻，强制滚回顶部会和列表实际位置打架，表现就是
    // 「折叠状态下切走再切回，标题回闪一下、列表跳回顶部」。
    LaunchedEffect(tab) {
        if (tab == Tab.Home) {
            ruleCount = store.loadDispatch().size
            rulesOn = store.loadRulesEnabled()
        }
    }
    val tap = rememberTapHaptics()

    LaunchedEffect(Unit) {
        installed = withContext(Dispatchers.IO) { InstalledApps.load(context) }
        val info = withContext(Dispatchers.IO) { ModuleState.query() }
        moduleEnabled = if (!info.connected) null else info.runningTargets > 0
        frameworkLine = frameworkLineOf(info)
        installedLoaded = true
        // 闹钟在重启后会丢，每次进应用补挂一次（周期与开关在 AutoBackup 里读）；
        // 顺手看看有没有「已经到点但没跑成」的那一轮，补做一次。
        withContext(Dispatchers.IO) {
            AutoBackup.schedule(context)
            AutoBackup.runIfDue(context)
        }
        // 内置规则刚升级过：重发配置文件，注入侧（微信等）才会读到新的规则与白名单
        if (store.consumeMigration()) {
            val json = store.exportJson(store.load())
            withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
        }
    }

    // 框架的 binder 可能比界面晚到：连上后把状态补一遍，并顺手把配置推一次
    LaunchedEffect(Unit) {
        val listener: (io.github.libxposed.service.XposedService?) -> Unit = { svc ->
            if (svc != null) {
                scope.launch {
                    val info = withContext(Dispatchers.IO) { ModuleState.query() }
                    moduleEnabled = if (!info.connected) null else info.runningTargets > 0
                    frameworkLine = frameworkLineOf(info)
                    val json = store.exportJson(apps)
                    withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
                }
            } else {
                moduleEnabled = null
            }
        }
        XposedConnection.addListener(listener)
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            XposedConnection.removeListener(listener)
        }
    }

    fun persist(list: List<TargetApp>) {
        apps = list
        store.save(list)
        scope.launch {
            val json = store.exportJson(list)
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
            if (!ok) {
                HintState.show("配置下发失败：LSPosed 未连接，且没有 root 权限")
            }
        }
    }

    /**
     * 恢复配置之后统一收尾：写回状态、把作用域同步成新配置、通知 Xposed 侧。
     *
     * 作用域只同步「本模块管理的那批已安装应用」：syncAll 是「多退少补」，
     * 直接把目标列表丢进去会把用户手动勾的系统框架 / 系统界面作用域删掉，
     * 复制直达的 A 通道（system_server 侧）随之静默失效。
     */
    fun applyRestored(restored: List<TargetApp>) {
        persist(restored)
        scope.launch {
            val installedPkgs = installed.map { it.pkg }.toHashSet()
            withContext(Dispatchers.IO) {
                val current = ScopeManager.readScope()
                val wanted = restored
                    .filter { it.enabled && it.packageName in installedPkgs }
                    .map { it.packageName }
                if (current == null) {
                    ScopeManager.syncAll(wanted)
                } else {
                    val managed = current.filter { it in installedPkgs }.toSet()
                    ScopeManager.syncAll((current - managed) + wanted)
                }
            }
        }
    }

    fun markFirstTime(pkg: String) {
        val prefs = context.getSharedPreferences("nxb_notified", android.content.Context.MODE_PRIVATE)
        val notified = prefs.getStringSet("pkg", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (pkg !in notified) {
            notified.add(pkg)
            prefs.edit().putStringSet("pkg", notified).apply()
            HintState.show("已加入 LSPosed 作用域，重启该应用后接管才会生效")
        }
    }

    // refreshing 只驱动应用页的下拉刷新动画；root 同步的状态单独用一个不驱动 UI 的标志，
    // 这样未授权 root 时（su 会卡在授权上）也不会把界面顶在刷新态。
    var refreshing by remember { mutableStateOf(false) }
    var syncingScope by remember { mutableStateOf(false) }

    fun syncFromScope(silent: Boolean = false) {
        if (syncingScope) return
        scope.launch {
            syncingScope = true
            try {
                val remote = withContext(Dispatchers.IO) { ScopeManager.readScope() }
                val installedPkgs = installed.map { it.pkg }.toHashSet()
                when {
                    remote == null -> if (!silent) {
                        HintState.show("读取 LSPosed 作用域失败：未连接到框架，请先在 LSPosed 里启用本模块")
                    }
                    remote.isEmpty() -> {
                        val pkgs = apps.filter { it.enabled && it.packageName in installedPkgs }
                            .map { it.packageName }
                        val ok = withContext(Dispatchers.IO) {
                            ScopeManager.syncAll(pkgs) &&
                                ScopeManager.publishConfig(context, store.exportJson(apps))
                        }
                        if (!silent) {
                            HintState.show(
                                if (ok) "已把当前接管的应用写入 LSPosed" else "写入 LSPosed 作用域失败",
                            )
                        }
                    }
                    else -> {
                        val updated = apps.map { app ->
                            if (app.packageName in installedPkgs) {
                                app.copy(enabled = app.packageName in remote)
                            } else {
                                app
                            }
                        }
                        persist(updated)
                        if (!silent) HintState.show("已同步 LSPosed 作用域（${remote.size} 个应用）")
                    }
                }
                val info = withContext(Dispatchers.IO) { ModuleState.query() }
                moduleEnabled = if (!info.connected) null else info.runningTargets > 0
                frameworkLine = frameworkLineOf(info)
            } catch (e: Exception) {
                android.util.Log.w("ExLinkNoBrowser", "syncFromScope failed", e)
            } finally {
                // 无论成功、失败还是异常都要复位，不然刷新功能会永久失效
                syncingScope = false
            }
        }
    }

    LaunchedEffect(installed) {
        if (installed.isEmpty()) return@LaunchedEffect
        // 旧版本为了接管系统那颗气泡，会自动把「澎湃 AI 引擎」勾进作用域；
        // 现在气泡完全独立，这里顺手把它摘掉（幂等，只改本模块的 scope）。
        withContext(Dispatchers.IO) {
            if (ScopeManager.readScope()?.contains(Constants.COPY_DIRECT_HOST) == true) {
                ScopeManager.setScope(Constants.COPY_DIRECT_HOST, false)
            }
        }
        syncFromScope(silent = true)
    }

    /**
     * 重扫已安装应用。刚装/卸载过应用时用（应用页下拉、「添加应用」页）。
     * root 同步单独在后台跑，可能很慢甚至卡在授权上，不参与 UI 状态。
     */
    fun reloadApps() {
        scope.launch {
            refreshing = true
            try {
                val started = System.currentTimeMillis()
                installed = withContext(Dispatchers.IO) { InstalledApps.load(context) }
                installedLoaded = true
                // 让刷新动画至少转一下，否则一闪而过像是没反应
                val elapsed = System.currentTimeMillis() - started
                if (elapsed < 400) kotlinx.coroutines.delay(400 - elapsed)
            } catch (e: Exception) {
                android.util.Log.w("ExLinkNoBrowser", "reloadApps failed", e)
            } finally {
                refreshing = false
            }
            syncFromScope(silent = true)
        }
    }

    fun syncScope(pkg: String, enabled: Boolean, silent: Boolean = false) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { ScopeManager.setScope(pkg, enabled) }
            if (silent) return@launch
            val msg = if (ok) {
                // 作用域只对之后启动的进程生效，没有 root 就没法替用户杀掉目标应用
                if (enabled) "已接管并加入 LSPosed 作用域，重启该应用后生效" else "已取消接管，作用域已移除"
            } else {
                "作用域同步失败：请先在 LSPosed 里启用本模块"
            }
            HintState.show(msg)
        }
    }

    fun toggle(pkg: String, enabled: Boolean) {
        persist(apps.map { if (it.packageName == pkg) it.copy(enabled = enabled) else it })
        syncScope(pkg, enabled)
    }

    /** 从首页移除：保留规则到用户模板，取消接管，应用回到「添加应用」列表。 */
    fun removeApp(pkg: String) {
        val target = apps.firstOrNull { it.packageName == pkg } ?: return
        val wasEnabled = target.enabled
        store.saveUserTemplate(target)                       // 规则保留
        persist(apps.filterNot { it.packageName == pkg })
        if (wasEnabled) {
            // 已接管：一并取消作用域，并给一条明确的提示
            syncScope(pkg, false, silent = true)
            HintState.show("已移除并取消接管，规则已保留")
        }
        // 未接管：作用域在关闭开关时已清掉，这里不再同步、也不提示
    }

    fun addApp(pkg: String, label: String) {
        if (apps.any { it.packageName == pkg }) return
        val base = store.userTemplate(pkg)
            ?: store.templateFor(pkg)
            ?: TargetApp(appName = label, packageName = pkg, builtIn = false, enabled = false)
        persist(
            apps + base.copy(
                appName = if (base.appName.isBlank()) label else base.appName,
                enabled = true,
                frequent = false,
                addedByUser = true,
            ),
        )
        syncScope(pkg, true)
    }

    // 底栏玻璃的采样源：录制**整页**（含每页自己的顶栏），底栏与它自己不在录制范围内，
    // 避免玻璃把自身录进背景。不支持运行时着色器时退化为 null（底栏自动用不透明材质）。
    val shaderOk = remember { isRuntimeShaderSupported() }
    val pageBg = MiuixTheme.colorScheme.background
    val barBackdrop = if (shaderOk) {
        rememberLayerBackdrop {
            drawRect(pageBg)
            drawContent()
        }
    } else {
        null
    }

    // 玻璃对话框 / 玻璃弹层从这里取采样源：录的是整页内容（不含浮层自身）
    CompositionLocalProvider(LocalGlassBackdrop provides barBackdrop) {
    Box(Modifier.fillMaxSize()) {
    // 底栏是浮层，不占布局高度：一二级页可用高度完全一致，
    // 进出二级页时列表锚点不会被视口高度变化顶动。
    // 注意：外层不能再让状态栏，否则会和 Miuix TopAppBar 内置的
    // windowInsetsPadding(systemBars.only(Top)) 叠加，顶栏整体下移一个状态栏高度。
    Scaffold(
        containerColor = MiuixTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.systemBars
            .union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            // 页面内容进录制层；底栏、FAB、提示条都留在这层外面（否则会被录进玻璃背景）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (barBackdrop != null) Modifier.layerBackdrop(barBackdrop) else Modifier),
            ) {
            AnimatedContent(
                targetState = route,
                transitionSpec = {
                    // 横滑推进：往深一层走新页从右侧推入，往回走反向推出
                    val forward = targetState.depth() > initialState.depth()
                    if (forward) {
                        (
                            slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } +
                                fadeIn(tween(180))
                            ) togetherWith (
                            slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 6 } +
                                fadeOut(tween(160))
                            )
                    } else {
                        (
                            slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 6 } +
                                fadeIn(tween(180))
                            ) togetherWith (
                            slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } +
                                fadeOut(tween(160))
                            )
                    }
                },
                label = "route",
            ) { current ->
                // 页面内容抽成一个 composable lambda：根页套 SaveableStateProvider 保留状态，
                // 二级页直接调用，每次进入都是全新一页（见下面的 if 分支）。
                val page: @Composable () -> Unit = {
                when (current) {
                    is Route.Root -> HorizontalPager(
                        state = tabPagerState,
                        modifier = Modifier.fillMaxSize(),
                        key = { Tab.entries[it].name },
                        // 四页全部常驻：一旦被回收，重建首帧顶栏会先按「展开」画一帧再折回去，
                        // 表现就是折叠状态下切走再切回，标题回闪一下。四页都很轻，常驻成本可接受。
                        beyondViewportPageCount = Tab.entries.size - 1,
                        // 规则页进入编辑态时要整屏，横拖容易误触，先禁掉
                        userScrollEnabled = !(tab == Tab.Rules && dispatchEditing),
                    ) { index ->
                        val currentTab = Tab.entries[index]
                        routeStates.SaveableStateProvider("tab:" + currentTab.name) {
                        if (currentTab == Tab.Home) {
                            HomeScreen(
                                moduleEnabled = moduleEnabled,
                                enabledApps = apps.count { it.enabled && it.packageName in installedPkgSet },
                                rulesCount = ruleCount,
                                rulesOn = rulesOn,
                                frameworkLine = frameworkLine,
                                listState = homeListState,
                                barState = homeBarState,
                                onRefresh = {
                                    scope.launch {
                                        val info = withContext(Dispatchers.IO) { ModuleState.query() }
                                        moduleEnabled = if (!info.connected) null else info.runningTargets > 0
                                        frameworkLine = frameworkLineOf(info)
                                        ruleCount = store.loadDispatch().size
                                        rulesOn = store.loadRulesEnabled()
                                    }
                                },
                            )
                        } else if (currentTab == Tab.Apps) {
                            AppsScreen(
                                apps = apps,
                                installed = installed,
                                defaultPkgs = remember { store.defaultApps().map { it.packageName }.toSet() },
                                installedLoaded = installedLoaded,
                                listState = appsListState,
                                barState = appsBarState,
                                refreshing = refreshing,
                                onRefresh = { reloadApps() },
                                onToggle = { pkg, enabled ->
                                    tap()
                                    toggle(pkg, enabled)
                                },
                                onOpen = { route = Route.Edit(it) },
                                onRemoveApp = { pkg -> removeApp(pkg) },
                                onBuiltInLongPress = {
                                    HintState.show("内置应用不能删除，用开关关闭接管即可")
                                },
                                onAdd = {
                                    tap()
                                    route = Route.Add
                                },
                            )
                        } else if (currentTab == Tab.Rules) {
                            DispatchScreen(
                                store = store,
                                listState = rulesListState,
                                barState = rulesBarState,
                                onEditingChange = { dispatchEditing = it },
                                addRequest = ruleAddTick,
                                installed = installed,
                            )
                        } else {
                            SettingsScreen(
                                store = store,
                                listState = settingsListState,
                                barState = settingsBarState,
                                onOpenAbout = { route = Route.About },
                                onOpenLogs = { route = Route.Logs },
                                onOpenBackup = { route = Route.Backup },
                                onOpenNotice = { route = Route.Notice },
                                onOpenCopyBlocklist = { route = Route.CopyBlocklist },
                                onOpenDiagnostics = { route = Route.Diagnostics },
                            )
                        }
                        }
                    }

                    is Route.Add -> AddAppScreen(
                        installed = installed,
                        existing = apps.map { it.packageName }.toSet(),
                        onBack = { route = Route.Root },
                        onReload = { reloadApps() },
                        onPick = { label, pkg ->
                            addApp(pkg, label)
                            route = Route.Root
                        },
                    )

                    is Route.Edit -> {
                        val app = apps.firstOrNull { it.packageName == current.pkg }
                        if (app == null) {
                            route = Route.Root
                        } else {
                            EditScreen(
                                app = app,
                                onBack = { route = Route.Root },
                                onSave = { changed ->
                                    val previous = apps.firstOrNull { it.packageName == changed.packageName }
                                    persist(apps.map { if (it.packageName == changed.packageName) changed else it })
                                    if (previous != null && previous.enabled != changed.enabled) {
                                        syncScope(changed.packageName, changed.enabled)
                                    }
                                },
                            )
                        }
                    }

                    is Route.Logs -> ModuleLogScreen(onBack = { route = Route.Root })

                    is Route.Diagnostics -> DiagnosticsScreen(
                        listState = diagnosticsListState,
                        barState = diagnosticsBarState,
                        onBack = { route = Route.Root },
                    )

                    is Route.Notice -> NoticeScreen(onBack = { route = Route.Root })

                    is Route.CopyBlocklist -> CopyBlocklistScreen(
                        store = store,
                        onAddApps = { route = Route.CopyBlockPicker },
                        onBack = { route = Route.Root },
                    )

                    is Route.CopyBlockPicker -> CopyBlockPickerScreen(
                        store = store,
                        onBack = { route = Route.CopyBlocklist },
                    )

                    is Route.About -> AboutScreen(onBack = { route = Route.Root })

                    is Route.Backup -> BackupScreen(
                        apps = apps,
                        store = store,
                        listState = backupListState,
                        barState = backupBarState,
                        onBack = { route = Route.Root },
                        onOpenRecords = { route = Route.BackupRecords },
                        onOpenExportRules = { route = Route.ExportRules },
                        onRestore = { restored -> applyRestored(restored) },
                    )

                    is Route.ExportRules -> ExportRulesScreen(
                        store = store,
                        apps = apps,
                        onBack = { route = Route.Backup },
                    )

                    is Route.BackupRecords -> BackupRecordsScreen(
                        store = store,
                        onBack = { route = Route.Backup },
                        onApplied = { restored -> applyRestored(restored) },
                    )

                }
                }

                // 只有根页（首页 / 设置）保存状态：从二级页返回时列表位置、折叠标题都不丢。
                // 二级页（添加 / 编辑 / 关于 / 日志 / 备份）不经过 SaveableStateProvider，
                // 退出再进入就是全新一页，不会停在上次的滚动位置。
                if (current is Route.Root) {
                    routeStates.SaveableStateProvider(current.saveKey()) { page() }
                } else {
                    page()
                }
            }
            }

            // 返回键：不在首页时先回到首页，首页再按才退到桌面。
            // 二级页各自有 BackHandler（层级更深、注册更晚，会优先命中），这里只管底栏那四个页面；
            // 规则页的编辑态也交给 DispatchScreen 自己处理，不然一按就跳到首页会丢掉正在改的规则。
            BackHandler(
                enabled = route is Route.Root && tab != Tab.Home &&
                    !(tab == Tab.Rules && dispatchEditing),
            ) {
                tab = Tab.Home
            }

            // 首页底栏：0.9.4 的 FloatingNavigationBar，浮层压在内容上，不影响任何页面的可用高度
            if (route is Route.Root && !(tab == Tab.Rules && dispatchEditing)) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .zIndex(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    BottomBar(
                        current = Tab.entries[tabPagerState.currentPage],
                        backdrop = barBackdrop,
                        onSelect = { next ->
                            // Pager 下页面是连续组合的，顶栏折叠量和列表位置天然一致。
                            // 这里不要再把目标页的 heightOffset 复位成 0：一复位就会先画一帧
                            // 展开态，紧接着被列表位置拉回折叠，看着就是「标题回闪一下」。
                            if (tabPagerState.currentPage != next.ordinal) {
                                scope.launch { tabPagerState.animateScrollToPage(next.ordinal) }
                            } else {
                                tab = next
                            }
                        },
                    )
                }
                // 加号：应用页和规则页共用同一颗，统一浮在底栏上方。
                // 判断用 Pager 的 currentPage，而不是翻页落定才更新的 tab——后者会让加号
                // 等落定后才出现/消失，看着就是「延迟一截」。进出用淡入 + 缩放，避免突现。
                val fabTab = Tab.entries[tabPagerState.currentPage]
                // 列表滚动时淡到 40%，停手 1 秒再复原：既保留可点，又不挡行内开关
                val scrolling = when (fabTab) {
                    Tab.Apps -> appsListState.isScrollInProgress
                    Tab.Rules -> rulesListState.isScrollInProgress
                    else -> false
                }
                // 半透明时同时缩到 0.85、并且不吃点击：原来只降透明度，点击域还是完整 52dp，
                // 滑到底部时手指一蹭就会直接跳进「新增」，看着像误触。
                val fabAlpha by animateFloatAsState(
                    targetValue = if (scrolling) 0.4f else 1f,
                    animationSpec = Motion.Fade,
                    label = "addFabAlpha",
                )
                val fabScale by animateFloatAsState(
                    targetValue = if (scrolling) 0.85f else 1f,
                    animationSpec = Motion.Press,
                    label = "addFabScale",
                )
                AnimatedVisibility(
                    visible = fabTab == Tab.Apps || fabTab == Tab.Rules,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp)
                        .padding(bottom = bottomBarReservedHeight() + 4.dp),
                    enter = fadeIn(tween(140)) + scaleIn(animationSpec = tween(140), initialScale = 0.8f),
                    exit = fadeOut(tween(110)) + scaleOut(animationSpec = tween(110), targetScale = 0.8f),
                ) {
                    AddAppFab(
                        contentDescription = if (fabTab == Tab.Rules) "新增规则" else "添加应用",
                        modifier = Modifier
                            .alpha(fabAlpha)
                            .graphicsLayer {
                                scaleX = fabScale
                                scaleY = fabScale
                            },
                        // 滚动中不接受点击：透明度已经降到 0.4，再能点就是纯粹误触源
                        enabled = !scrolling,
                        onClick = {
                            tap()
                            if (fabTab == Tab.Rules) ruleAddTick++ else route = Route.Add
                        },
                    )
                }
            }

            // 提示条：自绘胶囊（Hint.kt），样式 / 时长 / 顶掉旧消息的逻辑都在 HintState 里
            //
            // 键盘弹起时必须让位给 IME：Activity 开了 enableEdgeToEdge（adjustResize
            // 只缩内容、不缩窗口），提示条贴在根 Box 底部，不补偿的话
            // 「已保存」这类提示会整条被键盘盖住，用户以为没保存成功。
            val imePad = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            val navPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            HintBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(2f)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = when {
                            imePad > 0.dp -> imePad + 8.dp
                            // 首页底栏是浮层（胶囊 + 浮动留白），提示条紧贴它上沿：
                            // 之前沿用 Snackbar 的 +76dp，自绘之后显得悬在半空、挡正文
                            route is Route.Root -> bottomBarReservedHeight() + 12.dp
                            // 二级页没有底栏，但必须让开手势/导航条：贴底边的一条会被它压掉一半
                            else -> navPad + 12.dp
                        },
                    ),
            )
        }
    }


    }
    }
}

@Composable
private fun BottomBar(
    current: Tab,
    backdrop: Backdrop?,
    onSelect: (Tab) -> Unit,
) {
    val tap = rememberTapHaptics()
    // 官方玻璃悬浮导航条：胶囊自适应宽度居中，选中态是玻璃指示胶囊
    GlassNavigationBar(
        items = listOf(
            GlassNavigationItem(
                icon = MiuixIcons.Medium.Home,
                label = "首页",
                contentDescription = "首页",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Medium.GridView,
                label = "应用",
                contentDescription = "应用",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Medium.Link,
                label = "规则",
                contentDescription = "规则",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Medium.Settings,
                label = "设置",
                contentDescription = "设置",
            ),
        ),
        selectedIndex = when (current) {
            Tab.Home -> 0
            Tab.Apps -> 1
            Tab.Rules -> 2
            Tab.Settings -> 3
        },
        onSelect = { index ->
            tap()
            onSelect(
                when (index) {
                    0 -> Tab.Home
                    1 -> Tab.Apps
                    2 -> Tab.Rules
                    else -> Tab.Settings
                },
            )
        },
        backdrop = backdrop,
        // GlassNavigationBar 内部强制 fillMaxWidth：280dp 时四项各 66dp，
        // 图标 25dp + 两字标签居中，两侧留白约 52dp，接近 KSU 那种紧凑观感。
        modifier = Modifier.width(280.dp),
    )
}

/** 底栏（玻璃胶囊 + 浮动留白）从屏幕底边算起占掉的高度，与 GlassNavigationBar 内部公式一致。 */
@Composable
private fun bottomBarReservedHeight(): Dp {
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val floatingMargin = when {
        nav <= 16.dp -> 28.dp
        nav >= 28.dp -> nav
        else -> 12.dp + nav
    }
    return GlassNavigationBarDefaults.Height + floatingMargin
}

/** 应用页 / 规则页共用的右下角加号：KSU 模块页那种独立浮动按钮，不占底栏。 */
@Composable
private fun AddAppFab(
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // 自绘圆钮：官方 FloatingActionButton 是 Surface，外面加 border 会被它的背景盖住，
    // 这里直接用 Box 画「底色 + 0.5dp 描边」，深色下才不会和同色的卡片融成一片。
    Box(
        modifier = modifier
            .size(52.dp)
            .shadow(4.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(MiuixTheme.colorScheme.primary)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.Add,
            contentDescription = contentDescription,
            modifier = Modifier.size(24.dp),
            tint = Color.White,
        )
    }
}

/** 卡片第三行：`v5.0.6 (38) · LSPosed 2.2.1`，框架信息取不到时只留版本。 */
private fun frameworkLineOf(info: FrameworkInfo): String {
    val self = "v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
    val fw = listOfNotNull(
        info.framework?.takeIf { it.isNotBlank() },
        info.version?.takeIf { it.isNotBlank() },
    ).joinToString(" ")
    return if (fw.isEmpty()) self else self + " · " + fw
}
