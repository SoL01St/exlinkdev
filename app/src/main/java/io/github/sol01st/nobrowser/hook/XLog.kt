package io.github.sol01st.nobrowser.hook

/**
 * 宿主进程里的调试日志。
 *
 * 为什么不用 `android.util.Log`：AGP 的 `proguard-android-optimize.txt`（即 R8 内置的
 * android-optimize 规则）里有
 *
 * ```
 * -assumenosideeffects class android.util.Log { ... }
 * ```
 *
 * release 包里 `d/i/w/e` 连同 `println` 一起被当成「无副作用调用」整条删掉 —— 线上出问题
 * 什么都看不到，之前只能靠 Toast 猜链路走到哪一步。
 *
 * 所以这里双写：
 * - Logcat：调试期实时看，release 包会被删掉（无所谓）；
 * - [HookLog]：provider 推回模块 App 的 `hook.log`。这条调用本身有副作用，R8 不会删，
 *   是 release 包唯一能看到日志的地方，也是「运行诊断」页读的那份文件。
 *
 * 只做 I/W/E：判定日志（intercept / skip / whitelisted）早就有自己的 `d()` / `i()` 通道，
 * 不要重复。
 */
internal object XLog {

    private const val TAG = "ExLinkNoBrowser"

    /** 配置里的日志总开关关闭时不写，跟判定日志保持一致。 */
    @Volatile
    var enabled: Boolean = true

    fun i(msg: String) = emit('I', msg, null)

    fun w(msg: String, t: Throwable? = null) = emit('W', msg, t)

    fun e(msg: String, t: Throwable? = null) = emit('E', msg, t)

    private fun emit(level: Char, msg: String, t: Throwable?) {
        if (!enabled) return
        // 异常只记类型和 message：堆栈进 logcat 就够，hook.log 是给人看的滚动文件
        val text = if (t == null) {
            msg
        } else {
            msg + " · " + t.javaClass.simpleName + ": " + (t.message ?: "")
        }
        when (level) {
            'I' -> android.util.Log.i(TAG, text)
            'W' -> android.util.Log.w(TAG, text, t)
            else -> android.util.Log.e(TAG, text, t)
        }
        // 上一行在 release 包里没了，真正留下来的是这一行
        HookLog.write("[" + level + "] " + text.take(400))
    }
}
