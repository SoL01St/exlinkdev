package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.Str

import android.content.Context
import io.github.sol01st.nobrowser.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * 检查更新：读仓库 main 分支的 app/build.gradle.kts，正则提 versionName 与本机比较。
 *
 * 不走 api.github.com/releases/latest：那是未认证请求、每出口 IP 每小时 60 次的共享配额，
 * 挂 VPN 时出口被别人用满就返回 403（实测）。raw 和 jsDelivr 都是静态文件 CDN，
 * 没有这层限流，且 build.gradle.kts 每次发版必改，main 上永远是新版本号。
 * 两个源并行请求、取版本号最大的那份（jsDelivr 对 @main 有 12h 共享缓存，会落后，
 * 串行「谁先回听谁」会被它盖住而永远显示已是最新）。
 */
object UpdateChecker {

    private const val OWNER_REPO = "SoL01St/exlinkdev"
    private const val RAW = "https://raw.githubusercontent.com/$OWNER_REPO/main/app/build.gradle.kts"
    private const val CDN = "https://cdn.jsdelivr.net/gh/$OWNER_REPO@main/app/build.gradle.kts"
    const val RELEASES_PAGE = "https://github.com/$OWNER_REPO/releases"
    // 国内镜像：gh-proxy 代理 GitHub releases 页，实测国内不挂 VPN 可打开；与官方二选一
    const val MIRROR_PAGE = "https://gh-proxy.com/https://github.com/$OWNER_REPO/releases"
    private val VERSION_RE = Regex("versionName\\s*=\\s*\"([^\"]+)\"")

    sealed interface Result {
        data class Newer(val version: String, val url: String) : Result
        data object Latest : Result
        data class Failed(val reason: String) : Result
    }

    fun check(): Result {
        val urls = listOf(RAW, CDN)
        // 两个源并行请求、取版本号最大的那份：谁先回听谁的话，慢源（或还没刷新的
        // jsDelivr 12h 缓存）会把新版本盖掉，结果一直「已是最新」。
        val versions = AtomicReferenceArray<String?>(urls.size)
        val errors = AtomicReferenceArray<String?>(urls.size)
        val latch = CountDownLatch(urls.size)
        urls.forEachIndexed { i, url ->
            Thread {
                try {
                    val body = fetch(url)
                    val tag = VERSION_RE.find(body)?.groupValues?.get(1)?.trim()
                    if (tag.isNullOrEmpty()) errors.set(i, Str.t("响应中缺少版本号"))
                    else versions.set(i, tag)
                } catch (t: Throwable) {
                    errors.set(i, t.message?.takeIf { m -> m.isNotBlank() } ?: Str.t("网络错误"))
                } finally {
                    latch.countDown()
                }
            }.apply { isDaemon = true }.start()
        }
        latch.await(12, TimeUnit.SECONDS)
        val tags = (0 until urls.size).mapNotNull { versions.get(it) }
        if (tags.isEmpty()) {
            val reason = (0 until urls.size).firstNotNullOfOrNull { errors.get(it) } ?: Str.t("网络错误")
            return Result.Failed(reason)
        }
        val best = tags.maxWithOrNull { a, b -> compare(a, b) }!!
        return if (isNewer(best, BuildConfig.VERSION_NAME)) {
            Result.Newer(best, RELEASES_PAGE)
        } else {
            Result.Latest
        }
    }

    /** 版本号长短比较：a 比 b 新返回正数，比 b 旧返回负数，相同返回 0。 */
    private fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        repeat(maxOf(x.size, y.size)) { i ->
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "nxb/" + BuildConfig.VERSION_NAME)
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private const val PREFS = "nxb_ui"
    private const val KEY_CACHED_NEW = "update_cached_new_version"

    /**
     * 记住「发现新版本」这个状态，退出关于页再进来仍能看见。
     * 只缓存 Newer；Latest / Failed 由调用方清掉（避免过期的失败提示一直挂着）。
     * 读回时用 isNewer 复核：本机已升级到该版本或更高就不再显示。
     */
    fun saveLatest(ctx: Context, version: String) {
        runCatching {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_CACHED_NEW, version).commit()
        }
    }

    fun cachedLatest(ctx: Context, current: String): String? {
        val v = runCatching {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_NEW, null)
        }.getOrNull()?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        return if (isNewer(v, current)) v else null
    }

    fun clearLatest(ctx: Context) {
        runCatching {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_CACHED_NEW).commit()
        }
    }

    /** 逐段比较 x.y.z，remote 更大返回 true。 */
    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.toIntOrNull() ?: 0 }
        repeat(maxOf(r.size, l.size)) { i ->
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }
}
