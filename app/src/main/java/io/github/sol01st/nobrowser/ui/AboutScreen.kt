package io.github.sol01st.nobrowser.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.UpdateChecker
import io.github.sol01st.nobrowser.data.UpdateNotifier
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.ui.effect.BgEffectBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AboutScreen(onBack: () -> Unit, onOpenChangelog: () -> Unit) {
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
    // 自动检查更新：默认关，打开时模块 App 启动后会自己查一次
    var autoCheck by remember { mutableStateOf(UiPrefs.autoCheckUpdate(context)) }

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

    // 深浅判断 + 流光背景采样层：logo 用 textureBlur 的 DstIn 把流光裁进字形，
    // 字色随背景实时流动（照 HyperExtreme 关于页的做法，不再用固定的预设取色）。
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val shaderSupported = remember { isRuntimeShaderSupported() }
    val surface = MiuixTheme.colorScheme.surface
    // 先铺一层不透明表面再录背景，避免 shader 透明区被 textureBlur 采成半透明色块。
    val logoBackdrop = rememberLayerBackdrop(onDrawUnderlay = { drawRect(surface) })
    val logoBlend = remember(isDark) {
        if (isDark) {
            listOf(
                BlendColorEntry(Color(0xe6a1a1a1), BlurBlendMode.ColorDodge),
                BlendColorEntry(Color(0x4de6e6e6), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af500), BlurBlendMode.Lab),
            )
        } else {
            listOf(
                BlendColorEntry(Color(0xcc4a4a4a), BlurBlendMode.ColorBurn),
                BlendColorEntry(Color(0xff4f4f4f), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af200), BlurBlendMode.Lab),
            )
        }
    }

    /**
     * 滚动相关的状态提到 scaffold 外面：顶栏标题的透明度也要读滚动进度。
     *
     * 照 HyperExtreme 关于页的布局：**标题区在滚动容器之外**。
     * 应用名 + 版本号固定不动，卡片区自己滚动；卡片滚到顶时停在顶栏下方。
     * 标题区随滚动进度渐隐并轻微缩小，免得被卡片盖住。
     */
    val density = LocalDensity.current
    // 顶栏下到标题区、标题区到卡片的两段留白
    val topGap = 80.dp
    val bottomGap = 110.dp
    var titleHeightPx by remember { mutableIntStateOf(0) }
    var viewportPx by remember { mutableIntStateOf(0) }
    var cardHeightPx by remember { mutableIntStateOf(0) }
    val titleHeight = with(density) { titleHeightPx.toDp() }
    val cardScroll = rememberScrollState()
    /**
     * 流光背景是否正在跑动画。
     *
     * 这一页同时叠了两层每帧全屏 AGSL：流光背景 + 顶栏渐进模糊（后者还要采前者）。
     * 滑动时两者每帧重算，GPU 压力叠加，手感比别的页明显「有阻力」。
     * 滚动期间把流光冻住（着色器仍画，但不再逐帧插值颜色），滚动结束再恢复动画 ——
     * 视觉上察觉不到，卡顿就没了。
     */
    var scrolling by remember { mutableStateOf(false) }
    // 停止滚动后延迟一小会儿再恢复动画：手势惯性滑完时 scrollState 还在动，
    // 立刻恢复会又卡一下。
    LaunchedEffect(scrolling) {
        if (scrolling) {
            delay(220)
            scrolling = false
        }
    }
    // 监听滚动：开始滑就冻住流光，停了 220ms 后恢复。
    LaunchedEffect(cardScroll) {
        snapshotFlow { cardScroll.value }
            .distinctUntilChanged()
            .collect { scrolling = true }
    }
    /**
     * 折叠行程：内容上滑多少算完全折叠。
     *
     * 顶栏的大标题是空的（应用名单独画在内容层），miuix 默认的行程只有一行空文字那么短，
     * 紧凑标题会立刻出现、渐进模糊带也来不及渐变。这里给一个固定行程，
     * 并让**顶栏折叠进度与标题淡出进度用同一个分母**，两者严格对应：
     *   · 顶栏折叠进度 = 卡片已滚距离 / foldTravel
     *   · 应用名淡出   = 同一个进度，0.05 → 0.20 淡完
     *   · 紧凑标题     = miuix 的 collapsedFraction * 3 >= 1，即进度到 1/3 才出现
     * 1/3 在 0.20 之后，所以紧凑标题出现时应用名已经淡出了。
     */
    val foldTravel = 280.dp
    // 滚动进度：与顶栏折叠同一个分母。
    // derivedStateOf 只通知读它的图层，不会每帧重组整页。
    val progress = remember(density, foldTravel) {
        derivedStateOf {
            val px = with(density) { foldTravel.toPx() }
            if (px <= 0f) 0f else (cardScroll.value / px).coerceIn(0f, 1f)
        }
    }

    // 对标 KSU：展开态大标题为空（只有返回箭头），上滑折叠后顶栏显示紧凑标题「版本信息」
    val scrollBehavior = MiuixScrollBehavior()
    /**
     * 顶栏折叠进度**跟着卡片滚动走**，而不是各走各的。
     *
     * miuix 默认的嵌套滚动连接会先吃掉上滑量去折叠顶栏，卡片反而不动 ——
     * 那紧凑标题会在应用名还看得见的时候就出现。这里改成：
     * 卡片先滚，顶栏的 `heightOffset` 按卡片已滚距离等比推进，
     * 于是「应用名淡出 → 紧凑标题出现 → 渐进模糊带渐变」是同一个进度的三个阶段。
     */
    NxbPageScaffold(
        title = "版本信息",
        largeTitle = "",
        scrollBehavior = scrollBehavior,
        foldTravel = foldTravel,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
    ) { barHeight ->
        BgEffectBackground(
            dynamicBackground = true,
            // 滚动时停掉着色器的逐帧动画循环：这一页还叠了顶栏渐进模糊，
            // 两层每帧全屏 AGSL 叠加起来滑动明显比别的页卡。
            // 只是不逐帧重绘，画面保留当前状态，视觉上察觉不到。
            animate = !scrolling,
            modifier = Modifier.fillMaxSize(),
            bgModifier = if (shaderSupported) Modifier.layerBackdrop(logoBackdrop) else Modifier,
            isFullSize = true,
        ) {
            // 底部留白：让卡片能滑到**顶栏下沿**就停住（不越过折叠标题）。
            // 留白 = 视口高 - 卡片高 - 顶栏高，于是 maxScroll = 标题区总高，
            // 滚到底时卡片顶正好压在顶栏下面，顶栏的渐进模糊带能采到它的顶部。
            val bottomFill = with(density) {
                (viewportPx - cardHeightPx - barHeight.toPx()).coerceAtLeast(0f).toDp()
            }
            Box(Modifier.fillMaxSize()) {
                // 固定标题区：位置不动，只按进度渐隐缩小
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = barHeight + topGap)
                        .onSizeChanged { titleHeightPx = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppText(
                        text = "ExLink",
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (shaderSupported) Color.White else MiuixTheme.colorScheme.onSurface,
                        modifier = (if (shaderSupported) {
                            Modifier.textureBlur(
                                backdrop = logoBackdrop,
                                shape = RoundedCornerShape(0.dp),
                                blurRadius = 60f,
                                colors = BlurDefaults.blurColors(blendColors = logoBlend),
                                contentBlendMode = ComposeBlendMode.DstIn,
                            )
                        } else {
                            Modifier
                        }).graphicsLayer {
                            // 大标题：0.20 → 0.35 淡出 + 缩到 95%
                            val k = ((progress.value - 0.20f) / 0.15f).coerceIn(0f, 1f)
                            alpha = 1f - k
                            scaleX = 1f - k * 0.05f
                            scaleY = 1f - k * 0.05f
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    AppText(
                        text = "v" + BuildConfig.VERSION_NAME,
                        fontSize = 15.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.graphicsLayer {
                            // 版本号比大标题更早淡出（0.05 → 0.20）
                            val k = ((progress.value - 0.05f) / 0.15f).coerceIn(0f, 1f)
                            alpha = 1f - k
                            scaleX = 1f - k * 0.05f
                            scaleY = 1f - k * 0.05f
                        },
                    )
                }

                // 卡片区：整屏滚动。内容从顶栏底下穿过，顶栏的渐进模糊才有东西可采。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewportPx = it.height },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // 顶栏折叠进度跟卡片滚动走：卡片先滚，顶栏的 heightOffset
                            // 再按已滚距离等比推进。这里用自定义连接器而不是 miuix 的
                            // —— 默认连接器会先吃掉上滑量去折叠顶栏，卡片反而不动。
                            .nestedScroll(
                                remember(cardScroll, scrollBehavior) {
                                    object : NestedScrollConnection {
                                        override fun onPostScroll(
                                            consumed: Offset,
                                            available: Offset,
                                            source: NestedScrollSource,
                                        ): Offset {
                                            val state = scrollBehavior.state
                                            val limit = state.heightOffsetLimit
                                            if (limit == 0f) return Offset.Zero
                                            // 卡片已滚的距离 → 顶栏折叠量
                                            val ratio = (cardScroll.value / -limit).coerceIn(0f, 1f)
                                            val old = state.heightOffset
                                            state.heightOffset = limit * ratio
                                            return Offset(0f, state.heightOffset - old)
                                        }
                                    }
                                },
                            )
                            .verticalScroll(cardScroll),
                    ) {
                        // 占位：让卡片初始位置在标题区下方（顶栏高度 + 两段留白）
                        Spacer(Modifier.height(barHeight + topGap + titleHeight + bottomGap))
                        Box(Modifier.onSizeChanged { cardHeightPx = it.height }) {
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                            ) {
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
                                    title = "自动检查更新",
                                    summary = "启动时检查 GitHub 最新版本",
                                    endActions = {
                                        Switch(
                                            checked = autoCheck,
                                            onCheckedChange = { on ->
                                                autoCheck = on
                                                UiPrefs.setAutoCheckUpdate(context, on)
                                                if (on) {
                                                    // 刚打开就查一次，省得等下次冷启动
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
                                                        if (result is UpdateChecker.Result.Newer) {
                                                            UpdateChecker.saveLatest(context, result.version)
                                                            UpdateNotifier.notifyNewVersion(context, result.version)
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    },
                                )
                                GroupDivider(startIndent = 16.dp)
                                BasicComponent(
                                    title = "更新日志",
                                    summary = "查看历史版本的更新内容",
                                    endActions = { NxbArrow() },
                                    onClick = onOpenChangelog,
                                )
                                GroupDivider(startIndent = 16.dp)
                                BasicComponent(
                                    title = "项目主页",
                                    summary = "SoL01St/exlinkdev",
                                    endActions = { NxbArrow() },
                                    onClick = { openUrl("https://github.com/SoL01St/exlinkdev") },
                                )
                            }
                        }
                        Spacer(Modifier.height(bottomFill))
                    }
                }
            }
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
