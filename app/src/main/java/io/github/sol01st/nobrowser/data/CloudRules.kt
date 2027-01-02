package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.Str

import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RulesCodec
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 云端规则。
 *
 * 只做「取一个 JSON 回来并解析成分发规则」，不绑定任何托管服务：
 * 地址由用户自己填，可以是 GitHub raw、自建服务器或局域网文件。
 *
 * 支持三种格式：
 * - 裸数组 `[{...}]`
 * - `{"dispatch": [...]}`（与本模块导出的配置一致）
 * - `{"rules": [...]}`
 */
/** 默认请求超时：镜像与自定义地址用这个，官方主源另给更短的（见 [fetchOfficial]）。 */
private const val TIMEOUT_MS = 10_000

object CloudRules {

    /** 阻塞网络调用，必须在 IO 线程执行。 */
    fun fetch(address: String, timeoutMs: Int = TIMEOUT_MS): List<DispatchRule> {
        val url = address.trim()
        require(url.startsWith("http://") || url.startsWith("https://")) { Str.t("地址需以 http(s):// 开头") }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ExLink-Rules")
        }
        try {
            val code = conn.responseCode
            check(code in 200..299) { Str.t("服务器返回 %d", code) }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(text)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 解析规则文本：裸数组 `[{...}]`、`{"dispatch": [...]}`、`{"rules": [...]}`，
     * 以及**单条规则对象** `{...}` 都认（粘贴导入时最常见的就是最后这种）。
     */
    fun parse(text: String): List<DispatchRule> = RulesCodec.parseLoose(text)

    /** 把一批规则编码成可分享的 JSON（给「导出给朋友」用，暂未接 UI）。 */
    fun encode(rules: List<DispatchRule>): String =
        JSONObject().put("dispatch", JSONArray().apply { rules.forEach { put(it.toJson()) } }).toString()
}

/** 官方规则仓库（仓库：https://github.com/SoL01St/exlink-rules）。 */
const val OFFICIAL_RULES_URL = "https://raw.githubusercontent.com/SoL01St/exlink-rules/main/rules.json"

/** jsDelivr 镜像：raw.githubusercontent 在国内经常连不上，主源失败时切这里。 */
const val OFFICIAL_RULES_MIRROR =
    "https://cdn.jsdelivr.net/gh/SoL01St/exlink-rules@main/rules.json"

/**
 * 拉官方仓库：先主源，失败再走镜像。
 *
 * 返回「规则 + 实际来源名」，界面据此告诉用户这批是从主源还是镜像拿的
 * —— 镜像有几分钟缓存，条数可能落后，用户需要知道。
 *
 * 主源给的超时更短（raw.githubusercontent 通的话通常 1s 内就回）：主源挂掉时
 * 不必干等 10s 才轮到镜像。两个源都失败时把各自的错误都带上，否则用户只看到
 * 镜像的错，会误判成「仓库文件没了」。
 *
 * @param onProgress 在 IO 线程回调，调用方自行切主线程写 UI。
 */
fun fetchOfficial(onProgress: (String) -> Unit = {}): Pair<List<DispatchRule>, String> {
    val errors = mutableListOf<String>()
    val sources = listOf(
        Triple(Str.t("官方仓库"), OFFICIAL_RULES_URL, 6_000),
        Triple(Str.t("jsDelivr 镜像"), OFFICIAL_RULES_MIRROR, TIMEOUT_MS),
    )
    sources.forEachIndexed { index, (label, url, timeout) ->
        onProgress(if (index == 0) Str.t("正在连接%s…", label) else Str.t("主源无响应，正在试 %s…", label))
        val list = runCatching { CloudRules.fetch(url, timeout) }
            .onFailure { errors += "$label：${describeNetError(it)}" }
            .getOrNull()
        if (list != null && list.isNotEmpty()) return list to label
        if (list != null) errors += Str.t("%s：返回 0 条", label)
    }
    throw IllegalStateException(errors.joinToString("；"))
}

/**
 * 把 Java 的网络异常翻成一句人话。
 *
 * 直接用 `Throwable.message` 会往界面上抛 "timeout"、"Failed to connect to cdn.jsdelivr.net/1.2.3.4:443"
 * 这类半截英文和裸 IP，用户看不懂是哪里出了问题。
 */
private fun describeNetError(t: Throwable): String {
    val raw = t.message?.trim().orEmpty()
    return when {
        raw.isEmpty() -> t.javaClass.simpleName
        raw.equals("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
            Str.t("连接超时")
        raw.startsWith("Failed to connect", ignoreCase = true) ->
            Str.t("连不上 %s", raw.substringAfter("connect to ", raw).trim())
        else -> raw
    }
}
