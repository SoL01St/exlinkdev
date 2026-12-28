package io.github.sol01st.nobrowser.data

import android.util.Log
import io.github.sol01st.nobrowser.core.Constants

/**
 * LSPosed 配置读写，全部走框架 service（libxposed API 102），不需要 root。
 *
 * 5.1.4 起点击接管与复制直达都在 system_server 里运行，应用不再需要加入作用域；
 * 这里只剩两件事：
 *  - [removeScope] → `removeScope()`，清理旧版本误勾的应用（如 com.xiaomi.aicr）
 *  - [publishConfig] → `getRemotePreferences()`，宿主侧用同名 group 读取
 *
 * 框架 service 不可用时返回 false，调用方负责提示用户。
 */
object ScopeManager {

    private const val TAG = "ExLinkNoBrowser"

    /** 框架是否已连接；false 时下面所有操作都会失败。 */
    fun available(): Boolean = XposedConnection.connected()

    /** 取消一个应用的作用域（幂等）。 */
    fun removeScope(packageName: String): Boolean {
        val svc = XposedConnection.service() ?: return false
        return runCatching {
            if (packageName in svc.scope) svc.removeScope(listOf(packageName))
            true
        }.getOrElse { e ->
            Log.w(TAG, "移除作用域失败：$packageName", e)
            false
        }
    }

    /**
     * 下发规则配置。
     *
     * 写进 `nxb_config` 这个 group，宿主进程用
     * `getRemotePreferences("nxb_config")` 读到的是同一份数据，全程不需要 root。
     */
    fun publishConfig(json: String): Boolean {
        val svc = XposedConnection.service() ?: return false
        return runCatching {
            svc.getRemotePreferences(Constants.PREFS_NAME)
                .edit()
                .putString(Constants.PREFS_KEY_RULES, json)
                .commit()
        }.getOrElse { e ->
            Log.w(TAG, "写入框架远程配置失败", e)
            false
        }
    }
}
