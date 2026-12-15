package io.github.sol01st.nobrowser

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.data.UpdateChecker
import io.github.sol01st.nobrowser.data.UpdateNotifier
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
        autoCheckUpdate()
    }

    /**
     * 自动检查更新：开关打开时，模块 App 启动后在后台查一次版本号。
     *
     * 只查「远端版本号 > 本机版本号」，不发请求到别的接口；命中新版本才发一条通知。
     * 关着的时候（默认）这里什么都不做，只有用户手动点「检查更新」才会联网。
     */
    private fun autoCheckUpdate() {
        if (!UiPrefs.autoCheckUpdate(this)) return
        ioScope.launch {
            when (val result = UpdateChecker.check()) {
                is UpdateChecker.Result.Newer -> {
                    // 记进缓存：首页提示卡靠它显示（系统通知可能被用户关掉，不可靠）
                    UpdateChecker.saveLatest(this@App, result.version)
                    UpdateNotifier.notifyNewVersion(this@App, result.version)
                }

                else -> Unit
            }
        }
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
                    ioScope.launch { runCatching { syncManagedScope() } }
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
