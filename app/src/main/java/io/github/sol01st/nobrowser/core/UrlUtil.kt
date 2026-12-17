package io.github.sol01st.nobrowser.core

import android.net.Uri

object UrlUtil {

    private val URL_RE = Regex("https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+")

    /**
     * 文本里能认出来的链接形态：网页、磁力、迅雷、电驴，以及高德这类应用深链。
     *
     * 剪贴板里拿到的东西经常不是干净 URL：口令是「标题 + 短链」，磁力是 magnet:?xt= 开头，
     * 地图分享是 androidamap://。只认 http 的话这些内容在第一步就判成「没有链接」，
     * 后面所有规则都不会有机会执行。
     */
    private val URI_RE = Regex(
        "(?i)(?:https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+" +
            "|magnet:\\?[^\\s\\u4e00-\\u9fa5]+" +
            "|thunder://[^\\s\\u4e00-\\u9fa5]+" +
            "|ed2k://\\|file\\|[^|\\r\\n]*\\|[^|\\r\\n]*\\|[^|\\r\\n]*\\|(?:h=[^|\\r\\n]*\\|)?/" +
            "|(?:androidamap|amapuri|iosamap)://[^\\s\\u4e00-\\u9fa5]+)",
    )

    /** 抽出文本里的第一种链接；磁力、深链也算。 */
    fun findUri(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return URI_RE.find(text)?.value?.let { trimTrailing(it) }
    }

    /** 常见顶级域：裸域名（没写 https://）靠它判断，避免把 1.5V、2024.11 当链接。 */
    private val LINK_TLDS = setOf(
        "com", "cn", "net", "org", "cc", "co", "io", "me", "tv", "top", "vip",
        "xyz", "app", "cloud", "site", "info", "pro", "tech", "link", "online",
        "store", "shop", "fun", "icu", "wang", "club", "live", "biz", "mobi",
        "name", "asia", "work", "ltd", "group", "dev", "page", "one", "run",
    )

    /** 裸域名：前面是边界，主体必须是「标签.标签…」，可带路径。 */
    private val BARE_HOST_RE = Regex(
        "(?i)(?:^|[\\s，。、；：！？()（）\\[\\]【】<>\"'“”‘’])" +
            "((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,12})(/[^\\s]*)?",
    )

    /**
     * 剪贴板过滤：这段文本值不值得弹气泡。
     *
     * 判据是「能认出一条链接」，不是「命中规则」——没命中也要弹（交给浏览器），
     * 但纯数字、纯文字、验证码、邮箱一律不打扰。命中文本类规则的情况由调用方另外放行。
     */
    fun looksLikeLink(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        if (findUri(text) != null) return true
        val s = text.trim().take(2048)
        if (s.contains("@")) return false // 邮箱 / 社交账号，不当链接
        for (m in BARE_HOST_RE.findAll(s)) {
            val host = m.groupValues[1].lowercase()
            val path = m.groupValues[2]
            if (host.substringAfterLast('.') in LINK_TLDS) return true
            // 后缀不认识但带路径，也当链接（dw4.co/t/xxx 这类短链就靠这条兜住）
            if (path.isNotEmpty() && host.any { it.isLetter() }) return true
        }
        return false
    }

    /** 取 scheme（小写），拿不到返回 null。 */
    fun schemeOf(value: String): String? =
        runCatching { Uri.parse(value).scheme }.getOrNull()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** 非 http(s) 的 scheme 当「主机名」用：磁力规则就可以继续用域名匹配那种写法。 */
    private fun schemeAsHost(value: String): String? {
        val s = schemeOf(value) ?: return null
        return if (s == "http" || s == "https") null else s
    }


    /** 链接尾部常见的中英文标点，提取时经常被一起带出来。 */
    private const val TRAILING = ",，.。;；、:：)）]】\"'”’ \t\r\n"

    /** 白名单里的「精确匹配」前缀：=mail.qq.com 表示只匹配这个 host，不含子域。 */
    const val EXACT_PREFIX = "="

    fun trimTrailing(raw: String): String {
        var s = raw.trim()
        while (s.isNotEmpty() && TRAILING.indexOf(s.last()) >= 0) {
            s = s.dropLast(1)
        }
        return s
    }

