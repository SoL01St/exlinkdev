package io.github.sol01st.nobrowser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 静态注册的包变化接收器。
 *
 * 之前是 App 里动态注册的匿名 receiver：进程被系统回收时收不到广播，装回应用那次
 * PACKAGE_ADDED 就丢了，规则卡在关闭。改成 manifest 静态注册后，系统包变化会直接
 * 拉起本进程处理，不需要用户先打开 ExLink。
 *
 * PACKAGE_ADDED / REMOVED / REPLACED 在 Android 8+ 隐式广播限制的白名单里，静态注册有效；
 * exported=false 仍能收到系统广播，同时挡住第三方 App 伪造广播误开关规则。
 */
class PackageChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.data?.schemeSpecificPart ?: return
        // 自己升级由 ACTION_MY_PACKAGE_REPLACED 走不到这里，这里只处理别人
        if (pkg == context.packageName) return
        val action = intent.action ?: return
        // 覆盖安装会先发 REMOVED(replacing=true) 再发 ADDED：跳过中间那次 REMOVED，
        // 否则规则会被关一下又开一下（虽然结果对，但会多下发一次配置）。
        val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        if (action == Intent.ACTION_PACKAGE_REMOVED && replacing) return

        // onReceive 跑在主线程且有时限；落盘 + publishConfig 是 IO，必须 goAsync
        // 保住进程，否则可能做一半就被系统杀掉，规则开关只改了一半。
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext
                runCatching { syncManagedScope(app) }
                // 链接去向规则按安装状态联动：卸载关掉、装回来打开，
                // 只动系统自动关的那些，不碰用户手动关的。
                val installed = action != Intent.ACTION_PACKAGE_REMOVED
                runCatching { RuleStore(app).onPackageChanged(pkg, installed) }
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * 把作用域对齐成「本模块管理的那批已安装应用」。
     *
     * syncAll 是多退少补，不能把用户手动勾的系统框架 / 系统界面直接删掉，
     * 所以只在「已安装应用」这个范围内做差集（与 AppRoot 启动那次同一套语义）。
     */
    private fun syncManagedScope(context: Context) {
        val store = RuleStore(context)
        val apps = store.load()
        val installed = InstalledApps.load(context).mapTo(HashSet()) { it.pkg }
        val wanted = apps
            .filter { it.enabled && it.packageName in installed }
            .map { it.packageName }
        val current = ScopeManager.readScope()
        val ok = if (current == null) {
            ScopeManager.syncAll(wanted)
        } else {
            val managed = current.filter { it in installed }.toSet()
            ScopeManager.syncAll((current - managed) + wanted)
        }
        if (!ok) {
            android.util.Log.w("ExLinkNoBrowser", "package change: sync scope failed")
        }
    }
}
