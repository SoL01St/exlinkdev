package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.DispatchRule

/**
 * 规则检查：只读分析「链接去向」规则表，找出「配了但永远不会生效」的条目。
 *
 * 判定链（UrlUtil.matchDispatch）按列表顺序从前到后匹配、命中第一条为结果，所以一条规则
 * 如果被前面更宽的规则完整覆盖，就永远轮不到 —— 列表里看不出任何异常，表现只是「改了规则
 * 没反应」。这里只报告，不改规则、不动顺序。
 *
 * 判据刻意保守：只认能确定的覆盖关系（同 matchMode、同来源或来源为 both），宁可漏报不误报。
 */
object DispatchAudit {

    sealed interface Issue {
        /** 问题规则在列表里的下标（0 起）。 */
        val index: Int

        /** 和前面某条规则内容完全一样，这条重复、永远轮不到。 */
        data class Duplicate(override val index: Int, val earlier: Int) : Issue

        /** 被前面一条更宽的规则先命中，这条永远轮不到。 */
        data class Shadowed(override val index: Int, val earlier: Int) : Issue

        /** 「匹配内容」为空，永远不会命中。 */
        data class EmptyMatch(override val index: Int) : Issue

        /** 没填目标应用：命中后只会退回浏览器，等于这条规则不生效。 */
        data class EmptyTarget(override val index: Int) : Issue
    }

    fun check(rules: List<DispatchRule>): List<Issue> {
        if (rules.isEmpty()) return emptyList()
        val out = ArrayList<Issue>()
        for (i in rules.indices) {
            val r = rules[i]
            if (!r.enabled) continue
            if (patternsOf(r).isEmpty()) {
                out.add(Issue.EmptyMatch(i))
                continue
            }
            if (r.target.isBlank()) out.add(Issue.EmptyTarget(i))
            var dup = -1
            var shadow = -1
            for (j in 0 until i) {
                val a = rules[j]
                if (!a.enabled) continue
                if (!covers(a, r)) continue
                if (sameContent(a, r)) {
                    dup = j
                    break
                }
                if (shadow < 0) shadow = j
            }
            when {
                dup >= 0 -> out.add(Issue.Duplicate(i, dup))
                shadow >= 0 -> out.add(Issue.Shadowed(i, shadow))
            }
        }
        return out
    }

    /** 这条规则写给用户看的短名字：规则名，否则匹配内容第一行，否则目标包名。 */
    fun labelOf(r: DispatchRule): String =
        r.name.ifBlank {
            r.match.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { r.target }
        }

    /** 与 UrlUtil.matchesDispatch 同一套拆分规则：域名/精确还接受逗号、空格等分隔。 */
    private fun patternsOf(r: DispatchRule): List<String> =
        r.match.split('\n').flatMap { line ->
            if (r.matchMode == DispatchRule.MATCH_REGEX ||
                r.matchMode == DispatchRule.MATCH_TEXT ||
                r.matchMode == DispatchRule.MATCH_KEYWORD
            ) {
                listOf(line)
            } else {
                line.split(',', '，', ' ', '\t', '、')
            }
        }.map { it.trim() }.filter { it.isNotEmpty() }

    /** 两条规则判定与动作完全一致 = 重复。名字不算（改名不影响行为）。 */
    private fun sameContent(a: DispatchRule, b: DispatchRule): Boolean =
        a.matchMode == b.matchMode && a.match == b.match &&
            a.source == b.source && a.target == b.target &&
            a.action == b.action && a.activity == b.activity &&
            a.scheme == b.scheme && a.template == b.template && a.extract == b.extract

    /** a 排在 b 前面时，a 是否一定先命中 b 能命中的所有链接。 */
    private fun covers(a: DispatchRule, b: DispatchRule): Boolean {
        if (!sourceCovers(a.source, b.source)) return false
        // a 的模板要捕获组时，捕获不到的链接会跳过 a（matchDispatch 的两轮判定）→ 不算覆盖
        val tpl = a.template.ifBlank { a.scheme }
        if (GROUP_RE.containsMatchIn(tpl)) return false
        if (a.matchMode == DispatchRule.MATCH_KEYWORD && a.extract.isNotBlank()) return false
        if (a.matchMode != b.matchMode) return false
        val ap = patternsOf(a)
        val bp = patternsOf(b)
        if (ap.isEmpty() || bp.isEmpty()) return false
        return bp.all { bx -> ap.any { ax -> coversOne(a.matchMode, ax, bx) } }
    }

    private val GROUP_RE = Regex("\\{[1-9]\\}")

    private fun sourceCovers(a: String, b: String): Boolean =
        if (a == DispatchRule.FROM_BOTH) true else a == b

    private fun coversOne(mode: String, a: String, b: String): Boolean = when (mode) {
        DispatchRule.MATCH_HOST -> hostCovers(a, b)
        DispatchRule.MATCH_EXACT -> a.equals(b, ignoreCase = true)
        DispatchRule.MATCH_REGEX, DispatchRule.MATCH_TEXT -> a == b
        // 关键词是「文本包含 pattern」：b 里包含 a，则含 b 的文本必然含 a
        DispatchRule.MATCH_KEYWORD -> b.contains(a, ignoreCase = true)
        else -> false
    }

    private data class HostPat(val host: String, val exact: Boolean)

    /** 与 UrlUtil.matchesOne 的 host 分支同样地归一化域名模式。 */
    private fun parseHost(pattern: String): HostPat? {
        var p = pattern.lowercase().removePrefix("http://").removePrefix("https://").trim()
        val exact = p.startsWith("=")
        if (exact) p = p.substring(1)
        p = p.removePrefix("*.").substringBefore('/').substringBefore('?').trim()
        if (p.isEmpty()) return null
        return HostPat(p, exact)
    }

    /** a 的域名模式能覆盖 b 能命中的所有主机。 */
    private fun hostCovers(a: String, b: String): Boolean {
        val pa = parseHost(a) ?: return false
        val pb = parseHost(b) ?: return false
        if (pb.exact) {
            // b 只命中这一个主机名
            return pb.host == pa.host || (!pa.exact && pb.host.endsWith("." + pa.host))
        }
        // b 非精确 = 命中 b 本身及其任意子域：只有 a 也是非精确、且 a 是 b 的父域（或相同）才算覆盖
        if (pa.exact) return false
        return pa.host == pb.host || pb.host.endsWith("." + pa.host)
    }
}
