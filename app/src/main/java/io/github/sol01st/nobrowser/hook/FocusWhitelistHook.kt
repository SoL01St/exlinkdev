package io.github.sol01st.nobrowser.hook

import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap

/**
 * 小米超级岛（焦点通知）白名单放行。
 *
 * 系统按包名限制谁能发焦点通知，ExLink 自己的通知虽然已经带齐 miui.focus.* 参数，
 * 但不在白名单里就只会被降级成普通通知。这里在 LSPosed 作用域内放行判定，
 * 不需要给 ExLink 授予 root，也不需要装 HyperCeiler。
 *
 * 作用域：
 *  - com.android.systemui：放行焦点通知白名单判定与签名校验；新版 HyperOS 把这部分
 *    放进了 miui.systemui.plugin 的独立 ClassLoader，所以额外盯住 PluginFactory
 *    .createPluginContext，拿到插件 Context 的 classLoader 后再装一次 hook。
 *  - com.xiaomi.xmsf（可选）：若 SystemUI 侧放行后仍被 XMSF 的鉴权拦下，勾上此作用域。
 */
internal object FocusWhitelistHook {

    private const val TAG = "ExLinkNoBrowser"
    private const val SETTINGS_MANAGER = "miui.systemui.notification.NotificationSettingsManager"
    private const val SIGNATURE_CHECKER = "miui.systemui.notification.focus.SignatureChecker"
    private const val PLUGIN_FACTORY = "com.android.systemui.shared.plugins.PluginInstance\$PluginFactory"
    private const val AUTH_SESSION = "com.xiaomi.xms.auth.AuthSession"

    private val hookedLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )

    private fun returnTrue() = object : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? = true
    }

    fun installSystemUi(module: XposedModule, loader: ClassLoader) {
        if (!installFocus(module, loader)) installPluginClassLoader(module, loader)
    }

    /** 放行 XMSF 的焦点通知签名鉴权：验证失败时把 errorCode 置 0 并走成功回调。 */
    fun installXmsf(module: XposedModule, loader: ClassLoader) {
        val clazz = runCatching { loader.loadClass(AUTH_SESSION) }.getOrNull()
        if (clazz == null) {
            module.log(Log.INFO, TAG, "focus auth class absent: $AUTH_SESSION")
            return
        }
        val method = clazz.declaredMethods.firstOrNull { it.name == "b" && it.parameterCount == 1 }
        if (method == null) {
            module.log(Log.WARN, TAG, "focus auth method b(error) not found")
            return
        }
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                val error = chain.args[0] ?: return chain.proceed()
                val target = chain.thisObject ?: return chain.proceed()
                return try {
                    val code = intField(error, "a")
                    setIntField(error, "a", 0)
                    val success = callNoArg(target, "h") ?: return chain.proceed()
                    module.log(Log.INFO, TAG, "focus auth bypassed: originalCode=$code")
                    success
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "focus auth bypass failed: ${t.message}")
                    chain.proceed()
                }
            }
        })
        module.log(Log.INFO, TAG, "focus auth hook installed")
    }

    /**
     * 插件 ClassLoader 兜底：SystemUI 的 miui.systemui.plugin 是运行时才创建的独立加载器，
     * 直接从默认 loader 找不到 NotificationSettingsManager 时，等 createPluginContext 返回后补装。
     */
    private fun installPluginClassLoader(module: XposedModule, loader: ClassLoader) {
        val factory = runCatching { loader.loadClass(PLUGIN_FACTORY) }.getOrNull()
        if (factory == null) {
            module.log(Log.WARN, TAG, "plugin factory absent: $PLUGIN_FACTORY")
            return
        }
        val methods = factory.declaredMethods.filter { it.name == "createPluginContext" }
        if (methods.isEmpty()) {
            module.log(Log.WARN, TAG, "createPluginContext not found")
            return
        }
        methods.forEach { method ->
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    val pluginLoader = (result as? Context)?.classLoader
                    if (pluginLoader != null) installFocus(module, pluginLoader)
                    return result
                }
            })
        }
        module.log(Log.INFO, TAG, "plugin class loader observer installed")
    }

    private fun installFocus(module: XposedModule, loader: ClassLoader): Boolean {
        if (hookedLoaders.contains(loader)) return true
        var hooked = false

        runCatching {
            val clazz = loader.loadClass(SETTINGS_MANAGER)
            clazz.declaredMethods
                .filter {
                    (it.name == "canShowFocus" || it.name == "canCustomFocus") &&
                        it.returnType == java.lang.Boolean.TYPE
                }
                .forEach { method ->
                    module.hook(method).intercept(returnTrue())
                    hooked = true
                    module.log(Log.INFO, TAG, "focus whitelist hooked: ${method.name}")
                }
        }.onFailure {
            module.log(Log.INFO, TAG, "focus settings manager absent in ${loader.javaClass.simpleName}")
        }

        runCatching {
            val clazz = loader.loadClass(SIGNATURE_CHECKER)
            clazz.declaredMethods
                .filter { it.name == "checkSignatures" && it.returnType == java.lang.Boolean.TYPE }
                .forEach { method ->
                    module.hook(method).intercept(returnTrue())
                    hooked = true
                    module.log(Log.INFO, TAG, "focus signature checker hooked")
                }
        }.onFailure {
            module.log(Log.INFO, TAG, "focus signature checker absent in ${loader.javaClass.simpleName}")
        }

        if (hooked) hookedLoaders.add(loader)
        return hooked
    }

    private fun intField(instance: Any, name: String): Int {
        var c: Class<*>? = instance.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f.get(instance) as? Int ?: 0
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return 0
    }

    private fun setIntField(instance: Any, name: String, value: Int) {
        var c: Class<*>? = instance.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                f.set(instance, value)
                return
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
    }

    private fun callNoArg(instance: Any, name: String): Any? {
        var c: Class<*>? = instance.javaClass
        while (c != null) {
            try {
                val m = c.getDeclaredMethod(name)
                m.isAccessible = true
                return m.invoke(instance)
            } catch (_: NoSuchMethodException) {
                c = c.superclass
            }
        }
        return null
    }
}
