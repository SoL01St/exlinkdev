package io.github.sol01st.nobrowser.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.ModuleState
import io.github.sol01st.nobrowser.data.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var checking by remember { mutableStateOf(false) }
    // 进页面时读回上次查到的新版本（已升级则自动为 null），退出再进仍显示
    var latest by remember {
        mutableStateOf(UpdateChecker.cachedLatest(context, BuildConfig.VERSION_NAME))
    }
    var note by remember {
        mutableStateOf(latest?.let { "发现新版本 $it，点击查看" })
    }
    // 弹窗只在当次检查后弹，不持久化，避免每次进页面都弹
    var pendingUpdate by remember { mutableStateOf<UpdateChecker.Result.Newer?>(null) }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun checkUpdate() {
        if (checking) return
        checking = true
        note = null
        pendingUpdate = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
            checking = false
            when (result) {
                is UpdateChecker.Result.Newer -> {
                    latest = result.version
                    note = "发现新版本 ${result.version}，点击查看"
                    UpdateChecker.saveLatest(context, result.version)
                    // 不直接跳网页：先弹选择，用户决定去不去
                    pendingUpdate = result
                }

                UpdateChecker.Result.Latest -> {
                    latest = null
                    note = "已是最新版本"
                    UpdateChecker.clearLatest(context)
                }

                is UpdateChecker.Result.Failed -> {
                    latest = null
                    note = "检查失败：${result.reason}"
                    UpdateChecker.clearLatest(context)
                }
            }
        }
    }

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

    // 框架信息要问 binder，异步取一次即可：关于页不需要实时状态
    var frameworkLine by remember { mutableStateOf("读取中…") }
    LaunchedEffect(Unit) {
        val info = withContext(Dispatchers.IO) { ModuleState.query() }
        frameworkLine = if (!info.connected) {
            "未连接"
        } else {
            val name = listOfNotNull(info.framework, info.version)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "框架" }
            if (info.apiVersion > 0) "已连接 · $name · API ${info.apiVersion}" else "已连接 · $name"
        }
    }

    val listState = rememberLazyListState()

    // 和首页一致：大标题上滑折叠成中间小标题
    val scrollBehavior = MiuixScrollBehavior()
    NxbPageScaffold(
        title = "关于",
        largeTitle = "关于",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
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
            item { SmallTitle("设备") }
            item {
                GroupCard {
                    BasicComponent(title = "设备名称", summary = deviceName)
                    GroupDivider()
                    BasicComponent(title = "系统版本", summary = systemVersion)
                    GroupDivider()
                    BasicComponent(title = "Android 版本", summary = androidLine)
                    GroupDivider()
                    BasicComponent(title = "框架服务", summary = frameworkLine)
                }
            }

            item { SmallTitle("更新") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "当前版本",
                        summary = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = if (checking) "正在检查…" else "检查更新",
                        summary = note
                            ?: if (latest != null) "发现新版本 $latest" else "从 GitHub 获取最新版本号",
                        enabled = !checking,
                        endActions = { NxbArrow() },
                        onClick = { checkUpdate() },
                    )
                    GroupDivider(startIndent = 16.dp)
                    BasicComponent(
                        title = "GitHub 仓库",
                        summary = "SoL01St/exlinkdev",
                        endActions = { NxbArrow() },
                        onClick = { openUrl("https://github.com/SoL01St/exlinkdev") },
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }

    pendingUpdate?.let { update ->
        AppDialog(onDismiss = { pendingUpdate = null }) {
            AppText("发现新版本", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText("最新版本 ${update.version}", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                AppText("当前版本 ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.height(4.dp))
                AppText("下载慢或打不开时，试试「国内镜像」。", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Spacer(Modifier.height(16.dp))
            DialogActions {
                DialogAction("取消", onClick = { pendingUpdate = null })
                DialogAction("国内镜像", onClick = {
                    pendingUpdate = null
                    openUrl(UpdateChecker.MIRROR_PAGE)
                })
                DialogAction("前往下载", primary = true, onClick = {
                    pendingUpdate = null
                    openUrl(update.url)
                })
            }
        }
    }
}
