package io.github.sol01st.nobrowser.core

import org.json.JSONObject

/**
 * 纯文本规则格式：一行一条，竖线分段。
 *
 * ```
 * # 井号开头是注释
 * 163cn.tv,music.163.com | 网易云音乐 | orpheus://song/{1} | extract=[?&]id=(\d+) | 302
 * ```
 *
 * 段含义：`匹配内容 | 目标 | [启动模板] | [附加项…]`
 *
 * - 目标可以写包名（带点的），也可以写应用名；应用名重名时把候选交回界面让用户选
 * - 附加项是若干 `k=v`，或者无值开关：`302` `redistribute` `off`
 * - 支持的 k：`name` `mode` `extract` `action` `source` `activity` `template`
 *
 * 整段 JSON 也认（含单条对象），交给 [RulesCodec.parseLoose]。导出时如果某条规则
 * 用行格式表达不了（值里带竖线、或 match 是多行正则），那一条就降级成单行 JSON——
 * 解析器逐行都认 JSON，所以这套格式是「可读优先、无损兜底」。降级时只写非默认字段
 * （见 [DispatchRule.toJson] 的 compact），一条从 370 字符左右压到 150 上下。
 *
 * 开了「跳转前清空剪贴板」的规则也走单行 JSON：行格式没有对应的附加项，
 * 而这个设置是 5.1.1 才加的字段，给它加标记（比如 `clearclip`）会让老版本
 * 的 [parseLine] 落到「看不懂的附加项」把整行作废。JSON 行老版本照样读得进来，
 * 只是读不到这个键时按 false 处理，等于「老版本降级、新版本完整」。
 */
object TextRules {

    /** 解析出来的一行。 */
    data class Line(
        val lineNo: Int,
        /** 已解析的规则；目标有歧义时 target 为空，等用户选。 */
        val rule: DispatchRule? = null,
        val rawTarget: String = "",
        /** 同名/近似的候选包名，非空表示要用户挑一个。 */
        val candidates: List<String> = emptyList(),
        val error: String? = null,
    )

    data class Parsed(
        val lines: List<Line> = emptyList(),
        /** 整段就是 JSON，不走逐行解析。 */
        val fromJson: Boolean = false,
    ) {
        /** 已经能直接导入的条目。 */
        val ready: List<DispatchRule>
            get() = lines.mapNotNull { it.rule }.filter { it.target.isNotBlank() }

        val errors: List<Line> get() = lines.filter { it.error != null }

        val ambiguous: List<Line>
            get() = lines.filter { it.candidates.isNotEmpty() && it.rule?.target.isNullOrBlank() }

        val hasProblem: Boolean get() = errors.isNotEmpty() || ambiguous.isNotEmpty()
    }

    /** 应用名比较用的规范化：去首尾空白、全角空格、大小写。 */
    fun norm(s: String): String =
        s.trim().replace("\u3000", " ").replace(" ", "").lowercase()

    /** `label → 包名列表`，给 [parse] 解析应用名用。 */
    fun labelsOf(items: List<Pair<String, String>>): Map<String, List<String>> =
        items.groupBy({ norm(it.first) }, { it.second })

    // ---------- 解析 ----------

    fun parse(text: String, byLabel: Map<String, List<String>> = emptyMap()): Parsed {
        val body = text.trim().removePrefix("\uFEFF").trim()
        if (body.isEmpty()) return Parsed()
        // 整段 JSON：完整配置 / 裸数组 / 单条对象，都交给 parseLoose
        if (body.startsWith("{") || body.startsWith("[")) {
            val list = RulesCodec.parseLoose(body)
            if (list.isNotEmpty()) {
                return Parsed(list.mapIndexed { i, r -> Line(i + 1, rule = r) }, fromJson = true)
            }
        }
        val out = mutableListOf<Line>()
        body.split('\n').forEachIndexed { i, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
            out += parseLine(i + 1, line, byLabel)
        }
        return Parsed(out)
    }

