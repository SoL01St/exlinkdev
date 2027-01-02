package io.github.sol01st.nobrowser

import android.app.Application
import io.github.sol01st.nobrowser.data.RuleStore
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
        // 包装卸无法靠广播监听（HyperOS 不派发 PACKAGE_* 给第三方 App），
        // 改为主动校正：启动时按当前安装状态对齐一次「自动关闭」的规则；
        // 规则页每次进入时也会校正（见 DispatchScreen）。
        ioScope.launch { runCatching { RuleStore(this@App).reconcileAutoDisabled() } }
        // 自动检查更新放在 AppRoot（界面层）做：查到的结果要同时更新首页提示卡和通知，
        // 在这里做拿不到界面状态，会多查一遍网络。
    }
}
