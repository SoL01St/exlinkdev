package io.github.sol01st.nobrowser.hook

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.UrlUtil

/**
 * 复制直达的触发层。
 *
 * 两条通道，二选一（C2，互斥启用）：
 *
 * 1. 系统通道 [installSystem]：hook system_server 的 `ClipboardService.setPrimaryClip`。
 *    覆盖全机所有应用，但要求模块作用域里勾了「系统框架(android)」。
 *    装成功后往 provider 写一条开机计时心跳，其它进程据此判断系统通道是否可用。
 *
 * 2. 应用通道 [installApp]：hook 被接管应用进程内的 `ClipboardManager.setPrimaryClip`。
 *    不需要任何额外作用域，只覆盖作用域里的应用；系统通道可用时自动不装。
 *
 * 官方（aicr）气泡一律不碰：不再插 cue、不改包名、不改跳转。我们的气泡是独立的悬浮窗，
 * 由 `BubbleOverlayService` 渲染，和系统那条各显示各的。
 */
object CopyDirectHook {

    private const val TAG = "ExLinkCopyDirect"
    private const val CLIPBOARD_CLEAR_MARKER = "io.github.sol01st.nobrowser.CLEAR_CLIPBOARD.v1"

    /** 在系统剪贴板服务进程内写入空文本，并读回确认。仅调用专用标记 hook，不向用户剪贴板暴露标记。 */
    fun clearClipboardViaSystem(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val previous = cm.primaryClip
        cm.setPrimaryClip(ClipData.newPlainText("", CLIPBOARD_CLEAR_MARKER))
        val actual = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        val cleared = actual.orEmpty().isEmpty()
        if (!cleared && actual == CLIPBOARD_CLEAR_MARKER) {
            // system_server hook 未接管时，恢复原剪贴板，绝不把内部标记留给用户或淘宝。
            if (previous != null) cm.setPrimaryClip(previous) else cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
        cleared
    }.getOrDefault(false)

    /** 心跳有效期：超过这个时长就认为系统通道不在（本次开机没装上）。 */
    private const val CHANNEL_TTL_MS = 12 * 60 * 60 * 1000L

    /** 同一段文本 2 秒内只弹一次（进程内），跨进程的重复交给 provider 端去重。 */
    @Volatile private var lastClipText: String = ""
    @Volatile private var lastClipAt: Long = 0L

    /** 我们自己写剪贴板时的抑制标记，防止 OPEN_COPY 再触发一轮气泡。 */
    private val suppressing = ThreadLocal<Boolean>()

    // ---------------------------------------------------------------- 系统通道

    /** system_server 侧安装：每次写入剪贴板都会走这里。只有勾了「系统框架」作用域才会调用。 */
    fun installSystem(module: XposedModule, loader: ClassLoader) {
        // 先给自己开一条后台启动豁免：气泡是后台服务，没有它 startActivity 会被静默拦掉。
        // 这样普通用户不需要 root，也不需要碰系统权限。
        installBackgroundStartGuard(module, loader)
        runCatching {
            val cls = loader.loadClass("com.android.server.clipboard.ClipboardService")
            var count = 0
            cls.declaredMethods.filter {
                it.name.startsWith("setPrimaryClip") &&
                    it.parameterTypes.any { p -> ClipData::class.java.isAssignableFrom(p) }
            }.forEach { method ->
                module.hook(method).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        // 气泡服务发起的专用清理请求：将带标记的剪贴板内容在 system_server
                        // 内替换为空文本后同步交给原 ClipboardService 写入，调用方可读回验证。
                        val args = chain.args.toTypedArray()
                        val markerAt = args.indexOfFirst { arg ->
                            arg is ClipData && textOf(arg) == CLIPBOARD_CLEAR_MARKER
                        }
                        if (markerAt >= 0) {
                            args[markerAt] = ClipData.newPlainText("", "")
                            module.log(Log.INFO, TAG, "clipboard clear marker handled in system_server method=${chain.executable.name}")
                            return chain.proceed(args)
                        }
                        runCatching {
                            // 自己写进去的链接不要再弹一次，否则「气泡 -> 点击 -> 写剪贴板」会循环。
                            // 调用方 uid 必须在这条 binder 线程里取：下面交给队列线程前会清 identity。
                            val uid = Binder.getCallingUid()
                            if (uid != selfUid(module)) {
                                val sources = packagesForUid(uid)
                                args.forEach { arg ->
                                    if (arg is ClipData) notifyClipboard(module, textOf(arg), sources)
                                }
                            }
                        }
                        return chain.proceed()
                    }
                })
                count++
            }
            if (count > 0) {
                // 先确认 system_server 里真能读到模块配置，再宣布通道就绪。
                // 读不到还宣称就绪的话，应用侧兜底会被误关掉，复制气泡就彻底哑了。
                val readable = !configJson(module).isNullOrBlank()
                if (readable) {
                    markChannelReady(module)
                } else {
                    module.log(Log.WARN, TAG, "system channel: config unreadable, keep app fallback")
                }
                module.log(Log.INFO, TAG, "system clipboard hooked: $count")
            } else {
                module.log(Log.WARN, TAG, "system clipboard: no setPrimaryClip method")
            }
        }.onFailure {
            module.log(Log.WARN, TAG, "system clipboard failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /**
     * 在 system_server 里放行「我们自己」的后台启动。
     *
     * Android 10+ 的后台启动检查最终会落到 `ActivityStarter` 的
     * `shouldAbortBackgroundActivityStart(...)` / `isBackgroundActivityStartsAllowed(...)` 上，
     * 这里按方法名动态找（不同版本类名和签名会变，找不到就安静跳过），
     * 参数里出现我们自己的 uid 时直接给出「允许」的答案。
     */
    private fun installBackgroundStartGuard(module: XposedModule, loader: ClassLoader) {
        // selfUid 在 system_server 里可能返回 -1（拿不到自己的 ApplicationInfo），
        // 以前这里直接 return，导致「hook 装了但放行逻辑一行没跑」，而且一点日志都不留。
        // 现在 uid 只作为辅助判据，主判据是参数里的 callingPackage 包名。
        val self = selfUid(module)
        module.log(Log.INFO, TAG, "bal guard enter self=$self")
        var hooked = 0

        // Android 14+ 把「后台能否启动 Activity」的判定收进了
        // com.android.server.wm.BackgroundActivityStartController#checkBackgroundActivityStart，
        // 返回内部类 BalVerdict（blocks() = mCode == 127）。
        // 只放行「调用方是我们自己」的那一种，其它应用照旧受系统限制。
        runCatching {
            val cls = loader.loadClass("com.android.server.wm.BackgroundActivityStartController")
            val verdictCls = loader.loadClass(
                "com.android.server.wm.BackgroundActivityStartController\$BalVerdict",
            )
            // 用 BAL_ALLOW_VISIBLE_WINDOW(4) 而不是 ALLOW_BY_DEFAULT(1)：
            // 实测返回 1 时系统把这次启动标成 "invisible launch"（Activity 建了但不可见），
            // MIUI 的 wakepath 据此仍然拒绝；4 对应「调用方有可见窗口」，正是气泡的实际情况。
            val allow = runCatching {
                val ctor = verdictCls.getDeclaredConstructor(
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                ).apply { isAccessible = true }
                ctor.newInstance(4, "BAL_ALLOW_VISIBLE_WINDOW", false)
            }.getOrElse {
                verdictCls.getDeclaredField("ALLOW_BY_DEFAULT").apply { isAccessible = true }.get(null)
            } ?: return@runCatching
            cls.declaredMethods
                .filter { it.name == "checkBackgroundActivityStart" }
                .forEach { m ->
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            // 包名和 uid 两种判据都认：PendingIntent 场景 callingPackage 是我们，
                            // 而 selfUid 在 system_server 里偶尔取不到（拿不到自己的 ApplicationInfo），
                            // 只靠 uid 会静默失效，表现就是「放行 hook 装了但没用」。
                            val ours = runCatching {
                                chain.args.any { arg -> arg is String && arg == Constants.SELF_PACKAGE } ||
                                    chain.args.any { arg -> arg is Int && arg == self }
                            }.getOrDefault(false)
                            if (ours) return allow
                            return chain.proceed()
                        }
                    })
                    hooked++
                }
            module.log(Log.INFO, TAG, "bal verdict hooked=$hooked self=$self")
        }.onFailure {
            module.log(Log.WARN, TAG, "bal verdict hook failed: ${it.javaClass.simpleName} ${it.message}")
        }

        // 旧版（Android 13 及以前）是 ActivityStarter 上的两个布尔方法，找不到就算了。
        val classes = listOf(
            "com.android.server.wm.ActivityStarter",
            "com.android.server.wm.BackgroundActivityStartController",
        )
        for (className in classes) {
            runCatching {
                val cls = loader.loadClass(className)
                cls.declaredMethods.filter { m ->
                    m.returnType == Boolean::class.javaPrimitiveType &&
                        (
                            m.name.contains("shouldAbortBackgroundActivityStart", true) ||
                                m.name.contains("isBackgroundActivityStartsAllowed", true)
                            )
                }.forEach { m ->
                    val abort = m.name.contains("shouldAbort", true)
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val ours = runCatching {
                                chain.args.any { arg -> arg is Int && arg == self }
                            }.getOrDefault(false)
                            if (ours) return if (abort) false else true
                            return chain.proceed()
                        }
                    })
                    hooked++
                }
            }
        }
        if (hooked > 0) {
            module.log(Log.INFO, TAG, "background start guard hooked: $hooked")
        } else {
            module.log(Log.WARN, TAG, "background start guard: no method found")
        }
    }

    // ---------------------------------------------------------------- 应用通道

    /** 被接管应用进程内安装；系统通道已就绪时不装，避免同一次复制触发两遍。 */
    fun installApp(module: XposedModule, loader: ClassLoader) {
        if (channelReady(module)) {
            module.log(Log.INFO, TAG, "app clipboard skipped: system channel alive")
            return
        }
        runCatching {
            val cm = loader.loadClass("android.content.ClipboardManager")
            val methods = cm.declaredMethods.filter {
                it.name == "setPrimaryClip" &&
                    it.parameterTypes.size == 1 &&
                    ClipData::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            if (methods.isEmpty()) {
                module.log(Log.WARN, TAG, "app clipboard: no setPrimaryClip method")
                return
            }
            methods.forEach { method ->
                module.hook(method).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val result = chain.proceed()
                        runCatching {
                            if (suppressing.get() != true) {
                                // 应用通道里「来源」就是宿主自己：Context.getPackageName() 始终是主包名，
                                // 不会带 :push 这类进程后缀，不需要再做归一化。
                                val selfPkg = anyContext()?.packageName.orEmpty()
                                val sources =
                                    if (selfPkg.isBlank()) arrayOf<String>() else arrayOf(selfPkg)
                                chain.args.forEach { arg ->
                                    if (arg is ClipData) notifyClipboard(module, textOf(arg), sources)
                                }
                            }
                        }
                        return result
                    }
                })
            }
            module.log(Log.INFO, TAG, "app clipboard hooked: ${methods.size}")
        }.onFailure {
            module.log(Log.WARN, TAG, "app clipboard failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /**
     * 我们自己往剪贴板写内容时调用，抑制 [installApp] 的 hook。
     *
     * 只在同一进程内有效；system_server 那条靠 callingUid 判断，两边都堵住。
     */
    fun <T> selfWrite(block: () -> T): T {
        val old = suppressing.get()
        suppressing.set(true)
        return try {
            block()
        } finally {
            suppressing.set(old)
        }
    }

    // ---------------------------------------------------------------- 心跳

    private fun channelUri(): Uri =
        Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/channel")

    /** 系统通道装成功后写一条开机计时（elapsedRealtime 会随重启归零，天然绑定本次开机）。 */
    private fun markChannelReady(module: XposedModule) {
        runCatching {
            val ctx = anyContext() ?: return
            val extras = Bundle().apply {
                putLong(KEY_AT, android.os.SystemClock.elapsedRealtime())
            }
            ctx.contentResolver.call(channelUri(), METHOD_CHANNEL_SET, null, extras)
        }.onFailure {
            module.log(Log.WARN, TAG, "mark channel failed: ${it.javaClass.simpleName}")
        }
    }

    /** 系统通道是否还活着：本次开机写过，且没超过 TTL。 */
    private fun channelReady(module: XposedModule): Boolean = runCatching {
        val ctx = anyContext() ?: return@runCatching false
        val bundle = ctx.contentResolver.call(channelUri(), METHOD_CHANNEL_GET, null, null)
            ?: return@runCatching false
        val at = bundle.getLong(KEY_AT, 0L)
        if (at <= 0L) return@runCatching false
        val now = android.os.SystemClock.elapsedRealtime()
        now >= at && now - at < CHANNEL_TTL_MS
    }.getOrElse { false }

    // ---------------------------------------------------------------- 匹配与弹窗

    /**
     * 取剪贴板原文（截断到 4KB）。
     *
     * 以前这里直接把首段 http 链接抠出来，磁力和纯地址在第一步就被丢掉：
     * 磁力不匹配 https?，地址压根没有链接，用户复制完什么都不弹。
     * 现在把整段文本交给规则引擎，由 [UrlUtil.findUri] 判断这段文本里能认出什么链接，
     * 文本类规则（地址、口令）也有机会匹配。
     */
    private fun textOf(value: Any?): String? = runCatching {
        val clip = value as? ClipData ?: return@runCatching null
        if (clip.itemCount == 0) return@runCatching null
        val item = clip.getItemAt(0)
        val raw = item.text?.toString()
            ?: item.coerceToText(anyContext() ?: return@runCatching null)?.toString()
        val text = raw?.trim() ?: return@runCatching null
        if (text.isEmpty()) null else text.take(4096)
    }.getOrNull()

    private fun notifyClipboard(module: XposedModule, text: String?, sources: Array<String>) {
        if (text.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        if (text == lastClipText && now - lastClipAt < 2000) return
        lastClipText = text
        lastClipAt = now
        // 规则判断全部交给 app 进程：system_server 里读模块配置经常失败（provider 冷启动、
        // 应用被冻结），这里只负责把「剪贴板变了」和「谁写的」上报，弹不弹、弹谁由 app 自己算。
        offerClipboard(module, text, sources)
    }

    /**
     * 调用方 uid 可能对应多个包（共享 uid），整个数组都带过去。
     *
     * 判定不在这里做：白名单/黑名单是 app 进程的配置，hook 侧只管如实上报。
     */
    private fun packagesForUid(uid: Int): Array<String> = runCatching {
        val pm = anyContext()?.packageManager ?: return@runCatching arrayOf<String>()
        pm.getPackagesForUid(uid) ?: arrayOf<String>()
    }.getOrDefault(arrayOf<String>())

    /**
     * 单线程串行队列：把「剪贴板变了」的判定挪出调用链。
     *
     * 这段 IPC 原来跑在 system_server 的 binder 线程上、同步等模块 App 应答：
     * 模块被冻结或进程没起来时，连发起复制的那个应用都要跟着等，system_server 的
     * binder 线程也被占着。现在这里只负责投递，复制本身的调用立刻返回，气泡稍后再弹。
     *
     * 用单线程而不是线程池：剪贴板事件有先后，乱序会导致先复制的后弹气泡。
     */
    private val offerQueue: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "exlink-clip-offer").apply { isDaemon = true }
        }
    }

    /** 把剪贴板文本和来源一起交给 app 进程判定；一次 IPC，不读配置。 */
    private fun offerClipboard(module: XposedModule, text: String, sources: Array<String>) {
        val app = anyContext() ?: return
        // Binder identity 是线程级的，clear/restore 必须在同一个线程里配对，
        // 所以不能在这里 clear 完再扔进队列，只能整段搬进去。
        runCatching {
            offerQueue.execute { deliverClipText(app, module, text, sources) }
        }.onFailure { module.log(Log.WARN, TAG, "offer enqueue failed: $it") }
    }

    /** 队列线程里真正干活的那一段：跨进程告诉模块 App「剪贴板变了」。 */
    private fun deliverClipText(
        app: Context,
        module: XposedModule,
        text: String,
        sources: Array<String>,
    ) {
        runCatching {
            val identity = Binder.clearCallingIdentity()
            try {
                app.contentResolver.call(
                    Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/offer"),
                    "offer",
                    null,
                    Bundle().apply {
                        putString("text", text)
                        // 数组给新版读，单值给「读不到数组」的路径兜底：
                        // 实测有请求能打印出来源、provider 端 getStringArray 却是空的情况。
                        putString("source", sources.firstOrNull().orEmpty())
                        putStringArray("sources", sources)
                    },
                )
                module.log(Log.INFO, TAG, "offer -> ${text.take(60)} src=${sources.joinToString(",")}")
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }.onFailure { module.log(Log.WARN, TAG, "offer failed: $it") }
    }

    private fun showBubble(module: XposedModule, pkg: String, url: String) {
        val app = anyContext() ?: return
        runCatching {
            val extras = Bundle().apply {
                putString("url", url)
                putString("pkg", pkg)
            }
            val identity = Binder.clearCallingIdentity()
            try {
                app.contentResolver.call(
                    Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/show"),
                    "show",
                    null,
                    extras,
                )
                module.log(Log.INFO, TAG, "bubble show -> $pkg")
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }.onFailure { module.log(Log.WARN, TAG, "show bubble failed: $it") }
    }

    // ---------------------------------------------------------------- 工具

    /** system_server 里拿不到 Application，退回 ActivityThread.getSystemContext()。 */
    private fun anyContext(): Context? {
        currentApplication()?.let { return it }
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as? Context
        }.getOrNull()
    }

    /** aicr 进程里拿 Application：ActivityThread 在所有 Android 进程都存在。 */
    private fun currentApplication(): android.app.Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? android.app.Application
    }.getOrNull()

    private fun selfUid(module: XposedModule): Int = runCatching {
        val ctx = anyContext() ?: return@runCatching -1
        ctx.packageManager.getApplicationInfo(Constants.SELF_PACKAGE, 0).uid
    }.getOrDefault(-1)

    // ---------------------------------------------------------------- 配置

    /**
     * 配置 JSON：只问 app 的 provider。
     *
     * 不退回 LSPosed 的 remote prefs —— 那是「发布那一刻」的快照，进程内不刷新：
     * 用户关掉总开关后宿主进程读到的还是旧的 rulesEnabled=true。
     * provider 背后是 app 自己的 SharedPreferences，保存即生效；真读不到就当没有配置。
     */
    private fun configJson(module: XposedModule): String? {
        val viaProvider = runCatching {
            val ctx = anyContext() ?: return@runCatching null
            ctx.contentResolver
                .call(
                    Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/config"),
                    "config_get",
                    null,
                    null,
                )
                ?.getString("json")
        }.getOrNull()
        if (!viaProvider.isNullOrBlank()) return viaProvider
        // 不再退回 LSPosed 的 remote prefs：那是「发布那一刻」的快照，进程内不刷新。
        // 用户关掉总开关后，宿主进程里读到的还是旧的 rulesEnabled=true，
        // 表现就是「总开关关了复制还弹气泡，而且规则表为空所以一律显示浏览器」。
        return null
    }

    private const val METHOD_CHANNEL_GET = "channel_get"
    private const val METHOD_CHANNEL_SET = "channel_set"
    private const val KEY_AT = "at"

    /** 兜底：aicr 那套官方气泡 hook 已经整体移除，这里留一个空实现给旧调用点。 */
    @Deprecated("官方气泡不再改写")
    fun install(module: XposedModule, loader: ClassLoader) = Unit
}
