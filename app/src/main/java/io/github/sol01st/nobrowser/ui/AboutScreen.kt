package io.github.sol01st.nobrowser.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.core.Str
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
    // note 存的是「原文键 + 可选参数」，取用时再翻译：
    // 直接存翻译结果的话，切语言后这行会停在旧语言。
    var note by remember {
        mutableStateOf<Pair<String, Any?>?>(latest?.let { Pair("发现新版本 %s，点击查看", it) })
    }
    // 弹窗只在当次检查后弹，不持久化，避免每次进页面都弹
    var pendingUpdate by remember { mutableStateOf<UpdateChecker.Result.Newer?>(null) }
    // 自动检查更新：默认开，模块 App 启动后会自己查一次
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
                    note = Pair("发现新版本 %s，点击查看", result.version)
                    UpdateChecker.saveLatest(context, result.version)
                    // 不直接跳网页：先弹选择，用户决定去不去
                    pendingUpdate = result
                }

                UpdateChecker.Result.Latest -> {
                    latest = null
                    note = Pair("已是最新版本", null)
                    UpdateChecker.clearLatest(context)
                }

                is UpdateChecker.Result.Failed -> {
                    latest = null
                    note = Pair("检查失败：%s", result.reason)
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
    // 对标 KSU：展开态大标题为空（只有返回箭头），上滑折叠后顶栏显示紧凑标题「版本信息」
    val scrollBehavior = MiuixScrollBehavior()
    /**
     * 滚动进度：应用名/版本号的淡出、顶栏紧凑标题的淡入、背景变暗，全部由它驱动。
     *
     * ⚠️ 之前用的是 miuix 的 `collapsedFraction`（顶栏折叠进度），踩了坑：
     * 它的分母 `heightOffsetLimit` 是**大标题实测高度**，而这页的大标题是
     * 一行不可见占位 ⇒ 行程只有一行文字那么长 ⇒ 手指一滑进度直接冲到 1，
     * 表现为「应用名一滑就没」。所以进度必须来自**实际滚动量**，与顶栏折叠解耦
     * （这是 KernelSU 关于页 `AboutMiuix.kt` 的做法）。
     *
     * `travel` = 卡片已滚距离 + 顶栏折叠吃掉的那部分 = 手指走过的总距离。
     */
    val travel: State<Float> = remember(cardScroll, scrollBehavior) {
        derivedStateOf {
            cardScroll.value + (-scrollBehavior.state.heightOffset)
        }
    }
    /** 版本号淡出进度：先走一段（标题区高度的一部分），版本号淡完。 */
    val versionFade: State<Float> = remember(travel) {
        derivedStateOf {
            val stage = (titleHeightPx * 0.55f).coerceAtLeast(1f)
            (travel.value / stage).coerceIn(0f, 1f)
        }
    }
    /**
     * 应用名淡出进度：版本号淡完后开始。
     * 顶栏紧凑标题用同一个进度反向淡入 ⇒ 应用名淡完时标题刚好淡入，无缝交接。
     */
    val nameFade: State<Float> = remember(travel) {
        derivedStateOf {
            val stage1 = (titleHeightPx * 0.55f).coerceAtLeast(1f)
            val stage2 = (titleHeightPx * 0.80f).coerceAtLeast(1f)
            ((travel.value - stage1) / stage2).coerceIn(0f, 1f)
        }
    }    /**
     * 流光背景是否正在跑动画。
     *
     * 这一页同时叠了两层每帧全屏 AGSL：流光背景 + 顶栏渐进模糊（后者还要采前者）。
     * 滑动时两者每帧重算，GPU 压力叠加，手感比别的页明显「有阻力」。
     * 滚动期间把流光冻住（着色器仍画，但不再逐帧重绘），滚动结束再恢复动画 ——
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
     * 顶栏折叠进度**跟着卡片滚动走**，而不是各走各的。
     *
     * miuix 默认的嵌套滚动连接会先吃掉上滑量去折叠顶栏，卡片反而不动 ——
     * 那紧凑标题会在应用名还看得见的时候就出现。这里改成：
     * 卡片先滚，顶栏的 `heightOffset` 按卡片已滚距离等比推进，
     * 于是「应用名淡出 → 紧凑标题出现 → 渐进模糊带渐变」是同一个进度的三个阶段。
     */
    NxbPageScaffold(
        title = Str.t("版本信息"),
        // 大标题留一个**不可见的占位**：miuix 的折叠行程取自大标题实测高度，
        // 大标题为空时行程只有一行空文字那么短 ⇒ 折叠进度一滚就满，
        // 紧凑标题立刻出现、渐进模糊带也来不及渐变。
        // 占位不可见，但高度就是折叠行程，紧凑标题与渐进模糊随它自然变化。
        //
        // ⚠️ 不要用「覆写 heightOffsetLimit」的办法改行程：miuix 在大标题测量时
        // （onSizeChanged）会写这个值，两边每帧互相覆写 ⇒ heightOffset 被反复
        // 按不同分母 coerce，滚动增量被吃掉，表现为「一滑只能滑一点」。
        largeTitle = " ",
        scrollBehavior = scrollBehavior,
        // 顶栏标题跟着应用名淡出的进度**反向淡入**：
        // 应用名完全淡出时标题刚好完全出现，两者无缝交接，不再是「突然蹦出来」。
        titleAlpha = {
            val k = nameFade.value
            k.coerceIn(0f, 1f)
        },
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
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
            // 背景随滚动进度变暗（照 KSU 关于页 `alpha = { 1f - scrollProgress }`）：
            // 应用名淡出的同时流光背景也退到后面去，标题区不会一直抢眼。
            alpha = { (1f - nameFade.value * 0.45f).coerceIn(0f, 1f) },
        ) {
            // 底部留白：让卡片能滑到**顶栏下沿**就停住（不越过折叠标题）。
            //
            // ⚠️ 这里要用**折叠态**的顶栏高度，不是展开态的：
            // 卡片最终停在 viewport - cardHeight - bottomFill 处，用展开态高度算的话
            // 卡片会停在展开顶栏的高度上（比折叠态高一大截），底下空出一片。
            //
            // 折叠态顶栏 = 状态栏高度 + miuix 的 CollapsedHeight(52dp)。
            val collapsedBarPx = with(density) {
                WindowInsets.systemBars.getTop(density).toDp().toPx() + 52.dp.toPx()
            }
            val bottomFill = with(density) {
                (viewportPx - cardHeightPx - collapsedBarPx).coerceAtLeast(0f).toDp()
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
                            // 应用名：在「版本号淡完」之后开始淡出，同时缩到 95%
                            val k = nameFade.value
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
                            // 版本号：最先淡出
                            val k = versionFade.value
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
                            // 用 miuix 官方的连接器：它先把上滑量吃掉去折叠顶栏，
                            // 卡片再滚剩下的量 —— 这就是别的页面「一滑到底」的关键。
                            // 连接器必须包在滚动容器**外面**：verticalScroll 会吃掉滚动增量，
                            // 放在内侧的话顶栏收不到任何滚动量，永远不会折叠。
                            .nestedScroll(scrollBehavior.nestedScrollConnection)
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
                                    title = if (checking) Str.t("正在检查…") else Str.t("检查更新"),
                                    summary = note?.let { (key, arg) ->
                                        if (arg != null) Str.t(key, arg) else Str.t(key)
                                    } ?: if (latest != null) Str.t("发现新版本 %s", latest) else Str.t("从 GitHub 获取最新版本号"),
                                    enabled = !checking,
                                    endActions = { NxbArrow() },
                                    onClick = { checkUpdate() },
                                )
                                GroupDivider(startIndent = 16.dp)
                                BasicComponent(
                                    title = Str.t("自动检查更新"),
                                    summary = Str.t("启动时检查 GitHub 最新版本"),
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
                                    title = Str.t("更新日志"),
                                    summary = Str.t("查看历史版本的更新内容"),
                                    endActions = { NxbArrow() },
                                    onClick = onOpenChangelog,
                                )
                                GroupDivider(startIndent = 16.dp)
                                BasicComponent(
                                    title = Str.t("项目主页"),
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

    // show 交给 AppDialog：外层 let 会让组件当场被摘掉，退场动画播不出来
    AppDialog(show = pendingUpdate != null, onDismiss = { pendingUpdate = null }) {
        val update = pendingUpdate
        if (update != null) {
            AppText(Str.t("发现新版本"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText(Str.t("最新版本 %s", update.version), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                AppText(Str.t("当前版本 %s", BuildConfig.VERSION_NAME), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.height(4.dp))
                AppText(Str.t("下载慢或打不开时，试试「国内镜像」。"), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Spacer(Modifier.height(16.dp))
            DialogActions {
                DialogAction(Str.t("取消"), onClick = { pendingUpdate = null })
                DialogAction(Str.t("国内镜像"), onClick = {
                    pendingUpdate = null
                    openUrl(UpdateChecker.MIRROR_PAGE)
                })
                DialogAction(Str.t("前往下载"), primary = true, onClick = {
                    pendingUpdate = null
                    openUrl(update.url)
                })
            }
        }
    }
}
