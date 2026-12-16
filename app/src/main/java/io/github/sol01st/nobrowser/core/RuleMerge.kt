package io.github.sol01st.nobrowser.core

import io.github.sol01st.nobrowser.core.Str

/**
 * 导入时的合并：重复的覆盖，不重复的新增。
 *
 * 以前导入是「整表替换」，一份只有三条的规则文件会把用户辛苦配的三十条冲掉；
 * 现在按业务键合并，被覆盖的那条**留在原位置**（顺序即匹配优先级，不能随便打乱）。
 */
object RuleMerge {

    data class Result<T>(
        val list: MutableList<T>,
        val added: Int,
        val updated: Int,
        /** 只追加模式下被判成「已经有了」而跳过的条数；覆盖模式恒为 0。 */
        val skipped: Int = 0,
        /**
         * 本次真正新增进去的条目（顺序同传入顺序）。
         *
         * 导入后的提示要点名「新增的是哪几条」，列表也要据此打「新增」徽标，
         * 所以光有数字不够，必须把对象本身带出来。
         */
        val addedRules: List<T> = emptyList(),
    ) {
        val total: Int get() = added + updated
    }

    /**
     * 导入判重键：同一个应用 + 匹配内容 + 目标动作 = 同一条规则。
     *
     * 必须含 action/scheme/template/activity，否则「喜马拉雅」（track_id 深链）与
     * 「喜马拉雅·专辑」（album_id 深链）这种同域名同匹配、不同目标的规则会被判成
     * 一条，导入时丢掉其中一条（云表 65 条实际只进 63 条）。
     *
     * 不能含 name：导入重名会补圈号（喜马拉雅①），name 一变 key 就变，
     * 下次导入同一份规则又会被当成新规则，反复累积重复项。
     */
    fun mergeKey(rule: DispatchRule): String =
        rule.target.trim().lowercase() + "|" +
            rule.matchMode + "|" +
            normalizeMatch(rule.match) + "|" +
            rule.action + "|" +
            rule.scheme + "|" +
            rule.template + "|" +
            rule.activity

    /**
     * 显示用业务键（新增徽标、恢复提示等）：与 [mergeKey] 同一套字段，
     * 既不含 name（补圈号不算新规则），也不会把同域名不同目标的规则算成一条。
     */
    fun dispatchKey(rule: DispatchRule): String = mergeKey(rule)

    private fun normalizeMatch(match: String): String =
        match.replace(Regex("[\\r\\n]+"), " ").trim().replace(Regex("\\s+"), " ").lowercase()

    /**
     * 合并直达规则。
     *
     * 默认仍是「重复的覆盖、不重复的新增」（文本粘贴导入沿用这套，方便用户用一份新表更新旧表）。
     * [appendOnly] 打开后变成「只新增、重复的直接跳过」，云仓库导入和备份恢复走这条：
     * 恢复备份不该把本机后来配的规则改掉，而规则名撞车时自动补圈号，两条都留得住。
     */
    fun mergeDispatch(
        local: List<DispatchRule>,
        incoming: List<DispatchRule>,
        appendOnly: Boolean = false,
    ): Result<DispatchRule> {
        val out = local.toMutableList()
        val index = HashMap<String, Int>(out.size * 2)
        out.forEachIndexed { i, rule -> index[dispatchKey(rule)] = i }
        var added = 0
        var updated = 0
        var skipped = 0
        val fresh = ArrayList<DispatchRule>(incoming.size)
        for (rule in incoming) {
            if (rule.target.isBlank()) continue
            val key = dispatchKey(rule)
            val at = index[key]
            if (at != null) {
                if (appendOnly) {
                    skipped++
                    continue
                }
                // 只覆盖内容，保留本地的锁定状态：重导一份规则表不该顺手把锁解开
                out[at] = rule.copy(pinned = out[at].pinned || rule.pinned)
                updated++
            } else {
                index[key] = out.size
                val item = if (appendOnly) {
                    rule.copy(name = uniqueName(rule.name, out.map { it.name }))
                } else {
                    rule
                }
                out.add(item)
                fresh.add(item)
                added++
            }
        }
        return Result(out, added, updated, skipped, fresh)
    }

    /**
     * 恢复前后对比出「这次新增了哪些」。
     *
     * 备份、快照这类整包恢复不在合并处逐条出结果，但用户同样想知道新增的是哪几条：
     * 拿恢复前的 key 集合和恢复后的列表比一下就够了。业务键不含名字，
     * 自动补的 ①②③ 不会把它算成新规则。
     */
    fun addedBetween(before: List<DispatchRule>, after: List<DispatchRule>): List<DispatchRule> {
        if (after.isEmpty()) return emptyList()
        val old = before.mapTo(HashSet()) { dispatchKey(it) }
        return after.filter { dispatchKey(it) !in old }
    }

    /**
     * 导入完成后的提示文案。
     *
     * 只说「新增 N 条」的话，回到列表根本认不出是哪条：三条以内直接点名，
     * 再多只点前两条，剩下的交给列表里的「新增」徽标。
     */
    fun hintOf(
        added: List<DispatchRule>,
        skipped: Int = 0,
        tail: String = "",
        label: (DispatchRule) -> String = { it.name.ifBlank { it.target } },
    ): String {
        val fresh = added.map(label)
        val head = when {
            fresh.isEmpty() -> Str.t("没有新增")
            fresh.size <= 3 -> Str.t("新增 %d 条：%s", fresh.size, fresh.joinToString("、"))
            else -> Str.t("新增 %d 条：%s 等", fresh.size, fresh.take(2).joinToString("、"))
        }
        val skip = if (skipped > 0) Str.t("，跳过 %d 条已存在", skipped) else ""
        return head + skip + tail
    }

    /** 名称重名时补的圈号，最多到 ⑩；再撞就退化成「名字(11)」「名字(12)」。 */
    private val NAME_MARKS = listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩")

    /**
     * 给新增规则起一个不重复的名字。
     *
     * 空名字不动（列表里会退回显示目标应用名），非空才参与去重，
     * 免得把用户留白的规则突然改成「①」。
     */
    fun uniqueName(name: String, taken: Collection<String>): String {
        val base = name.trim()
        if (base.isEmpty()) return name
        val used = taken.mapTo(HashSet()) { it.trim() }
        if (base !in used) return base
        for (mark in NAME_MARKS) {
            val candidate = base + mark
            if (candidate !in used) return candidate
        }
        // ⑩ 也被占满：退化成「名字(11)」，不引入新的重名
        var n = 11
        while (true) {
            val candidate = "$base($n)"
            if (candidate !in used) return candidate
            n++
        }
    }

    /** 接管应用规则按包名判重。 */
    fun mergeApps(local: List<TargetApp>, incoming: List<TargetApp>): Result<TargetApp> {
        val out = local.toMutableList()
        val index = HashMap<String, Int>(out.size * 2)
        out.forEachIndexed { i, app -> index[app.packageName] = i }
        var added = 0
        var updated = 0
        for (app in incoming) {
            if (app.packageName.isBlank()) continue
            val at = index[app.packageName]
            if (at != null) {
                out[at] = app
                updated++
            } else {
                index[app.packageName] = out.size
                out.add(app)
                added++
            }
        }
        return Result(out, added, updated)
    }
}
