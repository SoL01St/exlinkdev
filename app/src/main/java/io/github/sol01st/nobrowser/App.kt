package io.github.sol01st.nobrowser

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.XposedConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // 尽早注册：框架的 binder 通过 XposedProvider 送进来，注册晚了会错过绑定，
        // 之后作用域读写与配置下发都会退回需要 root 的老通道。
        XposedConnection.init()
        registerPackageWatcher()
        // 装回应用时的 PACKAGE_ADDED 广播只有进程活着才收得到；进程被回收后那次广播
        // 就丢了，规则会卡在关闭。启动时按当前安装状态把「自动关闭」的规则对齐一遍。
        ioScope.launch { runCatching { RuleStore(this@App).reconcileAutoDisabled() } }
        // 自动检查更新放在 AppRoot（界面层）做：查到的结果要同时更新首页提示卡和通知，
        // 在这里做拿不到界面状态，会多查一遍网络。
    }

    /**
     * 新装 / 卸载 / 覆盖安装后自动对齐 LSPosed 作用域。
     *
     * 之前只在模块 App 启动时同步一次，于是最常见的一个坑是：用户刚装上贴吧、TIM 这类
     * 内置规则应用，打开模块看到列表里已经有了、开关也是开的，实际作用域里却没有这个包
     * → 点链接毫无反应，而且界面显示的是一切正常。
     *
     * 进程活着就一直有效；进程被杀后靠 AppRoot 启动时那次同步兜底。
     */
    private fun registerPackageWatcher() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val pkg = intent?.data?.schemeSpecificPart ?: return
                    // 自己升级由 ACTION_MY_PACKAGE_REPLACED 走不到这里，这里只处理别人
                    if (pkg == packageName) return
                    val action = intent.action ?: return
                    // 覆盖安装会先发 REMOVED(replacing=true) 再发 ADDED：跳过中间那次 REMOVED，
                    // 否则规则会被关一下又开一下（虽然结果对，但会多下发一次配置）。
                    val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    if (action == Intent.ACTION_PACKAGE_REMOVED && replacing) return
                    ioScope.launch {
                        runCatching { syncManagedScope() }
                        // 链接去向规则按目标应用安装状态联动开关：卸载关掉、装回来打开，
                        // 只动系统自动关的那些，不碰用户手动关的。
                        val installed = action != Intent.ACTION_PACKAGE_REMOVED
                        runCatching { RuleStore(context!!).onPackageChanged(pkg, installed) }
                    }
                }
            }
            // minSdk 33：系统广播用三参版本注册，避免 Android 14 要求的显式 flag 缺失
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        }
    }

    /**
     * 把作用域对齐成「本模块管理的那批已安装应用」。
     *
     * 和 AppRoot 里那次同步同一套语义：`syncAll` 是多退少补，不能把用户手动勾的
     * 系统框架 / 系统界面直接删掉，所以只在「已安装应用」这个范围内做差集。
     */
    private fun syncManagedScope() {
        val store = RuleStore(this)
        val apps = store.load()
        val installed = InstalledApps.load(this).mapTo(HashSet()) { it.pkg }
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
