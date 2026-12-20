package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.core.OpenIntent
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.TextRules
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.data.CloudRules
import io.github.sol01st.nobrowser.data.fetchOfficial
import io.github.sol01st.nobrowser.data.RuleInstaller
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.DispatchAudit
import io.github.sol01st.nobrowser.data.DispatchSort
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.data.ScopeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import androidx.compose.ui.state.ToggleableState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 启动方式的界面文案。 */
internal fun actionLabel(action: String): String = when (action) {
    DispatchRule.OPEN_SEND -> Str.t("分享方式")
    DispatchRule.OPEN_SCHEME -> Str.t("自定义 Scheme")
    DispatchRule.OPEN_COPY -> Str.t("复制后启动")
    else -> Str.t("直接启动")
}

/**
 * 列表行尾的触发来源徽标。
 *
 * 默认的「点击与复制」不占位：列表里绝大多数都是它，每行再标一遍只是噪音。
 */
internal fun sourceLabel(source: String): String = when (source) {
    DispatchRule.FROM_CLICK -> Str.t("仅点击")
    DispatchRule.FROM_COPY -> Str.t("仅复制")
    else -> ""
}

/** 匹配模式的界面文案。 */
internal fun matchLabel(mode: String): String = when (mode) {
    DispatchRule.MATCH_EXACT -> Str.t("精确匹配")
    DispatchRule.MATCH_REGEX -> Str.t("正则表达式")
    DispatchRule.MATCH_TEXT -> Str.t("文本匹配")
    DispatchRule.MATCH_KEYWORD -> Str.t("包含关键词")
    else -> Str.t("域名匹配")
}

/** 摘要里把多行匹配内容压成一行。 */
internal fun matchSummary(match: String): String =
    match.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / ")

/**
 * 匹配精度：数值越大越具体，只在「整理」排序和列表徽标里用。
 *
 * 只有域名匹配能静态判断精度——域名段数越多，覆盖范围越窄：
 * `pan.baidu.com` 只命中这一个子域，`meituan.com` 会连带 `waimai.meituan.com`。
 * 正则和文本没法静态算出宽窄，各占一个固定档位，不做「猜的排序」。
 */
private fun precisionOf(rule: DispatchRule): Int {
    if (rule.matchMode == DispatchRule.MATCH_EXACT) return 5
    if (rule.matchMode == DispatchRule.MATCH_REGEX) return 3
    if (rule.matchMode == DispatchRule.MATCH_TEXT) return 1
    if (rule.matchMode == DispatchRule.MATCH_KEYWORD) return 1
    val patterns = rule.match.split('\n')
        .flatMap { line -> line.split(',', '，', ' ', '\t', '、') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    // 一条规则写多个域名时取最具体的那个：只要有一个能命中，这条就算那个精度
    val segs = patterns.maxOfOrNull { p ->
        p.lowercase()
            .removePrefix("http://").removePrefix("https://")
            .removePrefix("=").removePrefix("*.")
            .substringBefore('/').substringBefore('?')
            .count { it == '.' } + 1
    } ?: 1
    return when {
        segs >= 3 -> 4
        segs == 2 -> 2
        else -> 1
    }
}

/** 列表摘要里的精度徽标。 */
private fun precisionLabel(rule: DispatchRule): String = when (precisionOf(rule)) {
    5 -> Str.t("精确")
    4 -> Str.t("子域")
    3 -> Str.t("正则")
    2 -> Str.t("域名")
    else -> Str.t("泛匹配")
}

/**
 * 规则排序比较器。
 *
 * 整理和「新增规则插入位置」共用同一个：两处各写一份比较逻辑迟早会漂移，
 * 表现就是列表按拼音排着，新加的那条却按另一套规矩钻到中间。
 */
private fun dispatchComparator(
    sort: DispatchSort,
    names: Map<String, String>,
): Comparator<DispatchRule> {
    val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
    return Comparator { a, b ->
        var r = 0
        if (sort.precision) r = precisionOf(b) - precisionOf(a)
        if (r == 0 && sort.enabled) {
            r = if (a.enabled == b.enabled) 0 else if (a.enabled) -1 else 1
        }
        if (r == 0 && sort.name) {
            val na = a.name.ifBlank { names[a.target] ?: a.target }
            val nb = b.name.ifBlank { names[b.target] ?: b.target }
            r = collator.compare(na, nb)
        }
        r
    }
}

private fun actionDescription(action: String): String = when (action) {
    DispatchRule.OPEN_SEND -> Str.t("以文本分享的方式交给目标应用，适合解析、下载类工具")
    DispatchRule.OPEN_SCHEME -> Str.t("按自定义 Scheme 模板启动，可回填捕获组")
    DispatchRule.OPEN_COPY -> Str.t("写入剪贴板后启动目标应用，由用户自行粘贴")
    else -> Str.t("以 ACTION_VIEW 交由目标应用处理这条链接")
}

private fun matchDescription(mode: String): String = when (mode) {
    DispatchRule.MATCH_EXACT -> Str.t("整条链接完全一致才命中")
    DispatchRule.MATCH_REGEX -> Str.t("按正则表达式匹配完整链接")
    DispatchRule.MATCH_TEXT -> Str.t("对整段复制内容做正则；内容里没有网页链接时才生效，适合地址、ed2k 这类纯文本")
    DispatchRule.MATCH_KEYWORD -> Str.t("只看整段复制内容里有没有这些词（多个用换行分隔，任意一个命中即算），带不带链接都生效；想避免「提一嘴品牌词」被误判，在下面加一条链接校验正则")
    else -> Str.t("按域名匹配，子域名一并命中；多个用空格分隔")
}

/**
 * 探测目标应用里能接住链接或分享的入口页面。
 *
 * 直接用 PackageManager 按三类 Intent 反查，比让用户自己拿 dumpsys 找类名靠谱得多；
 * 查不到就返回空表，界面上退化成「由系统解析」。
 */
private fun probeEntries(context: Context, pkg: String): List<Pair<String, String>> {
    if (pkg.isBlank()) return emptyList()
    val pm = context.packageManager
    val found = LinkedHashMap<String, String>()
    val probes = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply { setPackage(pkg) },
        Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).apply { setPackage(pkg) },
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(pkg)
        },
    )
    for (probe in probes) {
        runCatching {
            pm.queryIntentActivities(probe, 0).forEach { info ->
                val ai = info.activityInfo ?: return@forEach
                if (ai.packageName != pkg) return@forEach
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.name)
                found.putIfAbsent(ai.name, label)
            }
        }
    }
    return found.map { it.key to it.value }
}

/**
 * 分发规则。
 *
 * 规则为空时所有链接仍交给系统浏览器，行为与本功能上线前一致；
 * 只有命中规则的链接才会改投指定应用。
 */
