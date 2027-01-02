package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.core.CapsuleStyle
import io.github.sol01st.nobrowser.core.ClickAllowEntry
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.CopyBlockEntry
import io.github.sol01st.nobrowser.core.DefaultRules
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.GestureConfig
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.SmallWindowMode
import io.github.sol01st.nobrowser.core.TargetApp
import java.io.File
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 规则仓库。写入的 SharedPreferences 会被 Xposed 侧以
 * getRemotePreferences(Constants.PREFS_NAME) 读取，名字必须一致。
 */
class RuleStore(context: Context) {

    private val app = context.applicationContext
    private val sp = app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

    /** 本次启动是否刚升级了内置规则（AppRoot 据此重发一次配置文件）。 */
    @Volatile
    var justMigrated: Boolean = false
        private set

    /** 读取并清除「刚升级内置规则」标记。 */
    fun consumeMigration(): Boolean {
        if (!justMigrated) return false
        justMigrated = false
        return true
    }
    private val backupDir = File(app.filesDir, "backups")

    private val DEFAULT_ORDER = listOf(
        "com.tencent.mobileqq",
        "com.tencent.mm",
        "com.coolapk.market",
        "com.taobao.idlefish",
        "com.alibaba.android.rimet",
        "com.tencent.tim",
        "com.baidu.tieba",
        "com.tencent.androidqqmail",
    )

    /** 内置应用的默认展示顺序；应用页在「已安装 / 未安装」分组内按这个顺序排。 */
    fun defaultOrder(): List<String> = DEFAULT_ORDER

    fun defaultApps(): List<TargetApp> {
        val all = RulesCodec.decode(DefaultRules.JSON).filter { it.frequent }
        return all.sortedBy { entry ->
            val index = DEFAULT_ORDER.indexOf(entry.packageName)
            if (index >= 0) index else Int.MAX_VALUE
        }
    }

    fun isDefaultApp(packageName: String): Boolean = packageName in DEFAULT_ORDER

    fun load(): MutableList<TargetApp> {
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        if (saved.isNullOrBlank()) {
            val list = defaultApps().toMutableList()
            save(list)
            return list
        }
        val list = RulesCodec.decode(saved)
        val defaultPkgs = defaultApps().map { it.packageName }.toHashSet()
        // 老版本会把所有内置模板合并进列表，这里只保留默认应用与用户手动添加的
        val beforePrune = list.size
        list.removeAll { it.packageName !in defaultPkgs && !it.addedByUser }
        // 内置默认清单里删掉了某个应用（如网易邮箱）：过滤结果要写回磁盘，
        // 否则 provider / system_server / hook 侧读到的仍是旧配置（还以为它还在接管）
        val prunedBuiltIn = list.size != beforePrune
        // 内置默认项补全，避免版本升级后缺项
        val known = list.map { it.packageName }.toHashSet()
        val defaults = defaultApps()
        defaults.forEach { if (known.add(it.packageName)) list.add(it) }
        // 默认应用按固定顺序排在最前，其余保持添加顺序
        val order = defaults.map { it.packageName }
        list.sortWith(
            compareBy { entry ->
                val index = order.indexOf(entry.packageName)
                if (index >= 0) index else Int.MAX_VALUE
            },
        )
        migrateBuiltInRules(list)
        if (prunedBuiltIn) save(list)
        return list
    }

