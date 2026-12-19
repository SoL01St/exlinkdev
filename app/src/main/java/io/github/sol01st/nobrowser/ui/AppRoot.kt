package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.draw.alpha
import io.github.sol01st.nobrowser.BuildConfig
import androidx.compose.animation.core.animateFloatAsState
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.data.UpdateChecker
import io.github.sol01st.nobrowser.data.UpdateNotifier
import io.github.sol01st.nobrowser.data.XposedConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon

import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButton
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.Backdrop

enum class Tab { Home, Apps, Rules, Settings }

/** SaveableStateProvider 的 key：每个路由一个稳定字符串，返回时才能恢复页面状态。 */
private fun Route.saveKey(): String = when (this) {
    Route.Root -> "root"
    Route.Add -> "add"
    Route.About -> "about"
    Route.AboutApp -> "aboutApp"
    Route.Changelog -> "changelog"
    Route.Logs -> "logs"
    Route.Backup -> "backup"
    Route.BackupRecords -> "backupRecords"
    Route.ExportRules -> "exportRules"
    Route.Notice -> "notice"
    Route.CopyBlocklist -> "copyBlocklist"
    Route.CopyBlockPicker -> "copyBlockPicker"
    Route.Gesture -> "gesture"
    Route.ClickAllow -> "clickAllow"
    Route.BackgroundRun -> "backgroundRun"
    is Route.Edit -> "edit:" + pkg
}

/** 路由深度：决定转场方向（深的一定从右侧推入，浅的一定反向推出）。 */
private fun Route.depth(): Int = when (this) {
    Route.Root -> 0
    // 黑名单里的「添加应用」是三级页，从黑名单页进入也要算前进
    Route.CopyBlockPicker -> 2
    // 更新日志在「版本信息」下面，是它的下一层，从版本信息进入算前进
    Route.Changelog -> 2
    // 快照记录、导出规则同样是「备份与恢复」下面的下一层
    Route.BackupRecords -> 2
    Route.ExportRules -> 2
    else -> 1
}

sealed interface Route {
    data object Root : Route
    data object Add : Route
    data object About : Route
    /** 关于应用：三条使用说明，从首页入口进入。 */
    data object AboutApp : Route

    /** 更新日志：查看历史版本的更新内容。 */
    data object Changelog : Route

    data class Edit(val pkg: String) : Route

    /** 日志页：规则自检 + HookEngine 判定日志，一个入口。 */
    data object Logs : Route

    /** 备份与恢复页：创建快照 / 打开记录 / 云端配置 / 导入导出。 */
    data object Backup : Route

    /** 快照记录页：本地与云端列表，恢复 / 分享 / 删除。 */
    data object BackupRecords : Route

    /** 通知设置页：样式 / 自动清除 / 超级岛 / 常驻通知。 */
    data object Notice : Route

    /** 复制直达黑名单：这些应用复制内容时不弹气泡与通知。 */
    data object CopyBlocklist : Route

    /** 胶囊手势：四个手势各自的动作。 */
    data object Gesture : Route

    /** 点击跳转白名单：这些「应用 + 规则」下次点击直接跳、不再弹胶囊。 */
    data object ClickAllow : Route

    /** 后台运行建议：电池优化与自启动设置。 */
    data object BackgroundRun : Route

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
    // 应用页排序模式：提到这一层，返回键 / 离开 tab 时统一退出，避免切回来还停在排序态。
    var appsSorting by remember { mutableStateOf(false) }
    // 离开应用页（返回键回首页 / 底栏切换 / 手指滑页）就退出排序模式，
    // 否则 Pager 连续组合会保留 AppsScreen 的排序态，切回来还停在排序里。
    LaunchedEffect(tab) {
        if (tab != Tab.Apps) appsSorting = false
    }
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
    var frameworkLine by remember { mutableStateOf(BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")") }
    var installedLoaded by remember { mutableStateOf(false) }
    // 提到这一层：进出二级页后返回时保留滚动位置
    val homeListState = rememberLazyListState()
    val appsListState = rememberLazyListState()
    val rulesListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    // 备份页自己的列表位置：它下面还有「导出规则」「备份记录」两级子页，
    // 子页返回时如果 state 跟着页一起重建，列表就会弹回顶部。
    val backupListState = rememberLazyListState()
    // 顶栏折叠状态提到这一层，和上面的列表位置同生共死：
    // 否则进出二级页返回时列表位置恢复了、折叠量却被重置成展开，大标题会压在列表上。
    val homeBarState = rememberTopAppBarState()
    val appsBarState = rememberTopAppBarState()
    val rulesBarState = rememberTopAppBarState()
    val settingsBarState = rememberTopAppBarState()
    val backupBarState = rememberTopAppBarState()

