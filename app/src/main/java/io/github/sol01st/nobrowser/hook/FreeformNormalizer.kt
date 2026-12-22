package io.github.sol01st.nobrowser.hook

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.SmallWindow

/**
 * system_server 侧的小窗启动管家（需要勾「系统框架」作用域）。
 *
 * 只认领 ExLink 自己的小窗启动（intent 带 [Constants.EXTRA_FREEFORM] 且 options 是 freeform），
 * 做两件事（参考 memoryFreeform 的 adopt + 几何看护）：
 *
 * 1. **adopt：同包已有小窗就复用，不新建。**
 *    freeform 下系统不合并旧窗，每次启动都新建 task → 同一个 App 叠两个小窗时，澎湃的
 *    窗口装饰（顶部拖动条 / 底部小白条）只挂在其中一个 task 上，另一个「点了没反应」，
 *    甚至白屏（2026-12-22 实测：QQ 音乐、百度网盘、美团外卖、微信冷启动都出现过）。
 *    这里在 `ActivityStarter.executeRequest` 的 before 里看包名：有同包 freeform task 就给
 *    `ActivityOptions.setLaunchTaskId(旧 taskId)`，让这次 intent 落进旧 task 而不是新建。
 *    （之前那套「新建后 removeTask 旧窗」已删除：删旧窗会把新窗的装饰/层一起带坏。）
 *
 * 2. **几何看护：把系统避让改掉的 bounds 拉回 SmallWindow 那套系统几何。**
 *    实测：app 侧 options 给的 Rect(18,142)-(1174,1992)，但系统在启动参数阶段又做了一次
 *    「避让已有小窗」，新 task 出生时 bounds 变成 Rect(252,274)-(1408,2124)（视觉偏中）。
 *    之前靠 `record.getTask()` 事后校正，但美团等启动里 getTask() 恒为 null（重试 160ms
 *    也不行）→ 「有时居中有时左上」。现在换成不依赖 getTask 的看护：启动时把目标矩形记进
 *    pending，`Task.setBounds` 的 after 里看到同包 freeform task 被摆成别的矩形就立刻
 *    resize 回目标矩形（4 秒窗口内有效，一次性）。
 *
 * 安全约束：
 * - 全流程 runCatching，任何异常只记日志，绝不向 system_server 抛；
 * - 只处理带 EXTRA_FREEFORM 且 launchWindowingMode==5 的请求；
 * - resize 在 Task.mAtmService.mGlobalLock 内（调用方已持锁），与系统内部同一把锁。
 */
object FreeformNormalizer {

    private const val TAG = "ExLinkFreeform"

    /** WindowConfiguration.WINDOWING_MODE_FREEFORM */
    private const val WINDOWING_MODE_FREEFORM = 5

    /** Task.RESIZE_MODE_USER：模拟用户手动调整，触发正常 relayout。 */
    private const val RESIZE_MODE_USER = 0x20

    /** 启动后多久内仍把「系统摆到别处的 bounds」纠回目标矩形。 */
    private const val GUARD_MS = 4000L

    /** 四个边都小于这个像素差就认为位置已经对了。 */
    private const val TOLERANCE_PX = 12

    @Volatile private var installed = false

    /** 诊断日志条数上限：只记录前若干次，避免刷爆日志。 */
    private var traced = 0

    /** 几何看护：包名 → 目标矩形（截止时间）。 */
    private class Guard(val rect: Rect, val until: Long)

