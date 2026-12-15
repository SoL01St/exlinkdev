package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.AutoBackup
import io.github.sol01st.nobrowser.data.BackupStatus
import io.github.sol01st.nobrowser.data.CloudBackupPrefs
import io.github.sol01st.nobrowser.data.DavConfig
import io.github.sol01st.nobrowser.data.FullBackup
import io.github.sol01st.nobrowser.data.RestoreGroup
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.SnapshotApply
import io.github.sol01st.nobrowser.data.WebDavClient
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
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 备份与恢复。
 *
 * 这一页只做「动作入口」：创建、打开记录、配云端、导入导出；
 * 具体挑哪一份备份、恢复还是删除，交给 [BackupRecordsScreen]。
 * 备份内容是全量配置（规则 + 全部开关 + 主题通知等），由 [FullBackup] 打包。
 */
@Composable
fun BackupScreen(
    apps: List<TargetApp>,
    store: RuleStore,
    /** 由 AppRoot 持有：进「导出规则」再返回时，这一页的滚动位置才留得住。 */
    listState: LazyListState,
    /** 顶栏折叠量同样提到外层，不然返回来大标题又展开、列表看着又挪了一截。 */
    barState: TopAppBarState,
    onBack: () -> Unit,
    onOpenRecords: () -> Unit,
    /** 进「导出规则」选择页：勾选单条或多条，分开列出接管规则与直达规则。 */
    onOpenExportRules: () -> Unit,
    onRestore: (List<TargetApp>) -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = MiuixScrollBehavior(state = barState)

    fun toast(msg: String) = HintState.show(msg)

    var localFiles by remember { mutableStateOf(store.backups()) }
    var localState by remember { mutableStateOf(BackupStatus.local(context)) }
    var cloudState by remember { mutableStateOf(BackupStatus.cloud(context)) }
    var dav by remember { mutableStateOf(CloudBackupPrefs.load(context)) }
    var autoUpload by remember { mutableStateOf(CloudBackupPrefs.autoUpload(context)) }
    var dialogOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf("") }
    // 创建期间锁住入口：连点会连着挤掉旧备份（每创建一次按上限删最旧的一份）
    var creating by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf("") }
    var confirmClearCloud by remember { mutableStateOf(false) }
    var autoEnabled by remember { mutableStateOf(AutoBackup.enabled(context)) }
    var autoFreq by remember { mutableStateOf(AutoBackup.freq(context)) }
    var autoWifi by remember { mutableStateOf(AutoBackup.wifiOnly(context)) }

    var pendingFull by remember { mutableStateOf<FullBackup.Snapshot?>(null) }
    var pendingApps by remember { mutableStateOf<List<TargetApp>?>(null) }
    /** 规则文件里带的直达规则，和 [pendingApps] 一起进导入确认。 */
    var pendingDispatch by remember { mutableStateOf<List<DispatchRule>>(emptyList()) }

    fun reloadStates() {
        localFiles = store.backups()
        localState = BackupStatus.local(context)
        cloudState = BackupStatus.cloud(context)
    }

    /** 把文本当成备份内容：全量的走全量恢复，旧格式的走规则导入。 */
    fun stageRestore(text: String) {
        if (FullBackup.isFull(text)) {
            val snap = FullBackup.decode(text)
            if (snap == null) toast("备份内容为空") else pendingFull = snap
            return
        }
        // 旧格式规则文件里既有 list 也有 dispatch，两个都要读，否则导出的直达规则恢复不回来
        val parsed = store.importJson(text).orEmpty()
        val dispatch = RulesCodec.decodeDispatch(text)
        if (parsed.isEmpty() && dispatch.isEmpty()) {
            toast("文件格式不正确")
            return
        }
        if (RulesCodec.schemaVersionOf(text) > RulesCodec.SCHEMA_VERSION) {
            toast("备份来自更高版本，部分字段会被忽略")
        }
        pendingApps = parsed
        pendingDispatch = dispatch
    }

    fun createSnapshot() {
        if (creating) return
        creating = true
        val file = runCatching { store.backup() }.getOrNull()
        creating = false
        if (file == null) {
            BackupStatus.recordLocal(context, System.currentTimeMillis(), "创建失败")
            reloadStates()
            toast("创建备份失败")
            return
        }
        BackupStatus.recordLocal(context, FullBackup.timeOf(file.name).takeIf { it > 0L }
            ?: System.currentTimeMillis())
        reloadStates()
        toast("已创建 ${file.name}")
        if (!autoUpload) return
        if (!dav.ready) {
            toast("已创建，云端未配置")
            return
        }
        busy = "正在上传…"
        scope.launch {
            val content = file.readText()
            val result = withContext(Dispatchers.IO) {
                runCatching { WebDavClient.upload(dav, file.name, content) }
            }
            busy = ""
            result.onSuccess {
                BackupStatus.recordCloud(context, System.currentTimeMillis())
                cloudState = BackupStatus.cloud(context)
                lastResult = "已创建并上传：${file.name}"
                toast("已上传")
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                BackupStatus.recordCloud(context, System.currentTimeMillis(), msg)
                cloudState = BackupStatus.cloud(context)
                lastResult = "上传失败：$msg"
                toast("上传失败：$msg")
            }
        }
    }

    fun testConnection() {
        if (busy.isNotEmpty()) return
        if (!dav.ready) {
            toast("请填写服务器、账号和密码")
            dialogOpen = true
            return
        }
        busy = "正在测试连接…"
        testResult = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { WebDavClient.test(dav) } }
            busy = ""
            result.onSuccess {
                testResult = "可用 · ${timeShort(System.currentTimeMillis())}"
                toast("连接正常")
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                testResult = "失败 · $msg"
                toast("连接失败：$msg")
            }
        }
    }

    // ---------- 系统文件选择器 ----------
    val exportFullLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(FullBackup.encode(context).toByteArray())
                } ?: error("no stream")
            }.isSuccess
            toast(if (ok) "已导出完整配置" else "导出失败")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) toast("读取文件失败") else stageRestore(text)
    }

    NxbPageScaffold(
        title = "备份与恢复",
        largeTitle = "备份与恢复",
        subtitle = "本地与 WebDAV 云端",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = "返回")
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
            // ===== 备份 =====
            item { SmallTitle("备份") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "创建备份",
                        summary = if (creating) {
                            "正在写入…"
                        } else {
                            lastBackupSummary(
                                localState,
                                cloudState,
                                localFiles.firstOrNull()?.let { FullBackup.timeOf(it.name) } ?: 0L,
                            )
                        },
                        onClick = { createSnapshot() },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "备份记录",
                        summary = if (localFiles.isEmpty()) {
                            "还没有本地备份"
                        } else {
                            "本地 ${localFiles.size} 份 · 可恢复 / 分享 / 删除"
                        },
                        endActions = { NxbArrow() },
                        onClick = onOpenRecords,
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "从文件恢复",
                        summary = "系统文件选择器，自动识别完整配置或旧版规则",
                        onClick = {
                            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                    )
                }
            }

            // ===== 云端 =====
            item { SmallTitle("云端 WebDAV") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "WebDAV 连接",
                        summary = if (dav.ready) {
                            dav.server.trim().removePrefix("https://").removePrefix("http://")
                        } else {
                            "未配置 · 点此填写"
                        },
                        endActions = { NxbArrow() },
                        onClick = { dialogOpen = true },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "测试连接",
                        summary = when {
                            busy.isNotEmpty() -> busy
                            testResult.isNotBlank() -> testResult
                            else -> "确认地址、账号与目录可用"
                        },
                        enabled = busy.isEmpty(),
                        onClick = { testConnection() },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "创建后自动上云",
                        summary = if (!autoUpload) {
                            "开启后创建备份会同时上传"
                        } else if (!dav.ready) {
                            "云端未配置，暂不会上传"
                        } else {
                            "每次创建备份顺手推一份到云端目录"
                        },
                        endActions = {
                            Switch(
                                checked = autoUpload,
                                onCheckedChange = { on ->
                                    autoUpload = on
                                    CloudBackupPrefs.setAutoUpload(context, on)
                                    if (on && !dav.ready) toast("云端未配置")
                                },
                            )
                        },
                    )
                    if (dav.ready) {
                        GroupDivider()
                        BasicComponent(
                            title = "移除云端配置",
                            summary = "清掉地址、账号、密码与自动上传",
                            onClick = { confirmClearCloud = true },
                        )
                    }
                    if (lastResult.isNotBlank()) {
                        GroupDivider()
                        BasicComponent(
                            title = "最近一次",
                            summary = lastResult,
                            enabled = false,
                            onClick = {},
                        )
                    }
                }
            }

            // ===== 自动备份 =====
            item { SmallTitle("自动备份") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "自动备份",
                        summary = when {
                            !autoEnabled -> "开启后按周期自动备份"
                            else -> "周期 ${
                                AutoBackup.freqLabel(autoFreq)
                            } · 本地备份${if (autoUpload && dav.ready) "并上传云端" else ""}"
                        },
                        endActions = {
                            Switch(
                                checked = autoEnabled,
                                onCheckedChange = { on ->
                                    autoEnabled = on
                                    AutoBackup.setEnabled(context, on)
                                },
                            )
                        },
                    )
                    if (autoEnabled) {
                        GroupDivider()
                        GlassDropdownPreference(
                            title = "备份周期",
                            items = AutoBackup.FREQS.map { AutoBackup.freqLabel(it) },
                            selectedIndex = AutoBackup.FREQS.indexOf(autoFreq).coerceAtLeast(0),
                            backdrop = LocalGlassBackdrop.current,
                            onSelectedIndexChange = { index ->
                                val freq = AutoBackup.FREQS.getOrElse(index) { AutoBackup.FREQ_DAILY }
                                autoFreq = freq
                                AutoBackup.setFreq(context, freq)
                            },
                        )
                        GroupDivider()
                        BasicComponent(
                            title = "仅在 Wi-Fi 上传",
                            summary = if (autoWifi) {
                                "移动网络下只备份本地，不上传云端"
                            } else {
                                "任何网络都尝试上传云端"
                            },
                            endActions = {
                                Switch(
                                    checked = autoWifi,
                                    onCheckedChange = { on ->
                                        autoWifi = on
                                        AutoBackup.setWifiOnly(context, on)
                                    },
                                )
                            },
                        )
                    }
                }
            }
            item {
                AppText(
                    "闹钟由系统统一排队，省电策略下可能晚几个小时；应用被完全冻结时这一轮会跳过。",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            // ===== 文件导出 =====
            item { SmallTitle("文件导出") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "导出规则",
                        summary = "勾选单条或多条，接管应用与规则分开选",
                        onClick = onOpenExportRules,
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "导出完整配置",
                        summary = "规则 + 全部设置项，自己留档",
                        onClick = { exportFullLauncher.launch(FullBackup.fileName()) },
                    )
                }
            }

            item {
                AppText(
                    "备份是明文 JSON，含规则与设置（不含 WebDAV 密码）。" +
                        "密码用系统 Keystore 加密后存在应用私有目录。",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }

    // show 交给弹窗组件：外层 if 会让组件当场被摘掉，退场动画播不出来
    DavConfigDialog(
        show = dialogOpen,
        initial = dav,
        onDismiss = { dialogOpen = false },
        onSave = { cfg ->
            dialogOpen = false
            CloudBackupPrefs.save(context, cfg)
            dav = cfg
            testResult = ""
            toast("连接设置已保存")
        },
    )

    // 退场期间 pendingFull 已被置空，用 rememberLastNonNull 留住最后一份快照
    val fullSnap = rememberLastNonNull(pendingFull)
    RestoreDialog(
            show = fullSnap != null,
            title = "恢复完整配置",
            detail = fullSnap?.let { "备份时间 ${timeFull(it.time)} · 共 ${it.entryCount} 项" } ?: "",
            entryCount = fullSnap?.entryCount ?: 0,
            onDismiss = { pendingFull = null },
            onConfirm = { groups ->
                val snap = fullSnap ?: return@RestoreDialog
                pendingFull = null
                // 分组/整包恢复在合并处不逐条报结果，用恢复前后的 key 差集算出新增了哪几条
                val before = store.loadDispatch()
                val parsed = runCatching {
                    SnapshotApply.applyFull(context, store, snap, groups)
                }.getOrNull()
                if (parsed == null) {
                    toast("恢复失败")
                } else {
                    onRestore(parsed)
                    reloadStates()
                    val added = RuleMerge.addedBetween(before, store.loadDispatch())
                    store.markImported(added)
                    lastResult = "已恢复：${
                        if (groups.containsAll(RestoreGroup.ALL)) {
                            "全部配置"
                        } else {
                            groups.joinToString("、") { it.label }
                        }
                    }" + if (added.isEmpty()) "" else " · 新增 ${added.size} 条"
                    toast(
                        if (added.isEmpty()) {
                            "已恢复，界面设置重开应用后生效"
                        } else {
                            "已恢复，" + RuleMerge.hintOf(added)
                        },
                    )
                }
            },
        )

    SimpleDialog(
            show = confirmClearCloud,
            title = "移除云端配置",
            text = "会清掉 WebDAV 地址、账号、密码和「创建后自动上云」开关。\n\n" +
                "云端目录里已有的备份文件不会被删除，下次重新填好连接还能继续用。",
            confirmText = "移除",
            cancelText = "取消",
            onDismiss = { confirmClearCloud = false },
            onConfirm = {
                confirmClearCloud = false
                CloudBackupPrefs.clear(context)
                dav = DavConfig()
                autoUpload = false
                testResult = ""
                lastResult = "已移除云端配置"
                toast("已移除")
            },
        )

    val appsParsed = rememberLastNonNull(pendingApps)
    SimpleDialog(
            show = appsParsed != null,
            title = "导入规则",
            text = "文件里有 ${appsParsed?.size ?: 0} 个应用规则、${pendingDispatch.size} 条规则；" +
                "应用规则按包名合并；规则只新增不覆盖，重名自动补 ①②③。",
            confirmText = "导入",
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
                onRestore(applied.apps)
                reloadStates()
                val added = RuleMerge.addedBetween(before, store.loadDispatch())
                store.markImported(added)
                toast(
                    "新增 ${applied.appAdded} 个应用、" +
                        RuleMerge.hintOf(added, applied.ruleSkipped),
                )
            },
        )
    }