    // 首页概览用：规则条数、各开关的当前值
    var ruleCount by remember { mutableStateOf(0) }
    var ruleEnabledCount by remember { mutableStateOf(0) }
    var rulesOn by remember { mutableStateOf(store.loadRulesEnabled()) }

    /**
     * 有新版本时首页顶部显示提示卡。
     *
     * 系统通知可能被用户在系统设置里关掉（很多 ROM 默认关），所以应用内提示才是主手段，
     * 通知只是补充。这里在进 App 时读一次缓存：自动检查发现新版本会把它写进
     * `update_cached_new_version`，用户忽略的版本记在 `update_ignored_version`。
     */
    var updateVersion by remember {
        mutableStateOf(
            UpdateChecker.cachedLatest(context, BuildConfig.VERSION_NAME)
                ?.takeIf { it != UiPrefs.updateIgnoredVersion(context) },
        )
    }

    /** 打开下载页：官方打不开就退到国内镜像。 */
    fun openUpdate(version: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.RELEASES_PAGE))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.MIRROR_PAGE))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    /** 重新读一遍缓存里的新版本，决定首页提示卡要不要显示。 */
    fun syncUpdateCard() {
        val cached = UpdateChecker.cachedLatest(context, BuildConfig.VERSION_NAME)
        val ignored = UiPrefs.updateIgnoredVersion(context)
        updateVersion = cached?.takeIf { it != ignored }
    }
    // 路由切换时把每个页面的可保存状态（顶栏折叠量、列表位置、滚动位置…）存起来，
    // 返回时原样恢复。AnimatedContent 默认会直接销毁旧页面，rememberSaveable 也就没了。
    val routeStates = rememberSaveableStateHolder()

    // 切到首页时刷新统计数字。列表位置和顶栏折叠量这里不再复位：
    // Pager 的四页常驻，强制滚回顶部会和列表实际位置打架，表现就是
    // 「折叠状态下切走再切回，标题回闪一下、列表跳回顶部」。
    LaunchedEffect(tab) {
        if (tab == Tab.Home) {
            val rules = store.loadDispatch()
            ruleCount = rules.size
            ruleEnabledCount = rules.count { it.enabled }
            rulesOn = store.loadRulesEnabled()
            // 顺带同步新版本提示：在「版本信息」页手动查过、或后台自动检查刚跑完，
            // 回到首页都要能看到提示卡
            syncUpdateCard()
        }
    }

    /**
     * 自动检查更新：开关打开时，进 App 后台查一次版本号。
     *
     * 放在这里而不是 Application 里，是为了拿到结果能直接更新首页的提示卡状态。
     * （Application.onCreate 那次检查只能发通知，用户看不到界面上的变化。）
     * 检查走网络，放在 IO 线程，不挡界面。
     */
    LaunchedEffect(Unit) {
        if (!UiPrefs.autoCheckUpdate(context)) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
        if (result is UpdateChecker.Result.Newer) {
            UpdateChecker.saveLatest(context, result.version)
            UpdateNotifier.notifyNewVersion(context, result.version)
            syncUpdateCard()
        }
    }

    // 从「版本信息」页退回首页时也要同步：在那儿手动查过更新，卡片得跟着出现。
    // （上面那个 LaunchedEffect(tab) 只在切 tab 时触发，从二级页返回不算切 tab。）
    LaunchedEffect(route) {
        if (route is Route.Root) syncUpdateCard()
    }
    val tap = rememberTapHaptics()

    // 冷启动读一次语言：早于任何页面首帧，避免先中文闪一下再变英文。
    // 之后切换由设置页直接改 LangState（mutableStateOf），Compose 自动重组，不用 recreate。
    // Load persisted language synchronously before child screens compose, so nested page titles
    // do not briefly render with the default Chinese state.
    // LangState.load 会同时定下「用户选的」与「实际生效的」：
    // 跟随系统这一档要按系统 locale 解析，不能直接当语言用。
    remember(context) { LangState.load(context); Unit }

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
                HintState.show(Str.t("规则未下发：LSPosed 未连接，本机无 root"))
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
            HintState.show(Str.t("已加入作用域，重启应用后生效"))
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
                        HintState.show(Str.t("读取作用域失败：LSPosed 未连接或未启用模块"))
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
                                if (ok) Str.t("已写入作用域") else Str.t("写入作用域失败"),
                            )
                        }
                    }
                    else -> {
                        // 只勾了系统框架（system-only 实验）：scope 里没有任何本模块管理的应用，
                        // 这时不能把各应用的 enabled 同步成 false——否则 system_server 侧读配置
                        // 全是「未启用」，点击接管直接失效。保留 enabled 原样，由 system 侧 hook 兜底。
                        val managedInScope = remote.filter { it in installedPkgs }
                        if (managedInScope.isEmpty()) {
                            if (!silent) HintState.show(Str.t("已同步作用域：%d 个应用", remote.size))
                        } else {
                            val updated = apps.map { app ->
                                if (app.packageName in installedPkgs) {
                                    app.copy(enabled = app.packageName in remote)
                                } else {
                                    app
                                }
                            }
                            persist(updated)
                            if (!silent) HintState.show(Str.t("已同步作用域：%d 个应用", remote.size))
                        }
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
            val ok = withContext(Dispatchers.IO) {
                // 只勾系统框架（system-only）模式：scope 里只有 system、没有任何本模块管理的应用，
                // 这时不该再往 scope 里写 app——写进去会让 syncFromScope 把其它应用的 enabled
                // 覆写成「是否在 scope 里」，system_server 侧读到全是未启用，点击接管直接失效。
                val cur = ScopeManager.readScope()
                val installedPkgs = installed.map { it.pkg }.toHashSet()
                if (cur != null && Constants.SYSTEM_FRAMEWORK in cur && cur.none { it in installedPkgs }) {
                    true
                } else {
                    ScopeManager.setScope(pkg, enabled)
                }
            }
            // 成功不提示：开关与应用页行的状态本身就是反馈，只在下发失败时说话
            if (silent || ok) return@launch
            HintState.show(Str.t("作用域同步失败：LSPosed 未启用模块"))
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
            // 已接管：一并取消作用域，应用回到「添加应用」列表本身就是反馈，不再提示
            syncScope(pkg, false, silent = true)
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
        // rc03 起 rememberLayerBackdrop 不再收 onDraw 块：底色走 backgroundColor 参数，
        // 被录内容由组件自己 drawContent 录进去。不铺不透明底的话，
        // 玻璃会把透明区采成半透明色块（官方指南要求）。
        rememberLayerBackdrop(backgroundColor = pageBg)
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
                                rulesEnabled = ruleEnabledCount,
                                rulesOn = rulesOn,
                                frameworkLine = frameworkLine,
                                listState = homeListState,
                                barState = homeBarState,
                                onOpenAboutApp = { route = Route.AboutApp },
                                onOpenVersion = { route = Route.About },
                                updateVersion = updateVersion,
                                onUpdateClick = { v -> openUpdate(v) },
                                onUpdateDismiss = { v ->
                                    UiPrefs.setUpdateIgnoredVersion(context, v)
                                    updateVersion = null
                                },
                            )
                        } else if (currentTab == Tab.Apps) {
                            AppsScreen(
                                apps = apps,
                                installed = installed,
                                defaultPkgs = remember { store.defaultApps().map { it.packageName }.toSet() },
                                defaultOrder = remember { store.defaultOrder() },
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
                                    HintState.show(Str.t("内置应用不可删除，可关闭接管开关"))
                                },
                                onAdd = {
                                    tap()
                                    route = Route.Add
                                },
                                sorting = appsSorting,
                                onSortingChange = { appsSorting = it },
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
                                onOpenLogs = { route = Route.Logs },
                                onOpenBackup = { route = Route.Backup },
                                onOpenNotice = { route = Route.Notice },
                                onOpenCopyBlocklist = { route = Route.CopyBlocklist },
                                onOpenGesture = { route = Route.Gesture },
                                onOpenClickAllow = { route = Route.ClickAllow },
                                onOpenBackgroundRun = { route = Route.BackgroundRun },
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

                    is Route.Notice -> NoticeScreen(onBack = { route = Route.Root })

                    is Route.Gesture -> GestureScreen(onBack = { route = Route.Root })

                    is Route.ClickAllow -> ClickAllowScreen(
                        store = store,
                        onBack = { route = Route.Root },
                    )

                    is Route.BackgroundRun -> BackgroundRunScreen(onBack = { route = Route.Root })

                    is Route.CopyBlocklist -> CopyBlocklistScreen(
                        store = store,
                        onAddApps = { route = Route.CopyBlockPicker },
                        onBack = { route = Route.Root },
                    )

                    is Route.CopyBlockPicker -> CopyBlockPickerScreen(
                        store = store,
                        onBack = { route = Route.CopyBlocklist },
                    )

                    is Route.About -> AboutScreen(
                        onBack = { route = Route.Root },
                        onOpenChangelog = { route = Route.Changelog },
                    )
                    is Route.Changelog -> ChangelogScreen(onBack = { route = Route.About })
                    is Route.AboutApp -> AboutAppScreen(onBack = { route = Route.Root })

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

            // 返回键：应用页排序态下只退出排序（留在应用页），不跳首页、也不保存拖动；
            // 其它情况不在首页时先回到首页，首页再按才退到桌面。
            // 二级页各自有 BackHandler（层级更深、注册更晚，会优先命中），这里只管底栏那四个页面；
            // 规则页的编辑态也交给 DispatchScreen 自己处理，不然一按就跳到首页会丢掉正在改的规则。
            BackHandler(
                enabled = route is Route.Root && tab != Tab.Home &&
                    !(tab == Tab.Rules && dispatchEditing),
            ) {
                if (tab == Tab.Apps && appsSorting) {
                    appsSorting = false
                } else {
                    tab = Tab.Home
                }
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
                        contentDescription = if (fabTab == Tab.Rules) Str.t("新增规则") else Str.t("添加应用"),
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

            // 提示条：队列 / 时长 / 滑动消失交给官方 SnackbarHost
            //
            // 键盘弹起时必须让位给 IME：Activity 开了 enableEdgeToEdge（adjustResize
            // 只缩内容、不缩窗口），Snackbar 又贴在根 Box 底部，不补偿的话
            // 「已保存」这类提示会整条被键盘盖住，用户以为没保存成功。
            val imePad = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            SnackbarHost(
                state = HintState.host,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(2f)
                    .padding(
                        bottom = when {
                            imePad > 0.dp -> imePad + 8.dp
                            // 首页底栏是浮层（胶囊 + 浮动留白约 120dp），提示条要整体落在它上方
                            route is Route.Root -> bottomBarReservedHeight() + 76.dp
                            else -> 0.dp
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
                icon = NxbIcons.home,
                label = Str.t("首页"),
                contentDescription = Str.t("首页"),
            ),
            GlassNavigationItem(
                icon = NxbIcons.grid,
                label = Str.t("应用"),
                contentDescription = Str.t("应用"),
            ),
            GlassNavigationItem(
                icon = NxbIcons.link,
                label = Str.t("规则"),
                contentDescription = Str.t("规则"),
            ),
            GlassNavigationItem(
                icon = NxbIcons.settings,
                label = Str.t("设置"),
                contentDescription = Str.t("设置"),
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
    // 官方玻璃 FAB：默认 fill=primary、stroke=高光边、shape=正圆，正好替代原来手画的
    // 「底色 + 描边 + 阴影」。GlassFAB 没有 enabled 参数，滚动禁点用 onClick 守卫保留。
    GlassFloatingActionButton(
        onClick = { if (enabled) onClick() },
        modifier = modifier,
        size = 52.dp,
        content = {
            Icon(
                NxbIcons.add,
                contentDescription = contentDescription,
                modifier = Modifier.size(24.dp),
                tint = Color.White,
            )
        },
    )
}

/** 卡片第三行：`v5.0.6 (38) · LSPosed 2.2.1`，框架信息取不到时只留版本。 */
private fun frameworkLineOf(info: FrameworkInfo): String =
    BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
