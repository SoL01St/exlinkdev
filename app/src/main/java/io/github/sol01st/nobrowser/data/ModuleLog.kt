package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.Str

/**
 * 模块日志：读取宿主进程里 HookEngine 打出的判定日志。
 *
 * 日志格式（tag 固定 ExLinkNoBrowser）：
 *   D skip(no-entry) pkg=… caller=… target=…
 *   D skip(no-url) pkg=… caller=… target=… keys=ExAuto
 *   D skip(scan) pkg=… caller=… target=…
 *   I whitelisted pkg=… url=https://…
 *   I unwrap pkg=… url=… to=…
 *   I intercept pkg=… caller=… target=… url=https://…
 *
 * 另有一类不走 logcat：气泡服务（ExLink 自己进程里）直接写文件的直达记录，
 * 形如 12:31:08 direct pkg=… rule=… action=… url=… result=ok via=root，
 * 所以解析时不能拿 tag 一刀切。
 *
 * 注意 skip 系列是 DEBUG 级别，读的时候必须用 `-s TAG:D`；用 :I 会把它们全过滤掉。
 * pkg 是后加的字段，老日志没有也能解析（显示成未知应用）。
 */
data class ModuleLogEntry(
    /** 打出这条日志的宿主包名。 */
    val packageName: String?,
    /** logcat 行首时间，形如 15:42:28。 */
    val time: String?,
    /** 原始判定结果：intercept / whitelisted / no-entry / no-target / target-mismatch / no-url / scan / direct。 */
    val kind: String,
    val caller: String?,
    val target: String?,
    val url: String?,
    /** skip(no-url) 里回显的取值字段，用于判断是不是字段取错了。 */
    val keys: String? = null,
    /**
     * 解包 / 嗅探出来的真实地址（原始 url 是中转地址时用得上）。
     *
     * 跟 [url] 的区别：[url] 是这次点击真正带出来的地址（可能是中转页），
     * [derived] 是我们从中转页里挖出来的真实地址。
     */
    val derived: String? = null,
    /** 复制直达：命中的规则名。 */
    val rule: String? = null,
    /** 复制直达：ok / fallback / failed。 */
    val result: String? = null,
    /** 复制直达：实际走的启动通道 root / forward / pending / start。 */
    val via: String? = null,
    /** 复制直达：规则的启动方式 view / send / scheme / copy / browser。 */
    val action: String? = null,
) {
    val intercepted: Boolean get() = kind == "intercept"

    /** 复制直达的记录（由气泡服务写，不走 logcat）。 */
    val isDirect: Boolean get() = kind == "direct"

    /** 复制直达里真正把目标应用拉起来的那条，列表里和「拦截」一样标成主色。 */
    val isDirectOk: Boolean get() = isDirect && result == "ok"

    val shortCaller: String get() = caller?.substringAfterLast('.') ?: "-"

    val shortTarget: String get() = target?.substringAfterLast('.') ?: "-"

    val host: String? get() = url?.let { ModuleLog.hostOf(it) }

    /** 是不是「拦截之后实际交给了谁」那条记录。 */
    val isDispatch: Boolean get() = kind == "dispatch"

    /**
     * 列表里用的可识别片段：域名 + 路径，去掉 query。
     *
     * 只显示域名时，同一个站的不同链接长得一模一样；把路径带上来才能一眼分清是哪个页面。
     */
    val shortUrl: String?
        get() {
            val u = url?.takeIf { it.isNotBlank() } ?: return null
            val head = u.substringBefore('?').substringBefore('#')
            return if (head.length <= 48) head else head.take(45) + "…"
        }

    /** 发起页和目标页是同一个时，列表里没必要画「X → X」。 */
    val samePage: Boolean get() = caller != null && caller == target

    val reason: String
        get() = when (kind) {
            "intercept" -> Str.t("已拦截")
            "dispatch" -> Str.t("已分发")
            "whitelisted" -> Str.t("放行 · 白名单")
            "no-entry" -> Str.t("放行 · 页面未登记")
            "no-target" -> Str.t("放行 · 未配置目标")
            "target-mismatch" -> Str.t("放行 · 目标页不匹配")
            "no-url" -> Str.t("放行 · 没取到链接")
            "scan" -> Str.t("放行 · 扫码")
            "relay-bare" -> Str.t("放行 · 中转页挖不出真链接")
            "client-only" -> Str.t("放行 · 只能在客户端打开")
            "mail-detail" -> Str.t("放行 · 邮件详情页")
            "dup-click" -> Str.t("放行 · 重复点击")
            "unwrap" -> Str.t("已解包中转链接")
            "direct" -> when (result) {
                "ok" -> Str.t("已打开")
                "queued" -> Str.t("正在打开")
                "fallback" -> Str.t("退回浏览器")
                "failed" -> Str.t("打开失败")
                else -> Str.t("直达")
            }

            else -> Str.t("放行 · %s", kind)
        }

    /** 详情里的一句话解释：把「页面未登记」这类术语翻成人话。 */
    val detailHint: String
        get() = when (kind) {
            "intercept" -> Str.t("这次跳转被拦下了，按规则交给目标应用。")
            "dispatch" -> Str.t("拦截之后真的把链接交出去了：下面是交给哪个应用、用什么方式打开、交的是哪条链接。")
            "whitelisted" -> Str.t("链接的域名在这个应用的放行白名单里，故意不拦。")
            "no-entry" -> Str.t("发起这次跳转的页面不在任何规则里，所以照原样打开；想拦它就到「应用」页给这个应用加规则。")
            "no-target" -> Str.t("规则命中了，但目标应用是空的，只能照原样打开。")
            "target-mismatch" -> Str.t("发起页面登记了，但这次打开的目标页不在登记范围里，按原样放行。")
            "no-url" -> Str.t("拦截的两端都对上了，只是那个字段里没有链接（比如纯文本消息），没有可分发的内容。")
            "scan" -> Str.t("长按识别二维码的跳转，故意放行。")
            "relay-bare" -> Str.t("这个链接是个「空壳中转页」，真实地址既不在地址栏里、也从 Intent 其它字段里挖不出来，所以照原样打开。这类多半是站外短链或陌生跳转域名被漏掉了。")
            "client-only" -> Str.t("这个页面只能在原来的应用里打开（服务通知、会员页、钱包页之类），交给浏览器会打不开，所以故意放行。")
            "mail-detail" -> Str.t("这是邮件详情页本身，不是中转页，正文就在页面里，故意放行。")
            "dup-click" -> Str.t("同一次点击被应用重复触发，胶囊已经在了，这里不再重复弹一次。")
            "unwrap" -> Str.t("这个链接外面裹了一层中转地址，已经拆出里面的真实地址。")
            "direct" -> when (result) {
                "ok" -> Str.t("点了气泡，目标应用已经正常打开。")
                "queued" -> Str.t("已经发起启动，结果要等系统回调。")
                "fallback" -> Str.t("目标应用不收这条内容，改用浏览器打开。")
                "failed" -> Str.t("系统拒绝了这次启动，通常是后台启动限制或目标页不对外。")
                else -> ""
            }

            else -> ""
        }

    /** 复制直达的动作名，列表里当副标题用。 */
    val actionLabel: String
        get() = when (action) {
            "view" -> Str.t("直接启动")
            "send" -> Str.t("分享方式")
            "scheme" -> Str.t("自定义 Scheme")
            "copy" -> Str.t("复制后启动")
            "browser" -> Str.t("交给浏览器")
            else -> ""
        }

    /** 复制 / 导出时的一行长文本。 */
    fun toLine(): String = buildString {
        append(time ?: "--:--:--")
        append('\t').append(reason)
        packageName?.let { append('\t').append(it) }
        if (isDirect) {
            rule?.let { append(Str.t("\t规则=")).append(it) }
            via?.let { append(Str.t("\t通道=")).append(it) }
        } else if (isDispatch) {
            action?.let { append(Str.t("\t动作=")).append(it) }
        } else {
            caller?.let { append('\t').append(it) }
            target?.let { append(" → ").append(it) }
        }
        url?.let { append('\t').append(it) }
        keys?.let { append("\tkeys=").append(it) }
    }
}