    private fun parseLine(no: Int, line: String, byLabel: Map<String, List<String>>): Line {
        // 单行 JSON：导出时对那些没法写进行格式的规则就是这么降级的
        if (line.startsWith("{")) {
            val obj = runCatching { JSONObject(line) }.getOrNull()
                ?: return Line(no, error = Str.t("这行像 JSON，但读不出来"))
            val rule = runCatching { DispatchRule.fromJson(obj) }.getOrNull()
                ?: return Line(no, error = Str.t("JSON 里的字段对不上"))
            if (rule.target.isBlank()) return Line(no, error = Str.t("缺少 target"))
            return Line(no, rule = rule)
        }

        val parts = line.split('|').map { it.trim() }
        if (parts.size < 2) return Line(no, error = Str.t("至少要写「匹配内容 | 目标」两段"))
        if (parts[0].isEmpty()) return Line(no, error = Str.t("匹配内容是空的"))
        if (parts[1].isEmpty()) return Line(no, error = Str.t("目标应用是空的"))

        val tpl = parts.getOrElse(2) { "" }
        var rule = DispatchRule(
            match = parts[0],
            action = if (tpl.isNotBlank()) DispatchRule.OPEN_SCHEME else DispatchRule.OPEN_VIEW,
            scheme = tpl,
            // 粘贴导入最常见的场景就是「复制直达」，默认只对复制生效；
            // 想连点击一起接管，写 source=both。
            source = DispatchRule.FROM_COPY,
        )

        for (i in 3 until parts.size) {
            val item = parts[i]
            if (item.isEmpty()) continue
            val key = item.substringBefore('=').trim().lowercase()
            val value = if (item.contains('=')) item.substringAfter('=').trim() else ""
            when (key) {
                "name" -> rule = rule.copy(name = value)
                "mode" -> rule = rule.copy(
                    matchMode = modeOf(value) ?: return Line(
                        no, error = Str.t("mode 只能是 host / exact / regex / text"),
                    ),
                )
                "extract" -> rule = rule.copy(extract = value)
                "action" -> rule = rule.copy(
                    action = actionOf(value) ?: return Line(
                        no, error = Str.t("action 只能是 view / send / scheme / copy"),
                    ),
                )
                "source" -> rule = rule.copy(
                    source = sourceOf(value) ?: return Line(
                        no, error = Str.t("source 只能是 both / click / copy"),
                    ),
                )
                "activity" -> rule = rule.copy(activity = value)
                "template" -> rule = rule.copy(template = value)
                "302" -> rule = rule.copy(resolve302 = true)
                "redistribute" -> rule = rule.copy(redistribute = true)
                // 旧字段：功能已移除，读到就忽略，避免老文本导入直接报「看不懂的附加项」
                "copyafter" -> Unit
                "pinned" -> rule = rule.copy(pinned = true)
                "off" -> rule = rule.copy(enabled = false)
                else -> return Line(no, error = Str.t("看不懂的附加项「%s」", item))
            }
        }

        val (pkg, candidates, miss) = resolveTarget(parts[1], byLabel)
        return when {
            pkg != null -> Line(no, rule = rule.copy(target = pkg))
            candidates.isNotEmpty() -> Line(no, rule = rule, rawTarget = parts[1], candidates = candidates)
            else -> Line(no, rawTarget = parts[1], error = miss ?: Str.t("找不到应用「%s」", parts[1]))
        }
    }

    /**
     * 目标解析：包名直用，应用名去已安装列表里查。
     *
     * 顺序：精确同名 → 唯一近似 → 多个候选交给界面选。
     */
    private fun resolveTarget(
        raw: String,
        byLabel: Map<String, List<String>>,
    ): Triple<String?, List<String>, String?> {
        val t = raw.trim()
        if (t.isEmpty()) return Triple(null, emptyList(), Str.t("目标应用是空的"))
        if (t.contains('.')) return Triple(t, emptyList(), null)
        val key = norm(t)
        val exact = byLabel[key].orEmpty().distinct()
        if (exact.size == 1) return Triple(exact[0], emptyList(), null)
        if (exact.size > 1) return Triple(null, exact, null)
        val fuzzy = byLabel.filterKeys { it.contains(key) }.values.flatten().distinct()
        return when {
            fuzzy.size == 1 -> Triple(fuzzy[0], emptyList(), null)
            fuzzy.isNotEmpty() -> Triple(null, fuzzy.take(8), null)
            else -> Triple(null, emptyList(), Str.t("找不到应用「%s」", t))
        }
    }

