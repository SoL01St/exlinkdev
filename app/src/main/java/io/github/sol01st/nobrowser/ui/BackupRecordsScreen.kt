package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.RuleMerge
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
import top.yukonga.miuix.kmp.basic.TabRowWithContour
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
            lastResult = Str.t("云端还没配置，先去上一页填 WebDAV 连接")
            cloudLoaded = true
            return
        }
        loading = true
        lastResult = Str.t("正在读取云端…")
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { WebDavClient.list(dav) } }
            loading = false
            cloudLoaded = true
            result.onSuccess { files ->
                cloudFiles = files
                lastResult = if (files.isEmpty()) Str.t("云端还没有备份") else Str.t("云端 %d 份备份", files.size)
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                lastResult = Str.t("读取失败：%s", msg)
                toast(Str.t("读取云端失败：%s", msg))
            }
        }
    }

    /** 当前 tab 的状态行文案：切回云端时不该只剩一片空白。 */
    fun cloudSummary() {
        if (!dav.ready) {
            lastResult = Str.t("云端还没配置，先去上一页填 WebDAV 连接")
            return
        }
        lastResult = if (cloudFiles.isEmpty()) Str.t("云端还没有备份") else Str.t("云端 %d 份备份", cloudFiles.size)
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
            if (snap == null) toast(Str.t("备份内容为空")) else pendingFull = snap
            return
        }
        // 旧格式规则文件里既有 list 也有 dispatch，两个都要读
        val parsed = store.importJson(text).orEmpty()
        val dispatch = RulesCodec.decodeDispatch(text)
        if (parsed.isEmpty() && dispatch.isEmpty()) {
            toast(Str.t("文件格式不正确"))
            return
        }
        pendingApps = parsed
        pendingDispatch = dispatch
    }

    fun applyFull(snap: FullBackup.Snapshot, groups: Set<RestoreGroup>) {
        // 恢复是整包/分组写回，合并处不会逐条报结果；这里用恢复前后的 key 差集算出新增了哪几条
        val before = store.loadDispatch()
        val parsed = runCatching { SnapshotApply.applyFull(context, store, snap, groups) }.getOrNull()
        if (parsed == null) {
            toast(Str.t("恢复失败"))
            return
        }
        onApplied(parsed)
        val added = RuleMerge.addedBetween(before, store.loadDispatch())
        store.markImported(added)
        val what = if (groups.containsAll(RestoreGroup.ALL)) {
            Str.t("全部配置")
        } else {
            groups.joinToString("、") { Str.t(it.label) }
        }
        lastResult = Str.t("已恢复：%s", what) + if (added.isEmpty()) "" else Str.t(" · 新增 %d 条", added.size)
        toast(
            if (added.isEmpty()) {
                Str.t("已恢复，界面设置重开应用后生效")
            } else {
                Str.t("已恢复，") + RuleMerge.hintOf(added)
            },
        )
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
            context.startActivity(android.content.Intent.createChooser(send, Str.t("分享备份")))
        }.onFailure { toast(Str.t("分享失败：%s", it.message ?: Str.t("无可用应用"))) }
    }

    fun shareCloud(item: DavFile) {
        loading = true
        lastResult = Str.t("正在下载…")
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { WebDavClient.download(dav, item.name) } }
            loading = false
            text.onSuccess { content ->
                val dir = File(context.cacheDir, "share").apply { mkdirs() }
                val file = File(dir, item.name)
                val ok = runCatching { file.writeText(content) }.isSuccess
                if (ok) {
                    lastResult = Str.t("已下载待分享")
                    shareFile(file, item.name)
                } else {
                    lastResult = Str.t("写入临时文件失败")
                    toast(Str.t("分享失败：无法写入临时文件"))
                }
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                lastResult = Str.t("下载失败：%s", msg)
                toast(Str.t("下载失败：%s", msg))
            }
        }
    }

    NxbPageScaffold(
        title = Str.t("备份记录"),
        largeTitle = Str.t("备份记录"),
        subtitle = Str.t("点一行恢复，右上角刷新"),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
        actions = {
            GlassIconButton(
                onClick = {
                    if (tab == 0) {
                        refresh()
                        toast(Str.t("已刷新"))
                    } else {
                        loadCloud()
                    }
                },
            ) {
                Icon(NxbIcons.refresh, contentDescription = Str.t("刷新"))
            }
        },
        overlay = { bd ->
            // 组件常驻、只喂 show：退场动画要靠组件留在 composition 里才播得完
            val target = menu
            GlassPopup(
                show = target != null,
                onDismissRequest = { menu = null },
                anchorBounds = menuBounds,
                backdrop = bd,
            ) {
                if (target != null) {
                    GlassPopupItem(
                        text = Str.t("恢复这份备份"),
                        onClick = {
                            menu = null
                            when (target) {
                                is RecordTarget.Local -> {
                                    val text = runCatching { target.file.readText() }.getOrNull()
                                    if (text.isNullOrBlank()) toast(Str.t("读取失败")) else stageRestore(text)
                                }
                                is RecordTarget.Cloud -> {
                                    loading = true
                                    lastResult = Str.t("正在下载…")
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching { WebDavClient.download(dav, target.file.name) }
                                        }
                                        loading = false
                                        r.onSuccess {
                                            lastResult = Str.t("已下载，待确认")
                                            stageRestore(it)
                                        }.onFailure {
                                            val msg = it.message?.takeIf { m -> m.isNotBlank() }
                                                ?: it.javaClass.simpleName
                                            lastResult = Str.t("下载失败：%s", msg)
                                            toast(Str.t("下载失败：%s", msg))
                                        }
                                    }
                                }
                            }
                        },
                    )
                    GlassPopupItem(
                        text = Str.t("分享"),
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
                        text = Str.t("删除"),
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
                TabRowWithContour(
                    tabs = listOf(Str.t("本地"), Str.t("云端")),
                    selectedTabIndex = tab,
                    onTabSelected = { index ->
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
                    modifier = Modifier.padding(horizontal = 16.dp),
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
                item { SmallTitle(Str.t("本地备份")) }
                item {
                    GroupCard {
                        if (localFiles.isEmpty()) {
                            BasicComponent(
                                title = Str.t("还没有本地备份"),
                                summary = Str.t("回上一页点「创建备份」"),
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
                                            Str.t("本地"),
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
                item { SmallTitle(Str.t("云端备份")) }
                item {
                    GroupCard {
                        when {
                            !dav.ready -> BasicComponent(
                                title = Str.t("云端未配置"),
                                summary = Str.t("回上一页填写 WebDAV 连接"),
                                onClick = {},
                            )
                            loading && cloudFiles.isEmpty() -> BasicComponent(
                                title = Str.t("正在读取…"),
                                summary = Str.t("从云端目录列文件"),
                                onClick = {},
                            )
                            cloudFiles.isEmpty() -> BasicComponent(
                                title = Str.t("云端还没有备份"),
                                summary = Str.t("打开「本地备份后自动上传」，或回上一页手动上传"),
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
                                            Str.t("云端"),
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
                    Str.t("恢复会覆盖当前的规则与设置；删除不可撤销。"),
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    // ---------- 弹窗 ----------

    // show 交给弹窗组件：外层 let 会让组件当场被摘掉，退场动画播不出来。
    // 退场期间 pendingFull 已被置空，用 rememberLastNonNull 留住最后一份快照。
    val fullSnap = rememberLastNonNull(pendingFull)
    RestoreDialog(
        show = pendingFull != null,
        title = Str.t("恢复这份备份"),
        detail = fullSnap?.let { Str.t("备份时间 %s · 共 %d 项", recordTimeFromStamp(it.time), it.entryCount) } ?: "",
        entryCount = fullSnap?.entryCount ?: 0,
        onDismiss = { pendingFull = null },
        onConfirm = { groups ->
            val snap = fullSnap
            pendingFull = null
            if (snap != null) applyFull(snap, groups)
        },
    )

    val appsParsed = rememberLastNonNull(pendingApps)
    SimpleDialog(
        show = pendingApps != null,
        title = Str.t("导入规则"),
        text = Str.t("文件里有 %d 个应用规则、%d 条直达规则；", appsParsed?.size ?: 0, pendingDispatch.size) +
            Str.t("应用规则按包名合并；直达规则只新增不覆盖，重名的自动补 ①②③。"),
        confirmText = Str.t("导入"),
        onDismiss = {
            pendingApps = null
            pendingDispatch = emptyList()
        },
        onConfirm = {
            val parsed = appsParsed ?: return@SimpleDialog
            pendingApps = null
            val before = store.loadDispatch()
            val applied = SnapshotApply.applyRules(store, parsed, pendingDispatch)
            pendingDispatch = emptyList()
            onApplied(applied.apps)
            val added = RuleMerge.addedBetween(before, store.loadDispatch())
            store.markImported(added)
            lastResult = Str.t("新增 %d 个应用、%d 条直达规则，", applied.appAdded, applied.ruleAdded) +
                Str.t("跳过 %d 条已存在", applied.ruleSkipped)
            toast(Str.t("导入完成，") + RuleMerge.hintOf(added, applied.ruleSkipped))
        },
    )

    // 退场期间 pendingDelete 已被置空，用 rememberLastNonNull 留住最后一份
    val delTarget = rememberLastNonNull(pendingDelete)
    val delLabel = delTarget?.let { target ->
        when (target) {
            is RecordTarget.Local -> Str.t("本地备份 %s", recordTime(target.file.name, target.file.lastModified()))
            is RecordTarget.Cloud -> Str.t("云端备份 %s", target.file.name)
        }
    } ?: ""
    SimpleDialog(
        show = pendingDelete != null,
        title = Str.t("删除备份"),
        text = Str.t("确定删除 %s？删除后无法恢复。", delLabel),
        confirmText = Str.t("删除"),
        cancelText = Str.t("取消"),
        onDismiss = { pendingDelete = null },
        onConfirm = {
            val target = delTarget ?: return@SimpleDialog
            pendingDelete = null
            when (target) {
                is RecordTarget.Local -> {
                    val ok = store.deleteBackup(target.file)
                    localFiles = store.backups()
                    lastResult = if (ok) Str.t("已删除本地备份") else Str.t("删除失败")
                    toast(if (ok) Str.t("已删除") else Str.t("删除失败"))
                }
                is RecordTarget.Cloud -> {
                    loading = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching { WebDavClient.delete(dav, target.file.name) }
                        }
                        loading = false
                        r.onSuccess {
                            lastResult = Str.t("已删除云端备份")
                            toast(Str.t("已删除"))
                            loadCloud()
                        }.onFailure {
                            val msg = it.message?.takeIf { m -> m.isNotBlank() }
                                ?: it.javaClass.simpleName
                            lastResult = Str.t("删除失败：%s", msg)
                            toast(Str.t("删除失败：%s", msg))
                        }
                    }
                }
            }
        },
    )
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
        bytes < 0 -> Str.t("大小未知")
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
    return if (newest) Str.t("%s · %s · 最新", where, size) else Str.t("%s · %s", where, size)
}
