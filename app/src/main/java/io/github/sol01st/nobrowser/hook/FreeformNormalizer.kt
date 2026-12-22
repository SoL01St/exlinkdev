package io.github.sol01st.nobrowser.hook

import android.graphics.Point
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.Collections
import java.util.WeakHashMap
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.SmallWindow

/**
 * system_server 侧的小窗位置归一化（需要勾「系统框架」作用域）。
 *
 * 为什么需要它：`ActivityOptions.setLaunchBounds` 只对「我们发起的那一次新建任务」有效。
 * 实测（2026-12-10）两类情况它管不住：
 *
 * 1. 复用已有任务：Via 这类常驻浏览器，系统直接复用旧任务（#509），完全忽略新传的 bounds，
 *    位置沿用任务记录（Rect(651,532)），视觉上就跑到右上角。
 * 2. 应用内部二次启动：美团主页 -> WMRestaurantActivity、百度网盘 MainActivity -> ChainInfoActivity，
 *    这些启动不带任何窗口参数，系统按默认位置分配，于是「启动页居中、跳转后跑偏」。
 *
 * 注入点选 `ActivityStarter.startActivityUnchecked(...)`，不是 `execute()`：
 * `execute()` 在返回前会走 onExecutionComplete() -> factory.recycle() -> starter.reset(true)，
 * 把 `mStartActivity` 置空，after hook 里读到的永远是 null（2026-12-10 实测日志
 * 全是 `trace: no mStartActivity`）。而 startActivityUnchecked 的第一个参数就是 ActivityRecord，
 * 且此时任务已经创建或复用完成。
 *
 * 安全约束：
 * - 全流程 runCatching，任何异常只记日志，绝不向 system_server 抛；
 * - 只在 freeform 任务上动手，全屏任务一律跳过；
 * - 差量小于容差不动，避免反复 resize 抖动；
 * - resize 在 Task.mAtmService.mGlobalLock 内执行，和系统内部同一把锁，可重入。
 */
object FreeformNormalizer {

    private const val TAG = "ExLinkFreeform"

    /** WindowConfiguration.WINDOWING_MODE_FREEFORM */
    private const val WINDOWING_MODE_FREEFORM = 5

    /** Task.RESIZE_MODE_USER：模拟用户手动调整，触发正常 relayout。 */
    private const val RESIZE_MODE_USER = 0x20

    /** 四个边都小于这个像素差就认为位置已经对了。 */
    private const val TOLERANCE_PX = 12

    /** 启动后第一次校验：等这一轮启动流程收尾、窗口开始布局。 */
    private const val FIRST_CHECK_MS = 300L

    /** 第二次兜底：覆盖页面加载较慢、稍后才切成小窗的情况。 */
    private const val SECOND_CHECK_MS = 1200L

    @Volatile private var installed = false

    /** 诊断日志条数上限：只记录前若干次，避免刷爆日志。 */
    private var traced = 0

    /** resize 日志节流：同一任务 2 秒内只打一次。 */
    private var lastLogAt = 0L
    private var lastLogTask = -1

    /** getRealSize 不可用只提示一次，避免刷掉其它 trace。 */
    @Volatile private var warnedRealSize = false

    /**
     * 已经校正过的 task（弱引用：task 销毁后自动清理，不怕 taskId 复用）。
     *
     * 一个 task 只归位一次：小窗内跳二级页面（微信聊天框→相册、美团主页→餐厅页）时
     * 窗口 layer 已按旧 bounds 建好，此时再 resize 只改 task bounds、显示层不跟着重排，
     * 内容按新宽布局却显示在旧 layer 里 → 右侧头像/右下角按钮被裁（issue #17）。
     * launchBounds 在首次建窗口前生效，没有这个问题，所以首次归位保留、后续跳过。
     */
    private val corrected = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

