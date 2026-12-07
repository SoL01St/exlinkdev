package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 提示的语气：只决定左边那颗图标，不改底色——任何底色上都要保证可读。 */
enum class HintKind { Info, Done, Warn }

data class HintMessage(val text: String, val kind: HintKind)

/**
 * 全局轻提示。
 *
 * 从官方 Snackbar 换成自绘胶囊，原因有三：
 * 1. Snackbar 是「操作反馈」语义，带方形表面和主题色动作按钮，用在「已保存」这类提示上太重；
 * 2. 自绘之后入场/退场能和 [Motion] 保持一致（淡入 + 轻微上移），位置也不再被 IME 顶得忽高忽低；
 * 3. 50 个调用点全走 [show] 这一个入口，改样式不用逐个改。
 *
 * [show] 仍是普通函数、不要求协程上下文；新消息直接顶掉旧消息，不排队——
 * 提示条本来就不该让人等上一条播完。
 */
object HintState {

    /** 当前要显示的提示；null 表示没有。渲染见 [HintBar]。 */
    var message: HintMessage? by mutableStateOf(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var hideJob: Job? = null

    fun show(text: String) = show(text, null)

    /**
     * @param kind 传 null 时按文案猜：带「失败 / 无法 / 未连接」用警告图标，
     *   带「已 / 成功 / 完成」用对勾，其余用信息点。猜错只是图标不同，不影响内容。
     */
    fun show(text: String, kind: HintKind?) {
        if (text.isBlank()) return
        message = HintMessage(text, kind ?: guessKind(text))
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(ShowMillis)
            message = null
        }
    }

    /**
     * 停留时长。原来 2400ms，「新增 12 条，跳过 30 条已存在…」这种长文案读不完；
     * 3200ms 够扫一眼整句，又不至于挡着下一步操作。
     */
    private const val ShowMillis = 3200L

    private val warnWords = listOf(
        "失败", "错误", "打不开", "无法", "不可用", "未连接", "未启用",
        "没有", "拒绝", "超时", "异常", "不支持",
    )
    private val doneWords = listOf("已", "成功", "完成", "保存")

    private fun guessKind(text: String): HintKind = when {
        warnWords.any { text.contains(it) } -> HintKind.Warn
        doneWords.any { text.contains(it) } -> HintKind.Done
        else -> HintKind.Info
    }
}

private val HintKind.vector: ImageVector
    get() = when (this) {
        HintKind.Info -> Icons.Filled.Info
        HintKind.Done -> Icons.Filled.Done
        HintKind.Warn -> Icons.Filled.Warning
    }

/**
 * 提示条本体：圆角 18dp 的实色胶囊 + 0.5dp 描边 + 投影，左侧语气图标。
 *
 * 用实色而不是毛玻璃：提示条经常出现在列表、开关上面，透出内容会让 13sp 的字看不清。
 */
@Composable
fun HintBar(modifier: Modifier = Modifier) {
    val hint = HintState.message
    // 退场时 message 已经被清空，这里留一份最后的内容：
    // 否则淡出的那一帧文字先变空、只剩一个空胶囊，看着像闪了一下
    var last by remember { mutableStateOf<HintMessage?>(null) }
    LaunchedEffect(hint) { if (hint != null) last = hint }
    val shown = hint ?: last

    AnimatedVisibility(
        visible = hint != null,
        modifier = modifier,
        enter = fadeIn(tween(140)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 2 },
    ) {
        val m = shown
        if (m != null) {
            Row(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .shadow(6.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .border(
                        0.5.dp,
                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                        RoundedCornerShape(18.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = m.kind.vector,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.width(9.dp))
                AppText(
                    m.text,
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 3,
                )
            }
        }
    }
}