    private val pending = ConcurrentHashMap<String, Guard>()

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        runCatching { hookExecuteRequest(module, loader) }
            .onFailure {
                module.log(Log.WARN, TAG, "executeRequest hook failed ${it.javaClass.simpleName} ${it.message}")
            }
        runCatching { hookTaskSetBounds(module, loader) }
            .onFailure {
                module.log(Log.WARN, TAG, "Task.setBounds hook failed ${it.javaClass.simpleName} ${it.message}")
            }
        installed = true
    }

    // ---------------------------------------------------------------- 挂点 1：启动请求

    private fun hookExecuteRequest(module: XposedModule, loader: ClassLoader) {
        val cls = loader.loadClass("com.android.server.wm.ActivityStarter")
        val method = cls.declaredMethods.firstOrNull {
            it.name == "executeRequest" && it.parameterCount == 1
        } ?: return module.log(Log.WARN, TAG, "executeRequest not found")
        method.isAccessible = true
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                runCatching { onExecuteRequest(module, chain) }
                    .onFailure { trace(module, "executeRequest threw ${it.javaClass.simpleName} ${it.message}") }
                return chain.proceed()
            }
        })
        module.log(Log.INFO, TAG, "installed: executeRequest hooked")
    }

    private fun onExecuteRequest(module: XposedModule, chain: XposedInterface.Chain) {
        val request = chain.args.firstOrNull() ?: return
        val intent = instanceField(request, "intent") as? Intent
            ?: instanceField(request, "mIntent") as? Intent
            ?: return
        if (!intent.getBooleanExtra(Constants.EXTRA_FREEFORM, false)) return
        val pkg = intent.component?.packageName ?: intent.`package` ?: return
        if (pkg.isBlank()) return

        // 只认领小窗 kind 的启动（别人全屏启动即使带上同名 extra 也不碰）。
        val safe = instanceField(request, "activityOptions")
        val opts = safe?.let { invoke(it, "getOriginalOptions") as? ActivityOptions }
        if (opts == null) return trace(module, "adopt skip: no options pkg=$pkg")
        val mode = invoke(opts, "getLaunchWindowingMode") as? Int
        if (mode != WINDOWING_MODE_FREEFORM) return trace(module, "adopt skip: mode=$mode pkg=$pkg")

        val starter = chain.thisObject ?: return
        val atm = instanceField(starter, "mService") ?: return
        val rwc = instanceField(atm, "mRootWindowContainer") ?: return
        val lock = instanceField(atm, "mGlobalLock") ?: return

        val existing = findFreeformTask(module, rwc, lock, pkg)
        if (existing > 0) {
            // 复用旧 task：setLaunchTaskId 让这次 intent 落进旧 task，不再新建。
            val ok = runCatching {
                val m = ActivityOptions::class.java.getDeclaredMethod(
                    "setLaunchTaskId", Int::class.javaPrimitiveType,
                )
                m.isAccessible = true
                m.invoke(opts, existing)
                true
            }.getOrDefault(false)
            module.log(Log.INFO, TAG, "adopt reuse pkg=$pkg task=$existing setLaunchTaskId=$ok")
            return
        }

        // 没有现成小窗：记下几何目标，交给 Task.setBounds 看护。
        val ctx = instanceField(atm, "mContext") as? Context ?: return
        val rect = runCatching { SmallWindow.systemRect(ctx, pkg) }.getOrNull() ?: return
        pending[pkg] = Guard(Rect(rect), SystemClock.uptimeMillis() + GUARD_MS)
        module.log(Log.INFO, TAG, "adopt new pkg=$pkg guard=$rect")
    }

    /** 枚举所有 task，找同包 freeform 的 task，取 taskId 最大的（最近的那个窗）。 */
    private fun findFreeformTask(module: XposedModule, rwc: Any, lock: Any, pkg: String): Int {
        var best = -1
        synchronized(lock) {
            runCatching {
                val consumer = java.util.function.Consumer<Any> { t ->
                    runCatching {
                        val id = invoke(t, "getTaskId") as? Int ?: return@runCatching
                        val m = invoke(t, "getWindowingMode") as? Int
                        val r = instanceField(t, "realActivity") as? ComponentName
                        if (id > best && m == WINDOWING_MODE_FREEFORM && r?.packageName == pkg) {
                            best = id
                        }
                    }
                }
                // forAllTasks 有 Consumer / Predicate 两个单参重载，必须按参数类型挑。
                var cls: Class<*>? = rwc.javaClass
                var fm: java.lang.reflect.Method? = null
                while (cls != null && cls != Any::class.java && fm == null) {
                    fm = cls.declaredMethods.firstOrNull {
                        it.name == "forAllTasks" && it.parameterCount == 1 &&
                            it.parameterTypes[0].name == "java.util.function.Consumer"
                    }
                    cls = cls.superclass
                }
                fm?.isAccessible = true
                fm?.invoke(rwc, consumer)
            }.onFailure { trace(module, "find task failed ${it.javaClass.simpleName}") }
        }
        return best
    }

    // ---------------------------------------------------------------- 挂点 2：几何看护

    private fun hookTaskSetBounds(module: XposedModule, loader: ClassLoader) {
        val cls = loader.loadClass("com.android.server.wm.Task")
        val method = cls.declaredMethods.firstOrNull {
            it.name == "setBounds" && it.parameterCount == 1 && it.parameterTypes[0] == Rect::class.java
        } ?: return module.log(Log.WARN, TAG, "Task.setBounds(Rect) not found")
        method.isAccessible = true
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                val result = chain.proceed()
                runCatching { onTaskSetBounds(module, chain.thisObject) }
                    .onFailure { trace(module, "setBounds hook threw ${it.javaClass.simpleName}") }
                return result
            }
        })
        module.log(Log.INFO, TAG, "installed: Task.setBounds hooked")
    }

    private fun onTaskSetBounds(module: XposedModule, task: Any?) {
        if (task == null || pending.isEmpty()) return
        val pkg = (instanceField(task, "realActivity") as? ComponentName)?.packageName ?: return
        val guard = pending[pkg] ?: return
        val now = SystemClock.uptimeMillis()
        if (now > guard.until) {
            pending.remove(pkg)
            return
        }
        val mode = invoke(task, "getWindowingMode") as? Int ?: return
        if (mode != WINDOWING_MODE_FREEFORM) return
        val cur = invoke(task, "getBounds") as? Rect ?: return
        if (closeEnough(cur, guard.rect)) {
            pending.remove(pkg)
            return
        }
        val before = Rect(cur)
        val target = Rect(guard.rect)
        // 先摘掉，避免下面这次 resize 再进 hook 递归。
        pending.remove(pkg)
        val ok = invoke(task, "resize", target, RESIZE_MODE_USER, true) as? Boolean
        val after = (invoke(task, "getBounds") as? Rect)?.let { Rect(it) }
        module.log(
            Log.INFO, TAG,
            "guard setBounds pkg=$pkg before=$before target=$target after=$after ok=$ok",
        )
    }

    // ---------------------------------------------------------------- 反射小工具

    private fun closeEnough(a: Rect, b: Rect): Boolean =
        kotlin.math.abs(a.left - b.left) <= TOLERANCE_PX &&
            kotlin.math.abs(a.top - b.top) <= TOLERANCE_PX &&
            kotlin.math.abs(a.right - b.right) <= TOLERANCE_PX &&
            kotlin.math.abs(a.bottom - b.bottom) <= TOLERANCE_PX

    private fun instanceField(target: Any, name: String): Any? = runCatching {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                return@runCatching f.get(target)
            }
            cls = cls.superclass
        }
        null
    }.getOrNull()

    /**
     * 反射调用。必须用 declaredMethods 逐级向上找：ActivityRecord.getTask() 和
     * Task.resize(...) 在 AOSP 里都是包私有（smali 里 `.method getTask()` 没有 public），
     * `javaClass.methods` 只返回 public 方法，会在第一步就拿到 null。
     */
    private fun invoke(target: Any, name: String, vararg args: Any?): Any? = runCatching {
        var cls: Class<*>? = target.javaClass
        while (cls != null && cls != Any::class.java) {
            val m = cls.declaredMethods.firstOrNull {
                it.name == name && it.parameterCount == args.size
            }
            if (m != null) {
                m.isAccessible = true
                return@runCatching m.invoke(target, *args)
            }
            cls = cls.superclass
        }
        null
    }.getOrNull()

    /** 只记录前若干次失败原因，方便定位卡在哪一步。 */
    private fun trace(module: XposedModule, msg: String) {
        if (traced >= 15) return
        traced++
        module.log(Log.INFO, TAG, "trace: $msg")
    }
}
