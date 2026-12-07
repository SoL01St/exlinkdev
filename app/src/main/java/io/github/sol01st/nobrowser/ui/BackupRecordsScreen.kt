package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.CloudBackupPrefs
import io.github.sol01st.nobrowser.data.DavFile
import io.github.sol01st.nobrowser.data.FullBackup
import io.github.sol01st.nobrowser.data.RestoreGroup
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.SnapshotApply
import io.github.sol01st.nobrowser.data.WebDavClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 菜单指向的那一份备份。 */
private sealed class RecordTarget {
    data class Local(val file: File) : RecordTarget()
    data class Cloud(val file: DavFile) : RecordTarget()
}

/**
 * 备份记录：本地和云端各一份列表，点一行弹菜单（恢复 / 分享 / 删除）。
 *
 * 和上一页的分工：上一页只放「创建 / 打开记录 / 从文件导入」，具体选哪一份、
 * 恢复还是删除都在这页做 —— 备份多了以后不会把设置页撑成一长条列表。
 */
@Composable
fun BackupRecordsScreen(
    store: RuleStore,
    onBack: () -> Unit,
    onApplied: (List<TargetApp>) -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    fun toast(msg: String) = HintState.show(msg)

    var tab by remember { mutableStateOf(0) } // 0 本地 / 1 云端
    var localFiles by remember { mutableStateOf(store.backups()) }
    var cloudFiles by remember { mutableStateOf<List<DavFile>>(emptyList()) }
    var cloudLoaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf("") }

    var menu by remember { mutableStateOf<RecordTarget?>(null) }
    var menuBounds by remember { mutableStateOf(Rect.Zero) }
    val rowBounds = remember { mutableStateMapOf<String, Rect>() }

    var pendingFull by remember { mutableStateOf<FullBackup.Snapshot?>(null) }
    var pendingApps by remember { mutableStateOf<List<TargetApp>?>(null) }
    /** 规则文件里带的直达规则，和 [pendingApps] 一起进导入确认。 */
    var pendingDispatch by remember { mutableStateOf<List<DispatchRule>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<RecordTarget?>(null) }

    val dav = remember { CloudBackupPrefs.load(context) }

    fun loadCloud() {
        if (loading) return
        if (!dav.ready) {
            lastResult = "云端还没配置，先去上一页填 WebDAV 连接"
            cloudLoaded = true
            return
        }
        loading = true
        lastResult = "正在读取云端…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { WebDavClient.list(dav) } }
            loading = false
            cloudLoaded = true
            result.onSuccess { files ->
                cloudFiles = files
                lastResult = if (files.isEmpty()) "云端还没有备份" else "云端 ${files.size} 份备份"
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                lastResult = "读取失败：$msg"
                toast("读取云端失败：$msg")
            }
        }
    }

    /** 当前 tab 的状态行文案：切回云端时不该只剩一片空白。 */
    fun cloudSummary() {
        if (!dav.ready) {
            lastResult = "云端还没配置，先去上一页填 WebDAV 连接"
            return
        }
        lastResult = if (cloudFiles.isEmpty()) "云端还没有备份" else "云端 ${cloudFiles.size} 份备份"
    }

    fun refresh() {
        localFiles = store.backups()
        cloudLoaded = false
        cloudFiles = emptyList()
        if (tab == 1) loadCloud()
    }

    LaunchedEffect(Unit) { refresh() }

    /** 把一段文本当作备份内容，判断是全量还是旧格式，交给确认弹窗。 */
    fun stageRestore(text: String) {
        if (FullBackup.isFull(text)) {
            val snap = FullBackup.decode(text)
            if (snap == null) toast("备份内容为空") else pendingFull = snap
            return
        }
        // 旧格式规则文件里既有 list 也有 dispatch，两个都要读
        val parsed = store.importJson(text).orEmpty()
        val dispatch = RulesCodec.decodeDispatch(text)
        if (parsed.isEmpty() && dispatch.isEmpty()) {
            toast("文件格式不正确")
            return
        }
        pendingApps = parsed
        pendingDispatch = dispatch
    }

    fun applyFull(snap: FullBackup.Snapshot, groups: Set<RestoreGroup>) {
        val parsed = runCatching { SnapshotApply.applyFull(context, store, snap, groups) }.getOrNull()
        if (parsed == null) {
            toast("恢复失败")
            return
        }
        onApplied(parsed)
        val what = if (groups.containsAll(RestoreGroup.ALL)) {
            "全部配置"
        } else {
            groups.joinToString("、") { it.label }
        }
        lastResult = "已恢复：$what"
        toast("已恢复，界面设置重开应用后生效")
    }

    fun shareFile(file: File, displayName: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, displayName)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(send, "分享备份"))
        }.onFailure { toast("分享失败：${it.message ?: "无可用应用"}") }
    }

    fun shareCloud(item: DavFile) {
        loading = true
        lastResult = "正在下载…"
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { WebDavClient.download(dav, item.name) } }
            loading = false
            text.onSuccess { content ->
                val dir = File(context.cacheDir, "share").apply { mkdirs() }
                val file = File(dir, item.name)
                val ok = runCatching { file.writeText(content) }.isSuccess
                if (ok) {
                    lastResult = "已下载待分享"
                    shareFile(file, item.name)
                } else {
                    lastResult = "写入临时文件失败"
                    toast("分享失败：无法写入临时文件")
                }
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                lastResult = "下载失败：$msg"
                toast("下载失败：$msg")
            }
        }
    }

    NxbPageScaffold(
        title = "备份记录",
        largeTitle = "备份记录",
        subtitle = "点一行恢复，右上角刷新",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
        actions = {
            GlassIconButton(
                onClick = {
                    if (tab == 0) {
                        refresh()
                        toast("已刷新")
                    } else {
                        loadCloud()
                    }
                },
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "刷新")
            }
        },
        overlay = { bd ->
            val target = menu
            if (target != null) {
                GlassPopup(
                    show = true,
                    onDismissRequest = { menu = null },
                    anchorBounds = menuBounds,
                    backdrop = bd,
                ) {
                    GlassPopupItem(
                        text = "恢复这份备份",
                        onClick = {
                            menu = null
                            when (target) {
                                is RecordTarget.Local -> {
                                    val text = runCatching { target.file.readText() }.getOrNull()
                                    if (text.isNullOrBlank()) toast("读取失败") else stageRestore(text)
                                }
                                is RecordTarget.Cloud -> {
                                    loading = true
                                    lastResult = "正在下载…"
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching { WebDavClient.download(dav, target.file.name) }
                                        }
                                        loading = false
                                        r.onSuccess {
                                            lastResult = "已下载，待确认"
                                            stageRestore(it)
                                        }.onFailure {
                                            val msg = it.message?.takeIf { m -> m.isNotBlank() }
                                                ?: it.javaClass.simpleName
                                            lastResult = "下载失败：$msg"
                                            toast("下载失败：$msg")
                                        }
                                    }
                                }
                            }
                        },
                    )
                    GlassPopupItem(
                        text = "分享",
                        onClick = {
                            menu = null
                            when (target) {
                                is RecordTarget.Local -> shareFile(
                                    target.file,
                                    target.file.name,
                                )
                                is RecordTarget.Cloud -> shareCloud(target.file)
                            }
                        },
                    )
                    GlassPopupItem(
                        text = "删除",
                        onClick = {
                            menu = null
                            pendingDelete = target
                        },
                    )
                }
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
                top = barHeight + 6.dp,
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                SegmentedSwitch(
                    options = listOf("本地", "云端"),
                    selected = tab,
                    onSelect = { index ->
                        if (index != tab) {
                            tab = index
                            // 状态行属于刚离开的那一侧（比如「云端 3 份备份」），
                            // 不清掉的话切回本地它还挂在那儿，看着像本地有 3 份云端备份
                            lastResult = ""
                            when {
                                index != 1 -> Unit
                                !cloudLoaded -> loadCloud()
                                else -> cloudSummary()
                            }
                        }
                    },
                )
            }
            item { Spacer(Modifier.height(6.dp)) }

            if (lastResult.isNotBlank()) {
                item {
                    AppText(
                        lastResult,
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            if (tab == 0) {
                item { SmallTitle("本地备份") }
                item {
                    GroupCard {
                        if (localFiles.isEmpty()) {
                            BasicComponent(
                                title = "还没有本地备份",
                                summary = "回上一页点「创建备份」",
                                onClick = {},
                            )
                        } else {
                            localFiles.forEachIndexed { index, file ->
                                if (index > 0) GroupDivider()
                                Box(
                                    Modifier.onGloballyPositioned {
                                        rowBounds[file.absolutePath] = it.boundsInWindow()
                                    },
                                ) {
                                    BasicComponent(
                                        title = recordTime(file.name, file.lastModified()),
                                        summary = recordSummary(
                                            "本地",
                                            file.length(),
                                            index == 0,
                                        ),
                                        endActions = { NxbArrow() },
                                        onClick = {
                                            menuBounds = rowBounds[file.absolutePath] ?: Rect.Zero
                                            menu = RecordTarget.Local(file)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                item { SmallTitle("云端备份") }
                item {
                    GroupCard {
                        when {
                            !dav.ready -> BasicComponent(
                                title = "云端未配置",
                                summary = "回上一页填写 WebDAV 连接",
                                onClick = {},
                            )
                            loading && cloudFiles.isEmpty() -> BasicComponent(
                                title = "正在读取…",
                                summary = "从云端目录列文件",
                                onClick = {},
                            )
                            cloudFiles.isEmpty() -> BasicComponent(
                                title = "云端还没有备份",
                                summary = "打开「本地备份后自动上传」，或回上一页手动上传",
                                onClick = {},
                            )
                            else -> cloudFiles.forEachIndexed { index, file ->
                                if (index > 0) GroupDivider()
                                Box(
                                    Modifier.onGloballyPositioned {
                                        rowBounds[file.name] = it.boundsInWindow()
                                    },
                                ) {
                                    BasicComponent(
                                        title = recordTime(file.name, file.modified),
                                        summary = recordSummary(
                                            "云端",
                                            file.size,
                                            index == 0,
                                        ),
                                        endActions = { NxbArrow() },
                                        onClick = {
                                            menuBounds = rowBounds[file.name] ?: Rect.Zero
                                            menu = RecordTarget.Cloud(file)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(10.dp)) }
            item {
                AppText(
                    "恢复会覆盖当前的规则与设置；删除不可撤销。",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    // ---------- 弹窗 ----------

    pendingFull?.let { snap ->
        RestoreDialog(
            title = "恢复这份备份",
            detail = "备份时间 ${recordTimeFromStamp(snap.time)} · 共 ${snap.entryCount} 项",
            entryCount = snap.entryCount,
            onDismiss = { pendingFull = null },
            onConfirm = { groups ->
                pendingFull = null
                applyFull(snap, groups)
            },
        )
    }

    pendingApps?.let { parsed ->
        SimpleDialog(
            title = "导入规则",
            text = "文件里有 ${parsed.size} 个应用规则、${pendingDispatch.size} 条直达规则；" +
                "应用规则按包名合并；直达规则只新增不覆盖，重名的自动补 ①②③。",
            confirmText = "导入",
            onDismiss = {
                pendingApps = null
                pendingDispatch = emptyList()
            },
            onConfirm = {
                pendingApps = null
                val applied = SnapshotApply.applyRules(store, parsed, pendingDispatch)
                pendingDispatch = emptyList()
                onApplied(applied.apps)
                lastResult = "新增 ${applied.appAdded} 个应用、${applied.ruleAdded} 条直达规则，" +
                    "跳过 ${applied.ruleSkipped} 条已存在"
                toast("导入完成")
            },
        )
    }

    pendingDelete?.let { target ->
        val label = when (target) {
            is RecordTarget.Local -> "本地备份 ${recordTime(target.file.name, target.file.lastModified())}"
            is RecordTarget.Cloud -> "云端备份 ${target.file.name}"
        }
        SimpleDialog(
            title = "删除备份",
            text = "确定删除 $label？删除后无法恢复。",
            confirmText = "删除",
            cancelText = "取消",
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                when (target) {
                    is RecordTarget.Local -> {
                        val ok = store.deleteBackup(target.file)
                        localFiles = store.backups()
                        lastResult = if (ok) "已删除本地备份" else "删除失败"
                        toast(if (ok) "已删除" else "删除失败")
                    }
                    is RecordTarget.Cloud -> {
                        loading = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                runCatching { WebDavClient.delete(dav, target.file.name) }
                            }
                            loading = false
                            r.onSuccess {
                                lastResult = "已删除云端备份"
                                toast("已删除")
                                loadCloud()
                            }.onFailure {
                                val msg = it.message?.takeIf { m -> m.isNotBlank() }
                                    ?: it.javaClass.simpleName
                                lastResult = "删除失败：$msg"
                                toast("删除失败：$msg")
                            }
                        }
                    }
                }
            },
        )
    }
}

/** 本地 / 云端切换：胶囊轨道 + 选中块，和对话框里的分段控件同一套观感。 */
@Composable
private fun SegmentedSwitch(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val dark = LocalDarkTheme.current
    val track = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
    val thumb = if (dark) Color(0xFF3C3C3C) else Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(50))
            .background(track)
            .padding(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val on = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(if (on) thumb else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    color = if (on) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                )
            }
        }
    }
}

private fun recordTime(name: String, fallback: Long): String {
    val stamp = FullBackup.timeOf(name)
    val date = if (stamp > 0L) Date(stamp) else Date(fallback)
    return SimpleDateFormat("MM-dd HH:mm", Locale.US).format(date)
}

private fun recordTimeFromStamp(stamp: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(stamp))

private fun recordSummary(where: String, bytes: Long, newest: Boolean): String {
    val size = when {
        bytes < 0 -> "大小未知"
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
    return if (newest) "$where · $size · 最新" else "$where · $size"
}
