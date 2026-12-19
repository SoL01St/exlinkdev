package io.github.sol01st.nobrowser.hook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.EmbedPage
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.core.UrlUtil
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 系统侧点击接管：只在 system_server 里拦，不勾任何 app 作用域。
 *
 * 钩子点是 `com.android.server.wm.ActivityStartInterceptor.intercept(...)`。
 * 它由 ActivityStarter 在启动 Activity 之前调用：返回 `true` 时，ActivityStarter 会改读
 * 这个拦截器对象上的 `mIntent / mRInfo / mAInfo / mResolvedType / mCallingUid / ...` 继续启动。
 * 所以我们可以：
 *
 * 1. 先 `chain.proceed()`，让系统原有的拦截（应用锁、有害应用等）先跑完；
 * 2. 没有命中系统拦截时，自己判一遍：
 *    - caller 是我们接管的 app、目标是该 app 规则里的网页容器（`scope=target` 那些类名）、
 *      能从 Intent 里取到 http 链接；
 *    - 命中的话把这次启动改写成 ExLink 的 `ClickMenuActivity`（网格菜单），
 *      原始请求（Intent / ResolveInfo / ActivityInfo / caller uid & pid / userId ...）
 *      存进 token 表；
 * 3. 用户在菜单里选「应用内打开」时，`ClickMenuActivity` 发一个带回 token 的
 *    `ACTION_REPLAY` Intent 过来，hook 把原始请求的字段原样写回去再返回 `true`，
 *    系统就会按原来的样子启动（微信的 MMWebViewUI 之类）。
 *
 * 安全约束：
 * - 全程 runCatching，任何异常都当「没拦」处理（返回 chain.proceed() 的结果）；
 * - **绝不在拦截器里做跨进程调用**：配置在后台线程刷新（实测 provider 调用可能卡 20 秒，
 *   放在 wm 线程里会把整个系统拖死）；
 * - 不勾任何 app 作用域，app 进程里没有任何 ExLink 的代码。
 */
internal object SystemClickHook {

    private const val TAG = "ExLinkSysClick"
    private const val INTERCEPTOR_CLASS = "com.android.server.wm.ActivityStartInterceptor"

    const val ACTION_REPLAY = "io.github.sol01st.nobrowser.action.SYS_CLICK_REPLAY"
    const val EXTRA_TOKEN = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TOKEN"
    const val EXTRA_URL = "io.github.sol01st.nobrowser.extra.SYS_CLICK_URL"
    const val EXTRA_CALLER = "io.github.sol01st.nobrowser.extra.SYS_CLICK_CALLER"
    const val EXTRA_TARGET = "io.github.sol01st.nobrowser.extra.SYS_CLICK_TARGET"
    const val CLICK_MENU_CLASS = "io.github.sol01st.nobrowser.data.ClickMenuActivity"

    /** 配置刷新节流：两次刷新请求之间至少隔这么久。 */
    private const val CONFIG_REFRESH_MS = 5000L
    /** token 有效期。 */
    private const val TOKEN_TTL_MS = 60_000L
    /** 回放后的「一次放行」时间窗：宿主（微信）常会把同一次点击再发一次。 */
    private const val SINGLE_PASS_MS = 3000L
    /** 日志上限，防刷屏。 */
    private const val MAX_LOGS = 500

    // 候选 URL 的通用 extras key（抓不到规则里配的 extrasKey 时用）
    private val URL_EXTRA_KEYS = listOf(
        "rawUrl", "url", "webUrl", "link", "target_url", "targetUrl",
        "extraUrl", "redirectUrl", "loadUrl", "original_url", "href", "uri",
    )

    @Volatile private var installed = false

    private var fIntent: Field? = null
    private var fRInfo: Field? = null
    private var fAInfo: Field? = null
    private var fCallingPackage: Field? = null
    private var fCallingUid: Field? = null
    private var fCallingPid: Field? = null
    private var fRealCallingUid: Field? = null
    private var fRealCallingPid: Field? = null
    private var fResolvedType: Field? = null
    private var fUserId: Field? = null
    private var fStartFlags: Field? = null
    private var fSupervisor: Field? = null
    private var fServiceContext: Field? = null

    @Volatile private var mResolveIntent: Method? = null
    @Volatile private var mResolveActivity: Method? = null

    /** token -> 原始请求。 */
    private class Pending(
        val intent: Intent,
        val rInfo: ResolveInfo?,
        val aInfo: ActivityInfo?,
        val callingUid: Int,
        val callingPid: Int,
        val realCallingUid: Int,
        val realCallingPid: Int,
        val resolvedType: String?,
        val startFlags: Int,
        val userId: Int,
        val url: String,
        val at: Long,
    )