    /**
     * 内置规则升级：把内置应用（非用户手动添加的）的规则与白名单刷新到最新默认值，
     * 保留用户自己的开关、每次询问设置与列表顺序。改了 DefaultRules 就提升 RULES_VERSION。
     */
    private fun migrateBuiltInRules(list: MutableList<TargetApp>) {
        if (sp.getInt(KEY_RULES_VERSION, 1) >= RULES_VERSION) return
        val defaults = defaultApps().associateBy { it.packageName }
        for (i in list.indices) {
            val app = list[i]
            if (app.addedByUser) continue
            val def = defaults[app.packageName] ?: continue
            // 白名单取并集：内置新增（如 wecity.qq.com、vip.qq.com）能补上，
            // 用户自己加过的域名也不会在升级时被冲掉。
            val mergedWhite = (def.whiteUrls + app.whiteUrls.filter { it !in def.whiteUrls })
                .toMutableList()
            // 规则也走并集：内置新增的（如折叠群聊 caller）要进来，用户自己加的也不能被冲掉。
            // 判重键用 scope|activityName —— extrasKey / enabled 是这条规则的属性，
            // 若参与判重，用户关掉某条内置规则后升级会被当成新规则重新加回来。
            // 同键时内置为准（用内置版覆盖用户改过的 extrasKey），这是升级的预期行为。
            val mergedRules = (def.rules + app.rules.filter { usr ->
                def.rules.none { it.scope.equals(usr.scope, true) && it.activityName.equals(usr.activityName, true) }
            }).toMutableList()
            list[i] = app.copy(
                rules = mergedRules,
                whiteUrls = mergedWhite,
            )
        }
        // 手势样式统一切到新版网格：老用户若存了 classic，这次升级只覆盖 style，
        // 经典那套左右点击/长按动作仍留在配置里，用户随时能再切回经典。
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        val gridGestures = RulesCodec.gesturesOf(saved).copy(style = CapsuleStyle.GRID)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            configJson(list, loadDispatch(), gridGestures),
        ).commit()
        sp.edit().putInt(KEY_RULES_VERSION, RULES_VERSION).commit()
        justMigrated = true
        android.util.Log.i("ExLinkNoBrowser", "built-in rules migrated to v$RULES_VERSION")
    }

    fun templateFor(packageName: String): TargetApp? =
        RulesCodec.decode(DefaultRules.JSON).firstOrNull { it.packageName == packageName }

    fun save(list: List<TargetApp>) {
        // 同步写：规则很小，apply() 的异步落盘在进程被立刻回收时会丢。
        // 必须把链接去向一并写回，否则每次改宿主规则都会把用户配的去向清空。
        sp.edit().putString(Constants.PREFS_KEY_RULES, configJson(list, loadDispatch())).commit()
    }

    /**
     * 组装完整配置。复制直达的两个设置也要原样带回，
     * 否则改一次规则就把浏览器设置重置成默认值。
     */
    private fun configJson(
        apps: List<TargetApp>,
        dispatch: List<DispatchRule>,
        gestureOverride: GestureConfig? = null,
    ): String {
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        return RulesCodec.encode(
            apps,
            UiPrefs.logging(app),
            dispatch,
            RulesCodec.fixBrowserOf(saved),
            RulesCodec.browserPkgOf(saved),
            RulesCodec.rulesEnabledOf(saved),
            RulesCodec.rootBoostOf(saved),
            RulesCodec.copyBlocklistOf(saved),
            RulesCodec.smallWindowModeOf(saved).value,
            gestureOverride ?: RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
        )
    }

    /** 复制直达：把官方气泡点击的浏览器换成系统默认/指定浏览器。 */
    fun loadFixBrowser(): Boolean =
        RulesCodec.fixBrowserOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    /** 复制直达指定的浏览器，空串表示跟随系统默认。 */
    fun loadBrowserPkg(): String =
        RulesCodec.browserPkgOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    fun saveBrowserFix(fix: Boolean, pkg: String) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                fix,
                pkg,
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                RulesCodec.smallWindowModeOf(saved).value,
                RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
    }

    /** 小窗打开的范围，默认「点击与复制」。 */
    fun loadSmallWindowMode(): SmallWindowMode =
        RulesCodec.smallWindowModeOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    /** 用 Custom Tabs 打开交给浏览器的链接，默认关闭。 */
    fun loadCustomTabs(): Boolean =
        RulesCodec.customTabsOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    fun saveCustomTabs(enabled: Boolean) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                RulesCodec.smallWindowModeOf(saved).value,
                RulesCodec.gesturesOf(saved),
                LangPrefs.loadEffective(app).key,
                RulesCodec.clickAllowlistOf(saved),
                enabled,
            ),
        ).commit()
    }

    /** 胶囊手势，缺省是老手势（左长按仍是系统默认浏览器）。 */
    fun loadGestures(): GestureConfig =
        RulesCodec.gesturesOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    fun saveGestures(config: GestureConfig) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                RulesCodec.smallWindowModeOf(saved).value,
                config,
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
    }

    fun saveSmallWindowMode(mode: SmallWindowMode) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                mode.value,
                RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
    }

    /** 全部规则总开关：关掉后所有分发规则都不生效，配置原样保留。 */
    fun loadRulesEnabled(): Boolean =
        RulesCodec.rulesEnabledOf(sp.getString(Constants.PREFS_KEY_RULES, null))

    fun saveRulesEnabled(enabled: Boolean) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                enabled,
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                RulesCodec.smallWindowModeOf(saved).value,
                RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
    }

    /** 点击跳转白名单：这些「应用 + 规则」下次点击直接跳，不再弹胶囊。 */
    fun loadClickAllowlist(): MutableList<ClickAllowEntry> =
        RulesCodec.clickAllowlistOf(sp.getString(Constants.PREFS_KEY_RULES, null)).toMutableList()

    /**
     * 记住一条规则：记的是「这个应用里的这条规则」。
     *
     * 同一个 (pkg, ruleKey) 只留一条，重复记住等于刷新规则名快照。
     * 只改白名单，别的设置原样带回（见 configJson 的注释）。
     */
    fun addClickAllow(pkg: String, rule: DispatchRule, action: String): Boolean {
        if (pkg.isBlank() || rule.target.isBlank()) return false
        val key = RuleMerge.dispatchKey(rule)
        val next = loadClickAllowlist().filterNot { it.pkg == pkg && it.ruleKey == key } +
            ClickAllowEntry(
                pkg = pkg,
                ruleKey = key,
                ruleName = rule.name.ifBlank { rule.target },
                target = rule.target,
                at = System.currentTimeMillis(),
                action = action,
            )
        saveClickAllowlist(next)
        return true
    }

    fun removeClickAllow(pkg: String, ruleKey: String) {
        saveClickAllowlist(loadClickAllowlist().filterNot { it.pkg == pkg && it.ruleKey == ruleKey })
    }

    fun saveClickAllowlist(entries: List<ClickAllowEntry>) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        // 同一个 (pkg, ruleKey) 只留一条，顺序只求稳定
        val clean = entries.distinctBy { it.pkg + "\u0000" + it.ruleKey }
            .sortedWith(compareBy({ it.pkg }, { it.ruleName }))
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                RulesCodec.copyBlocklistOf(saved),
                RulesCodec.smallWindowModeOf(saved).value,
                RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            clean,
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
        // 白名单只改这项设置也必须下发：hook 跑在宿主进程里读的是框架远程配置，
        // 只写本地 prefs 的话签名不变，注入侧永远不会重新加载 —— 表现就是
        // 「白名单里有这条，下次点链接照样弹菜单」。
        //
        // 这条写入路径是宿主通过 provider 打进来的，模块进程可能刚被拉起、
        // 框架 service 还没连上，这时直接 publish 会静默回落成 root 文件通道
        // （远程配置里仍是旧的，注入侧读远程优先，等于没发）。所以连不上就等。
        if (ScopeManager.available()) {
            runCatching { ScopeManager.publishConfig(exportJson(load())) }
        } else {
            publishWhenConnected()
        }
    }

    /** 框架 service 还没连上时在后台等一会儿再下发，避免白名单写了却传不到宿主。 */
    private fun publishWhenConnected() {
        if (publishPending) return
        publishPending = true
        Thread {
            try {
                repeat(20) {
                    if (ScopeManager.available()) {
                        runCatching { ScopeManager.publishConfig(exportJson(load())) }
                        return@Thread
                    }
                    Thread.sleep(300)
                }
            } catch (_: InterruptedException) {
                // 进程要退出了，下一次写入还会再来一遍
            } finally {
                publishPending = false
            }
        }.apply {
            isDaemon = true
            name = "nxb-publish-click-allow"
        }.start()
    }

    /**
     * 复制直达黑名单：列表内的应用复制内容不弹气泡、不发通知。
     *
     * 空表 = 不限制（老配置没有这个字段，读出来就是空表，行为与加功能之前一致）。
     * 判定发生在 App 进程，改完立刻生效，不需要重启被接管的宿主。
     */
    fun loadCopyBlocklist(): MutableList<CopyBlockEntry> =
        RulesCodec.copyBlocklistOf(sp.getString(Constants.PREFS_KEY_RULES, null)).toMutableList()

    fun saveCopyBlocklist(entries: List<CopyBlockEntry>) {
        val apps = load()
        val saved = sp.getString(Constants.PREFS_KEY_RULES, null)
        sp.edit().putString(
            Constants.PREFS_KEY_RULES,
            RulesCodec.encode(
                apps,
                UiPrefs.logging(app),
                loadDispatch(),
                RulesCodec.fixBrowserOf(saved),
                RulesCodec.browserPkgOf(saved),
                RulesCodec.rulesEnabledOf(saved),
                RulesCodec.rootBoostOf(saved),
                // 同一个包只留一条（label 以最后一次写入的为准），顺序只求稳定
                entries.distinctBy { it.pkg }.sortedBy { it.pkg },
                RulesCodec.smallWindowModeOf(saved).value,
                RulesCodec.gesturesOf(saved),
            LangPrefs.loadEffective(app).key,
            RulesCodec.clickAllowlistOf(saved),
            RulesCodec.customTabsOf(saved),
            ),
        ).commit()
    }

    /** 链接去向规则；配置里没有这一段时是空表（等于全部走浏览器）。 */
    fun loadDispatch(): MutableList<DispatchRule> =
        RulesCodec.decodeDispatch(sp.getString(Constants.PREFS_KEY_RULES, null))

    /** 只改链接去向，宿主应用那一半配置原样保留。 */
    // ---------- 应用卸载 / 安装时自动开关「链接去向规则」 ----------

    private val autoSp = app.getSharedPreferences("nxb_auto_disabled", Context.MODE_PRIVATE)

    /**
     * 因目标应用未安装而被「自动关闭」的规则业务键集合。
     *
     * 单独存，不写进 [Constants.PREFS_KEY_RULES]：那是用户配置、会被备份/导入整包替换，
     * 而这个集合只是运行期的派生状态。用它区分「系统自动关的」和「用户手动关的」——
     * 只有前者才允许在应用装回来时自动打开。
     */
    private fun autoDisabled(): MutableSet<String> =
        autoSp.getStringSet(KEY_AUTO_DISABLED, emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun writeAutoDisabled(keys: Set<String>) {
        autoSp.edit().putStringSet(KEY_AUTO_DISABLED, keys).apply()
    }

    /** 用户手动切换了某条规则：清掉它的自动关闭标记，之后应用重装不再替他打开。 */
    fun clearAutoDisabled(key: String) {
        val cur = autoDisabled()
        if (key in cur) {
            cur.remove(key)
            writeAutoDisabled(cur)
        }
    }

    /**
     * 判断包是否「已安装」，包括被禁用（enabled=0）的包。
     *
     * [RuleInstaller.isInstalled] 用 getApplicationInfo，对「已安装但被禁用」的包会抛
     * NameNotFoundException → 误判成没装。用户装回应用后如果又禁用了它（不少第三方
     * 主题/冻结工具会这么干），reconcile 就会以为没装、不把规则打开。
     * getPackageInfo 对禁用包照常返回，用它判「装没装」才对。
     */
    private fun isPackagePresent(context: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    /**
     * 按当前安装状态全量校正「链接去向规则」的开关。
     *
     * HyperOS 不把 PACKAGE_ADDED/REMOVED 广播派发给第三方 App（静态/动态都实测收不到），
     * 所以无法在装卸那一刻联动。改为主动校正：App 启动、规则页进入时各跑一次。
     *
     * 用「自动关闭集合」区分系统关的与用户手动关的：
     * - target 没装 且 规则开着 → 关掉 + 记入集合（系统关的）
     * - target 已装 且 规则关着 且 集合里有 → 打开 + 清标记（系统之前关的，装回来了）
     * - target 已装 且 规则关着 且 集合里没有 → 用户手动关的，不动
     * - 集合里的孤立 key（规则已删）→ 清掉
     */
    @Synchronized
    fun reconcileAutoDisabled(): Boolean {
        val auto = autoDisabled()
        val rules = loadDispatch()
        var changed = false
        val keysInRules = HashSet<String>()
        rules.forEach { rule ->
            val key = rule.identityKey()
            keysInRules.add(key)
            val installed = isPackagePresent(app, rule.target)
            if (!installed && rule.enabled) {
                rule.enabled = false
                auto.add(key)
                changed = true
            } else if (installed && !rule.enabled && key in auto) {
                rule.enabled = true
                auto.remove(key)
                changed = true
            }
        }
        // 清掉规则已删的孤立标记
        val orphan = auto.filter { it !in keysInRules }.toSet()
        if (orphan.isNotEmpty()) {
            auto.removeAll(orphan)
            changed = true
        }
        if (!changed) return false
        writeAutoDisabled(auto)
        saveDispatch(rules)
        runCatching { ScopeManager.publishConfig(exportJson(load())) }
        return true
    }

    fun saveDispatch(rules: List<DispatchRule>) {
        val apps = load()
        sp.edit().putString(Constants.PREFS_KEY_RULES, configJson(apps, rules)).commit()
    }

    fun exportJson(list: List<TargetApp>): String = configJson(list, loadDispatch())

    /**
     * 用当前所有设置重拼一份配置并写回 prefs。
     *
     * 给「改了不在配置里、但会写进配置的项」之后调用，典型是界面语言（存在 nxb_lang）：
     * 只存那份偏好不会进到 [Constants.PREFS_KEY_RULES]，磁盘上的配置就还停在旧语言。
     */
    fun syncConfig() {
        sp.edit().putString(Constants.PREFS_KEY_RULES, configJson(load(), loadDispatch())).commit()
    }

    /** 只导出勾选的子集：接管应用与直达规则各带一部分，结构仍是备份恢复认的那份。 */
    fun exportJson(apps: List<TargetApp>, dispatch: List<DispatchRule>): String =
        configJson(apps, dispatch)

    fun importJson(text: String): MutableList<TargetApp>? {
        val list = RulesCodec.decode(text)
        return if (list.isEmpty()) null else list
    }

    fun resetToDefault(): MutableList<TargetApp> {
        val list = defaultApps().toMutableList()
        save(list)
        return list
    }

    // ---------- 用户模板：删除应用时保留其规则，重新添加时自动恢复 ----------

    private val templateSp = app.getSharedPreferences("nxb_user_templates", Context.MODE_PRIVATE)

    /** 记住用户自定义过规则的应用（含规则/白名单），供"从列表删除"后重新添加时恢复。 */
    fun saveUserTemplate(app: TargetApp) {
        runCatching {
            templateSp.edit().putString(app.packageName, app.toJson().toString()).apply()
        }
    }

    fun userTemplate(packageName: String): TargetApp? {
        val raw = templateSp.getString(packageName, null) ?: return null
        return runCatching { TargetApp.fromJson(org.json.JSONObject(raw)) }.getOrNull()
    }

    /**
     * 立即备份：写全量配置快照（规则 + 全部分发规则 + 各开关 + 主题 / 通知 / 界面偏好）。
     *
     * 5.0.5 之前这里只写 [exportJson]，丢掉了所有设置项；现在统一走 [FullBackup]。
     */
    fun backup(): File {
        backupDir.mkdirs()
        val file = File(backupDir, FullBackup.fileName())
        file.writeText(FullBackup.encode(app))
        // 只保留最近 MAX_BACKUPS 份，旧的自动删掉，避免无限堆积
        backups().drop(MAX_BACKUPS).forEach { runCatching { it.delete() } }
        return file
    }

    /**
     * 恢复完全量快照后调用：把「内置规则版本」钉成当前值。
     *
     * 不这么做的话，从旧备份恢复（rulesVersion 落后）后进程一重启就会触发内置规则升级，
     * 把用户刚恢复的规则又刷回默认 —— 表现为「恢复完还是默认规则」。
     */
    fun pinRulesVersion() {
        sp.edit().putInt(KEY_RULES_VERSION, RULES_VERSION).commit()
    }

    /** 删除单份备份（选择页长按用）。 */
    fun deleteBackup(file: File): Boolean = runCatching { file.delete() }.getOrDefault(false)

    /** 备份文件列表，按修改时间从新到旧（供恢复时自选时间点）。 */
    fun backups(): List<File> =
        backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun latestBackup(): File? =
        backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.maxByOrNull { it.lastModified() }

    companion object {
        /**
         * 后台补发配置的排他标记。
         *
         * 放 companion 是因为宿主每次经 provider 打进来都是一个新的 [RuleStore] 实例，
         * 实例字段挡不住重复起线程。
         */
        @Volatile
        private var publishPending = false

        /** 备份保留份数上限（每份约 20 KB，10 份也就 200 KB，给连点留点余量）。 */
        const val MAX_BACKUPS = 10

        /** 内置规则版本：改动 DefaultRules 后加一，老用户下次启动会自动刷新内置规则。 */
        private const val RULES_VERSION = 34

        /** 导入后「新增」徽标保留多久：30 分钟，过时自动从列表上消失。 */
        const val IMPORT_MARK_TTL_MS = 30 * 60 * 1000L

        private const val MAX_IMPORT_MARKS = 200
        private const val KEY_IMPORT_MARKS = "import_marks"
        private const val KEY_RULES_VERSION = "rulesVersion"
        private const val KEY_AUTO_DISABLED = "auto_disabled_dispatch"
    }

    fun backupCount(): Int =
        backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.size ?: 0

    // ---------- 导入后的「新增」标记：列表上打徽标，30 分钟后自动消失 ----------

    /**
     * 读当前仍有效的新增标记：规则业务键 → 失效时刻。
     *
     * 过期项在这里顺手清掉，不在界面上做时间判断——列表每帧算一遍时间会很脏，
     * 而且清理时机也需要一个「确定的写入口」。
     */
    fun loadImportMarks(): Map<String, Long> {
        val raw = sp.getString(KEY_IMPORT_MARKS, null) ?: return emptyMap()
        val now = System.currentTimeMillis()
        val alive = LinkedHashMap<String, Long>()
        var dirty = false
        runCatching {
            val obj = JSONObject(raw)
            for (key in obj.keys()) {
                val at = obj.optLong(key, 0L)
                if (at > now) alive[key] = at else dirty = true
            }
        }.onFailure { dirty = true }
        if (dirty) writeImportMarks(alive)
        return alive
    }

    /** 记下这次导入真正新增的规则，30 分钟内它们会在列表里带「新增」徽标。 */
    fun markImported(rules: List<DispatchRule>) {
        if (rules.isEmpty()) return
        val alive = loadImportMarks().toMutableMap()
        val at = System.currentTimeMillis() + IMPORT_MARK_TTL_MS
        rules.forEach { alive[RuleMerge.dispatchKey(it)] = at }
        // 正常点一次导入不会有多少条；万一被反复触发，按失效时间留最近的 200 条，别把 prefs 撑大
        val trimmed = if (alive.size > MAX_IMPORT_MARKS) {
            alive.entries
                .sortedByDescending { it.value }
                .take(MAX_IMPORT_MARKS)
                .associate { it.key to it.value }
        } else {
            alive
        }
        writeImportMarks(trimmed)
    }

    private fun writeImportMarks(marks: Map<String, Long>) {
        if (marks.isEmpty()) {
            sp.edit().remove(KEY_IMPORT_MARKS).apply()
            return
        }
        val obj = JSONObject()
        marks.forEach { (key, at) -> obj.put(key, at) }
        sp.edit().putString(KEY_IMPORT_MARKS, obj.toString()).apply()
    }
}