    fun findUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return URL_RE.find(text)?.value?.let { trimTrailing(it) }
    }

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val s = trimTrailing(raw)
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        if (s.startsWith("//")) return "https:" + s
        if (s.startsWith("www.")) return "https://" + s
        return findUrl(s)
    }

    /**
     * 只认「真的像主机名」的 authority。
     *
     * `ed2k://|file|名字|大小|HASH|/` 的整段会被 Uri 当成 authority，取出来的 host 是
     * `|file|名字|大小|hash|` 这种垃圾；不校验就会一直认为「有 host」，永远走不到
     * matchesOne 里 schemeAsHost 的回退分支，于是「匹配写 ed2k」永远命不中。
     */
    private val HOST_RE = Regex("[a-z0-9.\\-_]+")

    fun hostOf(url: String): String? {
        val h = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase() ?: return null
        return h.takeIf { HOST_RE.matches(it) }
    }

    /**
     * 白名单匹配。
     *
     * 默认是「相等或子域名」：配 `qq.com` 会连带放行 `wx.qq.com`、`mail.qq.com` 等所有子域。
     * 加前缀 `=` 则只认这个 host 本身：`=mail.qq.com` 不再匹配 `wx.mail.qq.com`。
     *
     * 需要精确匹配的场景很常见：钉钉、贴吧、QQ 邮箱这些应用会把**外部链接**包在自家域名下中转
     * （如 `wx.mail.qq.com/xmspamcheck/xmsafejump?url=…`），用后缀匹配的白名单等于给所有外链放行。
     */
    fun matchWhite(url: String, whiteList: Collection<String>): Boolean {
        // 磁力、ed2k 这类没有 host 的协议，退化成用 scheme 当主机名，白名单里写 `magnet` 才有效
        val host = hostOf(url) ?: schemeAsHost(url) ?: return false
        for (w in whiteList) {
            val rule = w.trim().lowercase()
            if (rule.isEmpty()) continue
            if (rule.startsWith(EXACT_PREFIX)) {
                val exact = rule.substring(1).trim()
                if (exact.isNotEmpty() && host == exact) return true
                continue
            }
            if (host == rule) return true
            if (host.endsWith("." + rule)) return true
        }
        return false
    }

    // ---------- 外链中转解包 ----------

    /** 严格判断是不是完整 URL：`https%3A%2F%2F…` 这种编码串前 4 个字符也是 http，不能只看前缀。 */
    private fun isHttpUrl(v: String): Boolean =
        v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)

    /** 中转页里可能是多重编码，最多解三层，直到出现 http(s)。 */
    private fun decodeHttp(raw: String?): String? {
        var v: String = raw?.takeIf { it.isNotBlank() } ?: return null
        repeat(3) {
            if (isHttpUrl(v)) return v
            v = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
        }
        return if (isHttpUrl(v)) v else null
    }

    private fun queryParam(uri: Uri, key: String): String? =
        runCatching { uri.getQueryParameter(key) }.getOrNull()

    /**
     * 把「应用自家域名下的外链中转页」解包成真实链接。
     * 覆盖：闲鱼（reminderUrl）、QQ 邮箱（xmsafejump?url=）、钉钉（通用兜底）。
     * 解不出来就原样返回，绝不让 URL 变成空。
     */
    fun unwrapRedirect(url: String): String {
        return unwrapIdlefishRedirect(url).takeIf { it != url }
            ?: unwrapTiebaRedirect(url)?.takeIf { it != url }
            ?: unwrapQqMailRedirect(url)?.takeIf { it != url }
            ?: unwrapDingTalkRedirect(url)?.takeIf { it != url }
            ?: unwrapCoolapkRedirect(url)?.takeIf { it != url }
            ?: url
    }

    /**
     * 酷安的外链中转：https://www.coolapk.com/link?url=<真实链接>
     * coolapk.com 本身就在酷安白名单里，不解包的话站外链接会被整条放行。
     */
    private fun unwrapCoolapkRedirect(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "coolapk.com" && !host.endsWith(".coolapk.com")) return null
        val path = (uri.path ?: "").lowercase()
        if (path != "/link" && !path.startsWith("/link/")) return null
        return decodeHttp(queryParam(uri, "url"))
    }

    /**
     * QQ 邮箱的中转：https://wx.mail.qq.com/xmspamcheck/xmsafejump?url=<真实链接>
     * 这个接口只在邮箱 App 内有效，直接拿给浏览器会返回 {"ret":-5002,"stack":"Invalid url"}。
     */
    private fun unwrapQqMailRedirect(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "mail.qq.com" && !host.endsWith(".mail.qq.com")) return null
        val path = (uri.path ?: "").lowercase()
        if (!path.contains("xmsafejump") && !path.contains("xmspamcheck")) return null
        return decodeHttp(queryParam(uri, "url"))
    }

    /**
     * 钉钉的外链安全跳转：各家业务线格式不统一，按「钉钉自家域名 + 明确的跳转参数名」兜底。
     */
    private val DINGTALK_HOSTS = listOf("dingtalk.com", "dingtalkapps.com")
    private val REDIRECT_KEYS =
        listOf("url", "target", "link", "jumpUrl", "jump_url", "redirectUrl", "redirect", "to")

    private fun unwrapDingTalkRedirect(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (DINGTALK_HOSTS.none { host == it || host.endsWith(".$it") }) return null
        for (key in REDIRECT_KEYS) {
            val v = decodeHttp(queryParam(uri, key)) ?: continue
            if (v != url) return v
        }
        return null
    }

    /** 已知的「空壳中转页」：拿到手只有页面地址，真实链接不在 URL 参数里。 */
    private val BARE_RELAY_HOSTS = listOf(
        "wx.mail.qq.com", "qr.dingtalk.com", "link.dingtalk.com", "h5.m.goofish.com",
    )

    /** 这个 URL 是不是已知的中转域名（用来排除“中转页自身”被当成真实链接）。 */
    fun isRelayHost(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return BARE_RELAY_HOSTS.any { host == it || host.endsWith(".$it") } ||
            host.endsWith(".mail.qq.com") || host.endsWith(".dingtalk.com") ||
            host.endsWith(".goofish.com")
    }

    /**
     * 这次拿到的 URL 是不是「只有中转页、没有目标参数」。
     * 这类地址交给浏览器一般只能看到错误页或下载页，需要反过来去 Intent 的 extras 里找真实链接。
     */
    fun isBareRelay(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (BARE_RELAY_HOSTS.none { host == it || host.endsWith(".$it") }) return false
        // 能解出真实链接就不算空壳
        return unwrapRedirect(url) == url
    }

    /**
     * QQ 邮箱的「邮件详情」页，形如：
     *   https://wx.mail.qq.com/list/readtemplate?name=qq_login_jump.html&mailid=...
     *
     * 名字像中转页，其实它就是邮件正文本身——真正的外链在邮件 HTML 里，由 WebView 渲染，
     * 不在 Intent 里。把它当空壳去 extras 里嗅探，只会把 ARK 卡片摘要里的文本链接
     * （GitHub 通知正文里的 github.com/settings/...）捞出来当成点击目标，误弹胶囊。
     * 所以这种地址一律按站内页处理，不嗅探、不拦。
     */
    fun isMailDetailRelay(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host != "wx.mail.qq.com" && !host.endsWith(".mail.qq.com")) return false
        val path = (uri.path ?: "").lowercase()
        return path.contains("readtemplate")
    }

    /**
     * 贴吧的外链校验页：
     *   https://tieba.baidu.com/mo/q/checkurl?url=<真实链接>
     * 就是「您即将离开贴吧…继续访问」那一页。它的域名就在贴吧白名单里，不解包的话
     * 白名单会整条放行，用户点完只会进百度的提示页。
     */
    private fun unwrapTiebaRedirect(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "tieba.baidu.com" && !host.endsWith(".tieba.baidu.com")) return null
        val path = (uri.path ?: "").lowercase()
        if (!path.contains("checkurl")) return null
        return decodeHttp(queryParam(uri, "url"))
    }

    /**
     * 闲鱼的外链中转页：
     *   https://h5.m.goofish.com/wow/moyu/.../url-firewall/pages/reminder?reminderUrl=<真实链接>
     * 直接把外层地址交给浏览器，用户只会看到闲鱼的风险提示页，还得自己长按复制。
     * 这里把 reminderUrl 解出来，交给浏览器时换成真实地址。
     */
    fun unwrapIdlefishRedirect(url: String): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        val host = uri.host?.lowercase() ?: return url
        if (host != "goofish.com" && !host.endsWith(".goofish.com")) return url
        val path = (uri.path ?: "").lowercase()
        if (!path.contains("url-firewall") && !path.contains("reminder")) return url
        val target = decodeHttp(queryParam(uri, "reminderUrl")) ?: return url
        return target
    }

    // ---------- 链接去向（分发规则） ----------

    /**
     * 按分发规则表挑出这条链接的去向。
     *
     * 输入可以是「一段文本」也可以是一条链接：这里先尝试从文本里抽出链接，
     * 抽不到就把整段文本当成匹配对象（地址、口令这类内容本来就没有链接）。
     *
     * 顺序即优先级：用户在界面上排在前面的规则先判。表为空返回 null，
     * 调用方据此继续走「系统浏览器」的老路径。
     *
     * @param from 触发来源，[DispatchRule.FROM_CLICK] 或 [DispatchRule.FROM_COPY]。
     */
    fun matchDispatch(
        text: String,
        rules: List<DispatchRule>,
        from: String = DispatchRule.FROM_CLICK,
    ): DispatchRule? {
        if (rules.isEmpty()) return null
        val raw = text.trim()
        if (raw.isEmpty()) return null
        val uri = findUri(raw) ?: raw
        // 两轮：先挑「模板里的 {n} 在这条链接上真能填出来」的规则，再看兜底。
        // 否则同域名下的多条规则（喜马拉雅声音分享 / 专辑分享就是这样）永远是列表第一条说了算，
        // 命中另一类链接时捕获组取不到，展开成空串，用户看到的就是「识别到了却跳浏览器」。
        var fallback: DispatchRule? = null
        for (rule in rules) {
            if (!rule.enabled) continue
            val source = rule.source
            if (source != DispatchRule.FROM_BOTH && source != from) continue
            if (!matchesDispatch(raw, uri, rule)) continue
            if (groupsFillable(rule, raw, uri)) return rule
            // 关键词规则的兜底没有意义：它不展开短链，校验不过就是真不该跳；
            // 其余规则留着当兜底，是因为它们多半标了 resolve302，展开后还能重新匹配。
            if (fallback == null && rule.matchMode != DispatchRule.MATCH_KEYWORD) fallback = rule
        }
        // 全都填不出来时仍返回第一条命中的：它多半标了 resolve302，
        // 调用方会先把短链展开、拿真实地址再匹配一次，到那时才知道该归谁。
        return fallback
    }

    /**
     * 规则的模板里写了 {n}，而这条链接上 extract 又匹配不上 —— 这条规则注定拼出空地址，
     * 交给它只会退回浏览器。先跳过，让列表后面「能填」的规则接手。
     *
     * 关键词规则额外多一道校验：只要填了 extract，就要求链接本身也能匹配上。
     * 文案里提一嘴品牌词、链接却是别的站（或者短链被截断）都不算数——
     * 这正是「关键词兜底」最容易误伤的两类情况。
     */
    private fun groupsFillable(rule: DispatchRule, text: String, url: String): Boolean {
        if (rule.matchMode == DispatchRule.MATCH_KEYWORD && rule.extract.isNotBlank()) {
            val ok = findExtract(rule.extract, text) != null || findExtract(rule.extract, url) != null
            if (!ok) return false
        }
        return groupsAvailable(rule.template.ifBlank { rule.scheme }, rule.extract, text, url)
    }

    /**
     * 一条规则可以写多行，任一行命中即算命中。
     *
     * 域名与精确匹配还额外接受逗号/空格分隔；正则与文本匹配只按行拆——
     * 正则里出现逗号或空格太正常，拆了就会把合法表达式掰坏。
     */
    private fun matchesDispatch(text: String, uri: String, rule: DispatchRule): Boolean {
        val patterns = rule.match
            .split('\n')
            .flatMap { line ->
                if (rule.matchMode == DispatchRule.MATCH_REGEX ||
                    rule.matchMode == DispatchRule.MATCH_TEXT ||
                    rule.matchMode == DispatchRule.MATCH_KEYWORD
                ) {
                    listOf(line)
                } else {
                    line.split(',', '，', ' ', '\t', '、')
                }
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (patterns.isEmpty()) return false
        // 文本规则只在「这段内容里认不出网页链接」时生效。
        // 否则「标题 + 短链」的口令里随便一个「号」字都会把地址规则顶到前面，
        // 明明是得物口令却跑去高德搜了一圈。
        // 只对 http(s) 短路：ed2k / magnet 串没有「标题 + 短链」那种误判风险，
        // 一律短路会让「匹配内容」写 ed2k 的文本规则永远失效。
        // 关键词规则（MATCH_KEYWORD）不在这条短路里：它本来就是给「带链接的文案」用的，
        // 靠品牌词分流同域名的不同 App，具体域名规则排在它前面优先。
        if (rule.matchMode == DispatchRule.MATCH_TEXT && findUri(text)?.let { isHttpUrl(it) } == true) {
            return false
        }
        // 文本匹配看原文（地址、口令），其余模式看抽出来的链接
        val subject = if (rule.matchMode == DispatchRule.MATCH_TEXT ||
            rule.matchMode == DispatchRule.MATCH_KEYWORD
        ) {
            text
        } else {
            uri
        }
        return patterns.any { matchesOne(subject, rule.matchMode, it) }
    }

    /** 编译缓存：key 是「选项前缀 + 原文」，大小写敏感与不敏感分开存。 */
    private val REGEX_CACHE = java.util.concurrent.ConcurrentHashMap<String, Regex>(64)

    /**
     * 取一个编译好的正则。
     *
     * 拦截一次要按顺序比对几十条规则，其中 regex 占一半；复制气泡又是高频入口（每复制一次跑一遍）。
     * 每次都 Pattern.compile 纯属浪费，这里按「选项 + 原文」缓存，非法正则照旧返回 null，
     * 调用方维持原有的兜底行为。
     */
    private fun regexOf(pattern: String, ignoreCase: Boolean): Regex? {
        val key = (if (ignoreCase) "i:" else "s:") + pattern
        REGEX_CACHE[key]?.let { return it }
        val compiled = runCatching {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        }.getOrNull() ?: return null
        // 规则表再大也就几十条；真被灌爆就整体丢掉重建，别做 LRU 增加复杂度
        if (REGEX_CACHE.size > 512) REGEX_CACHE.clear()
        REGEX_CACHE[key] = compiled
        return compiled
    }

    private fun matchesOne(value: String, mode: String, pattern: String): Boolean {
        return when (mode) {
            DispatchRule.MATCH_EXACT ->
                trimTrailing(value).equals(trimTrailing(pattern), ignoreCase = true)

            DispatchRule.MATCH_REGEX, DispatchRule.MATCH_TEXT ->
                regexOf(pattern, ignoreCase = true)?.containsMatchIn(value) ?: false

            DispatchRule.MATCH_KEYWORD ->
                value.contains(pattern, ignoreCase = true)

            else -> {
                // 磁力这类 opaque URI 没有 host，退化成用 scheme 当主机名，
                // 于是「匹配内容写 magnet」就能命中 magnet:?xt=...
                val host = hostOf(value) ?: schemeAsHost(value) ?: return false
                var p = pattern.lowercase().removePrefix("http://").removePrefix("https://")
                val exact = p.startsWith(EXACT_PREFIX)
                if (exact) p = p.substring(1)
                p = p.removePrefix("*.").substringBefore('/').substringBefore('?')
                if (p.isEmpty()) return false
                if (exact) host == p else host == p || host.endsWith(".$p")
            }
        }
    }


    /**
     * 按规则改写链接：先正则提取，再套模板。
     *
     * 模板变量：{url} {scheme} {host} {path} {query}，以及提取正则的捕获组 {1} {2}…
     * 规则没有配提取或模板时原样返回，不会把链接变成空串。
     */
    /**
     * 展开规则里的目标 URI。
     *
     * 点击链路和复制气泡链路都走这里，避免两边读不同字段（历史上点击读 scheme、复制读 template，
     * 结果同一条规则在复制时永远退回原始 http 链接，表现成「点了能跳、复制只开浏览器」）。
     *
     * @param text 原始文本（可能是「口令 + 链接」）。模板里的 {text} 用它填充，
     *             捕获组也优先在它上面匹配，这样短链展开前后都能取出该取的参数。
     * @return 展开后的地址；**捕获组取不到时返回空串**，调用方据此回退，
     *         避免把 spuId= 这种残缺地址交给目标应用（得物会自己再跳一次浏览器）。
     */
    fun expandDispatch(url: String, rule: DispatchRule, text: String = url): String {
        // scheme 是 UI 里编辑的那个字段，template 是旧字段；两个都认，优先 template
        val tpl = if (rule.template.isNotBlank()) rule.template else rule.scheme
        if (tpl.isNotBlank()) {
            // 幂等：url 已经是本模板展开后的结果就原样返回。
            // 没有这层判断时，点击链路会展开两次——最终地址被当成「原始链接」
            // 又塞回一次模板参数，出现 taobao://...h5Url=taobao%3A%2F%2F... 这种嵌套。
            if (alreadyExpanded(url, tpl)) return url
            // 模板里写了 {1}..{9} 但正则一个都没匹配上时，填出来的是「https://…?id=」这类残废地址。
            // 交出去只会让目标应用自己判无效再转浏览器，不如让调用方走兜底。
            if (!groupsAvailable(tpl, rule.extract, text, url)) return ""
            // 关键：{1}..{9} 必须用「原始 url」去匹配 extract。
            // 之前先把 url 换成了捕获组里的片段再填模板，此时 extract 再也匹配不上，
            // {1} 全被替换成空串，bilibili://video/{1} 就成了 bilibili://video/，
            // B站打开后自然落在首页。
            return fillTemplate(tpl, url, rule.extract, text).ifBlank { url }
        }
        // 关键词规则的 extract 只当「链接校验」用（见 groupsFillable），不参与地址改写：
        // 否则会把完整链接换成匹配到的那一小段，目标应用收到个没 scheme 的残串。
        if (rule.matchMode == DispatchRule.MATCH_KEYWORD) return findUri(url) ?: url
        if (rule.extract.isNotBlank()) {
            val match = findExtract(rule.extract, text) ?: findExtract(rule.extract, url)
            if (match != null) {
                return if (match.groupValues.size > 1) match.groupValues[1] else match.value
            }
        }
        // 没有任何改写规则时，交给目标应用的应该是「干净的链接」，不是整段原文。
        // 从聊天里复制来的常常是「收藏一下 ed2k://…|/ 回头再下」这种混合文本，
        // 原样抛出去目标应用根本解析不了；url 本身已是链接时 findUri 原样返回，不受影响。
        return findUri(url) ?: url
    }

    /**
     * 按 [rule] 拼深链；这条链接给不出模板需要的捕获组时返回 null。
     *
     * 与 [expandDispatch] 的差别只在「失败」怎么表达：那边用空串/原链接兜底，
     * 调用方通常又把原 http 地址塞给目标应用，而目标应用并不认这个地址
     * （小黑盒收到 `https://api.xiaoheihe.cn/v3/bbs/app/api/web/share` 这种只有
     * 接口基地址、没有 link_id 的残片，会自己转浏览器或干脆什么都不做，
     * 表现就是「点了没反应」）。这里显式返回 null，让调用方改走浏览器。
     *
     * 模板里根本没写 `{1}`..`{9}` 时不存在「缺参数」的问题，行为与
     * [expandDispatch] 完全一致（只做地址清洗）。
     */
    fun expandOrNull(url: String, rule: DispatchRule, text: String = url): String? {
        val tpl = if (rule.template.isNotBlank()) rule.template else rule.scheme
        if (tpl.isBlank()) return expandDispatch(url, rule, text)
        if (alreadyExpanded(url, tpl)) return url
        if (!groupsAvailable(tpl, rule.extract, text, url)) return null
        return fillTemplate(tpl, url, rule.extract, text).ifBlank { url }
    }

    private val GROUP_RE = Regex("\\{[1-9]\\}")

    private fun findExtract(pattern: String, value: String): MatchResult? =
        regexOf(pattern, ignoreCase = false)?.find(value)

    /** 模板要用捕获组时，必须至少能匹配上一次，否则展开结果是残废地址。 */
    internal fun groupsAvailable(tpl: String, extract: String, text: String, url: String): Boolean {
        if (!GROUP_RE.containsMatchIn(tpl)) return true
        if (extract.isBlank()) return false
        return findExtract(extract, text) != null || findExtract(extract, url) != null
    }

    /** url 是否已经是 [template] 展开后的形态（按模板的固定前缀判断）。 */
    private fun alreadyExpanded(url: String, template: String): Boolean {
        val prefix = template.substringBefore('{').trimEnd('?', '&', '=', '/')
        if (prefix.length < 8) return false
        return url.startsWith(prefix, ignoreCase = true)
    }

    /**
     * 把模板里的占位符换成实际值；取不到的变量替换成空串而不是保留原样。
     *
     * 变量：{url} {url_enc} {scheme} {host} {path} {query} {text} {text_enc} {1}..{9}
     * {text} / {text_enc} 用于「文本类规则」——比如把一段地址塞进高德 keywordNavi。
     */
    fun fillTemplate(
        template: String,
        url: String,
        extractPattern: String = "",
        text: String = url,
    ): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val groups = if (extractPattern.isNotBlank()) {
            (findExtract(extractPattern, text) ?: findExtract(extractPattern, url))?.groupValues
                ?: emptyList()
        } else {
            emptyList()
        }
        var out = template
            .replace("{url_enc}", encode(url))
            .replace("{text_enc}", encode(text))
            .replace("{url}", url)
            .replace("{text}", text)
            .replace("{scheme}", uri?.scheme ?: "")
            .replace("{host}", uri?.host ?: "")
            .replace("{path}", uri?.path ?: "")
            .replace("{query}", uri?.query ?: "")
        for (i in 1..9) out = out.replace("{$i}", groups.getOrNull(i) ?: "")
        return out
    }

    private fun encode(value: String): String =
        runCatching { java.net.URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)


    /**
     * 跟随跳转拿到真实地址（短链展开）。
     *
     * 得物 dw4.co 这类短链是「302 → 另一个域名 301 → 200」两跳，而且末跳有时给的是
     * HTML 里的 meta refresh / JS 跳转，所以除了 3xx 的 Location 还要读一小段正文兜底。
     *
     * 这是**阻塞网络调用**，只能放在后台线程；失败或超时就返回原链接，绝不抛异常。
     */
    fun followRedirects(url: String, maxHops: Int = 3, timeoutMs: Int = 1200): String {
        if (!url.startsWith("http", ignoreCase = true)) return url
        var current = url
        var hops = 0
        while (hops < maxHops) {
            val conn = runCatching {
                (java.net.URL(current).openConnection() as java.net.HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    requestMethod = "GET"
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 " +
                            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                    )
                }
            }.getOrNull() ?: return current
            var next: String? = null
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (location != null) {
                        next = runCatching {
                            java.net.URL(java.net.URL(current), location).toString()
                        }.getOrNull()
                    }
                } else if (code == 200 && hops < maxHops - 1) {
                    // 有些短链服务直接回 200 + 页面内跳转，正文里读一小段就够判断。
                    // 必须循环读到 EOF 或读满缓冲：BufferedReader.read(char[]) 一次只返回
                    // 底层 read 解出来的那点字符（淘宝 m.tb.cn 实测只有 655 个），
                    // 而 `var url = '…goofish…'` 出现在 1300 字符之后，只读一次永远抓不到。
                    // 边读边解析：正文里那句 `var url = '…'`（或 meta refresh）一出现就停，
                    // 剩下的正文不用再下载。m.tb.cn 的标记在 1300 字符之后，正常读到那里只要
                    // 几十毫秒；以前非读满 8KB 才解析，等于白等一大截网络。上限仍是 8KB。
                    var body = ""
                    runCatching {
                        conn.inputStream.bufferedReader().use { r ->
                            val buf = CharArray(1024)
                            val sb = StringBuilder(8192)
                            var scanned = 0
                            while (sb.length < 8192) {
                                val n = r.read(buf)
                                if (n <= 0) break
                                sb.append(buf, 0, n)
                                if (sb.length - scanned >= 512) {
                                    scanned = sb.length
                                    if (parseHtmlRedirect(sb.toString()) != null) break
                                }
                            }
                            body = sb.toString()
                        }
                    }
                    next = parseHtmlRedirect(body)
                }
                if (next == null || !next.startsWith("http", ignoreCase = true) || next == current) {
                    return current
                }
                current = next
            } catch (_: Throwable) {
                return current
            } finally {
                runCatching { conn.disconnect() }
            }
            hops++
        }
        return current
    }

    private val META_REFRESH_RE = Regex(
        "(?i)<meta[^>]*http-equiv\\s*=\\s*[\"']?refresh[\"']?[^>]*content\\s*=\\s*[\"'][^\"']*url\\s*=\\s*([^\"'\\s>]+)",
    )
    private val JS_LOCATION_RE = Regex(
        "(?i)(?:window\\.)?location(?:\\.href)?\\s*=\\s*[\"'](https?://[^\"']+)[\"']",
    )

    /** `location.replace("https://…")`：和上一个等价，只是写法不同。 */
    private val JS_REPLACE_LITERAL_RE = Regex(
        "(?i)(?:window\\.)?location\\.replace\\(\\s*[\"'](https?://[^\"']+)[\"']",
    )

    /**
     * 先把目标地址存进变量、再 `location.replace(url)` 的写法。
     *
     * 淘宝 m.tb.cn 就是这种：`var url = 'https://h5.m.goofish.com/item?…itemId=…'`，
     * 之后才 `window.location.replace(url)`。只认字面量的正则全都抓不到，
     * 于是短链展开结果还是原链接，闲鱼 / 淘宝口令永远直达不了。
     */
    private val JS_URL_VAR_RE = Regex(
        "(?i)(?:var|let|const)\\s+url\\s*=\\s*[\"'](https?://[^\"']+)[\"']",
    )

    /**
     * 有些短链页不写 JS 跳转，而是塞一个「唤醒 App」的 iframe，例如 1688：
     * <iframe src="wireless1688://ma.m.1688.com/plugin?url=https%3A%2F%2Fm.1688.com%2Foffer%2F722753693392.html">
     * src 不是 http，直接交出去调用方会当成「没跳转」，把里面的 url 参数解出来才是真实页面。
     */
    private val IFRAME_SRC_RE = Regex("""(?i)<iframe[^>]*src\s*=\s*["']([^"']+)["']""")

    /** 唤醒链接里的 `url=` 参数（已编码的跳转目标）。 */
    private val EMBED_URL_RE = Regex("""(?i)[?&]url=([^&"'\s]+)""")

    /** 从 HTML 里找 meta refresh / location / iframe 唤醒跳转目标。 */
    private fun parseHtmlRedirect(html: String): String? {
        if (html.isEmpty()) return null
        META_REFRESH_RE.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        JS_LOCATION_RE.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        JS_REPLACE_LITERAL_RE.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        JS_URL_VAR_RE.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        IFRAME_SRC_RE.find(html)?.groupValues?.getOrNull(1)?.let { src ->
            embeddedTarget(src)?.let { return it }
        }
        return null
    }

    /**
     * 把 App 唤醒链接里的真实页面解出来：`wireless1688://…/plugin?url=<编码地址>` → `https://m.1688.com/…`。
     * 只认「src 本身不是 http」的那种，避免把普通网页 iframe（广告位、支付弹层）当成跳转。
     */
    private fun embeddedTarget(src: String): String? {
        if (src.startsWith("http://", ignoreCase = true) ||
            src.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val raw = EMBED_URL_RE.find(src)?.groupValues?.getOrNull(1) ?: return null
        val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        return if (decoded.startsWith("http://", ignoreCase = true) ||
            decoded.startsWith("https://", ignoreCase = true)
        ) {
            decoded
        } else {
            null
        }
    }
}
