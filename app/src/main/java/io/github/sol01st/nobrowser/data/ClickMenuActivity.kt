package io.github.sol01st.nobrowser.data

import android.app.Activity
import android.content.Intent
import android.os.Bundle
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
        dispatch(intent)
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        dispatch(newIntent)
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
        SystemClickMenu.show(this, token, url, caller)
    }
}
