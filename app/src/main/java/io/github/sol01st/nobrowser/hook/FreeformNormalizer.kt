package io.github.sol01st.nobrowser.hook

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

    /**
     * 允许「新开小窗后清掉同包旧小窗」的包名。
     *
     * 逐个确认会叠窗的 App 才加，别放开成全部——放开会让所有 App 的小窗都变单例，
     * 而 App 自己开的独立 activity task 也会被误删。
     *
     * - com.tencent.qqmusic：QQ 音乐（注意不是 com.luna.music，那是汽水音乐，
     *   2026-12-22 曾把这两个搞混，导致清理一次都没触发）。
     * - com.baidu.netdisk：百度网盘。
     * - com.sankuai.meituan.takeoutnew：美团外卖（外链先起一个 transfer task，
     *   再起 takeoutnew 主 task，一次点击就叠两个；两个 task 的 realActivity
     *   包名都是这个，靠 from == pkg 那条跳过包内自己起的，不会误删）。
     */
    private val CLEAN_STACKED_PKGS = setOf(
        "com.tencent.qqmusic",
        "com.baidu.netdisk",
        "com.sankuai.meituan.takeoutnew",
    )

    @Volatile private var installed = false

    /** 诊断日志条数上限：只记录前若干次，避免刷爆日志。 */
    private var traced = 0

    /** resize 日志节流：同一任务 2 秒内只打一次。 */
    private var lastLogAt = 0L
    private var lastLogTask = -1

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

        // 清理同包旧小窗：立即一次 + 300/1200ms 各补扫一次。
        //
        // 实测（2026-12-22 18:39:42）旧窗启动瞬间可能被系统临时切成全屏做过渡
        // （mFreeformTaskIdsInZOrder=[]、5315 windowingMode=1），此刻一次扫描会把它
        // 当成「不是 freeform」放过；约 30ms 后它才变回 freeform（43.024 的日志）。
        // 只扫一次就漏，所以照 resize 那三档的节奏补扫。
        val realPkg = (instanceField(task, "realActivity") as? android.content.ComponentName)?.packageName
        val fromPkg = instanceField(record, "launchedFromPackage") as? String
        if (realPkg != null && realPkg in CLEAN_STACKED_PKGS && fromPkg != realPkg) {
            runCatching { cleanupStacked(module, realPkg, fromPkg, task, "now") }
                .onFailure { trace(module, "cleanup threw ${it.javaClass.simpleName} ${it.message}") }
            scheduleCleanup(module, realPkg, fromPkg, task, "c1", FIRST_CHECK_MS)
            scheduleCleanup(module, realPkg, fromPkg, task, "c2", SECOND_CHECK_MS)
        }

        // 三档校正：
        // - now：排到主线程队列尾部，这一轮启动流程收尾后立刻做，避免任务先在错误位置显示；
        // - t1/t2：兜底，覆盖「启动瞬间任务还不是 freeform、稍后才切成小窗」的情况
        //   （百度网盘实测会先以 FULLSCREEN(1) 返回，系统稍后才应用 launch options）。
        // 这里不预判 windowingMode：每档到点自己看，全屏任务静默退出。
        schedule(module, task, "now", 0L)
        schedule(module, task, "t1", FIRST_CHECK_MS)
        schedule(module, task, "t2", SECOND_CHECK_MS)
    }

    /**
     * 清掉同包其它 freeform 任务，避免小窗叠窗（QQ 音乐连点叠多个）。
     *
     * freeform 下系统不自动合并旧窗（全屏下才会 replacingTask），每次带 launchBounds
     * 的启动都新建 task，旧的还浮着。这里在新 task 建好、确认也是小窗后，把同包旧的
     * freeform task 逐个 removeTask(taskId) —— 走 ActivityTaskManagerService 内部接口，
     * 就在 system_server 进程里调用，不需要 root，也不走 su。
     *
     * 只在「本次启动不是包内自己发起」时做（launchedFromPackage != pkg），避免 QQ 音乐
     * 自己开的二级任务被当成叠窗清掉；并且只清 taskId 比自己小的（历史上更早的窗），
     * 否则会把本次点击里 App 自己新起的 task 一起删掉 → 白屏/启动画面一闪就没。
     */
    private fun cleanupStacked(
        module: XposedModule,
        pkg: String,
        from: String?,
        task: Any,
        stage: String,
    ) {
        if (from == pkg) return
        val mode = invoke(task, "getWindowingMode") as? Int
        if (mode != WINDOWING_MODE_FREEFORM) return
        val myId = invoke(task, "getTaskId") as? Int ?: return
        val atm = instanceField(task, "mAtmService") ?: return
        val rwc = instanceField(atm, "mRootWindowContainer") ?: return
        val lock = instanceField(atm, "mGlobalLock") ?: return
        val victims = ArrayList<Int>()
        var ownSeen = false
        synchronized(lock) {
            runCatching {
                val consumer = java.util.function.Consumer<Any> { t ->
                    runCatching {
                        val id = invoke(t, "getTaskId") as? Int
                        if (id == myId) ownSeen = true
                        val m = invoke(t, "getWindowingMode") as? Int
                        val r = instanceField(t, "realActivity") as? android.content.ComponentName
                        // 只清「比自己更早」的 task：taskId 由系统单调递增分配，
                        // 本次点击里 App 自己新起的 task（QQ 音乐 5388、网盘 5396）
                        // id 必然 > mine，删了就白屏/闪退画面（2026-12-22 19:26 实测）。
                        if (id != null && id < myId && m == WINDOWING_MODE_FREEFORM &&
                            r?.packageName == pkg
                        ) {
                            victims.add(id)
                        }
                    }
                }
                // forAllTasks 有 Consumer / Predicate 两个单参重载，必须按参数类型挑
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
            }.onFailure { trace(module, "cleanup scan failed ${it.javaClass.simpleName}") }
            // 自己这个 task 都不在了（窗口已关）就别再删别人的
            if (!ownSeen) {
                module.log(Log.INFO, TAG, "cleanup skip($stage) own task gone pkg=$pkg mine=$myId")
                return@synchronized
            }
            module.log(
                Log.INFO, TAG,
                "cleanup check($stage) pkg=$pkg mine=$myId from=$from victims=${victims.size}",
            )
            for (id in victims) {
                val ok = runCatching { invoke(atm, "removeTask", id) }.getOrNull()
                module.log(Log.INFO, TAG, "cleanup stacked($stage) pkg=$pkg mine=$myId victim=$id ok=$ok")
            }
        }
    }

    /** 排一次延时补扫（旧窗在启动瞬间可能是「全屏过渡态」，一次扫不到）。 */
    private fun scheduleCleanup(
        module: XposedModule,
        pkg: String,
        from: String?,
        task: Any,
        stage: String,
        delayMs: Long,
    ) {
        runCatching {
            handler.postDelayed({
                runCatching { cleanupStacked(module, pkg, from, task, stage) }
                    .onFailure { trace(module, "cleanup $stage threw ${it.javaClass.simpleName}") }
            }, delayMs)
        }.onFailure { trace(module, "scheduleCleanup $stage failed ${it.javaClass.simpleName}") }
    }

    /** 实际执行 resize；调用方不必持锁，这里自己拿。 */
    private fun resizeIfNeeded(module: XposedModule, task: Any, stage: String) {
        val mode = invoke(task, "getWindowingMode") as? Int ?: return trace(module, "$stage no mode")
        if (mode != WINDOWING_MODE_FREEFORM) return

        val dc = invoke(task, "getDisplayContent") ?: return trace(module, "$stage no display")
        // 尺寸源：DisplayContent.getBounds()。本机实测它**已经是旋转感知的**——
        // 横屏返回 2510x1156、竖屏 1156x2510，宽高已按 rotation 交换好，直接可用。
        //
        // 曾经误判它不感知旋转，加了「rotation 90/270 就交换」的逻辑，结果把本来
        // 正确的 2510x1156 又换成 1156x2510，反而算出竖屏几何 Rect(173,273)-(1329,2122)
        // （1156x1849）塞进横屏 —— 宽只占 46%、字号异常放大、下半屏空白。
        // 2026-12-22 13:46 日志铁证：rot=1 nat=2510x1156。
        //
        // 但也不能完全信任（有些 ROM 会给 natural size），所以只在「宽高方向与
        // rotation 矛盾」时才交换。本机 rotated 与 bw>bh 一致，不会触发。
        val bounds = invoke(dc, "getBounds") as? Rect
            ?: return trace(module, "$stage no size")
        val rotation = rotationOf(dc)
        val bw = bounds.width()
        val bh = bounds.height()
        if (bw <= 0 || bh <= 0) return trace(module, "$stage bad size ${bw}x$bh")
        val rotated = rotation == 1 || rotation == 3
        val needSwap = rotated != (bw > bh)
        val width = if (needSwap) bh else bw
        val height = if (needSwap) bw else bh
        if (needSwap) trace(module, "$stage swapped ${bw}x$bh -> ${width}x$height rot=$rotation")

        // 校正目标：和 app 侧 SmallWindow 的启动 options 同源 —— 让系统自己算
        // （MiuiMultiWindowUtils.getCustomFreeformRect）。两处若各算各的，启动时系统
        // 摆好的几何会被这里的 resize 又掰回手算值（横屏就是 2510x852 的扁条）。
        //
        // 系统几何拿不到时退回手算 SmallWindow.rectFor；横屏下拿不到就保持现状
        // （实测 2026-12-22 系统横屏给的是 Rect(1084,223)-(1427,1075) = 1156x1734，
        // 微信、京东、小黑盒、美团都正常，别拿手算的扁条去 resize）。
        //
        // 竖屏仍要校正：系统对「未手动调过小窗」的应用会给 564x1156 这种窄条，
        // App 会拿到 sw188dp 而整页重排放大，那是这个类存在的原始理由。
        val atm = instanceField(task, "mAtmService") ?: return trace(module, "$stage no mAtmService")
        val pkg = (instanceField(task, "realActivity") as? android.content.ComponentName)?.packageName
        val sysCtx = instanceField(atm, "mContext") as? android.content.Context
        val sysTarget = if (pkg != null && sysCtx != null) {
            runCatching { SmallWindow.systemRect(sysCtx, pkg) }.getOrNull()
        } else null
        val target = sysTarget ?: run {
            if (width > height) return
            SmallWindow.rectFor(width, height)
        } ?: return trace(module, "$stage no target ${width}x$height")
        val geomSrc = if (sysTarget != null) "sys" else "manual"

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
            log(module, task, before, target, after, ok, "$stage/$geomSrc", rotation, "${bw}x${bh}")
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

    /**
     * 读当前显示旋转（0/90/180/270 对应 0/1/2/3）。
     *
     * 优先 DisplayContent.getDisplayInfo().rotation（DisplayInfo.rotation 是 public 字段），
     * 拿不到再退 DisplayRotation.mCurrentRotation。都失败按 0（竖屏）处理——
     * 这台设备自然方向就是竖屏，猜错也只是保持现状，不会比现在更糟。
     */
    private fun rotationOf(dc: Any): Int {
        runCatching {
            val info = invoke(dc, "getDisplayInfo") ?: instanceField(dc, "mDisplayInfo")
            (info?.let { instanceField(it, "rotation") } as? Int)?.let { return it }
        }
        runCatching {
            val dr = invoke(dc, "getDisplayRotation")
            (dr?.let { instanceField(it, "mCurrentRotation") } as? Int)?.let { return it }
        }
        return 0
    }

    private fun log(
        module: XposedModule,
        task: Any,
        before: Rect,
        target: Rect,
        after: Rect?,
        ok: Boolean?,
        stage: String,
        rotation: Int,
        natural: String,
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
        // rot/nat 一起打：这样「横屏却算出竖屏几何」能一眼看出来，不用再靠推断
        module.log(
            Log.INFO, TAG,
            "$stage resize task=$taskId pkg=$name rot=$rotation nat=$natural " +
                "before=$before target=$target after=$after ok=$ok",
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