    private val tokens = ConcurrentHashMap<String, Pending>()
    private val seq = AtomicLong(0)

    /** 回放出去的 URL + 时间：同一条链接马上又来一次时不重复拦（宿主重发）。 */
    @Volatile private var replayUrl: String? = null
    @Volatile private var replayAt: Long = 0L

    /** 最近一次读到的配置（后台线程写、wm 线程读）。 */
    @Volatile private var cfgApps: List<TargetApp> = emptyList()
    @Volatile private var cfgAt: Long = 0L
    @Volatile private var cfgLoading = false

    private val logCount = AtomicLong(0)
    private val hitCount = AtomicLong(0)

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        runCatching {
            val cls = loader.loadClass(INTERCEPTOR_CLASS)
            // 两个重载：10 参的转发壳（内部调 11 参那个），ActivityStarter 直接调 11 参的。
            val method = cls.declaredMethods.filter { m ->
                m.name == "intercept" &&
                    m.returnType == java.lang.Boolean.TYPE &&
                    m.parameterTypes.size >= 10 &&
                    m.parameterTypes[0] == Intent::class.java &&
                    m.parameterTypes[1] == ResolveInfo::class.java &&
                    m.parameterTypes[2] == ActivityInfo::class.java
            }.maxByOrNull { it.parameterTypes.size } ?: run {
                module.log(Log.WARN, TAG, "intercept() not found in $INTERCEPTOR_CLASS")
                return@runCatching
            }

            fIntent = fieldOf(cls, "mIntent")
            fRInfo = fieldOf(cls, "mRInfo")
            fAInfo = fieldOf(cls, "mAInfo")
            fCallingPackage = fieldOf(cls, "mCallingPackage")
            fCallingUid = fieldOf(cls, "mCallingUid")
            fCallingPid = fieldOf(cls, "mCallingPid")
            fRealCallingUid = fieldOf(cls, "mRealCallingUid")
            fRealCallingPid = fieldOf(cls, "mRealCallingPid")
            fResolvedType = fieldOf(cls, "mResolvedType")
            fUserId = fieldOf(cls, "mUserId")
            fStartFlags = fieldOf(cls, "mStartFlags")
            fSupervisor = fieldOf(cls, "mSupervisor")
            fServiceContext = fieldOf(cls, "mServiceContext")

            method.isAccessible = true
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (hitCount.incrementAndGet() == 1L) {
                        log(module, "first hit")
                    }
                    val result = chain.proceed()
                    if ((result as? Boolean) == true) return true
                    return try {
                        if (handle(module, chain)) true else result
                    } catch (t: Throwable) {
                        log(module, "handle threw ${t.javaClass.simpleName} ${t.message}")
                        result
                    }
                }
            })
            installed = true
            module.log(
                Log.INFO, TAG,
                "click hook installed: intercept/${method.parameterTypes.size} " +
                    "fields=${listOf(fIntent, fRInfo, fAInfo, fCallingPackage, fCallingUid, fUserId, fSupervisor).count { it != null }}/7",
            )
            // 启动后后台读一次配置（绝不阻塞 wm 线程）
            requestConfigRefresh(module)
        }.onFailure { module.log(Log.WARN, TAG, "install failed: $it") }
    }

    /** 返回 true = 本次启动被我们接管（ActivityStarter 改用我们写回的字段）。 */
    private fun handle(module: XposedModule, chain: XposedInterface.Chain): Boolean {
        val obj = chain.thisObject ?: return false
        val intent = fIntent?.get(obj) as? Intent ?: return false
        val callingPkg = fCallingPackage?.get(obj) as? String

        // 1) 回放：ClickMenuActivity 选「应用内打开」发来的请求
        if (intent.action == ACTION_REPLAY) {
            if (callingPkg != Constants.SELF_PACKAGE) {
                log(module, "replay rejected caller=$callingPkg")
                return false
            }
            val token = intent.getStringExtra(EXTRA_TOKEN) ?: return false
            val rec = tokens.remove(token) ?: run {
                log(module, "replay miss token=$token")
                return false
            }
            if (!restoreOriginal(obj, rec)) {
                log(module, "replay restore failed token=$token")
                return false
            }
            replayUrl = rec.url
            replayAt = SystemClock.elapsedRealtime()
            log(module, "replay ok url=${rec.url.take(120)}")
            return true
        }

        if (callingPkg.isNullOrBlank()) return false

        // 2) 配置：只用内存里的，绝不在这里读 provider（实测可能卡 20 秒）
        val now = SystemClock.elapsedRealtime()
        if (cfgApps.isEmpty() || now - cfgAt > CONFIG_REFRESH_MS) {
            requestConfigRefresh(module)
        }
        val app = cfgApps.firstOrNull { it.enabled && it.packageName == callingPkg }
        if (app == null) {
            // 只有名单里的 app 才值得记日志（其它系统噪声直接放行）
            if (cfgApps.isNotEmpty()) log(module, "skip:no-app caller=$callingPkg")
            else log(module, "skip:cfg-empty caller=$callingPkg")
            return false
        }

        // 3) 目标必须是这个 app 规则里的「网页容器」（scope=target 的类名，支持 * 通配）
        val target = (fAInfo?.get(obj) as? ActivityInfo)?.name
            ?: (fRInfo?.get(obj) as? ResolveInfo)?.activityInfo?.name
            ?: intent.component?.className
            ?: run {
                log(module, "skip:no-target caller=$callingPkg")
                return false
            }
        if (target.startsWith(Constants.SELF_PACKAGE)) return false
        val targetRules = app.targetRules()
        if (targetRules.isEmpty()) {
            log(module, "skip:no-target-rules caller=$callingPkg target=$target")
            return false
        }
        if (targetRules.none { it.matches(target) }) {
            log(module, "skip:target-mismatch caller=$callingPkg target=$target rules=${targetRules.joinToString { it.activityName }}")
            return false
        }

        // 4) 取 URL
        val rawUrl = extractUrl(intent, app)
        if (rawUrl == null) {
            val keys = runCatching { intent.extras?.keySet()?.take(12)?.joinToString(",") }.getOrDefault("?")
            log(module, "skip:no-url caller=$callingPkg target=$target data=${intent.dataString?.take(80)} extras=[$keys]")
            return false
        }
        val openUrl = UrlUtil.unwrapRedirect(rawUrl).ifBlank { rawUrl }
        if (!openUrl.startsWith("http", true)) {
            log(module, "skip:non-http caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }

        // 5) 回放后宿主重发同一条链接：放行（一次性）
        if (replayAt > 0 && now - replayAt < SINGLE_PASS_MS && replayUrl == openUrl) {
            replayAt = 0L
            replayUrl = null
            log(module, "single-pass ${openUrl.take(120)}")
            return false
        }

        // 6) 白名单 / 客户端专用页：放行
        val white = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(openUrl, white)) {
            log(module, "whitelisted caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }
        if (EmbedPage.bypass(callingPkg, openUrl)) {
            log(module, "client-only caller=$callingPkg url=${openUrl.take(120)}")
            return false
        }

        // 7) 拦截：存记录 → 改写成 ClickMenuActivity
        val token = "t" + seq.incrementAndGet() + "-" + now
        val userId = (fUserId?.get(obj) as? Int) ?: 0
        val callingUid = (fCallingUid?.get(obj) as? Int) ?: 0
        val callingPid = (fCallingPid?.get(obj) as? Int) ?: 0
        val rec = Pending(
            intent = Intent(intent),
            rInfo = fRInfo?.get(obj) as? ResolveInfo,
            aInfo = fAInfo?.get(obj) as? ActivityInfo,
            callingUid = callingUid,
            callingPid = callingPid,
            realCallingUid = (fRealCallingUid?.get(obj) as? Int) ?: callingUid,
            realCallingPid = (fRealCallingPid?.get(obj) as? Int) ?: callingPid,
            resolvedType = fResolvedType?.get(obj) as? String,
            startFlags = (fStartFlags?.get(obj) as? Int) ?: 0,
            userId = userId,
            url = openUrl,
            at = now,
        )
        val cut = now - TOKEN_TTL_MS
        if (tokens.size > 16) tokens.values.removeAll { it.at < cut }
        tokens[token] = rec

        val menuIntent = Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)).apply {
            component = ComponentName(Constants.SELF_PACKAGE, CLICK_MENU_CLASS)
            putExtra(EXTRA_TOKEN, token)
            putExtra(EXTRA_URL, openUrl)
            putExtra(EXTRA_CALLER, callingPkg)
            putExtra(EXTRA_TARGET, target)
        }
        if (!rewriteAndResolve(obj, menuIntent)) {
            tokens.remove(token)
            log(module, "rewrite failed caller=$callingPkg url=${openUrl.take(120)} " +
                "resolveIntent=${mResolveIntent != null} resolveActivity=${mResolveActivity != null}")
            return false
        }
        log(module, "intercept caller=$callingPkg target=$target url=${openUrl.take(120)} token=$token")
        return true
    }

    /** 把拦截器对象上的字段改成「启动我们的菜单 Activity」。 */
    private fun rewriteAndResolve(instance: Any, newIntent: Intent): Boolean {
        val supervisor = fSupervisor?.get(instance) ?: return false
        ensureSupervisorMethods(supervisor.javaClass)
        val resolveIntentMethod = mResolveIntent ?: return false
        val resolveActivityMethod = mResolveActivity ?: return false

        val callingUid = (fCallingUid?.get(instance) as? Int) ?: 0
        val callingPid = (fCallingPid?.get(instance) as? Int) ?: 0
        val realCallingUid = (fRealCallingUid?.get(instance) as? Int) ?: callingUid
        val realCallingPid = (fRealCallingPid?.get(instance) as? Int) ?: callingPid
        val startFlags = (fStartFlags?.get(instance) as? Int) ?: 0
        val originalUser = (fUserId?.get(instance) as? Int) ?: 0

        var effectiveUser = originalUser
        var resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, realCallingUid, realCallingPid)
        if (resolved == null && effectiveUser != 0) {
            effectiveUser = 0
            resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, realCallingUid, realCallingPid)
        }
        if (resolved == null) {
            // 包可见性过滤：用 SYSTEM_UID 兜底再解析一次（BrowserPicker 同款做法）
            resolved = invokeResolveIntent(resolveIntentMethod, supervisor, newIntent, effectiveUser, Process.SYSTEM_UID, Process.myPid())
        }
        if (resolved == null) return false

        val aInfo = invokeResolveActivity(resolveActivityMethod, supervisor, newIntent, resolved, startFlags)
            ?: return false

        fIntent?.set(instance, newIntent)
        fCallingPid?.set(instance, realCallingPid)
        fCallingUid?.set(instance, realCallingUid)
        fResolvedType?.set(instance, null)
        fRInfo?.set(instance, resolved)
        fAInfo?.set(instance, aInfo)
        if (effectiveUser != originalUser) fUserId?.set(instance, effectiveUser)
        return true
    }

    /** 把回放请求的字段恢复成最初那次启动（微信的 MMWebViewUI）。 */
    private fun restoreOriginal(instance: Any, rec: Pending): Boolean {
        return runCatching {
            fIntent?.set(instance, rec.intent)
            val r = rec.rInfo ?: return@runCatching false
            val a = rec.aInfo ?: return@runCatching false
            fRInfo?.set(instance, r)
            fAInfo?.set(instance, a)
            fResolvedType?.set(instance, rec.resolvedType)
            fCallingUid?.set(instance, rec.callingUid)
            fCallingPid?.set(instance, rec.callingPid)
            fRealCallingUid?.set(instance, rec.realCallingUid)
            fRealCallingPid?.set(instance, rec.realCallingPid)
            fUserId?.set(instance, rec.userId)
            fStartFlags?.set(instance, rec.startFlags)
            true
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- 配置（全在后台线程）

    /**
     * 后台刷新配置。**绝不能在 handle() 里同步调用**：实测 provider 调用可能花 20 秒，
     * 而 handle() 跑在持有 WindowManager 全局锁的线程上。
     *
     * 来源依次是 app 的 provider（实时配置）和 LSPosed remote prefs（可能读不到）。
     */
    private fun requestConfigRefresh(module: XposedModule) {
        if (cfgLoading) return
        cfgLoading = true
        cfgAt = SystemClock.elapsedRealtime()   // 从请求时刻开始算节流窗口
        Thread({
            try {
                val t0 = SystemClock.elapsedRealtime()
                var json: String? = null
                runCatching {
                    val ctx = systemContext() ?: return@runCatching
                    json = ctx.contentResolver.call(
                        Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/config"),
                        "config_get",
                        null,
                        null,
                    )?.getString("json")
                }
                val providerMs = SystemClock.elapsedRealtime() - t0
                if (json.isNullOrBlank()) {
                    val t1 = SystemClock.elapsedRealtime()
                    json = runCatching {
                        module.getRemotePreferences(Constants.PREFS_NAME)
                            .getString(Constants.PREFS_KEY_RULES, null)
                    }.getOrNull()
                    val remoteMs = SystemClock.elapsedRealtime() - t1
                    log(module, "config: provider=${providerMs}ms(empty) remote=${remoteMs}ms(${if (json.isNullOrBlank()) "empty" else "ok"})")
                } else {
                    log(module, "config: provider=${providerMs}ms ok(${json!!.length} chars)")
                }
                val raw = json
                if (!raw.isNullOrBlank()) {
                    val apps = runCatching { RulesCodec.decode(raw) }.getOrDefault(emptyList())
                    if (apps.isNotEmpty()) {
                        cfgApps = apps
                        log(module, "config loaded ${apps.size} apps")
                    }
                }
            } catch (t: Throwable) {
                log(module, "config refresh threw ${t.javaClass.simpleName} ${t.message}")
            } finally {
                cfgLoading = false
            }
        }, "ExLinkSysCfg").apply { isDaemon = true }.start()
    }

    private fun systemContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null)
        at.getMethod("getSystemContext").invoke(thread) as? Context
    }.getOrNull()

    // ---------------------------------------------------------------- URL 提取

    /**
     * 从 Intent 里拿 http(s) 链接。按「更可能准的」顺序：
     * 1. data（显式网页容器通常放这里）
     * 2. 该 app 规则里配过的 extrasKey（微信 rawUrl、QQ url、ExAuto 只认 data）
     * 3. 常见 URL key
     * 4. 扫一遍所有 extras 里的 String
     */
    private fun extractUrl(intent: Intent, app: TargetApp): String? {
        val data = intent.dataString?.trim()
        if (!data.isNullOrBlank() && isHttp(data)) return data

        val keys = LinkedHashSet<String>()
        app.rules.forEach { r ->
            val k = r.extrasKey
            if (k.isNotBlank() && k != "ExDat" && k != "ExAuto") keys.add(k)
        }
        keys.addAll(URL_EXTRA_KEYS)
        val extras = runCatching { intent.extras }.getOrNull()
        if (extras == null) return null
        for (k in keys) {
            val v = runCatching { extras.getString(k) }.getOrNull()?.trim()
            if (!v.isNullOrBlank() && isHttp(v)) return v
        }
        for (k in extras.keySet()) {
            val v = runCatching { extras.getString(k) }.getOrNull()?.trim()
            if (!v.isNullOrBlank() && isHttp(v)) return v
        }
        return null
    }

    private fun isHttp(raw: String): Boolean =
        raw.startsWith("http://", true) || raw.startsWith("https://", true)

    // ---------------------------------------------------------------- 反射工具

    private fun ensureSupervisorMethods(supervisorClass: Class<*>) {
        if (mResolveIntent == null) {
            mResolveIntent = findMethodInHierarchy(supervisorClass) { method ->
                method.name == "resolveIntent" &&
                    ResolveInfo::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterCount in 5..6 &&
                    method.parameterTypes[0] == Intent::class.java &&
                    method.parameterTypes[1] == String::class.java &&
                    method.parameterTypes[2] == Int::class.javaPrimitiveType
            }
        }
        if (mResolveActivity == null) {
            mResolveActivity = findMethodInHierarchy(supervisorClass) { method ->
                method.name == "resolveActivity" &&
                    ActivityInfo::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterCount in 3..4 &&
                    method.parameterTypes[0] == Intent::class.java &&
                    method.parameterTypes[1] == ResolveInfo::class.java &&
                    method.parameterTypes[2] == Int::class.javaPrimitiveType
            }
        }
    }

    private fun invokeResolveIntent(
        method: Method,
        supervisor: Any,
        intent: Intent,
        userId: Int,
        uid: Int,
        pid: Int,
    ): ResolveInfo? = runCatching {
        val result = when (method.parameterCount) {
            6 -> method.invoke(supervisor, intent, null, userId, 0, uid, pid)
            5 -> method.invoke(supervisor, intent, null, userId, 0, uid)
            else -> null
        }
        result as? ResolveInfo
    }.getOrNull()

    private fun invokeResolveActivity(
        method: Method,
        supervisor: Any,
        intent: Intent,
        rInfo: ResolveInfo,
        startFlags: Int,
    ): ActivityInfo? = runCatching {
        val result = when (method.parameterCount) {
            4 -> method.invoke(supervisor, intent, rInfo, startFlags, null)
            3 -> method.invoke(supervisor, intent, rInfo, startFlags)
            else -> null
        }
        result as? ActivityInfo
    }.getOrNull()

    private fun findMethodInHierarchy(cls: Class<*>, predicate: (Method) -> Boolean): Method? {
        var c: Class<*>? = cls
        while (c != null) {
            runCatching {
                val found = c.declaredMethods.firstOrNull(predicate)
                if (found != null) {
                    found.isAccessible = true
                    return found
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun fieldOf(cls: Class<*>, name: String): Field? {
        var c: Class<*>? = cls
        while (c != null) {
            runCatching {
                return c.getDeclaredField(name).apply { isAccessible = true }
            }
            c = c.superclass
        }
        return null
    }

    private fun log(module: XposedModule, msg: String) {
        if (logCount.getAndIncrement() >= MAX_LOGS) return
        module.log(Log.INFO, TAG, msg)
    }
}