object ModuleLog {

    private const val TAG = "ExLinkNoBrowser"

    private val TIME_RE = Regex("""^\d{2}-\d{2}\s+(\d{2}:\d{2}:\d{2})""")
    // 气泡服务直接写文件的行没有日期前缀，只有 HH:mm:ss
    private val TIME_SHORT_RE = Regex("""^(\d{2}:\d{2}:\d{2})\s""")
    private val DIRECT_RE = Regex(
        """direct pkg=(\S+) rule=(.+?) action=(\S+) url=(\S+) result=(\S+?)(?: via=(\S+))?$""",
    )
    private val INTERCEPT_RE = Regex("""intercept(?: pkg=(\S+))? caller=(\S+) target=(\S+) url=(\S+)""")

    /** 拦截之后真正分发给目标应用的那一行：dispatch action=scheme pkg=… url=… */
    private val DISPATCH_RE = Regex("""dispatch action=(\S+) pkg=(\S+) url=(\S.*)$""")
    private val SKIP_RE = Regex("""skip\(([\w-]+)\)(?: pkg=(\S+))? caller=(\S+)(?: target=(\S+))?(?: keys=(\S+))?""")
    /**
     * 只有 url、没有 caller 的放行记录。
     *
     * 这是**解析缺口**：SKIP_RE 里 caller= 是必需项，于是
     * `skip(relay-bare) pkg=… url=…` / `skip(client-only) …` / `skip(mail-detail) …`
     * / `skip(dup-click) …` 这几行全部匹配不上，被静默丢掉 ——
     * 其中 relay-bare 正是「未知中转域名静默放行」那一条，最该让人看见。
     *
     * 所以单独给它们一条正则：kind + pkg + url。
     */
    private val SKIP_URL_RE = Regex("""skip\(([\w-]+)\) pkg=(\S+) url=(\S+)""")
    /** 解包记录：中转地址 → 真实地址。 */
    private val UNWRAP_RE = Regex("""unwrap pkg=(\S+) url=(\S+) to=(\S+)""")
    private val WHITE_NEW_RE = Regex("""whitelisted pkg=(\S+) url=(\S+)""")
    private val WHITE_OLD_RE = Regex("""whitelisted: (\S+)""")
    private val HOST_RE = Regex("""^https?://([^/?#]+)""", RegexOption.IGNORE_CASE)