    private fun modeOf(v: String): String? = when (v.trim().lowercase()) {
        "host", "域名" -> DispatchRule.MATCH_HOST
        "exact", "精确" -> DispatchRule.MATCH_EXACT
        "regex", "正则" -> DispatchRule.MATCH_REGEX
        "text", "文本" -> DispatchRule.MATCH_TEXT
        "keyword", "关键词", "包含" -> DispatchRule.MATCH_KEYWORD
        else -> null
    }

    private fun actionOf(v: String): String? = when (v.trim().lowercase()) {
        "view", "启动" -> DispatchRule.OPEN_VIEW
        "send", "分享" -> DispatchRule.OPEN_SEND
        "scheme" -> DispatchRule.OPEN_SCHEME
        "copy", "复制" -> DispatchRule.OPEN_COPY
        else -> null
    }

    private fun sourceOf(v: String): String? = when (v.trim().lowercase()) {
        "both", "都" -> DispatchRule.FROM_BOTH
        "click", "点击" -> DispatchRule.FROM_CLICK
        "copy", "复制" -> DispatchRule.FROM_COPY
        else -> null
    }

    // ---------- 生成 ----------

    fun encode(rules: List<DispatchRule>): String = rules.joinToString("\n") { encodeRule(it) }

    fun encodeRule(rule: DispatchRule): String {
        val tpl = rule.template.ifBlank { rule.scheme }
        // 降级成 JSON 时只写非默认字段：完整版一条 370 字符左右，精简后 150 上下
        if (mustUseJson(rule, tpl)) return rule.toJson(compact = true).toString()
        // 清空剪贴板没有对应的附加项，加一个（clearclip）会让老版本的 parseLine
        // 报「看不懂的附加项」并把整行作废；单行 JSON 老版本能吃，只是读不到这个键
        // 就按 false 处理。宁可牺牲这一行的可读性，换跨版本可用。
        if (rule.clearClipboardBeforeJump) return rule.toJson(compact = true).toString()

        val parts = mutableListOf<String>()
        parts += rule.match.replace("\n", " ").trim()
        parts += rule.target
        parts += tpl
        if (rule.name.isNotBlank()) parts += "name=${rule.name}"
        if (rule.matchMode != DispatchRule.MATCH_HOST) parts += "mode=${rule.matchMode}"
        if (rule.extract.isNotBlank()) parts += "extract=${rule.extract}"
        val derived = if (tpl.isNotBlank()) DispatchRule.OPEN_SCHEME else DispatchRule.OPEN_VIEW
        if (rule.action != derived) parts += "action=${rule.action}"
        if (rule.source != DispatchRule.FROM_COPY) parts += "source=${rule.source}"
        if (rule.activity.isNotBlank()) parts += "activity=${rule.activity}"
        if (rule.resolve302) parts += "302"
        if (rule.redistribute) parts += "redistribute"
        if (rule.pinned) parts += "pinned"
        if (!rule.enabled) parts += "off"
        return parts.joinToString(" | ")
    }

    /** 行格式装不下这条规则时改走单行 JSON。 */
    private fun mustUseJson(rule: DispatchRule, tpl: String): Boolean {
        if (rule.template.isNotBlank() && rule.scheme.isNotBlank() && rule.template != rule.scheme) {
            return true
        }
        val values = listOf(rule.match, rule.target, tpl, rule.name, rule.extract, rule.activity)
        return values.any { it.contains('|') || it.contains('\n') || it.contains('\r') }
    }
}
