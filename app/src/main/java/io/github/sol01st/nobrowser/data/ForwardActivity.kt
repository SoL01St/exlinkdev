package io.github.sol01st.nobrowser.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

/**
 * 透明的跳板 Activity。
 *
 * 为什么需要它：气泡是后台服务里的悬浮窗，直接 startActivity 会被系统拒绝
 * （logcat: Abort background activity starts from <uid>），HyperOS 还会把它当成
 * 「后台应用跳转」再拦一道，表现就是点了气泡完全没反应。
 *
 * 这里先用 PendingIntent 把**自己**的 Activity 拉到前台（同应用启动不受跨应用限制），
 * 再由这个前台 Activity 去启动目标应用——此时调用方是前台应用，系统正常放行，
 * HyperOS 最多弹一次「允许跳转」确认，用户点一次之后就不再出现。
 *
 * 不加载任何布局，秒进秒退，视觉上几乎察觉不到。
 *
 * 结果回写：外层发起跳板时只能记「已发起」（queued），真实结果是这里
 * startActivity 之后才补进 hook.log 的——ok / fallback / failed 三种，
 * 免得启动失败也在日志里显示成成功。
 */
class ForwardActivity : Activity() {

    private var fired = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    /**
     * 真正的 startActivity 不能写在 onCreate 里。
     *
     * 跳板刚创建、WindowManager 还没把它认定为「已显示」的时候去启动别的应用，
     * 系统会把这次启动挂起来，实测要 18~29 秒才落到目标 App 上（有时干脆不落）。
     * 等 onResume 之后再等 200ms，跳板这时才算真的可见，第二层判定才放行。
     */
    override fun onResume() {
        super.onResume()
        if (fired) return
        fired = true
        window.decorView.postDelayed({ fire() }, 200L)
    }

    private fun fire() {
        val target = targetOf(intent)
        val opts = optionsOf(intent)
        val started = target != null && runCatching {
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (opts != null) startActivity(target, opts) else startActivity(target)
        }.isSuccess
        // 目标不收这条链接（百度网盘就是不收 http 的典型）时，至少让浏览器接住，
        // 否则用户看到的就是「点气泡只弹回 ExLink」
        val fellBack = if (started) false else openFallback(opts)
        record(if (started) "ok" else if (fellBack) "fallback" else "failed")
        // 不要立刻 finish：刚拉起来的目标还没完成绘制，这时退掉跳板会把它一起带走
        // （表现就是「启动页闪一下又退回」）。留半秒让目标先进入前台。
        window.decorView.postDelayed({
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }, 500)
    }

    /** 回退浏览器；成功返回 true。 */
    private fun openFallback(opts: Bundle? = null): Boolean {
        val url = intent.getStringExtra(EXTRA_FALLBACK) ?: return false
        return runCatching {
            val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (opts != null) startActivity(view, opts) else startActivity(view)
        }.isSuccess
    }

    /**
     * 把真实结果补进 hook.log。
     *
     * 前缀（pkg / rule / action / url）由发起方拼好传进来，这样两层记录的字段
     * 完全一致，日志页按 `direct` 行解析时不会出现半截记录。
     */
    private fun record(result: String) {
        val head = intent.getStringExtra(EXTRA_RECORD) ?: return
        if (!UiPrefs.logging(this)) return
        HookLogFile.append(this, "direct", "$head result=$result via=forward")
    }

    private fun targetOf(from: Intent): Intent? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            from.getParcelableExtra(EXTRA_TARGET, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            from.getParcelableExtra(EXTRA_TARGET) as? Intent
        }
    }.getOrNull()

    /** 小窗启动参数；没开小窗时是 null。 */
    private fun optionsOf(from: Intent): Bundle? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            from.getParcelableExtra(EXTRA_OPTIONS, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            from.getParcelableExtra(EXTRA_OPTIONS) as? Bundle
        }
    }.getOrNull()

    companion object {
        private const val EXTRA_TARGET = "target_intent"
        private const val EXTRA_OPTIONS = "target_options"
        private const val EXTRA_FALLBACK = "fallback_url"
        private const val EXTRA_RECORD = "record_head"

        /** 包一层跳板 intent，交给 PendingIntent 启动。 */
        fun wrap(
            context: Context,
            target: Intent,
            fallbackUrl: String? = null,
            recordHead: String? = null,
            options: Bundle? = null,
        ): Intent =
            Intent(context, ForwardActivity::class.java)
                .putExtra(EXTRA_TARGET, target)
                .apply {
                    if (options != null) putExtra(EXTRA_OPTIONS, options)
                    if (!fallbackUrl.isNullOrBlank()) putExtra(EXTRA_FALLBACK, fallbackUrl)
                    if (!recordHead.isNullOrBlank()) putExtra(EXTRA_RECORD, recordHead)
                }
    }
}