    fun hostOf(url: String): String? = HOST_RE.find(url)?.groupValues?.get(1)?.lowercase()

    /**
     * 读取最近的模块日志。
     *
     * @return 第一个值表示是否成功取到（false 表示既没有 hook.log 也没拿到 root）；第二个值是解析后的条目，新的在前。
     */
    fun fetch(
        context: android.content.Context,
        limitLines: Int = 1200,
    ): Pair<Boolean, List<ModuleLogEntry>> {
        // 1) 优先读 hook 主动推回来的 hook.log：不需要 root，也不受日志缓冲刷屏影响
        val fromHook = runCatching {
            val f = java.io.File(context.filesDir, "hook.log")
            if (f.exists() && f.length() > 0) {
                f.readLines().takeLast(limitLines).joinToString("\n")
            } else {
                null
            }
        }.getOrNull()
        if (!fromHook.isNullOrBlank()) {
            val list = parse(fromHook)
            if (list.isNotEmpty()) return true to list.reversed()
        }

        // 2) 兜底：有 root 就继续读 logcat（能拿到更早、hook 推送之前的历史）

        // 必须是 :D，skip 系列是 DEBUG 级别，用 :I 会把放行原因全过滤掉。
        // 不能用 `-t N`：那个参数取的是「全部日志的最后 N 行」，系统日志动辄十几万行，
        // 模块日志早就被挤出窗口了（实测 -t 3000 只剩 10 行，按 tag 过滤有 54 行）。
        // 所以先按 tag 过滤，再用 tail 截取，保证截到的是模块日志本身。
        val output = RootShell.capture("logcat -d -s $TAG:D | tail -n $limitLines")
            ?: return false to emptyList()
        return true to parse(output).reversed()
    }

