package io.github.sol01st.nobrowser.core

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * 「只能在应用客户端里打开」的页面判定。
 *
 * 微信服务通知（医保码、缴费、账单）、QQ 会员、QQ 钱包这类页面拿到浏览器里打开，要么提示
 * 「请在微信客户端打开」，要么直接跳微信网页授权。它们不是用户要拦的外部链接，
 * 但光看域名枚举不完，所以拦下之后再用**浏览器的身份**探一次：
 *
 * - 重定向链里出现 `open.weixin.qq.com/connect/oauth2/…`（微信网页授权）→ 客户端专用；
 * - 最终地址带 `#wechat_redirect` → 客户端专用；
 * - 正文里出现「请在微信客户端打开」「请在QQ内打开」这类文案 → 客户端专用。
 *
 * 探测**不阻塞点击**：命中与否都不影响胶囊弹出的速度。判定为客户端专用时回调宿主
 * 自动放行（胶囊自己关掉、页面在原应用里打开），用户感知是「胶囊闪一下」。
 * 结果按 host 缓存，同一个域只探一次。
 */
object EmbedPage {

    private const val TAG = "ExLinkNoBrowser"

    /** 参与探测的宿主：只有它们才有「必须客户端打开」的页面。 */
    private val PROBE_PKGS = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
    )

    private const val CONNECT_TIMEOUT = 3000
    private const val READ_TIMEOUT = 3000
    /** 正文只看开头 4KB：客户端专用提示页都是极短的跳转页，24KB 纯属浪费流量。 */
    private const val MAX_BODY = 4 * 1024
    private const val MAX_HOPS = 5

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /** 一看地址就知道只能客户端打开的：微信网页授权入口。 */
    private val CLIENT_URL_MARKS = listOf(
        "open.weixin.qq.com/connect/oauth2",
        "open.weixin.qq.com/connect/qrconnect",
        "open.weixin.qq.com/connect/confirm",
        "#wechat_redirect",
    )

    /** 浏览器打开后服务端直接吐出来的提示页文案。 */
    private val CLIENT_BODY_MARKS = listOf(
        "请在微信客户端打开",
        "请在微信中打开",
        "请在微信里打开",
        "请在微信打开",
        "请使用微信客户端",
        "请使用微信打开",
        "open in wechat",
        "wechat client",
        "请在qq内打开",
        "请在手机qq打开",
        "请在qq客户端打开",
        "请在qq中打开",
        "请用手机qq打开",
    )

    /**
     * key（host + 前两段路径）-> 已确认「客户端专用」。
     *
     * 只存 true：同一域名下不同路径结论可能相反（`open.weixin.qq.com` 既有授权入口也有普通页），
     * 按 host 缓存会把一个路径的结论套到全站，导致整站漏拦；而把 false 也缓存，一次网络抖动
     * 或风控误判就会让这个路径永久漏拦 —— 漏拦是最难被发现的失败方式。
     */
    private val cache = ConcurrentHashMap<String, Boolean>()

    /** key -> 已尝试过探测。同一路径只探一次，避免反复请求对方服务器。 */
    private val attempted = ConcurrentHashMap<String, Boolean>()

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** 该宿主是否有「只能在客户端打开」的页面（未开「每次询问」时也走探测）。 */
    fun isProbeHost(pkg: String): Boolean = pkg in PROBE_PKGS

    /**
     * 已经确定的结论：这条链接该不该原样交给应用。
     *
     * 只查缓存和地址特征，**不联网、不等待**，所以可以放在点击主路径上。
     */
    fun bypass(pkg: String, url: String): Boolean {
        if (pkg !in PROBE_PKGS) return false
        if (!url.startsWith("http", ignoreCase = true)) return false
        val key = cacheKey(url) ?: return false
        cache[key]?.let { return it }
        val lower = url.lowercase()
        if (CLIENT_URL_MARKS.any { lower.contains(it) }) {
            // 地址本身就带授权特征，不用联网就能定论
            remember(key)
            return true
        }
        return false
    }

    /**
     * 后台探一次；判定为客户端专用时在主线程回调 [onClientOnly]。
     *
     * 同一个 key（host + 前两段路径）只探一次；只有「确认是客户端专用」才留结论，
     * 探不出结果（超时、连不上）会放开重试。带一次性凭据的链接直接不探。
     *
     * 回调时机取决于网络，宿主必须自己确认「现在放行还合不合适」（比如胶囊是不是还开着）。
     */
    fun probeAsync(pkg: String, url: String, onClientOnly: () -> Unit) {
        if (pkg !in PROBE_PKGS) return
        if (!url.startsWith("http", ignoreCase = true)) return
        val key = cacheKey(url) ?: return
        cache[key]?.let {
            mainHandler.post { runCatching { onClientOnly() } }
            return
        }
        // 带一次性凭据的链接不探：GET 这一下可能把领取/确认/退订这类凭据真的用掉。
        // 这类页面极少是「请用客户端打开」，宁可少判一次也不替用户消耗链接。
        if (hasOneShotParam(url)) return
        if (attempted.putIfAbsent(key, true) != null) return
        Thread({
            var result = false
            var failed = false
            try {
                result = lookClientOnly(url)
            } catch (t: Throwable) {
                failed = true
                Log.w(TAG, "embed probe failed: $url", t)
            }
            when {
                // 确认是客户端专用：留结论
                result -> remember(key)
                // 网络抖动 / 超时这类没得出结论的，放开重试；正常返回 false 才算「探过了」
                failed -> attempted.remove(key)
            }
            if (attempted.size > 512) attempted.clear()
            if (result) mainHandler.post { runCatching { onClientOnly() } }
        }, "ExLink-embed-probe").apply { isDaemon = true }.start()
    }

    private fun remember(key: String) {
        if (cache.size > 512) cache.clear()
        cache[key] = true
    }

    /** host + 前两段路径：同域不同路径分别留结论，避免整站一刀切。 */
    private fun cacheKey(url: String): String? = runCatching {
        val u = URL(url)
        val segs = u.path.orEmpty().split('/').filter { it.isNotEmpty() }.take(2)
        u.host.lowercase() + "/" + segs.joinToString("/")
    }.getOrNull()

    /**
     * 明确的凭据参数名。
     *
     * 刻意不收 timestamp / expire 这类几乎每条链接都带的字段 —— 那会把所有链接都挡在探测之外，
     * 等于关掉这个功能。只认真正「用一次就失效」的那几个。
     */
    private val ONE_SHOT_PARAMS = listOf(
        "token=", "access_token=", "id_token=", "sign=", "signature=",
        "ticket=", "code=", "nonce=", "auth=", "share_token=", "invite=",
    )

    private fun hasOneShotParam(url: String): Boolean {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return false
        val lower = query.lowercase()
        return ONE_SHOT_PARAMS.any { lower.contains(it) }
    }

    // ---------- 探测实现 ----------

    /** 跟最多 [MAX_HOPS] 跳重定向，任一跳命中客户端特征就返回 true。 */
    private fun lookClientOnly(url: String): Boolean {
        var current = url
        var hops = 0
        while (hops < MAX_HOPS) {
            if (looksClientUrl(current)) return true
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                requestMethod = "GET"
                setRequestProperty("Range", "bytes=0-" + (MAX_BODY - 1))
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return false
                    current = runCatching { URL(URL(current), location).toString() }.getOrNull()
                        ?: return false
                    hops++
                    continue
                }
                if (code !in 200..299) return false
                return looksClientBody(readBody(conn.inputStream))
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        return looksClientUrl(current)
    }

    private fun looksClientUrl(url: String): Boolean {
        val lower = url.lowercase()
        return CLIENT_URL_MARKS.any { lower.contains(it) }
    }

    private fun looksClientBody(body: String): Boolean {
        if (body.isEmpty()) return false
        val lower = body.lowercase()
        return CLIENT_BODY_MARKS.any { lower.contains(it) }
    }

    private fun readBody(input: InputStream): String {
        val buf = ByteArray(8 * 1024)
        val out = java.io.ByteArrayOutputStream()
        try {
            while (out.size() < MAX_BODY) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, minOf(n, MAX_BODY - out.size()))
            }
        } finally {
            runCatching { input.close() }
        }
        // 页面可能是 GBK，这里按 UTF-8 解，解不开的字节替换掉；关键字都是中文，够用
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