/** WebDAV 连接设置：一个对话框四行输入，密码掩码可切换。 */
@Composable
private fun DavConfigDialog(
    show: Boolean,
    initial: DavConfig,
    onDismiss: () -> Unit,
    onSave: (DavConfig) -> Unit,
) {
    var server by remember { mutableStateOf(initial.server) }
    var user by remember { mutableStateOf(initial.user) }
    var pass by remember { mutableStateOf(initial.pass) }
    var dir by remember { mutableStateOf(initial.dir) }

    AppDialog(show = show, onDismiss = onDismiss) {
        AppText("WebDAV 连接", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        AppText(
            "坚果云：账号填邮箱，密码填「应用密码」而非登录密码。",
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DavField(
                label = "服务器地址",
                value = server,
                onValueChange = { server = it },
            )
            DavField(
                label = "账号 / 邮箱",
                value = user,
                onValueChange = { user = it },
            )
            DavField(
                label = "密码 / 应用密码",
                value = pass,
                password = true,
                onValueChange = { pass = it },
            )
            DavField(
                label = "远程目录",
                value = dir,
                onValueChange = { dir = it },
            )
        }
        Spacer(Modifier.height(14.dp))
        DialogActions {
            DialogAction("取消", onClick = onDismiss)
            DialogAction(
                "保存",
                primary = true,
                onClick = {
                    onSave(
                        DavConfig(
                            server = server.trim(),
                            user = user.trim(),
                            pass = pass.trim(),
                            dir = dir.trim().ifBlank { DavConfig.DEFAULT_DIR },
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun DavField(
    label: String,
    value: String,
    password: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    var revealed by remember { mutableStateOf(false) }
    val dark = LocalDarkTheme.current
    val fill = if (dark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.05f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            useLabelAsPlaceholder = true,
            singleLine = true,
            visualTransformation = if (password && !revealed) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            colors = TextFieldDefaults.textFieldColors(
                backgroundColor = fill,
                labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            ),
            modifier = Modifier
                .weight(1f)
                .border(
                    width = 0.5.dp,
                    color = MiuixTheme.colorScheme.outline,
                    shape = RoundedCornerShape(TextFieldDefaults.CornerRadius),
                ),
        )
        if (password) {
            AppText(
                if (revealed) "隐藏" else "显示",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .clickable { revealed = !revealed },
            )
        }
    }
}

/**
 * 「上次本地 / 上次云端」压成一行，放在「创建备份」下面。
 *
 * 没有记录时（比如刚更新版本、或者备份是旧版创建的）退回用最新那份备份的文件时间，
 * 免得明明有备份却显示「未备份」。
 */
private fun lastBackupSummary(
    local: BackupStatus.Entry?,
    cloud: BackupStatus.Entry?,
    fallbackLocal: Long,
): String {
    val parts = mutableListOf<String>()
    val localTime = local?.time ?: fallbackLocal
    parts += when {
        localTime <= 0L -> "本地 未备份"
        local == null -> "本地 ${timeShort(localTime)}"
        else -> "本地 ${timeShort(localTime)}${if (local.ok) "" else " 失败"}"
    }
    if (cloud != null) {
        parts += "云端 ${timeShort(cloud.time)}${if (cloud.ok) "" else " 失败"}"
    }
    return parts.joinToString(" · ")
}

private fun timeShort(stamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(stamp))

private fun timeFull(stamp: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(stamp))
