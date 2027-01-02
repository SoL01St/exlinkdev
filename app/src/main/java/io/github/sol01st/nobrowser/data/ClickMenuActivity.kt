package io.github.sol01st.nobrowser.data

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.WindowInsetsController
import android.view.WindowManager
import io.github.sol01st.nobrowser.hook.SystemClickHook
import io.github.sol01st.nobrowser.hook.SystemClickMenu

/**
 * 系统侧点击接管用的透明菜单宿主。
 *
 * 不勾任何 app 作用域时，点击接管发生在 system_server 里（[SystemClickHook]）：
 * 它把「点链接启动网页容器」改写成启动这个 Activity，原始请求用 token 存在 system_server。
 * 这里负责加载配置、跑判定、弹同款菜单（[SystemClickMenu]），选完「应用内打开」时
 * 发一个带回 token 的请求，让 system_server 把原始启动原样放回去。
 *
 * 无界面：窗口全透明（主题见 manifest），真正的内容是 [SystemClickMenu] 弹的对话框。
 */
class ClickMenuActivity : Activity() {

    private var shownUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Activity 级转场各宿主表现不一（微信里是从右往左滑入），菜单进场交给胶囊自己的缩放。
        runCatching { overridePendingTransition(0, 0) }
        runCatching { window?.setWindowAnimations(0) }
        // 确保 DecorView 已建立：window.insetsController 依赖它，onCreate 里不先碰一下会拿到 null，
        // 状态栏外观就设不进去（只剩主题默认值）。
        runCatching { window?.decorView }
        val hostAppearance = intent.getIntExtra(SystemClickHook.EXTRA_STATUS_APPEARANCE, -1)
        io.github.sol01st.nobrowser.hook.HookEngine.selfLog("sys-click status extra=$hostAppearance")
        setupTransparentBars(hostAppearance)
        dispatch(intent)
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        dispatch(newIntent)
    }

    /**
     * 透明菜单壳默认会把状态栏变成一整条黑（主题没画系统栏背景、也没有透明色）。
     * 这里让系统栏透明、图标颜色跟随深浅色，弹出菜单时上下的内容就还是宿主的画面。
     */
    private fun setupTransparentBars(hostAppearance: Int = -1) {
        runCatching {
            val w = window ?: return@runCatching
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            w.statusBarColor = Color.TRANSPARENT
            w.navigationBarColor = Color.TRANSPARENT
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val appearance = if (hostAppearance >= 0) {
                // 照抄发起页当前的状态栏外观：微信/酷安这类深色状态栏下保持白色图标，不反色
                hostAppearance and mask
            } else {
                val light = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
                    Configuration.UI_MODE_NIGHT_YES
                if (light) mask else 0
            }
            w.insetsController?.setSystemBarsAppearance(appearance, mask)
        }
    }

    private fun dispatch(i: Intent?) {
        val token = i?.getStringExtra(SystemClickHook.EXTRA_TOKEN)
        val url = i?.getStringExtra(SystemClickHook.EXTRA_URL)
        val caller = i?.getStringExtra(SystemClickHook.EXTRA_CALLER)
        if (token.isNullOrBlank() || url.isNullOrBlank() || caller.isNullOrBlank()) {
            finish()
            return
        }
        // 同一条链接又被「启动」了一次（宿主重发）：沿用当前菜单，只更新 token
        val prev = shownUrl
        if (prev != null && prev == url && SystemClickMenu.isCurrent(url)) {
            SystemClickMenu.updateToken(token)
            return
        }
        shownUrl = url
        // 菜单窗口跟随点击：system_server 记录的手指落点（screen 坐标），PUT 给 HookEngine
        val tx = i.getIntExtra(SystemClickHook.EXTRA_TOUCH_X, -1)
        val ty = i.getIntExtra(SystemClickHook.EXTRA_TOUCH_Y, -1)
        io.github.sol01st.nobrowser.hook.HookEngine.selfLog("sys-click touch extra tx=$tx ty=$ty")
        if (tx >= 0 && ty >= 0) {
            io.github.sol01st.nobrowser.hook.HookEngine.setSelfTouch(tx, ty)
        }
        SystemClickMenu.show(this, token, url, caller)
    }
}