@Composable
fun DispatchScreen(
    store: RuleStore,
    listState: LazyListState,
    barState: TopAppBarState,
    /** 编辑态需要收起底栏，避免遮挡表单。 */
    onEditingChange: (Boolean) -> Unit = {},
    /** 由 AppRoot 的共用加号递增：值变化时进入「新建规则」。 */
    addRequest: Int = 0,
    /** 已安装应用清单由 AppRoot 在后台线程加载好传进来。
     *  原来这里 `remember { InstalledApps.load(context) }` 是在主线程同步查 PackageManager
     *  （全量应用 + Collator 排序），每进一次规则页都重跑一遍，切 Tab 就会卡一下。 */
    installed: List<InstalledApps.Item> = emptyList(),
) {
    var rules by remember { mutableStateOf(store.loadDispatch()) }
    /** 规则检查：配了但永远不会生效的条目（重复 / 被前面更宽的规则挡住 / 匹配或目标为空）。 */
    val auditIssues = remember(rules) { DispatchAudit.check(rules) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var cloudOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var testOpen by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var rulesEnabled by remember { mutableStateOf(store.loadRulesEnabled()) }
    /** 选择模式：长按任意一行进入，顶栏换成「已选 N」，行内出现勾选圈和拖动把手。 */
    var selecting by remember { mutableStateOf(false) }
    /** 已选规则的 key（target|match）。用 key 而不是下标：拖过一次顺序就变了，下标会指错行。 */
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    /** 批量删除确认。 */
    var deleteOpen by remember { mutableStateOf(false) }
    /** 整理弹窗，以及三个可叠加的排序维度。 */
    var sortOpen by remember { mutableStateOf(false) }
    /** 拖动排序期间的临时顺序；null 表示没在拖，此时显示 rules 本身。 */
    var dragOrder by remember { mutableStateOf<List<DispatchRule>?>(null) }
    /** 正在拖的那一行：用 target+match 当稳定 key，换位时这块组合状态才不会丢。 */
    var dragKey by remember { mutableStateOf<String?>(null) }
    /** 正在拖的行在列表中的位置，-1 表示没有拖动。 */
    var dragIndex by remember { mutableIntStateOf(-1) }
    /** 拖动行相对当前槽位的位移（px）。 */
    var dragOffset by remember { mutableFloatStateOf(0f) }
    /** 行高（px）：绝对定位和换位阈值都用它；首帧还没测到时先用 58dp 顶一下。 */
    var rowHeightPx by remember { mutableIntStateOf(0) }
    /** 粘贴导入对话框。 */
    var pasteOpen by remember { mutableStateOf(false) }
    /** 导出为文本（整页覆盖在列表之上）。 */
    var exporting by remember { mutableStateOf(false) }
    /** 下拉刷新中。 */
    var refreshing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // 拖动排序换位的轻震动反馈（在可组合作用域取一次，供 pointerInput 闭包捕获）
    val dragHaptics = LocalHapticFeedback.current
    /**
     * 整理维度。弹窗回显、整理本身、新增规则找插入位置都用这一份：
     * 三处各存一套布尔值迟早会漂移。
     * 默认只开「按名称」，所以新加的规则默认按拼音落到它该在的位置。
     */
    var sortPrefs by remember { mutableStateOf(UiPrefs.dispatchSort(context)) }
    /** 刚导入进来的规则：业务键 → 失效时刻。列表据此打「新增」徽标，30 分钟后自动消失。 */
    var importMarks by remember { mutableStateOf(store.loadImportMarks()) }

    val names = remember(installed) { installed.associate { it.pkg to it.label } }
    /** 应用名 → 包名，粘贴导入时用来把「网易云音乐」换算成包名。 */
    val labels = remember(installed) { TextRules.labelsOf(installed.map { it.label to it.pkg }) }

    /** 规则在列表里的稳定标识：换位动画靠它保住每行的组合状态。 */
    /**
     * 一行规则的稳定 key。
     *
     * 不能只用 target+match：同一个域名下允许存在多条不同配置的条目
     * （比如微信的 intent 模板和 view 各一条，match 完全一样）。
     * 那样它们会共用一个 key —— 选择模式点一条会亮两条、计数只算一条，
     * 开关按 key 现查也永远只改到列表里的第一条。
     */
    fun ruleKey(r: DispatchRule): String = r.identityKey()

    /** 屏幕高度（px），拖动时判断「手指是否到了上下边缘」。 */
    val viewportHeightPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenHeightDp.dp.roundToPx()
    }.toFloat()

    val isEditing = editing != null
    // 导出页也是整页：一起把底栏和加号收起来，否则它们会压在导出按钮上
    // 选择模式同样收起底栏：顶栏要放删除和整理，底下再压一条导航栏会显得很挤
    LaunchedEffect(isEditing, exporting, selecting) {
        onEditingChange(isEditing || exporting || selecting)
    }

    // 0 = 列表、1 = 编辑、2 = 导出：导出和编辑同级，转场方向才一致
    val pageLevel = when {
        exporting -> 2
        editing != null -> 1
        else -> 0
    }

    // 共用加号在 AppRoot：只认「计数变了」，页面重建时把当前值当基线，
    // 否则从别的 Tab 切回来会莫名其妙又进新建态。
    val addBaseline = remember { addRequest }
    LaunchedEffect(addRequest) {
        if (addRequest != addBaseline) editing = -1
    }

    val scope = rememberCoroutineScope()

    /** 定位高亮：当前高亮行的 key，以及递增的计时令牌（连点同一行也能重新计时）。 */
    var highlightKey by remember { mutableStateOf<String?>(null) }
    var highlightTick by remember { mutableIntStateOf(0) }
    /** 每一行当前的窗口 y（行自己 onGloballyPositioned 时写入）：定位时据此把行挪到视口上三分之一。 */
    val rowWindowY = remember { mutableMapOf<String, FloatArray>() }

    // 进规则页时按当前安装状态校正一次开关。
    // HyperOS 不把 PACKAGE_ADDED/REMOVED 广播派发给第三方 App（静态/动态都收不到），
    // 卸载后无法即时自动关；改为「用户打开规则页就对齐」——这里校正后重读一次列表。
    LaunchedEffect(Unit) {
        val changed = withContext(Dispatchers.IO) { store.reconcileAutoDisabled() }
        if (changed) rules = store.loadDispatch()
    }

    /**
     * 落盘 + 下发。
     *
     * 只写 SharedPreferences 不生效：宿主进程读的是 LSPosed 的远程配置，
     * 必须再走一次 publishConfig，否则要等下次重启作用域才看得到新规则。
     */
    fun commit(list: MutableList<DispatchRule>) {
        rules = list
        store.saveDispatch(list)
        scope.launch {
            val json = store.exportJson(store.load())
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
            if (!ok) HintState.show(Str.t("规则未下发：LSPosed 未连接，本机无 root"))
        }
    }

    /** 记下这次导入真正新增的规则，列表里给它们挂 30 分钟的「新增」徽标。 */
    fun markFresh(added: List<DispatchRule>) {
        if (added.isEmpty()) return
        store.markImported(added)
        importMarks = store.loadImportMarks()
    }

    /**
     * 导入完成的提示。
     *
     * 原来只说「新增 N 条」，用户回列表根本认不出是哪条；三条以内直接点名，
     * 再多就点前两条，剩下的交给列表里的「新增」徽标。
     */
    fun importHint(added: List<DispatchRule>, skipped: Int, tail: String = ""): String =
        RuleMerge.hintOf(added, skipped, tail) {
            it.name.ifBlank { names[it.target] ?: it.target }
        }

    // 徽标到点得自己消失：没有这个轮询，列表要等下一次重组才会把过期的标摘掉
    LaunchedEffect(importMarks) {
        if (importMarks.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(20_000)
            val fresh = store.loadImportMarks()
            if (fresh != importMarks) importMarks = fresh
            if (fresh.isEmpty()) break
        }
    }

    /**
     * 进出选择模式前把「现在看到哪儿」记一下。
     *
     * 切换时顶栏、底栏、行内勾选圈全都在变，LazyColumn 会按 item index 复原滚动位置，
     * 长按列表底部那一行就会被弹回顶部。记下 firstVisibleItem + offset，布局稳定后写回去。
     */
    var savedScroll by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun anchorScroll() {
        savedScroll = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    }

    LaunchedEffect(selecting) {
        val target = savedScroll ?: return@LaunchedEffect
        // 两帧：先让顶栏与底栏的高度变化落地，再按新布局把位置写回去
        withFrameNanos { }
        withFrameNanos { }
        runCatching { listState.scrollToItem(target.first, target.second) }
        savedScroll = null
    }

    /** 退出选择模式：顶栏、行内勾选圈、拖动把手一起收起来。 */
    fun exitSelect() {
        anchorScroll()
        selecting = false
        selected = emptySet()
    }

    /** 点一行：选择模式下切换选中（允许一条不剩，退出由用户自己按 X 或返回键），否则进编辑页。 */
    fun toggleSelect(k: String) {
        selected = if (k in selected) selected - k else selected + k
    }

    /**
     * 当前搜索条件下可见的规则 key。
     *
     * 选择模式的全选只作用在这批上：开着搜索时把看不见的规则也选上，
     * 随后点删除会删掉一堆屏幕上根本没有的条目。
     */
    fun visibleKeys(): Set<String> {
        val q = search.trim()
        val base = if (q.isEmpty()) {
            rules
        } else {
            rules.filter {
                it.name.contains(q, true) ||
                    it.match.contains(q, true) ||
                    it.target.contains(q, true) ||
                    (names[it.target] ?: "").contains(q, true)
            }
        }
        return base.map { ruleKey(it) }.toSet()
    }

    /**
     * 整理用的重排：锁定的规则按原下标钉住，只给没锁的排序。
     *
     * 列表顺序就是匹配优先级，所以「锁定」= 这条规则占住这一格，不管按精度、
     * 按启用还是按名称排，它都待在原地，其余规则依次填空位。
     */
    fun reorderPinned(list: List<DispatchRule>, cmp: Comparator<DispatchRule>): List<DispatchRule> {
        if (list.none { it.pinned }) return list.sortedWith(cmp)
        val slots = list.mapIndexedNotNull { i, r -> if (r.pinned) i to r else null }
        val out = list.filterNot { it.pinned }.sortedWith(cmp).toMutableList()
        // 按原下标从小到大插回，每个锁定的规则都落回它原来那一格
        slots.forEach { (at, rule) -> out.add(at.coerceAtMost(out.size), rule) }
        return out
    }

    /** 整理：按勾选的维度依次比较，稳定排序，结果直接落盘并下发。 */
    fun applySort() {
        UiPrefs.setDispatchSort(context, sortPrefs)
        val sorted = reorderPinned(rules, dispatchComparator(sortPrefs, names))
        if (sorted.map { ruleKey(it) } == rules.map { ruleKey(it) }) {
            sortOpen = false
            exitSelect()
            return
        }
        commit(sorted.toMutableList())
        sortOpen = false
        exitSelect()
    }

    /**
     * 新规则插到哪。
     *
     * 用整理用的同一套比较器，找第一个「排在它后面」的位置插进去——
     * 整理成什么顺序，新加的就落到那个顺序里，而不是固定插在最前面。
     * 三个维度都没开（理论上整理时会被拦住）才退回插最前。
     */
    fun insertPosition(list: List<DispatchRule>, rule: DispatchRule): Int {
        if (sortPrefs.empty) return 0
        val cmp = dispatchComparator(sortPrefs, names)
        val at = list.indexOfFirst { !it.pinned && cmp.compare(rule, it) < 0 }
        return if (at < 0) list.size else at
    }

    /**
     * 导入后的顺序。
     *
     * 以前是「重复的覆盖原位、新的往后追加」，结果一份排得好好的列表只要粘贴导入
     * 一条就掉到最底，匹配优先级也跟着掉到最后。导入时按整理用的维度顺手排一次，
     * 出来的顺序和手动新增、手动整理保持一致；用户一个维度都没勾时按名称兜底。
     */
    fun importOrdered(list: List<DispatchRule>): MutableList<DispatchRule> {
        val prefs = if (sortPrefs.empty) sortPrefs.copy(name = true) else sortPrefs
        val cmp = dispatchComparator(prefs, names)
        // 以导入前的条数为分界：前段是已有规则（同名被覆盖，顺序不变），后段才是这次新增的。
        // 只给新增的找插入点，已有规则一条都不挪——直接整表排序会把用户手动拖的顺序冲掉。
        val keep = minOf(rules.size, list.size)
        val out = list.take(keep).toMutableList()
        list.drop(keep).forEach { rule ->
            val at = out.indexOfFirst { !it.pinned && cmp.compare(rule, it) < 0 }
            out.add(if (at < 0) out.size else at, rule)
        }
        return out
    }

    // 选择模式下侧滑/返回键先退选择，不直接退出应用
    BackHandler(enabled = selecting) { exitSelect() }

    /**
     * 列表页与编辑页之间的横滑转场。
     *
     * 参数照抄 AppRoot 的 route 转场（进二级页新页从右侧推入、旧页轻微左移淡出），
     * 这样规则编辑页的进入节奏和应用页进编辑页、设置页进二级页完全一致。
     * 之前这里是直接 return 换一整页，视觉上是硬切，所以看着生硬。
     */
    AnimatedContent(
        // 用「是否处于编辑态」当作动画键：新增保存后索引会从 -1 变成 0，
        // 如果拿索引当键，保存成功会白滑一次转场
        targetState = pageLevel,
        transitionSpec = {
            val forward = targetState > initialState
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
        label = "dispatchEditing",
        modifier = Modifier.fillMaxSize(),
    ) { page ->
        if (page == 2) {
            DispatchExportScreen(
                rules = rules,
                names = names,
                onBack = { exporting = false },
            )
            return@AnimatedContent
        }
        val index = editing ?: 0
        if (page == 1) {
            DispatchEditScreen(
                initial = rules.getOrNull(index) ?: DispatchRule(),
                isNew = index < 0,
                installed = installed,
                onCancel = { editing = null },
                onSave = { raw ->
                    val list = rules.toMutableList()
                    // 手输的正则 / 模板一律去掉首尾空白：多带一个空格，正则会静默匹配不上，
                    // 模板里的 {1} 会变成空串，最后表现成「规则写了却不生效」。
                    val saved = raw.copy(
                        name = uniqueName(raw, rules, index, names),
                        scheme = raw.scheme.trim(),
                        template = raw.template.trim(),
                        extract = raw.extract.trim(),
                    )
                    // 整理过就插到它该在的位置；没整理过沿用「插最前」，加完立刻能看到
                    var placedAt: Int? = index
                    if (index in list.indices) {
                        list[index] = saved
                    } else {
                        val at = insertPosition(list, saved)
                        placedAt = at
                        list.add(at, saved)
                    }
                    commit(list)
                    // 编辑页保存后不关闭页面，界面上没有任何变化，必须给一句确认
                    HintState.show(Str.t("已保存"))
                    // 新增保存后转为编辑态：用户可能还要继续改，不退回列表
                    if (index < 0) editing = placedAt ?: 0
                },
            )
        } else {

        val count = rules.count { ruleKey(it) in selected }
    AppDialog(show = deleteOpen, onDismiss = { deleteOpen = false }) {
            AppText(Str.t("删除规则"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            AppText(Str.t("已选中的 %d 条规则会被删除。", count), fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            DialogActions {
                DialogAction(Str.t("取消"), onClick = { deleteOpen = false })
                DialogAction(
                    Str.t("删除"),
                    primary = true,
                    onClick = {
                        val rest = rules.filterNot { ruleKey(it) in selected }
                        commit(rest.toMutableList())
                        deleteOpen = false
                        exitSelect()
                    },
                )
            }
        }

    AppDialog(show = sortOpen, onDismiss = { sortOpen = false }) {
            AppText(Str.t("整理规则"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                Str.t("勾选的维度会依次比较，规则顺序就是匹配优先级。锁定的规则不参与排序，停在原位。"),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(6.dp))
            SortOptionRow(
                title = Str.t("按匹配精度"),
                summary = Str.t("具体子域排在主域名、正则之前"),
                checked = sortPrefs.precision,
                onCheckedChange = { sortPrefs = sortPrefs.copy(precision = it) },
            )
            GroupDivider()
            SortOptionRow(
                title = Str.t("已启用在前"),
                summary = Str.t("开启的规则置顶，关闭的沉底"),
                checked = sortPrefs.enabled,
                onCheckedChange = { sortPrefs = sortPrefs.copy(enabled = it) },
            )
            GroupDivider()
            SortOptionRow(
                title = Str.t("按名称 (A-Z)"),
                summary = Str.t("按规则名称拼音或字母顺序"),
                checked = sortPrefs.name,
                onCheckedChange = { sortPrefs = sortPrefs.copy(name = it) },
            )
            Spacer(Modifier.height(12.dp))
            DialogActions {
                DialogAction(Str.t("取消"), onClick = { sortOpen = false })
                DialogAction(
                    Str.t("应用排序"),
                    primary = true,
                    onClick = {
                        if (!sortPrefs.precision && !sortPrefs.enabled && !sortPrefs.name) {
                            HintState.show(Str.t("请选择排序方式"))
                        } else {
                            applySort()
                        }
                    },
                )
            }
        }

    if (testOpen) {
        TestDialog(
            rules = rules,
            names = names,
            rulesEnabled = rulesEnabled,
            onDismiss = { testOpen = false },
        )
    }

    AppDialog(show = menuOpen, onDismiss = { menuOpen = false }) {
            AppText(Str.t("规则管理"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            BasicComponent(
                title = Str.t("从云端仓库恢复"),
                summary = Str.t("打开即拉官方仓库，逐条勾选导入"),
                onClick = {
                    menuOpen = false
                    cloudOpen = true
                },
            )
            GroupDivider()
            BasicComponent(
                title = Str.t("文本粘贴导入"),
                summary = Str.t("粘贴一段文本，单条多条都行"),
                onClick = {
                    menuOpen = false
                    pasteOpen = true
                },
            )
            GroupDivider()
            BasicComponent(
                title = Str.t("导出为文本"),
                summary = Str.t("勾选要导出的规则，预览后复制或存文件"),
                onClick = {
                    menuOpen = false
                    exporting = true
                },
            )
            Spacer(Modifier.height(10.dp))
            DialogActions {
                DialogAction(Str.t("关闭"), onClick = { menuOpen = false })
            }
        }

    if (cloudOpen) {
        CloudImportDialog(
            current = rules,
            onDismiss = { cloudOpen = false },
            onImport = { imported ->
                // 只新增不覆盖：本地已有的同一条规则原样保留，仓库里改过的会作为新条目加进来（名称自动补圈号）
                val adjusted = RuleInstaller.adjust(context, imported)
                val result = RuleMerge.mergeDispatch(rules, adjusted, appendOnly = true)
                commit(importOrdered(uniqueImportNames(rules, result.list, names)))
                cloudOpen = false
                markFresh(result.addedRules)
                val off = adjusted.count { !it.enabled }
                val tail = if (off > 0) Str.t("，%d 条目标应用未安装，已关闭", off) else ""
                HintState.show(importHint(result.addedRules, result.skipped, tail))
            },
        )
    }

    if (pasteOpen) {
        DispatchPasteDialog(
            rules = rules,
            names = names,
            labels = labels,
            onDismiss = { pasteOpen = false },
            onApply = { list, added, skipped ->
                commit(importOrdered(list))
                pasteOpen = false
                markFresh(added)
                HintState.show(importHint(added, skipped))
            },
        )
    }

    val scrollBehavior = MiuixScrollBehavior(state = barState)

    /**
     * 定位用的平滑滚动：把列表滚 [delta] 像素（正数 = 列表向上滚、内容上移），
     * 并把顶栏的折叠状态一起带上。
     *
     * LazyListState 的程序化滚动不走 nestedScroll，顶栏不会折叠：大标题会一直展开着
     * 压在滚上来的规则上（截图里「链接直达应用」和规则行叠在一起）。拖到边缘自动滚动
     * 那段同理手动给顶栏记账（contentOffset / heightOffset），这里照同一套做。
     */
    suspend fun scrollByWithBar(delta: Float) {
        if (kotlin.math.abs(delta) < 1f) return
        val anim = Animatable(0f)
        var applied = 0f
        anim.animateTo(delta, tween(320, easing = FastOutSlowInEasing)) {
            val step = value - applied
            if (step != 0f) {
                applied = value
                val want = step
                val barConsumed = scrollBehavior.nestedScrollConnection
                    .onPreScroll(Offset(0f, want), NestedScrollSource.Drag).y
                val remain = want - barConsumed
                val scrolled = if (remain != 0f) listState.dispatchRawDelta(remain) else 0f
                if (scrolled != 0f) {
                    val st = scrollBehavior.state
                    st.contentOffset -= scrolled
                    // 同拖拽自动滚动：往回滚不展开大标题（否则大标题压在还没回顶的列表上）
                    if (scrolled > 0f) {
                        st.heightOffset =
                            (st.heightOffset - scrolled).coerceIn(st.heightOffsetLimit, 0f)
                    }
                }
            }
        }
        // 真的滚回顶了，把顶栏恢复成展开态（大标题回来）
        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 4) {
            scrollBehavior.state.heightOffset = 0f
        }
    }

    /**
     * 定位到某条规则：平滑滚到那一行附近（视口上三分之一）、短暂高亮 2 秒。
     *
     * 规则卡片是 LazyColumn 里的**一个** item（里面几十行），所以不能
     * `scrollToItem(规则下标)`：直接用行的窗口 y 算一次滚动量滑过去；
     * 行还没量到坐标（首帧）才先 `scrollToItem(卡片)` 等一帧重排，再滑。
     * 搜索着的时候先清空搜索，否则那一行可能被过滤掉。
     */
    fun locateRule(index: Int) {
        val target = rules.getOrNull(index) ?: return
        val k = ruleKey(target)
        scope.launch {
            if (search.isNotBlank()) {
                search = ""
                delay(120)
            }
            var y = rowWindowY[k]?.getOrNull(0)
            if (y == null || y == 0f) {
                // 还没量到坐标（行不在组合里 / 首帧）：先把规则卡片滚出来
                var cardIdx = 4
                if (search.isBlank() && rules.size > 1) cardIdx += 1
                runCatching { listState.scrollToItem(cardIdx) }
                withFrameNanos { }
                withFrameNanos { }
                y = rowWindowY[k]?.getOrNull(0)
            }
            if (y != null && y != 0f) {
                val targetY = viewportHeightPx * 0.30f
                scrollByWithBar(y - targetY)
            }
            highlightKey = k
            highlightTick += 1
            val tick = highlightTick
            delay(2000)
            if (highlightTick == tick) highlightKey = null
        }
    }


    /** 选择模式的关闭按钮：放左侧，和二级页的返回箭头同一位置。 */
    val selectClose: (@Composable () -> Unit)? = if (selecting) {
        {
            GlassIconButton(onClick = { exitSelect() }) {
                Icon(NxbIcons.close, contentDescription = Str.t("退出选择"))
            }
        }
    } else {
        null
    }

    NxbPageScaffold(
        title = if (selecting) Str.t("已选 %d", selected.size) else Str.t("规则"),
        largeTitle = if (selecting) Str.t("已选 %d", selected.size) else Str.t("链接直达应用"),
        scrollBehavior = scrollBehavior,
        // 副标题只在展开态显示：折叠态只留「规则」，不再和紧凑标题挤成两行
        floatingSubtitle = if (selecting) {
            Str.t("点按选择，拖右侧把手调整顺序")
        } else {
            Str.t("点击：接管应用内触发；复制：任意应用触发")
        },
        navigationIcon = selectClose,
        // 新增规则的加号不在这里画：提到 AppRoot 层与应用页共用同一颗，
        // Tab 用 Crossfade 切换时两边同时存在，各画一颗会叠出"闪一下"。
        actions = {
            if (selecting) {
                // 全选不放在顶栏：顶栏 4 个控件吃掉 197dp，紧凑标题只剩 78dp，
                // 「已选 2」这种两三位数的标题直接被省略成「已…」。
                // 全选挪到列表首行（见下面的 hint 位），语义上也更贴合「只作用于当前可见条目」。
                // 锁定 / 解锁选中：锁住的规则占住当前这一格，整理、导入这类自动排序都不再挪它。
                // 选了多条时，只要还有没锁的就先全部锁上，再点一次才是全解锁。
                val anyUnlocked = selected.any { key -> rules.any { ruleKey(it) == key && !it.pinned } }
                GlassIconButton(onClick = {
                    val ids = selected
                    if (ids.isEmpty()) {
                        HintState.show(Str.t("请先选择规则"))
                    } else {
                        val lock = anyUnlocked
                        commit(
                            rules.map {
                                if (ruleKey(it) in ids) it.copy(pinned = lock) else it
                            }.toMutableList(),
                        )
                    }
                }) {
                    Icon(NxbIcons.lock, contentDescription = Str.t("锁定位次"))
                }
                // 整理与删除都收到顶栏：底部工具栏会压住列表，也不符合 Miuix 的观感
                GlassIconButton(onClick = { sortOpen = true }) {
                    Icon(NxbIcons.sort, contentDescription = Str.t("整理规则"))
                }
                GlassIconButton(onClick = {
                    // 允许「已选 0」停在选择模式里，这时删除不该弹一个「0 条会被删除」的框
                    if (selected.isEmpty()) {
                        HintState.show(Str.t("没有选中规则"))
                    } else {
                        deleteOpen = true
                    }
                }) {
                    Icon(NxbIcons.delete, contentDescription = Str.t("删除选中"))
                }
            } else {
                GlassIconButton(onClick = { testOpen = true }) {
                    Icon(NxbIcons.play, contentDescription = Str.t("测试规则"))
                }
                GlassIconButton(onClick = { menuOpen = true }) {
                    Icon(NxbIcons.more, contentDescription = Str.t("导入导出"))
                }
            }
        },
    ) { barHeight ->
        /**
         * 下拉刷新：规则存在 SharedPreferences 里，这里只重读磁盘，用来把外部导入、
         * 另一处改动同步回列表。刷新状态显示在大标题与首栏之间（contentPadding.top = barHeight）。
         * 顶栏折叠交给 PullToRefresh 驱动，LazyColumn 不再挂 nestedScroll。
         */
        PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = {
                // 选择模式下不刷新：重读磁盘会把列表换成另一份实例，选中状态就对不上了
                if (!selecting) {
                    refreshing = true
                    rules = store.loadDispatch()
                    rulesEnabled = store.loadRulesEnabled()
                    scope.launch {
                        delay(600)
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = barHeight),
            topAppBarScrollBehavior = scrollBehavior,
            refreshTexts = DispatchRefreshTexts,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 0.dp,
                    end = 0.dp,
                    top = barHeight + 10.dp,
                    bottom = listBottomPadding(170.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item {
                    GroupCard {
                        BasicComponent(
                            title = Str.t("规则总开关"),
                            summary = if (rulesEnabled) {
                                Str.t("关闭后规则全部暂停")
                            } else {
                                Str.t("已暂停，链接交给浏览器")
                            },
                            endActions = {
                                Switch(
                                    checked = rulesEnabled,
                                    onCheckedChange = { on ->
                                        rulesEnabled = on
                                        store.saveRulesEnabled(on)
                                        // 关掉总开关时把已经浮在屏幕上的气泡收掉，
                                        // 否则它会一直挂到自动消失，看起来像「关了还弹」
                                        if (!on) hideBubble(context)
                                        scope.launch {
                                            val json = store.exportJson(store.load())
                                            withContext(Dispatchers.IO) {
                                                ScopeManager.publishConfig(context, json)
                                            }
                                        }

                                    },
                                )
                            },
                        )
                    }
                }

                // 规则检查：只在真有问题时显示，说明哪条规则配了却永远不会生效。
                // 只读分析、不自动改动（覆盖关系有时是有意的），改法交给用户自己。
                //
                // item 本身必须一直在（key = "audit"）：点了被检查出来的那条规则的开关后，
                // 它不再算问题、卡片消失，若连 item 一起删掉 LazyColumn 就少一项，滚动位置按
                // index 复原时整页会往上弹一截（实测关掉「京东 落地页→商详」就把列表带跑了）。
                item(key = "audit") {
                    if (auditIssues.isNotEmpty()) {
                        GroupCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppText(
                                    Str.t("规则检查"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = WarnColorStrong,
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(WarnColorStrong.copy(alpha = 0.12f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    AppText(
                                        auditIssues.size.toString(),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = WarnColorStrong,
                                    )
                                }
                            }
                            auditIssues.forEach { issue ->
                                GroupDivider()
                                val rule = rules.getOrNull(issue.index)
                                val k = rule?.let { ruleKey(it) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            // 点一条 → 滚动到对应规则并短暂高亮
                                            if (issue.index in rules.indices) locateRule(issue.index)
                                        }
                                        .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        AppText(
                                            "#${issue.index + 1} " +
                                                (rule?.let { DispatchAudit.labelOf(it) } ?: ""),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                        )
                                        AppText(
                                            auditReason(issue, rules),
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                    NxbArrow()
                                }
                            }
                        }
                    }
                }

                if (rules.isEmpty()) {
                    item {
                        GroupCard {
                            // 空状态就是最好的引导位：把云仓库入口放在这里，
                            // 比让新用户去右上角 ⋮ 里翻「规则管理」可发现得多。
                            BasicComponent(
                                title = Str.t("尚未配置规则"),
                                summary = Str.t("当前所有链接仍交由系统浏览器打开。\n") +
                                    Str.t("点这里从官方仓库导入常用规则"),
                                endActions = { NxbArrow() },
                                onClick = { cloudOpen = true },
                            )
                        }
                    }
                } else {
                    // 列表小标题 + 搜索框：总开关已经单独一栏在顶部，
                    // 这两项只属于下面的规则列表，不参与「总开关」的语义
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SmallTitle(Str.t("规则"))
                            // 已启用/总数，只给数字：小标题旁边一眼能看出有多少条在生效。
                            // SmallTitle 自带 28dp 横向内边距，左移把数字拉回「规则」两个字后面
                            AppText(
                                "(${rules.count { it.enabled }}/${rules.size})",
                                modifier = Modifier.offset(x = (-24).dp),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.weight(1f))
                            // 全选贴着这个小标题放：不新增一行、不占高度，
                            // 只在选择模式下出现，只作用于当前搜索条件下可见的条目。
                            if (selecting) {
                                val keys = visibleKeys()
                                val allSelected = keys.isNotEmpty() && selected.containsAll(keys)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        // 极浅的胶囊底：小标题行底色和页面接近，纯蓝字像行内链接，
                                        // 加一层 surface 才像一颗能按的按钮，又不会抢小标题。
                                        .background(MiuixTheme.colorScheme.surface)
                                        .clickable {
                                            selected = if (allSelected) selected - keys else selected + keys
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                ) {
                                    AppText(
                                        text = if (allSelected) Str.t("取消全选") else Str.t("全选 %d", keys.size),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                            // 官方 SearchBar：胶囊底 + 放大镜 + 自带 SearchCleanup 清除钮，
                            // 样式和系统搜索框一致，不用自己拼 × 图标
                            AppSearchBar(
                                query = search,
                                onQueryChange = { search = it },
                                placeholder = Str.t("名称或域名"),
                            )
                        }
                    }

                    // 列表越靠前越先命中，长按才是多选入口。
                    // 选择模式下保留这个 item、只把文字收掉：整个删掉会让 LazyColumn 少一项，
                    // 滚动位置按 index 复原时就会错位（实测长按底部那行会直接弹回顶部）。
                    if (search.isBlank() && rules.size > 1) {
                        item(key = "hint") {
                            if (!selecting) {
                                AppText(
                                    Str.t("长按规则可多选、整理或删除；越靠前越先命中"),
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(start = 28.dp, top = 4.dp, bottom = 2.dp),
                                )
                            }
                        }
                    }

                    // 按真实顺序显示：列表顺序就是优先级，按名称排会让人误以为排在前面就先生效。
                    // 拖动期间（dragOrder 非 null）先用临时顺序渲染，松手那一下才落盘。
                    val shown = dragOrder ?: rules
                    val visible = shown.withIndex().filter { (_, r) ->
                        search.isBlank() ||
                            r.name.contains(search, true) ||
                            r.match.contains(search, true) ||
                            r.target.contains(search, true) ||
                            (names[r.target] ?: "").contains(search, true)
                    }

                    if (visible.isEmpty()) {
                        item {
                            // 过滤到 0 条时这张空态卡片淡进来，而不是替换掉整个列表
                            GroupCard(modifier = Modifier.animateItem()) {
                                BasicComponent(
                                    title = Str.t("没有匹配的规则"),
                                    summary = Str.t("换个名称、域名或应用名试试"),
                                )
                            }
                        }
                    } else {
                        item {
                            // 拖动只在「选择模式且没搜索」时开放：搜索态下 visible 是子集，
                            // 位置和真实索引对不上；平时不显示把手，避免列表看着像编辑态。
                            val canDrag = selecting && search.isBlank() && visible.size > 1
                            val density = LocalDensity.current
                            val rowH = if (rowHeightPx > 0) rowHeightPx else with(density) { 58.dp.roundToPx() }
                            // 搜索过滤时行数是跳变的，卡片自己补间高度，行收缩/卡片收高同时发生，
                            // 不会出现「列表瞬间短一截、下面的东西往上蹦」
                            GroupCard(modifier = Modifier.animateContentSize(Motion.expand())) {
                                visible.forEachIndexed { i, entry ->
                                    if (i > 0) GroupDivider()
                                    val index = entry.index
                                    val rule = entry.value
                                    val k = ruleKey(rule)
                                    key(k) {
                                        val dragging = dragKey == k
                                        // 这一行在窗口里的 y：拖动时换算成屏幕坐标，判断手指有没有到边缘。
                                        // 用数组而不是 state，避免每帧重组。
                                        // [0]=窗口 y、[1]=行高：拖动定位 / 规则检查定位都读实测值，不靠推算
                                        val rowTop = remember { floatArrayOf(0f, 0f) }
                                        // 行自己的坐标对象：拖动时把指针的本地坐标换算成屏幕坐标。
                                        // 不能直接用 position 的差值——行跟着手指做 graphicsLayer 位移后，
                                        // 本地坐标会同步反向变化，差值被抵消，表现就是「来回抖动」。
                                        val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
                                        // 规则检查「定位」用：记下这一行的窗口 y，定位后据此把行挪到视口上三分之一。
                                        // 行离屏被回收时要把登记清掉，否则会拿旧坐标当「它还在可见区」。
                                        rowWindowY[k] = rowTop
                                        DisposableEffect(k) {
                                            onDispose { if (rowWindowY[k] === rowTop) rowWindowY.remove(k) }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .zIndex(if (dragging) 1f else 0f)
                                                // 浏览态补一个按压回缩；选择模式本来就是长按 + 拖动，
                                                // 再叠缩放会和拖动手势抢注意力
                                                .then(if (selecting) Modifier else Modifier.pressScale())
                                                // 只做绘制位移：不改变布局，所以指针的相对坐标不会被自己带偏，
                                                // 也不会让 41 行跟着重组（上一版每帧重组就是「一直闪」的来源）。
                                                .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                                                .then(
                                                    if (dragging) {
                                                        Modifier
                                                            .background(
                                                                MiuixTheme.colorScheme.surface,
                                                                RoundedCornerShape(10.dp),
                                                            )
                                                            .border(
                                                                0.5.dp,
                                                                MiuixTheme.colorScheme.primary.copy(alpha = 0.35f),
                                                                RoundedCornerShape(10.dp),
                                                            )
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .onGloballyPositioned { co ->
                                                    coords[0] = co
                                                    rowTop[0] = co.localToWindow(Offset.Zero).y
                                                    rowTop[1] = co.size.height.toFloat()
                                                    if (i == 0 && co.size.height > 0) rowHeightPx = co.size.height
                                                },
                                        ) {
                                            CompactRuleRow(
                                                dimmed = !rulesEnabled,
                                                title = rule.name.ifBlank { names[rule.target] ?: rule.target },
                                                // 精度放在最前：整理按精度排序后，列表顺序才有解释力
                                                summary = "${precisionLabel(rule)} " +
                                                    matchSummary(rule.match),
                                                // 触发来源只在「仅点击 / 仅复制」时出现在行尾
                                                badge = sourceLabel(rule.source).ifBlank { null },
                                                pkg = rule.target,
                                                enabled = rule.enabled,
                                                selecting = selecting,
                                                selected = k in selected,
                                                pinned = rule.pinned,
                                                fresh = RuleMerge.dispatchKey(rule) in importMarks,
                                                highlighted = highlightKey == k,
                                                onToggle = { enabled ->
                                                    // 不能用组合期快照（shown/index）：手势块与行是复用的，
                                                    // 顺序一变旧索引就指向别的规则了。按 key 现查。
                                                    val list = (dragOrder ?: rules).toMutableList()
                                                    val at = list.indexOfFirst { ruleKey(it) == k }
                                                    if (at >= 0) {
                                                        list[at] = list[at].copy(enabled = enabled)
                                                        // 用户亲手改了这条，清掉「自动关闭」标记：
                                                        // 应用装回来时不再替他自动打开。
                                                        store.clearAutoDisabled(k)
                                                        commit(list)
                                                    }
                                                },
                                                onClick = {
                                                    if (selecting) {
                                                        if (dragOrder == null) toggleSelect(k)
                                                    } else if (dragOrder == null) {
                                                        val at = rules.indexOfFirst { ruleKey(it) == k }
                                                        if (at >= 0) editing = at
                                                    }
                                                },
                                                onLongClick = {
                                                    if (!selecting) {
                                                        anchorScroll()
                                                        selecting = true
                                                        selected = setOf(k)
                                                    }
                                                },
                                                handleModifier = if (canDrag) {
                                                    Modifier.pointerInput(k, visible.size) {
                                                        awaitEachGesture {
                                                            val down = awaitFirstDown(requireUnconsumed = false)
                                                            // 立刻消费 DOWN：父行的 combinedClickable 长按（删除确认）
                                                            // 就抢不到了，否则按在把手上会先弹出删除框。
                                                            down.consume()
                                                            var aborted = false
                                                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                                                while (true) {
                                                                    val event = awaitPointerEvent()
                                                                    // 认「同一个手指」；注入事件的 pointer id 可能每次不同，退回取第一个
                                                                    val c = event.changes.firstOrNull { it.id == down.id }
                                                                        ?: event.changes.firstOrNull()
                                                                    if (c == null || !c.pressed ||
                                                                        (c.position - down.position).getDistance() > viewConfiguration.touchSlop
                                                                    ) {
                                                                        aborted = true
                                                                        break
                                                                    }
                                                                }
                                                            }
                                                            if (aborted) return@awaitEachGesture
                                                            // 必须读最新的 rules：这个 pointerInput 块的 key 只有
                                                            // 行身份和列表长度，拖过一次顺序变了它也不会重建，
                                                            // 捕获的 shown 会一直是拖动前那份快照——松手时把旧顺序
                                                            // commit 回去，表现出来就是「长按一下顺序自动恢复」。
                                                            val snapshot = rules.toMutableList()
                                                            dragOrder = snapshot
                                                            dragKey = k
                                                            dragIndex = snapshot.indexOfFirst { ruleKey(it) == k }
                                                                .coerceAtLeast(0)
                                                            dragOffset = 0f
                                                            fun screenY(p: Offset): Float =
                                                                coords[0]?.localToWindow(p)?.y
                                                                    ?: (rowTop[0] + p.y)
                                                            var lastY = screenY(down.position)
                                                            var fingerY = lastY
                                                            // 拖动行的「槽位」窗口 y（不含 dragOffset 位移）。
                                                            // 列表滚动、换位都会挪槽位，自己记账后就能把行夹在
                                                            // 可视区里，不让它跟手跟出屏幕（被视口裁掉看不见）。
                                                            val grabDy = fingerY - rowTop[0]
                                                            // 可视区上下界：上面是顶栏下沿（不然行会滑到玻璃顶栏下面看不见），
                                                            // 下面给底栏留位（底部的列表留白就是它）。
                                                            val topLimit = with(density) { (barHeight + 8.dp).toPx() }
                                                            val bottomPad = with(density) { 170.dp.toPx() }

                                                            /**
                                                             * 跟随手指（按行实测坐标算，不做任何累加/推算）：
                                                             * - 目标行顶 = 手指 y - 抓取偏移，夹在可视区内；
                                                             * - 换位：拿目标位置和**其它行实测槽位中心**比，一次算好该插到第几位
                                                             *   （行高不一样、分隔线、快滑跨好几行都不怕）；
                                                             * - 自己被画的位移 = 目标行顶 - 自己槽位的实测 y
                                                             *   （下一行实测 y - 自己的高；没有下一行就用上一行底）。
                                                             */
                                                            fun followFinger() {
                                                                val cur = dragOrder ?: return
                                                                val myH = (coords[0]?.size?.height?.toFloat() ?: 0f)
                                                                    .takeIf { it > 0f } ?: rowH.toFloat()
                                                                val bottomTop = viewportHeightPx - bottomPad - myH
                                                                val top = (fingerY - grabDy)
                                                                    .coerceIn(topLimit, bottomTop.coerceAtLeast(topLimit))
                                                                val others = cur.filter { ruleKey(it) != k }
                                                                fun infoOf(r: DispatchRule): FloatArray? =
                                                                    rowWindowY[ruleKey(r)]?.takeIf { it[0] != 0f }
                                                                val myCenter = top + myH / 2f
                                                                var insertAt = others.size
                                                                for (idx in others.indices) {
                                                                    val info = infoOf(others[idx]) ?: continue
                                                                    val hh = info.getOrNull(1)?.takeIf { it > 0f }
                                                                        ?: rowH.toFloat()
                                                                    if (myCenter < info[0] + hh / 2f) {
                                                                        insertAt = idx
                                                                        break
                                                                    }
                                                                }
                                                                val from = cur.indexOfFirst { ruleKey(it) == k }
                                                                if (from < 0) return
                                                                if (insertAt != from) {
                                                                    val next = others.toMutableList()
                                                                    next.add(insertAt, cur[from])
                                                                    dragOrder = next
                                                                    dragIndex = insertAt
                                                                    dragHaptics.performHapticFeedback(
                                                                        HapticFeedbackType.TextHandleMove,
                                                                    )
                                                                }
                                                                val nextInfo = others.getOrNull(insertAt)?.let { infoOf(it) }
                                                                val prevInfo = others.getOrNull(insertAt - 1)?.let { infoOf(it) }
                                                                val slotY = when {
                                                                    nextInfo != null -> nextInfo[0] - myH
                                                                    prevInfo != null -> prevInfo[0] +
                                                                        (prevInfo.getOrNull(1)?.takeIf { it > 0f }
                                                                            ?: rowH.toFloat())
                                                                    else -> top
                                                                }
                                                                dragOffset = top - slotY
                                                            }
                                                            while (true) {
                                                                // 带超时：没有新事件时也走一轮，让边缘自动滚动能连续发生
                                                                val event = withTimeoutOrNull(24) { awaitPointerEvent() }
                                                                if (event != null) {
                                                                    val c = event.changes.firstOrNull { it.id == down.id }
                                                                        ?: event.changes.firstOrNull() ?: break
                                                                    if (!c.pressed) break
                                                                    c.consume()
                                                                    // 用屏幕坐标算位移：行怎么跟手移动都不影响这个值
                                                                    val sy = screenY(c.position)
                                                                    fingerY = sy
                                                                    lastY = sy
                                                                    followFinger()
                                                                }
                                                                // 拖到上下边缘自动滚：速度按「手指离边缘多近」线性放开
                                                                // （进带 10px/帧，贴到屏幕边 90px/帧）。以前固定 18px/帧
                                                                // （≈750px/s），手一快滚动跟不上，多出来的位移全堆进
                                                                // dragOffset，行被拖出视口就看不见了。
                                                                val scroll = when {
                                                                    fingerY < viewportHeightPx * 0.18f -> {
                                                                        val t = ((viewportHeightPx * 0.18f - fingerY) /
                                                                            (viewportHeightPx * 0.18f)).coerceIn(0f, 1f)
                                                                        -(10f + 80f * t)
                                                                    }
                                                                    fingerY > viewportHeightPx * 0.82f -> {
                                                                        val span = viewportHeightPx * 0.18f
                                                                        val t = ((fingerY - viewportHeightPx * 0.82f) / span)
                                                                            .coerceIn(0f, 1f)
                                                                        10f + 80f * t
                                                                    }
                                                                    else -> 0f
                                                                }
                                                                if (scroll != 0f) {
                                                                    // 先让顶栏折叠：这里绕过 nestedScroll 直接滚列表，
                                                                    // 不补这一步的话拖动时列表在走、顶栏不动，标题会压在内容上。
                                                                    // 手指上滑在协议里是负值，所以取反再算。
                                                                    val want = -scroll
                                                                    val barConsumed = scrollBehavior.nestedScrollConnection
                                                                        .onPreScroll(Offset(0f, want), NestedScrollSource.Drag).y
                                                                    val remain = want - barConsumed
                                                                    // 手势协程是「受限挂起」的，只能用非挂起的 dispatchRawDelta
                                                                    val scrolled = if (remain != 0f) {
                                                                        listState.dispatchRawDelta(-remain)
                                                                    } else {
                                                                        0f
                                                                    }
                                                                    if (scrolled != 0f) {
                                                                        // 列表滚了，行的实测 y 会跟着变：不用手动补 dragOffset，
                                                                        // 下面 followFinger() 用新坐标重算即可。
                                                                        // 顶栏的折叠/背景是由 contentOffset 驱动的（GlassTopAppBar 的 ramp），
                                                                        // dispatchRawDelta 绕过了嵌套滚动，不手动记账的话顶栏就一直是展开态，
                                                                        // 标题会压在滚上来的规则上。向下滚 contentOffset 记成负值。
                                                                        val st = scrollBehavior.state
                                                                        st.contentOffset -= scrolled
                                                                        // 折叠位置只跟着「向前滚」走：往回滚（往上拖到标题区）不展开大标题。
                                                                        // 实际正常滚动往回滚时顶栏也不会展开（Miuix 只在到顶后再下拉才展开），
                                                                        // 这里若展开，大标题会压在还没回顶的列表上（就是那个错乱）。
                                                                        if (scrolled > 0f) {
                                                                            st.heightOffset =
                                                                                (st.heightOffset - scrolled)
                                                                                    .coerceIn(st.heightOffsetLimit, 0f)
                                                                        }
                                                                        // 真的拖回顶了，顶栏恢复展开态（大标题回来）
                                                                        if (listState.firstVisibleItemIndex == 0 &&
                                                                            listState.firstVisibleItemScrollOffset < 4
                                                                        ) {
                                                                            st.heightOffset = 0f
                                                                        }
                                                                        followFinger()
                                                                    }
                                                                }
                                                            }
                                                            val moved = dragOrder
                                                            // 只长按不拖也要有个「有没有真的换过位置」的判断：
                                                            // 顺序没变就别写盘，避免一次误触把落盘顺序重写一遍。
                                                            val changed = moved != null &&
                                                                moved.map { ruleKey(it) } != rules.map { ruleKey(it) }
                                                            dragKey = null
                                                            dragIndex = -1
                                                            dragOffset = 0f
                                                            dragOrder = null
                                                            if (moved != null && changed) {
                                                                // 不弹「顺序已更新」：拖完新顺序就在眼前，
                                                                // 每次松手都来一条提示只会挡视线
                                                                commit(moved.toMutableList())
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    null
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
        }
    }
}

/**
 * 名称去重：留空时用目标应用名，重名时在后面补（1）（2）…
 *
 * [exclude] 是当前正在编辑的那条在原列表里的下标（新增时传 -1）。
 */
private fun uniqueName(
    rule: DispatchRule,
    all: List<DispatchRule>,
    exclude: Int,
    names: Map<String, String>,
): String {
    val base = rule.name.trim().ifBlank { names[rule.target] ?: rule.target }
    val taken = all.mapIndexedNotNull { i, r ->
        if (i == exclude) null else r.name.trim()
    }.toMutableSet()
    if (base !in taken) return base
    var n = 1
    while ("$base（$n）" in taken) n++
    return "$base（$n）"
}

/** 模板变量：点一下插到光标处，省得记拼写。 */
private val TemplateVariables = listOf(
    "{url}", "{url_enc}", "{scheme}", "{host}", "{path}", "{query}", "{1}", "{2}",
)

/** 单条规则的编辑页。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DispatchEditScreen(
    initial: DispatchRule,
    isNew: Boolean,
    installed: List<InstalledApps.Item>,
    onCancel: () -> Unit,
    onSave: (DispatchRule) -> Unit,
) {
    var rule by remember { mutableStateOf(initial) }
    var pickerOpen by remember { mutableStateOf(false) }
    var entryOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // 自检用的示例链接：留空由用户自己粘。
    // 以前默认拿剪贴板里那条，结果打开任何一个规则的编辑页都会「自动输入链接」，
    // 看着像规则被改写了，而且换一条规则还是同一条，很容易误判。
    var sample by remember { mutableStateOf("") }
    // 目标应用一换就重新探测，结果很少，直接同步查
    val entries = remember(rule.target) { probeEntries(context, rule.target) }

    // 没有这一行，侧滑返回会直接从编辑页退到桌面
    BackHandler { onCancel() }

    val scrollBehavior = MiuixScrollBehavior()
    val scroll = rememberScrollState()

    // 自检框自己记焦点：键盘弹起后 Compose 只把它贴到视口底边，
    // 下面那两行结果照样会被键盘盖住，这里再往上顶一段把它带出来
    val sampleInteraction = remember { MutableInteractionSource() }
    val sampleFocused by sampleInteraction.collectIsFocusedAsState()
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(sampleFocused, imeVisible) {
        if (sampleFocused && imeVisible) {
            delay(180)
            val extra = (170 * density.density).toInt()
            val target = (scroll.value + extra).coerceAtMost(scroll.maxValue)
            if (target > scroll.value) scroll.animateScrollTo(target)
        }
    }

    val actionItems = listOf(Str.t("直接启动"), Str.t("分享方式"), Str.t("自定义 Scheme"), Str.t("复制后启动"))
    val actionValues = listOf(
        DispatchRule.OPEN_VIEW,
        DispatchRule.OPEN_SEND,
        DispatchRule.OPEN_SCHEME,
        DispatchRule.OPEN_COPY,
    )
    val matchItems = listOf(Str.t("域名匹配"), Str.t("精确匹配"), Str.t("正则表达式"), Str.t("文本匹配"), Str.t("包含关键词"))
    val matchValues = listOf(
        DispatchRule.MATCH_HOST,
        DispatchRule.MATCH_EXACT,
        DispatchRule.MATCH_REGEX,
        DispatchRule.MATCH_TEXT,
        DispatchRule.MATCH_KEYWORD,
    )

    fun submit() {
        val check = matchCheck(rule.match, rule.matchMode)
        when {
            rule.target.isBlank() -> HintState.show(Str.t("请选择目标应用"))
            rule.match.isBlank() -> HintState.show(Str.t("请填写匹配内容"))
            !check.ok -> HintState.show(check.message)
            else -> onSave(rule)
        }
    }

    NxbPageScaffold(
        title = if (isNew) Str.t("新增规则") else Str.t("编辑规则"),
        largeTitle = if (isNew) Str.t("新增规则") else Str.t("编辑规则"),
        scrollBehavior = scrollBehavior,
        // 这一页全是输入框，键盘弹起时必须让出高度，否则最后一个框（保存前自检）会被盖住
        imeAware = true,
        navigationIcon = {
            GlassIconButton(onClick = onCancel) {
                Icon(NxbIcons.back, contentDescription = Str.t("返回"))
            }
        },
        actions = {
            // 蓝色胶囊底，但不要勾号，只留「保存」两个字
            Row(
                modifier = Modifier
                    .padding(end = 10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MiuixTheme.colorScheme.primary)
                    .clickable { submit() }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    Str.t("保存"),
                    fontSize = 15.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(scroll)
                // 顶部留白用固定值：折叠时顶栏变矮，内容位置不能跟着跳
                .padding(top = 186.dp)
                .padding(bottom = listBottomPadding(40.dp)),
        ) {
            // extract 一个字段两处用：scheme 模式是「提取用正则」，keyword 模式是「链接校验正则」。
            // 状态提到这一层，两个位置共用一个输入值，切换模式不会互相覆盖。
            var extractValue by remember {
                mutableStateOf(TextFieldValue(rule.extract, TextRange(rule.extract.length)))
            }
            SmallTitle(Str.t("规则名称"))
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = rule.name,
                        onValueChange = { rule = rule.copy(name = it) },
                        label = Str.t("留空显示应用名"),
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        Str.t("列表中的显示名，用于区分同一应用的多条规则"),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            SmallTitle(Str.t("匹配条件"))
            GroupCard {
                GlassDropdownPreference(
                    title = Str.t("匹配模式"),
                    items = matchItems,
                    selectedIndex = matchValues.indexOf(rule.matchMode).coerceAtLeast(0),
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { rule = rule.copy(matchMode = matchValues[it]) },
                )
                GroupDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = rule.match,
                        onValueChange = { rule = rule.copy(match = it) },
                        label = when (rule.matchMode) {
                            DispatchRule.MATCH_REGEX -> Str.t("正则表达式")
                            DispatchRule.MATCH_TEXT -> Str.t("文本正则，例如：省|市|区")
                            DispatchRule.MATCH_KEYWORD -> Str.t("关键词，多个用换行分隔，例如：抖省省")
                            DispatchRule.MATCH_EXACT -> Str.t("完整链接，多个用空格分隔")
                            else -> Str.t("域名或关键词，多个用空格分隔")
                        },
                        useLabelAsPlaceholder = true,
                        singleLine = rule.matchMode != DispatchRule.MATCH_REGEX &&
                            rule.matchMode != DispatchRule.MATCH_TEXT &&
                            rule.matchMode != DispatchRule.MATCH_KEYWORD,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    val check = matchCheck(rule.match, rule.matchMode)
                    AppText(
                        if (check.ok) Str.t("✓ %s", Str.t(check.message)) else Str.t("✗ %s", Str.t(check.message)),
                        fontSize = 12.sp,
                        color = if (check.ok) {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        } else {
                            Color(0xFFD9534F)
                        },
                    )
                    val sug = check.suggest
                    if (sug != null && sug != rule.match) {
                        Spacer(Modifier.height(4.dp))
                        AppText(
                            Str.t("点这里换成 %s", sug),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { rule = rule.copy(match = sug) },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    AppText(
                        matchDescription(rule.matchMode),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    // 关键词模式下 extract 是匹配条件而不是跳转参数，所以校验栏跟着关键词走；
                    // 下面「自定义 scheme」卡片里就不再重复渲染同一个框。
                    if (rule.matchMode == DispatchRule.MATCH_KEYWORD) {
                        // 不用 GroupDivider：它自带 16dp 起始缩进，放进这个已经 16dp padding 的
                        // Column 会缩成一半长度。这里自绘一条与文字左右对齐的细线。
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 14.dp)
                                .height(0.5.dp)
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f)),
                        )
                        Spacer(Modifier.height(12.dp))
                        AppText(
                            Str.t("链接校验正则"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = extractValue,
                            onValueChange = {
                                extractValue = it
                                rule = rule.copy(extract = it.text)
                            },
                            label = """
                                可选，如 v\.douyin\.com/[A-Za-z0-9]{6,}
                                链接匹配不上就不跳，留空则只看关键词
                            """.trimIndent(),
                            useLabelAsPlaceholder = true,
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        AppText(
                            Str.t("只做校验，不改写最终地址；关键词模式下启动模板的 {1} 也不会由它填充"),
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            SmallTitle(Str.t("目标应用"))
            GroupCard {
                BasicComponent(
                    title = rule.target.takeIf { it.isNotBlank() }?.let { pkg ->
                        installed.firstOrNull { it.pkg == pkg }?.label ?: pkg
                    } ?: Str.t("选择目标应用"),
                    summary = rule.target.ifBlank { Str.t("从已安装应用中选择") },
                    startAction = if (rule.target.isNotBlank()) {
                        { AppIcon(rule.target, size = 36.dp) }
                    } else {
                        null
                    },
                    endActions = { NxbArrow() },
                    onClick = { pickerOpen = true },
                )
                if (rule.action != DispatchRule.OPEN_COPY) {
                    GroupDivider()
                    BasicComponent(
                        title = Str.t("指定入口页面"),
                        summary = rule.activity.ifBlank { Str.t("留空则由系统按链接类型解析") },
                        endActions = { NxbArrow() },
                        onClick = { entryOpen = true },
                    )
                }
                // 触发来源跟匹配模式一样是下拉：放在启动方式之前，改完来源再改动作
                GroupDivider()
                GlassDropdownPreference(
                    title = Str.t("触发来源"),
                    items = listOf(Str.t("点击与复制"), Str.t("仅点击"), Str.t("仅复制")),
                    selectedIndex = when (rule.source) {
                        DispatchRule.FROM_CLICK -> 1
                        DispatchRule.FROM_COPY -> 2
                        else -> 0
                    },
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { picked ->
                        rule = rule.copy(
                            source = when (picked) {
                                1 -> DispatchRule.FROM_CLICK
                                2 -> DispatchRule.FROM_COPY
                                else -> DispatchRule.FROM_BOTH
                            },
                        )
                    },
                )
                GroupDivider()
                GlassDropdownPreference(
                    title = Str.t("启动方式"),
                    items = actionItems,
                    selectedIndex = actionValues.indexOf(rule.action).coerceAtLeast(0),
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { rule = rule.copy(action = actionValues[it]) },
                )
                GroupDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    AppText(
                        actionDescription(rule.action),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (rule.action == DispatchRule.OPEN_SCHEME) {
                // 两个框都用 TextFieldValue：变量要插到光标处，String 版拿不到 selection。
                // 初始 selection 放在末尾——没聚焦就点变量时按「追加」处理，插到开头会很意外。
                var schemeValue by remember {
                    mutableStateOf(TextFieldValue(rule.scheme, TextRange(rule.scheme.length)))
                }
                // 变量插给谁：最近聚焦的那个框，默认模板
                var editingField by remember { mutableStateOf(0) }

                fun insertVariable(token: String) {
                    val target = if (editingField == 1) extractValue else schemeValue
                    val at = target.selection.start.coerceIn(0, target.text.length)
                    val text = target.text.substring(0, at) + token + target.text.substring(at)
                    val next = TextFieldValue(text, TextRange(at + token.length))
                    if (editingField == 1) {
                        extractValue = next
                        rule = rule.copy(extract = text)
                    } else {
                        schemeValue = next
                        rule = rule.copy(scheme = text)
                    }
                }

                GroupCard(Modifier.padding(top = 10.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        AppText(
                            Str.t("启动模板"),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = schemeValue,
                            onValueChange = {
                                schemeValue = it
                                rule = rule.copy(scheme = it.text)
                            },
                            label = """
                                如 xhsdiscover://item/{1}
                                留空时直接把下方正则的捕获组当最终地址打开
                            """.trimIndent(),
                            useLabelAsPlaceholder = true,
                            singleLine = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { if (it.isFocused) editingField = 0 },
                        )
                        Spacer(Modifier.height(8.dp))
                        // 变量是模板语法，贴在模板下方；点一下插到光标处
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TemplateVariables.forEach { token ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MiuixTheme.colorScheme.surface)
                                        .border(
                                            1.dp,
                                            MiuixTheme.colorScheme.outline,
                                            RoundedCornerShape(8.dp),
                                        )
                                        .clickable { insertVariable(token) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    AppText(
                                        token,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                        // 关键词模式下这一栏已经搬到「匹配条件」卡片（那里它属于匹配条件），
                        // 这里只在 scheme 模式下渲染，避免同一个字段出现两个输入框。
                        if (rule.matchMode != DispatchRule.MATCH_KEYWORD) {
                            Spacer(Modifier.height(14.dp))
                            // 提取正则紧跟模板：两者是配套的（一个抓捕获组、一个回填 {1}），
                            // 分开放会让人以为「链接重写」是另一个独立功能。
                            AppText(
                                Str.t("提取用正则"),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.height(6.dp))
                            TextField(
                                value = extractValue,
                                onValueChange = {
                                    extractValue = it
                                    rule = rule.copy(extract = it.text)
                                },
                                label = """
                                    如 [?&]id=(\d+)
                                    留空取整条链接
                                """.trimIndent(),
                                useLabelAsPlaceholder = true,
                                singleLine = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { if (it.isFocused) editingField = 1 },
                            )
                        }
                    }
                }
            }

            SmallTitle(Str.t("高级选项"))
            GroupCard {
                BasicComponent(
                    title = Str.t("解析短链接"),
                    summary = Str.t("跟随 302 取得最终地址后再参与匹配"),
                    endActions = {
                        Switch(
                            checked = rule.resolve302,
                            onCheckedChange = { rule = rule.copy(resolve302 = it) },
                        )
                    },
                )
                GroupDivider()
                BasicComponent(
                    title = Str.t("解析后二次匹配"),
                    summary = Str.t("解析出的地址命中其他规则时，改用该规则"),
                    endActions = {
                        Switch(
                            checked = rule.redistribute,
                            onCheckedChange = { rule = rule.copy(redistribute = it) },
                        )
                    },
                )
                GroupDivider()
                BasicComponent(
                    title = Str.t("跳转前清空系统剪贴板"),
                    summary = Str.t("仅复制直达命中此规则时生效，避免跳转后二次弹窗询问；清空失败则取消跳转"),
                    endActions = {
                        Switch(
                            checked = rule.clearClipboardBeforeJump,
                            onCheckedChange = { rule = rule.copy(clearClipboardBeforeJump = it) },
                        )
                    },
                )
            }

            SmallTitle(Str.t("保存前自检"))
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = sample,
                        onValueChange = { sample = it },
                        label = Str.t("粘一条真实链接试试"),
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        interactionSource = sampleInteraction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    val targetLabel = if (rule.target.isBlank()) {
                        Str.t("（未选目标应用）")
                    } else {
                        remember(rule.target) {
                            runCatching {
                                context.packageManager.getApplicationLabel(
                                    context.packageManager.getApplicationInfo(rule.target, 0),
                                ).toString()
                            }.getOrDefault(rule.target)
                        }
                    }
                    val self = selfCheck(sample, rule, targetLabel)
                    AppText(
                        (if (self.ok) "✓ " else "✗ ") + self.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (self.ok) MiuixTheme.colorScheme.primary else Color(0xFFD9534F),
                    )
                    Spacer(Modifier.height(4.dp))
                    AppText(
                        self.detail,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    AppDialog(show = entryOpen, onDismiss = { entryOpen = false }) {
            AppText(Str.t("指定入口页面"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                Str.t("「直接启动」「分享方式」有效，留空由系统按链接类型解析"),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                item {
                    BasicComponent(
                        title = Str.t("由系统解析"),
                        summary = if (rule.activity.isBlank()) Str.t("当前选择") else Str.t("清空指定入口"),
                        onClick = {
                            rule = rule.copy(activity = "")
                            entryOpen = false
                        },
                    )
                }
                if (entries.isEmpty()) {
                    item {
                        BasicComponent(
                            title = Str.t("无可探测入口"),
                            summary = Str.t("未声明 VIEW 或 SEND 时可留空"),
                        )
                    }
                } else {
                    items(entries, key = { it.first }) { entry ->
                        BasicComponent(
                            title = entry.second,
                            summary = if (entry.first == rule.activity) Str.t("当前选择") else entry.first,
                            onClick = {
                                rule = rule.copy(activity = entry.first)
                                entryOpen = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            DialogActions {
                DialogAction(Str.t("关闭"), onClick = { entryOpen = false })
            }
        }

    if (pickerOpen) {
        AppPickerDialog(
            installed = installed,
            selected = rule.target,
            onDismiss = { pickerOpen = false },
            onPick = { item ->
                // 名字为空、或还等于上一个应用的显示名（说明是自动带出来的名），换应用时跟着改；
                // 用户自己起过名字就保留，不然改完目标应用列表里还是旧名字
                val oldLabel = installed.firstOrNull { it.pkg == rule.target }?.label
                val autoNamed = rule.name.isBlank() || rule.name == oldLabel
                rule = rule.copy(
                    target = item.pkg,
                    name = if (autoNamed) item.label else rule.name,
                )
                pickerOpen = false
            },
        )
    }
}

@Composable
private fun AppPickerDialog(
    installed: List<InstalledApps.Item>,
    selected: String,
    onDismiss: () -> Unit,
    onPick: (InstalledApps.Item) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // 0=全部 1=用户 2=系统：系统应用默认混在几百条里，分开列才找得到
    var category by remember { mutableStateOf(0) }
    val pool = remember(installed, category) {
        when (category) {
            1 -> installed.filter { !it.system }
            2 -> installed.filter { it.system }
            else -> installed
        }
    }
    val filtered = remember(pool, query) {
        if (query.isBlank()) {
            pool
        } else {
            val q = query.trim()
            pool.filter { it.label.contains(q, true) || it.pkg.contains(q, true) }
        }
    }

    AppDialog(onDismiss = onDismiss) {
        AppText(Str.t("选择目标应用"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        NxbFilterChips(
            labels = listOf(Str.t("全部应用"), Str.t("用户"), Str.t("系统")),
            selected = category,
            onSelect = { category = it },
        )
        Spacer(Modifier.height(8.dp))
        // 统一搜索框：胶囊底 + 放大镜 + 输入后自带的清除钮
        AppSearchBar(
            query = query,
            onQueryChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        if (filtered.isEmpty()) {
            AppText(
                Str.t("没有匹配的应用"),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                items(filtered, key = { it.pkg }) { item ->
                    BasicComponent(
                        // 搜索 / 切分类时行是增删的：给每行自己做淡入淡出 + 位置补间，
                        // 直接替换的话列表会「突然少一截」，视线要重新找位置
                        modifier = Modifier.animateItem(
                            fadeInSpec = Motion.Fade,
                            fadeOutSpec = Motion.Fade,
                        ),
                        title = item.label,
                        summary = if (item.pkg == selected) Str.t("当前选择") else item.pkg,
                        startAction = { AppIcon(item.pkg, size = 32.dp) },
                        onClick = { onPick(item) },
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        DialogActions {
            DialogAction(Str.t("取消"), onClick = onDismiss)
        }
    }
}

/**
 * 云端规则导入。
 *
 * 打开对话框就自动拉官方仓库，列表里逐条预览、逐条勾选，默认全选。
 * 手填地址降级成次要入口：官方主源和镜像都连不上、或者要拉别人的私有 JSON 时才展开。
 */
@Composable
private fun CloudImportDialog(
    current: List<DispatchRule>,
    onDismiss: () -> Unit,
    onImport: (List<DispatchRule>) -> Unit,
) {
    val context = LocalContext.current
    var custom by remember { mutableStateOf("") }
    var editingAddress by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var loadingText by remember { mutableStateOf(Str.t("正在获取官方仓库…")) }
    // 拉取中的进度文案是快照：切语言后它不会自己变，
    // 反正 busy 结束后这行就不显示了，属于可接受的短窗口。
    var message by remember { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf("") }
    /** 当前 [fetched] 对应的是哪个地址（空串 = 官方仓库）：改过地址但没重新获取时要能看出来。 */
    var loadedUrl by remember { mutableStateOf("") }
    var fetched by remember { mutableStateOf<List<DispatchRule>>(emptyList()) }
    /** 与 [fetched] 一一对应、已按本机安装情况校正过的副本；勾选变化时据此重算数字。 */
    var adjusted by remember { mutableStateOf<List<DispatchRule>>(emptyList()) }
    var checked by remember { mutableStateOf<List<Boolean>>(emptyList()) }
    /** 只看会新增的条目：几十条已存在里找一个新增，翻起来太费劲。 */
    var onlyFresh by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (busy) return
        busy = true
        // 填了自定义地址还说「正在获取官方仓库」会把来源搞混
        loadingText = if (custom.trim().isEmpty()) Str.t("正在获取官方仓库…") else Str.t("正在获取自定义地址…")
        message = null
        source = ""
        fetched = emptyList()
        adjusted = emptyList()
        checked = emptyList()
        scope.launch {
            val url = custom.trim()
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (url.isEmpty()) {
                        // 主源失败后要立刻换成「正在试镜像」，不能全程只有一个「获取中」
                        fetchOfficial { progress ->
                            scope.launch(Dispatchers.Main) { loadingText = progress }
                        }
                    } else {
                        CloudRules.fetch(url) to Str.t("自定义地址")
                    }
                }
            }
            busy = false
            result.onSuccess { pair ->
                val (list, from) = pair
                // 校正只做一次：它要查包管理器，勾选每变一次都重查会把界面拖住
                val normalized = RuleInstaller.adjust(context, list)
                onlyFresh = false
                loadedUrl = url
                fetched = list
                adjusted = normalized
                checked = normalized.map { true }
                source = from
                message = if (list.isEmpty()) Str.t("远端 0 条：没有解析到有效规则") else null
            }.onFailure {
                message = Str.t("获取失败：%s", it.message ?: it.javaClass.simpleName)
            }
        }
    }

    LaunchedEffect(Unit) { load() }

    val picked = fetched.filterIndexed { i, _ -> checked.getOrElse(i) { false } }
    val pickedAdjusted = adjusted.filterIndexed { i, _ -> checked.getOrElse(i) { false } }
    // 差异必须按导入时同样的预处理 + 同样的合并规则算，否则数字和实际导入对不上；
    // 且必须跟着勾选走 —— 按全量算再让用户改勾选，数字不动会被读成「勾了也没用」
    val merged = remember(pickedAdjusted, current) {
        if (pickedAdjusted.isEmpty()) {
            null
        } else {
            RuleMerge.mergeDispatch(current, pickedAdjusted, appendOnly = true)
        }
    }
    /** 与 [adjusted] 一一对应：true 表示本机还没有、这次会真正新增。 */
    val freshFlags = remember(adjusted, current) {
        val localKeys = current.map { RuleMerge.dispatchKey(it) }.toSet()
        adjusted.map { RuleMerge.dispatchKey(it) !in localKeys }
    }
    val freshCount = freshFlags.count { it }
    val allOn = checked.isNotEmpty() && checked.all { it }

    val summary = when {
        busy -> null
        fetched.isEmpty() -> message
        picked.isEmpty() -> Str.t("%s · %d 条 · 已选 0，导入不会新增", source, fetched.size)
        else -> Str.t("%s · %d 条 · 已选 %d", source, fetched.size, picked.size) +
            Str.t(" · 可新增 %d · 已存在 %d", merged?.added ?: 0, merged?.skipped ?: 0)
    }

    AppDialog(onDismiss = onDismiss) {
        AppText(Str.t("从云端仓库恢复"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        AppText(
            if (busy) loadingText else Str.t("逐条预览，勾选后合并导入"),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        summary?.let {
            Spacer(Modifier.height(6.dp))
            AppText(it, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }

        if (fetched.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(
                        if (allOn) Str.t("取消全选") else Str.t("全选"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { checked = fetched.map { !allOn } }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    if (freshCount > 0 && freshCount < fetched.size) {
                        AppText(
                            if (onlyFresh) Str.t("看全部") else Str.t("仅看新增 %d", freshCount),
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onlyFresh = !onlyFresh }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                AppText(
                    Str.t("已选 %d/%d", picked.size, fetched.size),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            // 只看新增时用原始下标列表，别把 checked 的下标也一起过滤掉
            val shownIdx = if (onlyFresh) {
                fetched.indices.filter { freshFlags.getOrElse(it) { false } }
            } else {
                fetched.indices.toList()
            }
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(shownIdx, key = { it }) { i ->
                    val rule = fetched[i]
                    val on = checked.getOrElse(i) { false }
                    val isFresh = freshFlags.getOrElse(i) { false }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                checked = checked.toMutableList().also { it[i] = !on }
                            }
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            state = if (on) ToggleableState.On else ToggleableState.Off,
                            onClick = {
                                checked = checked.toMutableList().also { it[i] = !on }
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        AppIcon(rule.target, size = 26.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            AppText(
                                rule.name.ifBlank { rule.target },
                                fontSize = 14.sp,
                                maxLines = 1,
                            )
                            AppText(
                                "${matchLabel(rule.matchMode)} " +
                                    "${matchSummary(rule.match)} · ${actionLabel(rule.action)}" +
                                    if (rule.enabled) "" else Str.t(" · 默认关闭"),
                                fontSize = 11.sp,
                                maxLines = 1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        if (isFresh) {
                            Spacer(Modifier.width(8.dp))
                            // 只标新增：已存在的不加任何字，也不压暗，和平时一样可选
                            AppText(
                                Str.t("新增"),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        AppText(
            if (editingAddress) Str.t("收起") else Str.t("填写其他地址"),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { editingAddress = !editingAddress }
                .padding(vertical = 6.dp),
        )
        if (editingAddress) {
            Spacer(Modifier.height(4.dp))
            TextField(
                value = custom,
                onValueChange = { custom = it },
                label = Str.t("https://…/rules.json（留空用官方仓库）"),
                useLabelAsPlaceholder = true,
                singleLine = false,
                modifier = Modifier.fillMaxWidth(),
            )
            // 地址不会自己生效：给一个明确的「获取」，否则用户填完只觉得按钮没反应
            val typed = custom.trim()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // 失败时上面已经有错误行，这里再说「地址已改动」会让人以为只是没点获取
                if (fetched.isEmpty()) {
                    Spacer(Modifier.weight(1f))
                } else {
                    AppText(
                        when {
                            typed.isEmpty() && loadedUrl.isEmpty() -> Str.t("当前就是官方仓库")
                            typed == loadedUrl -> Str.t("已按这个地址获取")
                            typed.isEmpty() -> Str.t("留空会回到官方仓库，点右侧「获取」")
                            else -> Str.t("地址已改动，点右侧「获取」")
                        },
                        fontSize = 11.sp,
                        maxLines = 1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                }
                AppText(
                    if (busy) Str.t("获取中…") else Str.t("获取"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (busy) MiuixTheme.colorScheme.onSurfaceVariantSummary
                    else MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !busy) { load() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        DialogActions {
            DialogAction(Str.t("取消"), onClick = onDismiss)
            DialogAction(
                when {
                    busy -> Str.t("获取中…")
                    fetched.isEmpty() -> Str.t("重试")
                    custom.trim() != loadedUrl -> Str.t("获取该地址")
                    else -> Str.t("导入 %d 条", picked.size)
                },
                primary = true,
                onClick = {
                    when {
                        busy -> Unit
                        fetched.isEmpty() -> load()
                        custom.trim() != loadedUrl -> load()
                        picked.isEmpty() -> HintState.show(Str.t("请勾选要导入的规则"))
                        else -> onImport(picked)
                    }
                },
            )
        }
    }
}

/** 页面级全宽主按钮：执行测试、保存规则都用它，和列表里的行式入口区分开。 */
@Composable
internal fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    NxbButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        variant = NxbButtonVariant.Primary,
        size = NxbButtonSize.L,
        enabled = enabled,
    )
}

/** 紧凑规则行：图标 28dp + 两行文字 + 开关，一行约 56dp，规则多时也能一屏看十来条。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun CompactRuleRow(
    title: String,
    summary: String,
    /** 行尾的小徽标（如「仅复制」）；null 表示不需要。 */
    badge: String? = null,
    pkg: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    dimmed: Boolean = false,
    /** 拖拽把手的手势修饰符；null 表示这行不可拖动（非选择模式或搜索态）。 */
    handleModifier: Modifier? = null,
    /** 选择模式：行首出现勾选圈、右侧出现把手、开关让位。 */
    selecting: Boolean = false,
    /** 选择模式下这一行是否已选中。 */
    selected: Boolean = false,
    /** 已锁定位置：整理、导入这类自动排序不会动它。 */
    pinned: Boolean = false,
    /** 刚导入进来的新条目：名称后挂一个「新增」小标，30 分钟后自动消失。 */
    fresh: Boolean = false,
    /** 规则检查「定位」后的短暂高亮。 */
    highlighted: Boolean = false,
) {
    // 总开关一关整列压暗：补间一下，几十行不会同时「闪」成灰色
    val rowAlpha by animateFloatAsState(
        targetValue = if (dimmed && !selecting) 0.4f else 1f,
        animationSpec = Motion.Fade,
        label = "compactRuleRowAlpha",
    )
    val switchAlpha by animateFloatAsState(
        targetValue = if (dimmed) 0.6f else 1f,
        animationSpec = Motion.Fade,
        label = "compactRuleSwitchAlpha",
    )
    // 选中底：从透明补到主色 10%，勾选时不会「啪」地冒出一块蓝
    val selectedBg by animateColorAsState(
        targetValue = if (selecting && selected) {
            MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
        } else {
            Color.Transparent
        },
        animationSpec = Motion.color(),
        label = "ruleSelectedBg",
    )
    // 规则检查定位后的高亮底：淡入、2 秒后淡出
    val highlightBg by animateColorAsState(
        targetValue = if (highlighted) {
            MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
        } else {
            Color.Transparent
        },
        animationSpec = Motion.color(),
        label = "ruleHighlightBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 选择模式下不压暗：否则勾选圈和图标一起变得看不清
            .alpha(rowAlpha)
            .background(selectedBg)
            .background(highlightBg)
            .combinedClickable(
                // 总开关关闭时也允许选择：暂停期间照样能清理不要的规则
                onClick = { if (!dimmed || selecting) onClick() },
                onLongClick = onLongClick,
            )
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
                    )
                    .border(
                        1.5.dp,
                        if (selected) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f)
                        },
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        NxbIcons.check,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = Color.White,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        AppIcon(pkg, size = 28.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(title, fontSize = 15.sp, maxLines = 1, modifier = Modifier.weight(1f, false))
                if (pinned) {
                    Spacer(Modifier.width(6.dp))
                    // 小锁只表示状态，点行本身还是走选中/编辑，别把手势抢走
                    Icon(
                        NxbIcons.lock,
                        contentDescription = Str.t("位置已锁定"),
                        modifier = Modifier.size(13.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (fresh) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        AppText(
                            Str.t("新增"),
                            fontSize = 9.sp,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            AppText(
                summary,
                fontSize = 12.sp,
                maxLines = 1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        val tag = badge
        if (tag != null) {
            // 只做状态描述：点行仍然是选中/编辑，别把点击手势抢走
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                AppText(
                    tag,
                    fontSize = 10.sp,
                    maxLines = 1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        if (!selecting) {
            Switch(
                checked = enabled,
                onCheckedChange = if (dimmed) null else onToggle,
                enabled = !dimmed,
                // 总开关关闭时开关本身也再淡一档，否则那抹蓝色比灰掉的文字还抢眼
                modifier = Modifier.alpha(switchAlpha),
            )
        }
        if (handleModifier != null) {
            Box(
                modifier = handleModifier.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    NxbIcons.drag,
                    contentDescription = Str.t("拖动排序"),
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        if (!selecting) NxbArrowStrong()
    }
}

/**
 * 整理弹窗里的一行：整行可点，右侧是 Miuix 的 Checkbox。
 *
 * 三个维度可叠加，比较顺序固定为「精度 → 启用 → 名称」，跟弹窗里的排列一致。
 */
@Composable
private fun SortOptionRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 整行可点、但刻意去掉了水波（弹窗里那圈扩散很抢眼）；
            // 用轻微按压回缩代替，否则点一下完全没有反馈
            .pressScale(0.98f)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) }
            .padding(start = 2.dp, end = 2.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(title, fontSize = 15.sp)
            Spacer(Modifier.height(2.dp))
            AppText(
                summary,
                fontSize = 12.sp,
                maxLines = 1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Spacer(Modifier.width(12.dp))
        Checkbox(
            state = if (checked) ToggleableState.On else ToggleableState.Off,
            onClick = { onCheckedChange(!checked) },
        )
    }
}

/**
 * 全局测试：输入一条链接，看它会被哪条规则接走；命中后直接给出可跳转的按钮。
 *
 * 跳转复用 [OpenIntent]（通知用的那套翻译），所以这里点「打开 xx」进去的效果
 * 与实际点链接、点气泡完全一致；目标没装或系统不收这条链接时一律回退浏览器。
 */
@Composable
private fun TestDialog(
    rules: List<DispatchRule>,
    names: Map<String, String>,
    rulesEnabled: Boolean = true,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    /** 命中的规则；为 null 表示还没有可跳转的目标（未测、未命中或总开关关闭）。 */
    var hit by remember { mutableStateOf<DispatchRule?>(null) }
    var hitUrl by remember { mutableStateOf("") }
    var hitInstalled by remember { mutableStateOf(false) }

    fun clearHit() {
        result = null
        hit = null
        hitUrl = ""
        hitInstalled = false
    }

    /**
     * 真正跳转。测试弹窗挂在 Activity 上，属于前台可见窗口，
     * 普通 startActivity 就能起来，不需要 root 或跳板。
     */
    fun launch(rule: DispatchRule?, url: String) {
        val intent = OpenIntent.build(context, url, rule)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            // 目标不收这条链接（没做 App Links 验证 / 没装）时退回浏览器，保证点了有反应
            val webOk = runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            if (webOk.isFailure) {
                // 应用内提示统一走官方 Snackbar，不再混用系统 Toast
                HintState.show(Str.t("启动失败：") + it.javaClass.simpleName)
            }
        }
    }

    fun runTest() {
        val raw = input.trim()
        clearHit()
        result = when {
            raw.isEmpty() -> Str.t("先输入链接或一段文本")
            !rulesEnabled -> Str.t("规则总开关已关闭，实际不会命中任何规则")
            rules.isEmpty() -> Str.t("当前没有启用中的规则，将交由系统浏览器打开")
            else -> {
                // 一次「测试」要把两条触发链路都走一遍：先按点击匹配，没中再按复制匹配。
                // 只按点击试的话，source=copy 的规则（现在规则表里绝大多数都是）永远显示未命中。
                val rule = UrlUtil.matchDispatch(raw, rules, DispatchRule.FROM_CLICK)
                    ?: UrlUtil.matchDispatch(raw, rules, DispatchRule.FROM_COPY)
                if (rule == null) {
                    Str.t("未命中：该链接将交由系统浏览器打开")
                } else {
                    val label = names[rule.target] ?: rule.target
                    // 发送动作要的是原文，其它动作（view / scheme / copy）以模板展开结果为准
                    val opened = if (rule.action == DispatchRule.OPEN_SEND) {
                        UrlUtil.findUri(raw) ?: raw
                    } else {
                        UrlUtil.expandDispatch(raw, rule).ifBlank { UrlUtil.findUri(raw) ?: raw }
                    }
                    val installed = runCatching {
                        context.packageManager.getApplicationInfo(rule.target, 0)
                    }.isSuccess
                    hit = rule
                    hitUrl = opened
                    hitInstalled = installed
                    val via = when (rule.source) {
                        DispatchRule.FROM_CLICK -> Str.t("点击触发")
                        DispatchRule.FROM_COPY -> Str.t("复制触发")
                        else -> Str.t("点击或复制")
                    }
                    buildString {
                        append(Str.t("命中（%s）", via))
                        append(" → ").append(actionLabel(rule.action)).append("｜").append(label)
                        append("\n").append(Str.t("最终链接：%s", opened))
                        if (!installed) {
                            append("\n").append(Str.t("目标应用未安装，实际会改用浏览器打开"))
                        }
                    }
                }
            }
        }
    }

    AppDialog(onDismiss = onDismiss) {
        AppText(Str.t("测试规则"), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        AppText(
            Str.t("按当前启用中的规则判断去向，命中后可跳转测试"),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        TextField(
            value = input,
            onValueChange = {
                input = it
                clearHit()
            },
            label = Str.t("输入链接或复制内容"),
            useLabelAsPlaceholder = true,
            singleLine = false,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        AppText(
            result ?: Str.t("等待测试"),
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        // 命中之后才出现的跳转按钮：占满一行，比和「关闭／执行测试」挤在一行更好点
        val hitRule = hit
        if (hitRule != null) {
            Spacer(Modifier.height(10.dp))
            DialogAction(
                text = if (hitInstalled) {
                    Str.t("打开 %s", names[hitRule.target] ?: hitRule.target)
                } else {
                    Str.t("用浏览器打开")
                },
                primary = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = { launch(if (hitInstalled) hitRule else null, hitUrl) },
            )
        }
        Spacer(Modifier.height(12.dp))
        DialogActions {
            DialogAction(Str.t("关闭"), onClick = onDismiss)
            DialogAction(Str.t("执行测试"), primary = hitRule == null, onClick = { runTest() })
        }
    }
}

/** 匹配栏的即时校验结果：ok=false 时把问题直接写出来，别等保存完才发现永远不命中。 */
private data class MatchCheck(
    val ok: Boolean,
    val message: String,
    /** 建议值：用户贴了整条链接时，一键换成纯域名。 */
    val suggest: String? = null,
)

private fun matchCheck(match: String, mode: String): MatchCheck {
    val v = match.trim()
    if (v.isEmpty()) {
        return MatchCheck(false, Str.t("这一栏决定什么样的链接会被接住，先填一个试试"))
    }
    if (mode == DispatchRule.MATCH_REGEX || mode == DispatchRule.MATCH_TEXT) {
        val err = runCatching { Regex(v) }.exceptionOrNull()
        return if (err == null) {
            MatchCheck(true, Str.t("正则语法正确，保存后立即生效"))
        } else {
            MatchCheck(false, Str.t("正则语法错误：") + (err.message ?: Str.t("无法编译")).take(80))
        }
    }
    if (mode == DispatchRule.MATCH_KEYWORD) {
        return MatchCheck(true, Str.t("文案里出现其中任意一个词就命中"))
    }
    val first = v.substringBefore(' ').trim()
    val host = UrlUtil.hostOf(first)
    if (mode == DispatchRule.MATCH_HOST) {
        if (first.contains("://") && !host.isNullOrBlank()) {
            return MatchCheck(true, Str.t("这是整条链接，域名是 %s", host), suggest = host)
        }
        if (host.isNullOrBlank() && v.contains('/')) {
            return MatchCheck(false, Str.t("域名匹配只比域名，带 / 路径不会命中；只写主机名即可"))
        }
        return MatchCheck(true, Str.t("保存后立即生效"))
    }
    return MatchCheck(true, Str.t("保存后立即生效"))
}

/** 保存前自检：用一条真实链接走完整匹配，把「会不会命中、最后交给谁」当场说清楚。 */
private data class SelfCheck(val ok: Boolean, val title: String, val detail: String)

private fun selfCheck(sample: String, rule: DispatchRule, targetLabel: String): SelfCheck {
    val text = sample.trim()
    if (text.isEmpty()) {
        return SelfCheck(false, Str.t("未填示例链接"), Str.t("粘贴一条链接，检查是否命中"))
    }
    if (rule.target.isBlank()) {
        return SelfCheck(false, Str.t("未选目标应用"), Str.t("请先选择目标应用"))
    }
    val from = if (rule.source == DispatchRule.FROM_CLICK) DispatchRule.FROM_CLICK else DispatchRule.FROM_COPY
    val hit = UrlUtil.matchDispatch(text, listOf(rule.copy(enabled = true)), from)
    if (hit == null) {
        return SelfCheck(
            false,
            Str.t("该规则不匹配此链接"),
            when (rule.matchMode) {
                DispatchRule.MATCH_HOST -> Str.t("域名匹配只比主机名，链接里的路径和参数不参与")
                DispatchRule.MATCH_EXACT -> Str.t("精确匹配要求整条链接完全一致")
                DispatchRule.MATCH_REGEX, DispatchRule.MATCH_TEXT -> Str.t("正则没匹配上，先看匹配栏下面的语法提示")
                DispatchRule.MATCH_KEYWORD -> Str.t("文案里没出现关键词，或链接没通过校验正则")
                else -> Str.t("检查匹配模式与内容是否对得上")
            },
        )
    }
    val finalUrl = UrlUtil.expandDispatch(text, rule, sample).ifBlank { UrlUtil.findUri(text) ?: text }
    return SelfCheck(
        true,
        Str.t("命中 → 交给 %s", targetLabel),
        Str.t("最终地址：%s", finalUrl),
    )
}


/** PullToRefresh 默认文案是英文，这里给出简体中文四态（与首页一致）。 */
private val DispatchRefreshTexts: List<String>
    get() = listOf(Str.t("下拉刷新"), Str.t("松开刷新"), Str.t("正在刷新…"), Str.t("刷新完成"))

/**
 * 让气泡服务收掉当前气泡。
 *
 * 关闭「规则总开关」时调用：气泡是独立悬浮窗，开关只影响之后要不要弹，
 * 不会自己去收已经画出来的那个，用户看到的就是「关了还挂着」。
 */
private fun hideBubble(context: android.content.Context) {
    runCatching {
        context.contentResolver.call(
            android.net.Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/hide"),
            "hide",
            null,
            null,
        )
    }
}

/** 规则检查里一条问题的简短原因（行内第二行用，不带规则名）。 */
private fun auditReason(issue: DispatchAudit.Issue, rules: List<DispatchRule>): String =
    when (issue) {
        is DispatchAudit.Issue.Duplicate -> Str.t("与 #%d 重复", issue.earlier + 1)
        is DispatchAudit.Issue.Shadowed -> {
            val by = rules.getOrNull(issue.earlier)?.let { DispatchAudit.labelOf(it) }.orEmpty()
            Str.t("被 #%d %s 覆盖", issue.earlier + 1, by)
        }
        is DispatchAudit.Issue.EmptyMatch -> Str.t("无匹配内容")
        is DispatchAudit.Issue.EmptyTarget -> Str.t("无目标应用")
    }