    private val handler by lazy { Handler(Looper.getMainLooper()) }

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        runCatching {
            val cls = loader.loadClass("com.android.server.wm.ActivityStarter")
            val method = cls.declaredMethods.firstOrNull {
                it.name == "startActivityUnchecked" &&
                    it.parameterTypes.firstOrNull()?.name?.endsWith("ActivityRecord") == true
            } ?: return@runCatching module.log(Log.WARN, TAG, "startActivityUnchecked not found")

            method.isAccessible = true
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    val record = runCatching { chain.args.firstOrNull() }.getOrNull()
                    runCatching { normalize(module, record) }
                        .onFailure { trace(module, "threw ${it.javaClass.simpleName} ${it.message}") }
                    return result
                }
            })
            installed = true
            module.log(
                Log.INFO, TAG,
                "installed: startActivityUnchecked hooked params=${method.parameterCount}",
            )
        }.onFailure {
            module.log(Log.WARN, TAG, "install failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /** 拿到这次启动落到的任务，排队做两次延时校正。 */
    private fun normalize(module: XposedModule, record: Any?) {
        if (record == null) return trace(module, "no record")

        val task = invoke(record, "getTask")
        if (task == null) return trace(module, "no task for ${record.javaClass.simpleName}")

        // 三档校正：
        // - now：排到主线程队列尾部，这一轮启动流程收尾后立刻做，避免任务先在错误位置显示；
        // - t1/t2：兜底，覆盖「启动瞬间任务还不是 freeform、稍后才切成小窗」的情况
        //   （百度网盘实测会先以 FULLSCREEN(1) 返回，系统稍后才应用 launch options）。
        // 这里不预判 windowingMode：每档到点自己看，全屏任务静默退出。
        schedule(module, task, "now", 0L)
        schedule(module, task, "t1", FIRST_CHECK_MS)
        schedule(module, task, "t2", SECOND_CHECK_MS)
    }

    /** 实际执行 resize；调用方不必持锁，这里自己拿。 */
    private fun resizeIfNeeded(module: XposedModule, task: Any, stage: String) {
        val mode = invoke(task, "getWindowingMode") as? Int ?: return trace(module, "$stage no mode")
        if (mode != WINDOWING_MODE_FREEFORM) return

        val dc = invoke(task, "getDisplayContent") ?: return trace(module, "$stage no display")
        // 尺寸源必须和发起端 SmallWindow.rect() 一致：那边用 Display.getRealSize()，
        // 不是 DisplayContent.getBounds()。HyperOS 上两者会差 1px（1200 vs 1201），
        // 方向判断若与之打架，横屏跳过就会失效（#16 卷土重来）。
        // 优先 DisplayContent.getDisplay() / mDisplay → getRealSize；拿不到才退回 getBounds。
        val display = invoke(dc, "getDisplay") ?: instanceField(dc, "mDisplay")
        val size = Point()
        val realOk = display != null && runCatching {
            @Suppress("UNCHECKED_CAST")
            invoke(display, "getRealSize", size)
            size.x > 0 && size.y > 0
        }.getOrDefault(false)
        val width: Int
        val height: Int
        if (realOk) {
            width = size.x
            height = size.y
        } else {
            val bounds = invoke(dc, "getBounds") as? Rect
                ?: return trace(module, "$stage no size")
            width = bounds.width()
            height = bounds.height()
            if (!warnedRealSize) {
                warnedRealSize = true
                trace(module, "$stage getRealSize unavailable, fallback getBounds ${width}x${height}")
            }
        }
        // 横屏（显示区宽 > 高）跳过居中校正：SmallWindow 的几何是照竖屏定的——宽度取 1.05
        // 倍屏宽、故意让右侧溢出以拿到更宽的 dp 布局。横屏套同一组比例会把 task 宽度撑到
        // 远超显示区短边（2772×1280 的横屏算出 2910 宽），geomBufferSize 与 geomLayerBounds
        // 宽度脱节，SurfaceFlinger 只能靠 letterbox 补偿，于是出现上下黑边 + 内容压扁（issue #16）。
        // 横屏的 sw 本来就够宽，不需要溢出那 5%，退回系统默认几何即可（5.1.3 及以前的行为）。
        if (width > height) return
        val target = SmallWindow.rectFor(width, height)
            ?: return trace(module, "$stage no target ${width}x${height}")

        val atm = instanceField(task, "mAtmService") ?: return trace(module, "$stage no mAtmService")
        val lock = instanceField(atm, "mGlobalLock") ?: return trace(module, "$stage no lock")

        synchronized(lock) {
            if (corrected.containsKey(task)) return@synchronized
            val now = invoke(task, "getBounds") as? Rect ?: return@synchronized
            if (closeEnough(now, target)) {
                corrected[task] = true
                return@synchronized
            }
            // getBounds() 返回的是任务内部持有的 Rect 实例，resize 之后内容会被就地改写，
            // 不先拷一份的话日志里永远显示 before == target，等于没有诊断价值。
            val before = Rect(now)
            val ok = invoke(task, "resize", target, RESIZE_MODE_USER, true) as? Boolean
            // 再读一次实际生效的 bounds：如果和 target 不一致，说明系统按自己的约束
            // （最小/最大尺寸、边距）clamp 过，这才是「底部显示不全」的真正来源。
            val after = (invoke(task, "getBounds") as? Rect)?.let { Rect(it) }
            if (ok == true) corrected[task] = true
            log(module, task, before, target, after, ok, stage)
        }
    }

    /** 排一次校正到主线程队列，[delayMs] 为 0 表示本轮启动流程收尾后立刻做。 */
    private fun schedule(module: XposedModule, task: Any, stage: String, delayMs: Long) {
        runCatching {
            val action = Runnable {
                runCatching { resizeIfNeeded(module, task, stage) }
                    .onFailure { trace(module, "$stage threw ${it.javaClass.simpleName}") }
            }
            if (delayMs <= 0L) handler.post(action) else handler.postDelayed(action, delayMs)
        }.onFailure { trace(module, "schedule $stage failed ${it.javaClass.simpleName}") }
    }

    private fun closeEnough(a: Rect, b: Rect): Boolean =
        kotlin.math.abs(a.left - b.left) <= TOLERANCE_PX &&
            kotlin.math.abs(a.top - b.top) <= TOLERANCE_PX &&
            kotlin.math.abs(a.right - b.right) <= TOLERANCE_PX &&
            kotlin.math.abs(a.bottom - b.bottom) <= TOLERANCE_PX

    private fun log(
        module: XposedModule,
        task: Any,
        before: Rect,
        target: Rect,
        after: Rect?,
        ok: Boolean?,
        stage: String,
    ) {
        val taskId = (invoke(task, "getTaskId") as? Int) ?: -1
        val at = System.currentTimeMillis()
        if (taskId == lastLogTask && at - lastLogAt < 1500L) return
        lastLogTask = taskId
        lastLogAt = at
        // 包名优先读 Task.realActivity（public 字段，ComponentName）；
        // getTopVisibleActivity 在延迟回调里经常是 null，之前日志全是 pkg=null。
        val real = instanceField(task, "realActivity") as? android.content.ComponentName
        val name = real?.packageName ?: run {
            val top = invoke(task, "getTopVisibleActivity")
            top?.let { invoke(it, "packageName") as? String }
        }
        module.log(
            Log.INFO, TAG,
            "$stage resize task=$taskId pkg=$name before=$before target=$target after=$after ok=$ok",
        )
    }

    // ---------------------------------------------------------------- 反射小工具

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
