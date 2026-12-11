package io.github.sol01st.nobrowser.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * 能打开 http 链接的应用，供「胶囊长按 → 选浏览器」使用。
 *
 * 这两个查询必须在**模块自己的进程**里做：宿主的包可见性由它自己的 `<queries>` 声明
 * 决定，同一个手机不同 app 里看到的浏览器可能不一样（微信里 7 个、某些小众 app 里
 * 可能只剩默认那一个）。模块 manifest 声明了 QUERY_ALL_PACKAGES，这里拿到的才是全量。
 *
 * 判定分两步：
 *  1. 硬指标：能响应 `ACTION_VIEW` + `http` 的 `CATEGORY_BROWSABLE`；
 *  2. 其中哪些算「浏览器」：**只看包名 / 应用名**（[KNOWN_BROWSERS] + [BROWSER_HINTS]）。
 *     不拿 `CATEGORY_APP_BROWSER` 当依据——国产浏览器（夸克、UC、QQ浏览器、X浏览器）
 *     几乎都不声明它，反倒是 1DM+ 这种下载器声明了，用它排序会把要用的浏览器挤掉。
 *     京东 / 天猫 / 微博 / WPS 之类虽然也声明了能打开 http，但不会被认成浏览器，
 *     hook 侧只显示 `browser = true` 的项，它们不会出现在列表里。
 *
 * [load] 仍然返回全量（带 browser 标记），留给以后「折叠显示其他应用」这种用法。
 */
object BrowserApps {

    data class Item(
        val packageName: String,
        val label: String,
        /** 认出来是浏览器：排在前面，不带副标题。 */
        val browser: Boolean,
    )

    /** 全部能打开 http 的应用：浏览器在前，其余按名称。 */
    fun load(context: Context): List<Item> {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return runCatching {
            pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != context.packageName && it.enabled }
                .map { info ->
                    val label = runCatching { pm.getApplicationLabel(info).toString() }
                        .getOrDefault(info.packageName)
                    Item(info.packageName, label, isBrowser(info.packageName, label))
                }
                .sortedWith(compareByDescending<Item> { it.browser }.thenBy { it.label.lowercase() })
        }.getOrDefault(emptyList())
    }

    /** [load] 的 JSON 形式，跨进程交给 hook（hook 在宿主进程里读不到全量）。 */
    fun loadJson(context: Context): String {
        val array = JSONArray()
        load(context).forEach { item ->
            array.put(
                JSONObject()
                    .put("pkg", item.packageName)
                    .put("label", item.label)
                    .put("browser", item.browser),
            )
        }
        return array.toString()
    }

    /**
     * 包名或应用名像不像浏览器。
     *
     * 应用名是用户能看到的那个（「夸克」「UC浏览器」「X浏览器」），包名兜底系统浏览器；
     * 两处都认不出就归到「可打开链接」，宁可排后面也不冒充浏览器。
     * 先过一遍 [NOT_BROWSER_HINTS]：同厂的网盘/下载器名字里常带着浏览器关键词
     * （「夸克网盘」），不排掉就会混进浏览器组。
     */
    private fun isBrowser(pkg: String, label: String): Boolean {
        val lower = label.lowercase()
        if (NOT_BROWSER_HINTS.any { lower.contains(it) }) return false
        if (pkg.lowercase() in KNOWN_BROWSERS) return true
        return BROWSER_HINTS.any { lower.contains(it) }
    }

    /** 名字里带这些的肯定不是浏览器，哪怕含「夸克」「UC」之类关键词。 */
    private val NOT_BROWSER_HINTS = listOf(
        "网盘",
        "云盘",
        "下载",
        "音乐",
        "商城",
        "office",
        "wps",
        "地图",
        "支付",
    )

    /** 已知浏览器包名（小写）：国产浏览器基本都不声明 CATEGORY_APP_BROWSER，只能按包名认。 */
    private val KNOWN_BROWSERS = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.microsoft.emmx",
        "mark.via",
        "mark.via.gp",
        "com.quark.browser",
        "com.ucmobile",
        "com.ucmobile.lite",
        "com.tencent.mtt",
        "com.android.browser",
        "com.miui.browser",
        "com.vivo.browser",
        "com.huawei.browser",
        "com.hihonor.browser",
        "com.sec.android.app.sbrowser",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.brave.browser",
        "com.kiwibrowser.browser",
        "com.duckduckgo.mobile.android",
        "com.vivaldi.browser",
        "com.mmbox.xbrowser",
        "com.mmbox.xbrowser.pro",
        "com.ktllq.play",
        "sogou.mobile.explorer",
        "com.qihoo.contents",
        "com.qihoo.browser",
        "com.baidu.browser",
        "com.oupeng.browser",
    )

    /** 应用名关键词（小写）：覆盖清单里没有的、以及各种"XX浏览器"。 */
    private val BROWSER_HINTS = listOf(
        "browser",
        "浏览器",
        "chrome",
        "chromium",
        "edge",
        "firefox",
        "opera",
        "brave",
        "vivaldi",
        "duckduckgo",
        "quark",
        "夸克",
        "via",
        "uc浏览",
        "qq浏览",
        "搜狗",
        "360",
        "雨见",
    )
}
