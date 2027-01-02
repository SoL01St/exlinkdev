package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.TargetApp

/**
 * 把一份备份落到配置里。
 *
 * 「备份与恢复」和「备份记录」两个页面都要恢复，逻辑放这里免得两边各写一遍、
 * 以后改一处忘另一处。
 */
object SnapshotApply {

    /**
     * 全量或分组恢复：写回偏好 → 钉住内置规则版本 → 读回新的应用列表。
     *
     * 不在这里发配置（[publish] 会走 Binder 阻塞调用），调用方放到 IO 线程去做。
     */
    fun applyFull(
        context: Context,
        store: RuleStore,
        snap: FullBackup.Snapshot,
        groups: Set<RestoreGroup> = RestoreGroup.ALL,
    ): MutableList<TargetApp> {
        FullBackup.restoreGroups(context, snap, groups)
        store.pinRulesVersion()
        return store.load()
    }

    /** 旧格式（只含规则）导入的结果，用来给用户报「新增几条、覆盖几条」。 */
    data class AppliedRules(
        val apps: MutableList<TargetApp>,
        val appAdded: Int,
        val appUpdated: Int,
        val ruleAdded: Int,
        val ruleUpdated: Int,
        /** 已存在、按「只新增不覆盖」跳过掉的直达规则条数。 */
        val ruleSkipped: Int,
    )

    /**
     * 旧格式（只含规则）导入：重复的覆盖，不重复的新增。
     *
     * 老实现是 `store.save(parsed)` 整表替换，一份只有三条的规则文件会把用户配的三十条冲掉；
     * 而且只解了 `list`，文件里的 `dispatch` 段直接被丢掉，导出的直达规则恢复不回来。
     */
    fun applyRules(
        store: RuleStore,
        parsedApps: List<TargetApp>,
        parsedDispatch: List<DispatchRule> = emptyList(),
    ): AppliedRules {
        val apps = RuleMerge.mergeApps(store.load(), parsedApps)
        // 恢复语义是「只新增」：本机后来配的规则不能被一份旧备份改掉，
        // 同名的自动补圈号，两条都在。
        val rules = RuleMerge.mergeDispatch(store.loadDispatch(), parsedDispatch, appendOnly = true)
        // 顺序不能反：save() 内部用 loadDispatch() 组整份配置，
        // 先 save 再 saveDispatch 会把刚合并的直达规则写回旧值。
        store.saveDispatch(rules.list)
        store.save(apps.list)
        return AppliedRules(
            apps.list, apps.added, apps.updated,
            rules.added, rules.updated, rules.skipped,
        )
    }

    /** 让 Xposed 侧立刻看到新配置；阻塞，必须在 IO 线程调用。 */
    fun publish(context: Context, store: RuleStore, apps: List<TargetApp>): Boolean =
        ScopeManager.publishConfig(store.exportJson(apps))
}
