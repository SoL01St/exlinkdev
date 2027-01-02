package io.github.sol01st.nobrowser.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * libxposed API 102 入口，见 META-INF/xposed/java_init.list。
 */
class HookEntry : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(Log.INFO, TAG, "module loaded: " + param.processName)
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        runCatching {
            when (param.packageName) {
                "com.android.systemui" ->
                    FocusWhitelistHook.installSystemUi(this, param.defaultClassLoader)
                "com.xiaomi.xmsf" ->
                    FocusWhitelistHook.installXmsf(this, param.defaultClassLoader)
                else -> HookEngine.onPackageLoaded(this, param.packageName, param.defaultClassLoader)
            }
        }.onFailure { log(Log.WARN, TAG, "onPackageLoaded failed", it) }
    }

    /**
     * 系统框架作用域勾上时才会走到这里：
     * 1. hook 剪贴板写入，复制后立刻就能弹气泡，不依赖任何宿主应用，也不依赖系统的复制直达开关；
     * 2. hook ActivityStarter.executeRequest + Task.setBounds：小窗启动时同包已有小窗就复用
     *    （adopt，不新建），新建的把系统避让改掉的 bounds 看护回 SmallWindow 的系统几何。
     */
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        runCatching {
            CopyDirectHook.installSystem(this, param.classLoader)
        }.onFailure { log(Log.WARN, TAG, "system clipboard hook failed", it) }
        runCatching {
            FreeformNormalizer.install(this, param.classLoader)
        }.onFailure { log(Log.WARN, TAG, "system freeform hook failed", it) }
        runCatching {
            SystemClickHook.install(this, param.classLoader)
        }.onFailure { log(Log.WARN, TAG, "system click hook failed", it) }
    }

    private companion object {
        const val TAG = "ExLinkNoBrowser"
    }
}