    fun parse(text: String): List<ModuleLogEntry> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<ModuleLogEntry>()
        for (line in text.lineSequence()) {
            val direct = line.contains(" direct pkg=")
            if (!line.contains(TAG) && !direct) continue
            val time = TIME_RE.find(line)?.groupValues?.get(1)
                ?: TIME_SHORT_RE.find(line)?.groupValues?.get(1)

            if (direct) {
                val d = DIRECT_RE.find(line) ?: continue
                out.add(
                    ModuleLogEntry(
                        packageName = d.groupValues[1].takeIf { it.isNotBlank() && it != "-" },
                        time = time,
                        kind = "direct",
                        caller = null,
                        target = d.groupValues[1].takeIf { it.isNotBlank() && it != "-" },
                        url = d.groupValues[4].takeIf { it.isNotBlank() && it != "-" },
                        keys = null,
                        rule = d.groupValues[2].takeIf { it.isNotBlank() && it != "-" },
                        result = d.groupValues[5].takeIf { it.isNotBlank() },
                        via = d.groupValues[6].takeIf { it.isNotBlank() },
                        action = d.groupValues[3].takeIf { it.isNotBlank() },
                    ),
                )
                continue
            }

            val hit = INTERCEPT_RE.find(line)
            if (hit != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = hit.groupValues[1].takeIf { it.isNotBlank() },
                        time = time,
                        kind = "intercept",
                        caller = hit.groupValues[2],
                        target = hit.groupValues[3],
                        url = hit.groupValues[4],
                        keys = null,
                    ),
                )
                continue
            }

            val dispatched = DISPATCH_RE.find(line)
            if (dispatched != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = dispatched.groupValues[2].takeIf { it.isNotBlank() && it != "-" },
                        time = time,
                        kind = "dispatch",
                        caller = null,
                        target = null,
                        url = dispatched.groupValues[3].takeIf { it.isNotBlank() },
                        keys = null,
                        action = dispatched.groupValues[1].takeIf { it.isNotBlank() },
                    ),
                )
                continue
            }

            val white = WHITE_NEW_RE.find(line)
            if (white != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = white.groupValues[1],
                        time = time,
                        kind = "whitelisted",
                        caller = null, target = null, url = white.groupValues[2], keys = null,
                    ),
                )
                continue
            }
            val whiteOld = WHITE_OLD_RE.find(line)
            if (whiteOld != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = null, time = time, kind = "whitelisted",
                        caller = null, target = null, url = whiteOld.groupValues[1], keys = null,
                    ),
                )
                continue
            }

            val skipUrl = SKIP_URL_RE.find(line)
            if (skipUrl != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = skipUrl.groupValues[2].takeIf { it.isNotBlank() && it != "-" },
                        time = time,
                        kind = skipUrl.groupValues[1],
                        caller = null,
                        target = null,
                        url = skipUrl.groupValues[3].takeIf { it.isNotBlank() && it != "-" },
                        keys = null,
                    ),
                )
                continue
            }

            val unwrap = UNWRAP_RE.find(line)
            if (unwrap != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = unwrap.groupValues[1].takeIf { it.isNotBlank() && it != "-" },
                        time = time,
                        kind = "unwrap",
                        caller = null,
                        target = null,
                        url = unwrap.groupValues[2].takeIf { it.isNotBlank() && it != "-" },
                        keys = null,
                        derived = unwrap.groupValues[3].takeIf { it.isNotBlank() && it != "-" },
                    ),
                )
                continue
            }

            val skip = SKIP_RE.find(line)
            if (skip != null) {
                out.add(
                    ModuleLogEntry(
                        packageName = skip.groupValues[2].takeIf { it.isNotBlank() },
                        time = time,
                        kind = skip.groupValues[1],
                        caller = skip.groupValues[3],
                        target = skip.groupValues[4].takeIf { it.isNotBlank() && it != "null" },
                        url = null,
                        keys = skip.groupValues[5].takeIf { it.isNotBlank() && it != "-" },
                    ),
                )
            }
        }
        return out
    }

    /** 导出成纯文本。 */
    fun toText(list: List<ModuleLogEntry>): String = buildString {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        appendLine(Str.t("# 不用内置浏览器打开 · 模块日志"))
        appendLine(Str.t("# 导出时间 %s", stamp))
        appendLine(Str.t("# 共 %d 条（新的在前）", list.size))
        appendLine()
        list.forEach { appendLine(it.toLine()) }
    }

    /** 导出文件名。 */
    fun defaultFileName(): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        return "module-log-$stamp.txt"
    }
}
