package io.github.sol01st.nobrowser.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 单条拦截规则。
 *
 * activityName 支持 * / ? 通配，extrasKey 支持 ExDat（intent.data）与 ExAuto（受限自动嗅探）。
 *
 * scope 决定这条规则匹配谁：
 * - SCOPE_CALLER：匹配**发起方** Activity，是「入口白名单」。只有登记过的入口发起的跳转才参与判定，
 *   没登记的（扫一扫、钱包账单、服务栏、小程序…）默认放行，不需要写排除名单。
 * - SCOPE_TARGET：匹配**目标** Activity，用于「打开网页的容器」这一层的兜底/限制。
 */
data class LinkRule(
    var activityName: String,
    var extrasKey: String,
    /** 单条规则开关：关掉后这条规则不参与匹配。 */
    var enabled: Boolean = true,
    /** 匹配对象：caller（发起方入口）/ target（目标容器），旧配置缺省为 target。 */
    var scope: String = SCOPE_TARGET,
) {
    fun matches(activity: String): Boolean = globMatch(activityName, activity)

    fun isCaller(): Boolean = scope.equals(SCOPE_CALLER, ignoreCase = true)

    fun isTarget(): Boolean = !isCaller()

    private fun globMatch(pattern: String, text: String): Boolean {
        if (pattern.isEmpty()) return false
        val sb = StringBuilder()
        for (c in pattern) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> if (c.isLetterOrDigit() || c == '.' || c == '_' || c == '$') sb.append(c) else sb.append('\\').append(c)
            }
        }
        return runCatching {
            Regex("^" + sb + "$", RegexOption.IGNORE_CASE).matches(text)
        }.getOrDefault(pattern.equals(text, ignoreCase = true))
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("activityName", activityName)
        put("extrasKey", extrasKey)
        put("enabled", enabled)
        put("scope", scope)
    }

    companion object {
        const val SCOPE_CALLER = "caller"
        const val SCOPE_TARGET = "target"
    }
}

data class TargetApp(
    var appName: String,
    var packageName: String,
    val rules: MutableList<LinkRule> = mutableListOf(),
    val whiteUrls: MutableList<String> = mutableListOf(),
    var enabled: Boolean = true,
    var builtIn: Boolean = true,
    /** 用户通过 + 号手动添加的应用。 */
    var addedByUser: Boolean = false,
    /** 被关掉的白名单条目（字符串本身不变，便于旧数据兼容）。 */
    val disabledWhiteUrls: MutableSet<String> = mutableSetOf(),
    /** 常用应用，列表中优先显示。 */
    var frequent: Boolean = false,
    /** 点击该应用里的链接时先弹胶囊询问；关掉后命中分发规则就直接跳转。 */
    var askEachTime: Boolean = true,
    /** 未命中任何「链接去向」规则时直接交给浏览器打开（不弹菜单）。默认关。 */
    var directWhenNoMatch: Boolean = false,
) {
    /** 入口白名单（scope=caller）。 */
    fun callerRules(): List<LinkRule> = rules.filter { it.enabled && it.isCaller() }

    /** 目标容器限制（scope=target）。 */
    fun targetRules(): List<LinkRule> = rules.filter { it.enabled && it.isTarget() }

    fun toJson(): JSONObject = JSONObject().apply {
        put("appName", appName)
        put("packageName", packageName)
        put("isUse", enabled)
        put("isUserBuild", !builtIn)
        put("addedByUser", addedByUser)
        put("frequent", frequent)
        put("askEachTime", askEachTime)
        put("directWhenNoMatch", directWhenNoMatch)
        put("rules", JSONArray().apply { rules.forEach { put(it.toJson()) } })
        put("whiteUrl", JSONArray().apply { whiteUrls.forEach { put(it) } })
        put("whiteUrlDisabled", JSONArray().apply { disabledWhiteUrls.forEach { put(it) } })
    }

    companion object {
        fun fromJson(o: JSONObject): TargetApp {
            val rules = mutableListOf<LinkRule>()
            o.optJSONArray("rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i) ?: continue
                    rules.add(
                        LinkRule(
                            activityName = r.optString("activityName"),
                            extrasKey = r.optString("extrasKey"),
                            enabled = r.optBoolean("enabled", true),
                            // 旧配置没有 scope，按历史上的「目标匹配」解释，保证升级不改变行为
                            scope = r.optString("scope").takeIf { it.isNotBlank() } ?: LinkRule.SCOPE_TARGET,
                        ),
                    )
                }
            }
            val white = mutableListOf<String>()
            o.optJSONArray("whiteUrl")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { white.add(it) }
            }
            val whiteDisabled = mutableSetOf<String>()
            o.optJSONArray("whiteUrlDisabled")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { whiteDisabled.add(it) }
            }
            val pkg = o.optString("packageName")
            return TargetApp(
                appName = o.optString("appName", pkg),
                packageName = pkg,
                rules = rules,
                whiteUrls = white,
                disabledWhiteUrls = whiteDisabled,
                enabled = o.optBoolean("isUse", true),
                builtIn = !o.optBoolean("isUserBuild", false),
                addedByUser = o.optBoolean("addedByUser", false),
                frequent = o.optBoolean("frequent", false),
                askEachTime = o.optBoolean("askEachTime", true),
                directWhenNoMatch = o.optBoolean("directWhenNoMatch", false),
            )
        }
    }
}

/**
 * 分发规则：一条链接该交给谁、怎么交。
 *
 * 与 [TargetApp] 的分工：
 * - `TargetApp` 管「宿主应用里哪些跳转要被拦」，按应用配置；
 * - `DispatchRule` 管「拦下来的链接最终去哪儿」，全局生效，与来源应用无关。
 *
 * 规则表默认为空。空表时所有链接仍交给系统浏览器，行为与本功能上线前完全一致。
 */
data class DispatchRule(
    /** 显示名，留空时界面上用目标应用名。 */
    var name: String = "",
    /** 匹配内容，含义由 [matchMode] 决定。 */
    var match: String = "",
    /** 匹配方式，见 MATCH_* 常量。 */
    var matchMode: String = MATCH_HOST,
    /** 目标应用包名。 */
    var target: String = "",
    /** 交给目标应用的方式，见 OPEN_* 常量。 */
    var action: String = OPEN_VIEW,
    /** action=view 时可指定入口 Activity，留空由系统解析。 */
    var activity: String = "",
    /** action=scheme 时的链接模板，支持 {url} {scheme} {host} {path} {query} {1} {2}。 */
    var scheme: String = "",
    /** 改写模板，留空表示不改写。变量同上。 */
    var template: String = "",
    /** 正则提取，留空表示取整条链接。 */
    var extract: String = "",
    /** 先跟随 302 展开短链接，再参与匹配。 */
    var resolve302: Boolean = false,
    /** 展开后按新链接再匹配一次（只判断一次，防循环）。 */
    var redistribute: Boolean = false,
    /** 触发来源，见 FROM_* 常量。 */
    var source: String = FROM_BOTH,
    var enabled: Boolean = true,
    /**
     * 锁定位置：整理、导入插序这类自动排序不动它，它停在当前这一格。
     *
     * 列表顺序就是匹配优先级，所以锁位置等于锁优先级（比如把「星海助手」钉在最前）。
     * 手动拖动照样能动；放下后的新位置就是新的锁定点。
     * 老配置里没有这个字段，缺省 false。
     */
    var pinned: Boolean = false,
    /** 从复制气泡跳转时，启动目标前清空系统剪贴板。缺省关闭，兼容旧规则。 */
    var clearClipboardBeforeJump: Boolean = false,
) {
    /**
     * 规则的完整身份键：用于需要逐条区分的场景（选择、拖动、自动关闭标记）。
     *
     * 不能用 RuleMerge.dispatchKey（只有 target|matchMode|match）：同一应用同一域名的
     * 多条规则（如「喜马拉雅」与「喜马拉雅·专辑」）dispatchKey 相同，会被当成一条，
     * 导致自动关闭标记只记一份、装回时只恢复其中一条。这里把 name/action/scheme 等
     * 一并算进来，和 UI 的 ruleKey 保持一致。
     */
    fun identityKey(): String =
        target + "|" + match + "|" + name + "|" + action + "|" + scheme + "|" + template + "|" + activity

    /**
     * 序列化。[compact] = true 时只写与默认值不同的字段，专供「导出为文本」。
     *
     * 缺失字段在 [fromJson] 里一律回落到默认值，所以精简后的 JSON 读回来完全等价；
     * 老版本同样按缺省处理，不会因为少了几个键就丢规则。
     */
    fun toJson(compact: Boolean = false): JSONObject = JSONObject().apply {
        fun keep(needed: Boolean, key: String, value: Any) {
            if (!compact || needed) put(key, value)
        }
        keep(name.isNotBlank(), "name", name)
        keep(match.isNotBlank(), "match", match)
        keep(matchMode != MATCH_HOST, "matchMode", matchMode)
        keep(target.isNotBlank(), "target", target)
        keep(action != OPEN_VIEW, "action", action)
        keep(activity.isNotBlank(), "activity", activity)
        keep(scheme.isNotBlank(), "scheme", scheme)
        keep(template.isNotBlank(), "template", template)
        keep(extract.isNotBlank(), "extract", extract)
        keep(resolve302, "resolve302", resolve302)
        keep(redistribute, "redistribute", redistribute)
        keep(source != FROM_BOTH, "source", source)
        keep(!enabled, "enabled", enabled)
        keep(pinned, "pinned", pinned)
        keep(clearClipboardBeforeJump, "clearClipboardBeforeJump", clearClipboardBeforeJump)
    }

    companion object {
        /** 网址包含：配 `qq.com` 连带 `wx.qq.com` 一起算命中。 */
        const val MATCH_HOST = "host"

        /** 整条链接完全一致。 */
        const val MATCH_EXACT = "exact"

        /** 正则表达式。 */
        const val MATCH_REGEX = "regex"

        /**
         * 文本匹配：直接对整段剪贴板文本做正则。
         *
         * 地址、口令这类内容本身没有「链接」，域名匹配无从下手；
         * 用它配合 scheme 模板（androidamap://keywordNavi?keyword={text_enc}）就能把一段地址交给高德。
         */
        const val MATCH_TEXT = "text"

        /**
         * 关键词匹配：只看整段复制内容里有没有这个词，不管里面有没有链接。
         *
         * [MATCH_TEXT] 遇到带链接的口令会主动让路（防止「标题 + 短链」被文字规则抢走），
         * 但有些场景恰恰只能靠原文里的品牌词分流：抖省省和抖音的分享短链都是
         * v.douyin.com，链接本身看不出区别，只有文案里的 App 名能区分。
         *
         * 列表顺序即优先级，关键词规则一般排在具体域名规则后面，前面没人接手时才兜底。
         */
        const val MATCH_KEYWORD = "keyword"

        /** 用目标应用直接打开这条链接。 */
        const val OPEN_VIEW = "view"

        /** 把链接分享给目标应用（解析、下载类工具走这条）。 */
        const val OPEN_SEND = "send"

        /** 按自定义链接模板打开目标应用。 */
        const val OPEN_SCHEME = "scheme"

        /** 只把链接放进剪贴板并打开目标应用，由用户自己粘贴。 */
        const val OPEN_COPY = "copy"

        /** 点击链接触发。 */
        const val FROM_CLICK = "click"

        /** 复制内容触发。 */
        const val FROM_COPY = "copy"

        /** 两种来源都算。 */
        const val FROM_BOTH = "both"

        /**
         * 读一条规则，同时把旧的「重写模板」归一进 Scheme 模板。
         *
         * 以前模板有两个字段：Scheme 模板（scheme）和重写模板（template），
         * 写法一模一样、优先级还不同，界面上很容易填错。现在只保留 Scheme 模板，
         * 老规则里带着 template 的（百度网盘那种 action=view + bdnetdisk://…）
         * 在读入时就搬进 scheme 并把动作改成 scheme，否则界面上没有地方能编辑它。
         */
        fun fromJson(o: JSONObject): DispatchRule {
            var scheme = o.optString("scheme").trim()
            var action = o.optString("action").takeIf { it.isNotBlank() } ?: OPEN_VIEW
            val legacyTemplate = o.optString("template").trim()
            if (scheme.isBlank() && legacyTemplate.isNotBlank()) {
                scheme = legacyTemplate
                if (action == OPEN_VIEW) action = OPEN_SCHEME
            }
            return DispatchRule(
                name = o.optString("name"),
                match = o.optString("match"),
                matchMode = o.optString("matchMode").takeIf { it.isNotBlank() } ?: MATCH_HOST,
                target = o.optString("target"),
                action = action,
                activity = o.optString("activity"),
                scheme = scheme,
                template = "",
                // 正则、模板这类手输字段一律去首尾空白：粘贴时多带一个空格或换行，
                // 正则就再也匹配不上，模板里的 {1} 会静默变成空串，最后表现成
                // 「规则明明写了、却按原链接打开」这种最难查的故障。
                extract = o.optString("extract").trim(),
                resolve302 = o.optBoolean("resolve302", false),
                redistribute = o.optBoolean("redistribute", false),
                source = o.optString("source").takeIf { it.isNotBlank() } ?: FROM_BOTH,
                enabled = o.optBoolean("enabled", true),
                pinned = o.optBoolean("pinned", false),
                clearClipboardBeforeJump = o.optBoolean("clearClipboardBeforeJump", false),
            )
        }
    }
}

/**
 * 复制直达黑名单的一条记录。
 *
 * 存的是包名 + 保存那一刻的应用名：[label] 唯一的用途是应用被卸载后还能显示
 * 「微信」而不是「com.tencent.mm」。应用还在时界面优先用实时读到的名字，
 * 这里存的值只当兜底，所以它过期了也不会显示错。
 */
data class CopyBlockEntry(val pkg: String, val label: String = "") {

    fun toJson(): JSONObject = JSONObject().apply {
        put("pkg", pkg)
        if (label.isNotBlank()) put("label", label)
    }

    companion object {
        fun fromJson(raw: Any?): CopyBlockEntry? = when (raw) {
            // 旧格式（纯包名数组）：升级前的配置就是这么存的
            is String -> raw.trim().takeIf { it.isNotBlank() }?.let { CopyBlockEntry(it) }
            is JSONObject -> raw.optString("pkg", "").trim().takeIf { it.isNotBlank() }?.let {
                CopyBlockEntry(it, raw.optString("label", ""))
            }
            else -> null
        }
    }
}

/**
 * 点击跳转白名单：命中的「应用 + 规则」下次直接跳转，不再弹胶囊。
 *
 * 分应用分规则——同一条直达规则在别的应用里照样弹胶囊。跨应用共享等于把
 * 那些应用的「点击链接先询问」一起废掉，那些应用里的其它链接就没有兜底了。
 *
 * [ruleKey] 用 [RuleMerge.dispatchKey]（target + matchMode + 归一化 match）：
 * 规则改名不影响；改了目标或匹配条件就自动失效，下次点击重新询问（条目留在
 * 列表里标成「规则已变更」）。
 */
data class ClickAllowEntry(
    /** 宿主应用包名：条目只在它里面生效。 */
    val pkg: String,
    /** 规则身份，见 [RuleMerge.dispatchKey]。 */
    val ruleKey: String,
    /** 保存那一刻的规则名快照：规则被删掉后列表里还能看出是哪一条。 */
    val ruleName: String = "",
    /** 目标应用包名：列表里显示它的图标与名字。 */
    val target: String = "",
    val at: Long = 0L,
    /**
     * 记住的打开方式，取值见 [ACTION_RULE] / [ACTION_INSIDE]。
     *
     * 只记两种：跳目标应用、应用内打开。复制、分享、其他浏览器不记——那三个动作
     * 看一眼就知道结果，没有「下次别再问我」的必要；记下来反而会让白名单里全是
     * 一次性动作，还得手动清。旧条目没有这个字段，缺省按「跳目标应用」解释。
     */
    val action: String = ACTION_RULE,
) {

    /** 记住的是「应用内打开」：不跳出去，等于放行这次加载。 */
    val inside: Boolean get() = action == ACTION_INSIDE

    fun toJson(): JSONObject = JSONObject().apply {
        put("pkg", pkg)
        put("ruleKey", ruleKey)
        if (ruleName.isNotBlank()) put("ruleName", ruleName)
        put("target", target)
        put("at", at)
        if (action != ACTION_RULE) put("action", action)
    }

    companion object {
        const val ACTION_RULE = "rule"
        const val ACTION_INSIDE = "inside"

        /** 从 [GestureAction] 映射：只有 RULE / INSIDE 可记，其余返回 null。 */
        fun actionOf(g: GestureAction?): String? = when (g) {
            GestureAction.RULE -> ACTION_RULE
            GestureAction.INSIDE -> ACTION_INSIDE
            else -> null
        }

        fun fromJson(raw: Any?): ClickAllowEntry? {
            val o = raw as? JSONObject ?: return null
            val pkg = o.optString("pkg", "").trim()
            val key = o.optString("ruleKey", "").trim()
            if (pkg.isBlank() || key.isBlank()) return null
            return ClickAllowEntry(
                pkg = pkg,
                ruleKey = key,
                ruleName = o.optString("ruleName", ""),
                target = o.optString("target", ""),
                at = o.optLong("at", 0L),
                // 只认这两个值，别的（老数据、手改坏了）一律当「跳目标应用」
                action = o.optString("action", ACTION_RULE).takeIf { it == ACTION_INSIDE } ?: ACTION_RULE,
            )
        }
    }
}

/**
 * 「使用小窗打开」的范围。
 *
 * 用户可选四种：保持全屏、仅点击接管、仅复制气泡、两者都开。
 */
enum class SmallWindowMode(val value: String, val title: String) {
    OFF("off", "保持全屏"),
    CLICK("click", "仅点击"),
    COPY("copy", "仅复制"),
    BOTH("both", "点击与复制");

    /** 点击接管（宿主内点链接跳外）用小窗。 */
    val forClick: Boolean get() = this == CLICK || this == BOTH

    /** 复制气泡（点气泡跳转）用小窗。 */
    val forCopy: Boolean get() = this == COPY || this == BOTH

    companion object {
        fun from(value: String?): SmallWindowMode = entries.firstOrNull { it.value == value } ?: OFF
    }
}

/**
 * 胶囊四个手势可以选的动作。
 *
 * [value] 是写进配置的稳定字符串，改文案不影响已存的配置；[label] 是设置页里的显示名。
 */
enum class GestureAction(
    val value: String,
    val label: String,
    /** 网格模式那一行的短文案：格子只有 80dp 宽，完整名字放不下。 */
    val shortLabel: String,
) {
    INSIDE("inside", "应用内打开", "应用内"),
    SYSTEM("system", "系统默认浏览器", "系统浏览器"),
    BROWSER_PICK("browser_pick", "其他浏览器打开", "其他"),
    BROWSER_FIXED("browser_fixed", "指定浏览器打开", "指定浏览器"),
    RULE("rule", "直达规则目标", "目标"),
    COPY("copy", "复制链接", "复制"),
    SHARE("share", "分享链接", "分享"),
    NONE("none", "无动作", "无动作");

    /** 能不能被「记住此目标打开方式」记下来。 */
    val memorable: Boolean get() = this == RULE || this == INSIDE;

    companion object {
        /**
         * 已经删掉的动作：旧配置里可能还留着，迁移到语义最近的替代，
         * 免得读到不认识的值直接回落到「应用内打开」（等于这个手势白设了）。
         */
        private val LEGACY = mapOf("app_pick" to SHARE)

        fun from(value: String?): GestureAction? =
            entries.firstOrNull { it.value == value } ?: LEGACY[value]
    }
}

/**
 * 胶囊的外观形态。
 *
 * 两套彼此独立：选哪一套就只显示哪一套的设置，互不影响。
 */
enum class CapsuleStyle(val value: String, val label: String) {
    /** 左右两半的横排胶囊，四个手势各管一个动作。 */
    CLASSIC("classic", "经典胶囊"),

    /** 一排四个方格（图标 + 名字），动作全部可见，没有长按。 */
    GRID("grid", "新版网格"),
    ;

    companion object {
        /**
         * 缺省就是「新版网格」。
         *
         * 升级上来的老配置里没有 style 这个键，会走到这里拿到 GRID——这正是想要的：
         * 新版默认网格。已经存过 `classic` 的不会被覆盖（那是用户主动选的）。
         */
        fun from(value: String?): CapsuleStyle =
            entries.firstOrNull { it.value == value } ?: GRID
    }
}

/**
 * 胶囊手势配置（经典与网格两套）。
 *
 * 经典那四项的缺省值就是 5.1.0 的老手势（左单击=应用内打开、左长按=系统默认浏览器、
 * 右单击=直达规则目标、右长按=复制链接），老配置里没有这个字段时读出来完全一致。
 *
 * [fixedBrowser] 只给 [GestureAction.BROWSER_FIXED] 用；那个浏览器卸载后退回「其他浏览器打开」。
 *
 * [grid] 是网格模式的四个格子，顺序即显示顺序。默认「目标 / 应用内 / 复制 / 其他」。
 * 少于四个时补齐、多于四个时截断（见 [normalizeGrid]），保证布局永远是一排四格。
 */
data class GestureConfig(
    val style: CapsuleStyle = CapsuleStyle.GRID,
    val leftClick: GestureAction = GestureAction.INSIDE,
    val leftLong: GestureAction = GestureAction.SYSTEM,
    val rightClick: GestureAction = GestureAction.RULE,
    val rightLong: GestureAction = GestureAction.COPY,
    val fixedBrowser: String = "",
    val grid: List<GestureAction> = DEFAULT_GRID,
) {

    fun toJson(): JSONObject = JSONObject()
        .put(KEY_STYLE, style.value)
        .put(KEY_LEFT_CLICK, leftClick.value)
        .put(KEY_LEFT_LONG, leftLong.value)
        .put(KEY_RIGHT_CLICK, rightClick.value)
        .put(KEY_RIGHT_LONG, rightLong.value)
        .put(KEY_FIXED_BROWSER, fixedBrowser)
        .put(KEY_GRID, JSONArray().apply { grid.forEach { put(it.value) } })

    companion object {
        const val KEY_STYLE = "style"
        const val KEY_LEFT_CLICK = "leftClick"
        const val KEY_LEFT_LONG = "leftLong"
        const val KEY_RIGHT_CLICK = "rightClick"
        const val KEY_RIGHT_LONG = "rightLong"
        const val KEY_FIXED_BROWSER = "fixedBrowser"
        const val KEY_GRID = "grid"

        /** 网格的默认四格：目标应用 / 应用内 / 复制 / 其他浏览器。 */
        val DEFAULT_GRID: List<GestureAction> = listOf(
            GestureAction.RULE,
            GestureAction.INSIDE,
            GestureAction.COPY,
            GestureAction.BROWSER_PICK,
        )

        /**
         * 网格固定四格。不足补「无动作」，重复的靠后那个降级成「无动作」，多余截断。
         *
         * 「无动作」最多 [MAX_NONE] 个：多出来的（旧配置存的、或者手改坏的）按顺序
         * 换成默认动作里还没用到的那个，保证网格里永远至少有 [MIN_VISIBLE] 格能点。
         * 显示时「无动作」整格不渲染，所以这条同时是「最少两格」的保证。
         */
        fun normalizeGrid(list: List<GestureAction>): List<GestureAction> {
            val out = ArrayList<GestureAction>(GRID_SLOTS)
            list.forEach { action ->
                if (out.size < GRID_SLOTS && action !in out) out.add(action)
            }
            while (out.size < GRID_SLOTS) out.add(GestureAction.NONE)

            var noneCount = out.count { it == GestureAction.NONE }
            if (noneCount > MAX_NONE) {
                for (i in out.indices) {
                    if (noneCount <= MAX_NONE) break
                    if (out[i] != GestureAction.NONE) continue
                    // 先挑默认四格里还没被占用的，都占满了就退回「目标应用」
                    val fill = DEFAULT_GRID.firstOrNull { it !in out } ?: GestureAction.RULE
                    if (fill !in out) {
                        out[i] = fill
                        noneCount--
                    }
                }
            }
            return out
        }

        /** 网格格子数：布局按四格排，不随配置变形。 */
        const val GRID_SLOTS = 4

        /** 允许多少格设成「无动作」。两个＝至少还有两格能点，不至于弹出个空窗。 */
        const val MAX_NONE = 2

        /** 网格最少显示几格（「无动作」不渲染，但也不能只剩一格孤零零）。 */
        const val MIN_VISIBLE = 2

        /** 读一份手势配置：字段缺失或值不认识时逐项回落到默认值。 */
        fun from(json: JSONObject?): GestureConfig {
            if (json == null) return GestureConfig()
            val defaults = GestureConfig()
            val grid = json.optJSONArray(KEY_GRID)?.let { arr ->
                (0 until arr.length()).mapNotNull { GestureAction.from(arr.optString(it)) }
            }
            return GestureConfig(
                style = CapsuleStyle.from(json.optString(KEY_STYLE)),
                leftClick = GestureAction.from(json.optString(KEY_LEFT_CLICK)) ?: defaults.leftClick,
                leftLong = GestureAction.from(json.optString(KEY_LEFT_LONG)) ?: defaults.leftLong,
                rightClick = GestureAction.from(json.optString(KEY_RIGHT_CLICK)) ?: defaults.rightClick,
                rightLong = GestureAction.from(json.optString(KEY_RIGHT_LONG)) ?: defaults.rightLong,
                fixedBrowser = json.optString(KEY_FIXED_BROWSER, "").trim(),
                grid = if (grid.isNullOrEmpty()) defaults.grid else normalizeGrid(grid),
            )
        }
    }
}

object RulesCodec {

    /** 规则文件格式版本，导入时用于兼容性判断。3 起链路规则带 scope。 */
    const val SCHEMA_VERSION = 3

    /** 复制直达：是否把「点官方气泡」的浏览器换成系统默认/用户选择的浏览器。 */
    const val CONFIG_FIX_BROWSER = "fixBrowser"

    /** 复制直达：指定浏览器包名，空串表示跟随系统默认浏览器。 */
    const val CONFIG_BROWSER_PKG = "browserPkg"

    /** 全部规则总开关：关掉后所有分发规则都不生效，配置保留。 */
    const val CONFIG_RULES_ENABLED = "rulesEnabled"

    /** 用 root 的 am start 加速/兜底启动目标应用，默认关闭（不授权 root 也能用）。 */
    const val CONFIG_ROOT_BOOST = "rootBoost"

    /**
     * 复制直达黑名单：列表内的应用复制内容不触发气泡/通知。
     * 空表 = 不限制（老配置没有这个字段就是空表，行为与加功能之前完全一致）。
     */
    const val CONFIG_COPY_BLOCKLIST = "copyBlocklist"

    /**
     * 跳转一律用小窗。开启后点击接管、复制气泡、浏览器兜底都用 HyperOS 系统小窗；
     * 关闭则跟以前一样全屏打外。缺省 true（老配置没这个字段时保持小窗体验）。
     */
    const val CONFIG_SMALL_WINDOW = "smallWindow"

    /** 胶囊四个手势的动作配置；老配置没有这个字段时按 5.1.0 的老手势处理。 */
    const val CONFIG_GESTURES = "gestures"

    /** 界面语言：zh / en。宿主进程读这份来翻译胶囊、提示与日志文案。 */
    const val CONFIG_LANG = "lang"

    /**
     * 点击跳转白名单：这些「应用 + 规则」下次点击直接跳转，不再弹胶囊。
     *
     * 老配置没有这个字段，读出来就是空表，行为与加功能之前完全一致。
     */
    const val CONFIG_CLICK_ALLOW = "clickAllow"

    /**
     * 用 Custom Tabs 打开交给浏览器的链接，默认关闭。
     *
     * 老配置没有这个字段，读出来就是 false，行为与加功能之前完全一致；
     * 浏览器不支持 Custom Tabs 时各出口自动回退普通打开。
     */
    const val CONFIG_CUSTOM_TABS = "customTabs"

    fun encode(
        apps: List<TargetApp>,
        logging: Boolean = true,
        dispatch: List<DispatchRule> = emptyList(),
        fixBrowser: Boolean = true,
        browserPkg: String = "",
        rulesEnabled: Boolean = true,
        rootBoost: Boolean = false,
        copyBlocklist: List<CopyBlockEntry> = emptyList(),
        smallWindow: String = SmallWindowMode.OFF.value,
        gestures: GestureConfig = GestureConfig(),
        lang: String = "zh",
        /**
         * 点击跳转白名单。**故意不给默认值**：漏传会被编译器拦下来。
         *
         * 历史上给设置项加默认值导致过一次静默重置（改一处设置把别的设置清空），
         * 白名单丢了等于用户刚记住的规则悄悄失效，比编译失败难查得多。
         */
        clickAllowlist: List<ClickAllowEntry>,
        /**
         * 用 Custom Tabs 打开。**同样故意不给默认值**，理由同 [clickAllowlist]：
         * 漏传一个调用点，这个开关就会被改别的设置时静默重置，编译器拦下来最便宜。
         */
        customTabs: Boolean,
    ): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("exportedAt", System.currentTimeMillis())
        .put("count", apps.size)
        .put("logging", logging)
        .put("list", JSONArray().apply { apps.forEach { put(it.toJson()) } })
        .put("dispatch", JSONArray().apply { dispatch.forEach { put(it.toJson()) } })
        .put(CONFIG_FIX_BROWSER, fixBrowser)
        .put(CONFIG_BROWSER_PKG, browserPkg)
        .put(CONFIG_RULES_ENABLED, rulesEnabled)
        .put(CONFIG_ROOT_BOOST, rootBoost)
        .put(CONFIG_COPY_BLOCKLIST, JSONArray().apply { copyBlocklist.forEach { put(it.toJson()) } })
        .put(CONFIG_SMALL_WINDOW, smallWindow)
        .put(CONFIG_GESTURES, gestures.toJson())
        .put(CONFIG_LANG, lang)
        .put(CONFIG_CLICK_ALLOW, JSONArray().apply { clickAllowlist.forEach { put(it.toJson()) } })
        .put(CONFIG_CUSTOM_TABS, customTabs)
        .toString()

    /** 界面语言，缺省 zh（老配置没有这个字段时按中文处理）。 */
    fun langOf(json: String?): String {
        if (json.isNullOrBlank()) return "zh"
        return runCatching { JSONObject(json).optString(CONFIG_LANG, "zh") }
            .getOrDefault("zh")
            .ifBlank { "zh" }
    }

    /** 胶囊手势，缺省就是老手势（左长按仍是系统默认浏览器）。 */
    fun gesturesOf(json: String?): GestureConfig {
        if (json.isNullOrBlank()) return GestureConfig()
        return runCatching {
            GestureConfig.from(JSONObject(json).optJSONObject(CONFIG_GESTURES))
        }.getOrDefault(GestureConfig())
    }

    /** 小窗开关，缺省 true。 */
    fun smallWindowOf(json: String?): Boolean = smallWindowModeOf(json) == SmallWindowMode.BOTH

    /**
     * 小窗打开的范围，缺省「点击与复制」。
     *
     * 兼容老配置：这个字段以前是布尔值（true = 全部小窗、false = 全屏），
     * 读到布尔就按 BOTH / OFF 解释，读到字符串就按新枚举。
     */
    fun smallWindowModeOf(json: String?): SmallWindowMode {
        if (json.isNullOrBlank()) return SmallWindowMode.OFF
        return runCatching {
            val root = JSONObject(json)
            if (!root.has(CONFIG_SMALL_WINDOW)) return SmallWindowMode.OFF
            when (val raw = root.opt(CONFIG_SMALL_WINDOW)) {
                is Boolean -> if (raw) SmallWindowMode.BOTH else SmallWindowMode.OFF
                is String -> SmallWindowMode.from(raw)
                else -> SmallWindowMode.OFF
            }
        }.getOrDefault(SmallWindowMode.OFF)
    }

    /** 点击跳转白名单，缺省空表（= 每条命中的链接都要问）。 */
    fun clickAllowlistOf(json: String?): List<ClickAllowEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONObject(json).optJSONArray(CONFIG_CLICK_ALLOW) ?: return emptyList()
            (0 until array.length()).mapNotNull { index -> ClickAllowEntry.fromJson(array.opt(index)) }
        }.getOrDefault(emptyList())
    }

    /** 复制直达黑名单，缺省空表（= 所有应用都触发）。兼容只存包名的旧格式。 */    fun copyBlocklistOf(json: String?): List<CopyBlockEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONObject(json).optJSONArray(CONFIG_COPY_BLOCKLIST) ?: return emptyList()
            (0 until array.length()).mapNotNull { index -> CopyBlockEntry.fromJson(array.opt(index)) }
        }.getOrDefault(emptyList())
    }

    /** 是否用 root 加速启动，缺省 false。 */
    fun rootBoostOf(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        return runCatching { JSONObject(json).optBoolean(CONFIG_ROOT_BOOST, false) }.getOrDefault(false)
    }

    /** 全部规则总开关，缺省 true。 */
    fun rulesEnabledOf(json: String?): Boolean {
        if (json.isNullOrBlank()) return true
        return runCatching {
            JSONObject(json).optBoolean(CONFIG_RULES_ENABLED, true)
        }.getOrDefault(true)
    }

    /** 复制直达的浏览器修复开关，缺省 true（官方气泡本来写死小米浏览器）。 */
    fun fixBrowserOf(json: String?): Boolean {
        if (json.isNullOrBlank()) return true
        return runCatching {
            JSONObject(json).optBoolean(CONFIG_FIX_BROWSER, true)
        }.getOrDefault(true)
    }

    /** 复制直达指定的浏览器，空串表示跟随系统默认。 */
    fun browserPkgOf(json: String?): String {
        if (json.isNullOrBlank()) return ""
        return runCatching {
            JSONObject(json).optString(CONFIG_BROWSER_PKG, "")
        }.getOrDefault("").trim()
    }

    /** 用 Custom Tabs 打开，缺省 false（老配置没有这个字段时普通打开）。 */
    fun customTabsOf(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        return runCatching {
            JSONObject(json).optBoolean(CONFIG_CUSTOM_TABS, false)
        }.getOrDefault(false)
    }

    /** 日志总开关：缺省 true，老配置没有这个字段时继续记录。 */
    fun loggingOf(json: String?): Boolean {
        if (json.isNullOrBlank()) return true
        return runCatching { JSONObject(json).optBoolean("logging", true) }.getOrDefault(true)
    }

    fun decode(json: String?): MutableList<TargetApp> {
        val out = mutableListOf<TargetApp>()
        if (json.isNullOrBlank()) return out
        runCatching {
            val root = runCatching { JSONObject(json) }.getOrNull()
            val arr = root?.optJSONArray("list") ?: JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val app = TargetApp.fromJson(o)
                // 包名为空的条目直接丢弃，避免导入脏数据
                if (app.packageName.isBlank()) continue
                out.add(app)
            }
        }
        return out
    }

    /**
     * 分发规则解码。
     *
     * 与 [decode] 分开解析，是为了让老版本读到新文件时忽略这个字段、不做任何行为改变；
     * 同时空表也安全——没有分发规则时链接一律走系统浏览器。
     */
    fun decodeDispatch(json: String?): MutableList<DispatchRule> {
        val out = mutableListOf<DispatchRule>()
        if (json.isNullOrBlank()) return out
        runCatching {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return@runCatching
            val arr = root.optJSONArray("dispatch") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rule = DispatchRule.fromJson(o)
                // 目标包名为空的条目直接丢弃，避免脏配置在拦截面刷异常
                if (rule.target.isBlank()) continue
                // 非正则模式下换行没有意义：统一成空格，
                // 否则单行的匹配内容输入框只会显示第一行，看着像丢了数据
                if (rule.matchMode != DispatchRule.MATCH_REGEX &&
                    rule.matchMode != DispatchRule.MATCH_TEXT &&
                    rule.matchMode != DispatchRule.MATCH_KEYWORD
                ) {
                    rule.match = rule.match.replace(Regex("[\\r\\n]+"), " ").trim()
                }
                out.add(rule)
            }
        }
        return out
    }

    /**
     * 宽松解析一段规则文本：完整配置、裸数组，或者**单条**规则对象都行。
     *
     * 粘贴导入时用户手上往往只有 `{"name":…,"target":…}` 这么一条，没有 `{"dispatch":[…]}` 外壳；
     * 文件导入则三种形态都可能出现。统一收口在这里，云端导入、粘贴导入、备份恢复都走它。
     */
    fun parseLoose(text: String?): MutableList<DispatchRule> {
        val body = text?.trim()?.removePrefix("\uFEFF")?.trim() ?: return mutableListOf()
        if (body.isEmpty()) return mutableListOf()
        if (body.startsWith("[")) return decodeDispatch("{\"dispatch\":$body}")
        if (!body.startsWith("{")) return mutableListOf()
        val obj = runCatching { JSONObject(body) }.getOrNull() ?: return mutableListOf()
        obj.optJSONArray("dispatch")?.let { return decodeDispatch(body) }
        obj.optJSONArray("rules")?.let { return decodeDispatch("{\"dispatch\":$it}") }
        // 单条规则：有 target 或 match 就当一条，套上外壳再走统一解码
        if (obj.optString("target").isNotBlank() || obj.has("match")) {
            return decodeDispatch("{\"dispatch\":[$body]}")
        }
        return mutableListOf()
    }

    /** 判断导入文件是否来自更新的版本（仅用于提示）。 */
    fun schemaVersionOf(json: String?): Int {
        if (json.isNullOrBlank()) return 0
        return runCatching { JSONObject(json).optInt("schemaVersion", 1) }.getOrDefault(1)
    }
}

object Constants {
    const val EXTRA_GUARD = "nxb_self_forward"

    /**
     * 「这次启动是小窗打开」的标记：ExLink 在交给系统前把 intent 带上它。
     * system_server 侧 FreeformNormalizer 靠它认领这次启动：同包已有小窗就复用
     * （setLaunchTaskId，不再新建 → 治叠窗/拖动条无效），新建的则做 4 秒几何看护
     * （系统避让把 bounds 摆到别处时拉回 SmallWindow 那套系统几何）。
     */
    const val EXTRA_FREEFORM = "exlink_freeform"
    const val KEY_EX_DAT = "ExDat"
    const val KEY_EX_AUTO = "ExAuto"
    const val PREFS_NAME = "nxb_config"
    const val PREFS_KEY_RULES = "rules_json"

    /** 复制直达「我们自己那条气泡」的拖动偏移（像素，形如 "12,-40"）。 */
    const val PREFS_KEY_BUBBLE_OFFSET = "bubble_offset"

    /**
     * 系统剪贴板通道的心跳：system_server 侧 hook 装成功时写入 elapsedRealtime。
     * 应用侧兜底 hook 读它判断要不要装，两条通道互斥。
     */
    const val PREFS_KEY_CHANNEL_AT = "clip_channel_at"

    /** 模块与宿主进程之间的调用通道（复制气泡偏移、剪贴板心跳、配置兜底、浏览器列表…）。 */
    const val CHOOSER_POS_AUTHORITY = "io.github.sol01st.nobrowser.pos"
    const val SELF_PACKAGE = "io.github.sol01st.nobrowser"

    /** 小米澎湃 AI 引擎，「复制直达」气泡的宿主；接管它不需要系统框架作用域。 */
    const val COPY_DIRECT_HOST = "com.xiaomi.aicr"

    /**
     * 我们自己插进气泡队列的那条 cue，在 intentUri 里带的标记。
     * 点击改写只认这个 extra，官方那条一律不动（保持它自己的浏览器语义）。
     */
    const val EXTRA_CD_REDIRECT = "exlink_redirect"

    /** 官方复制直达写死的浏览器包名。 */
    const val XIAOMI_BROWSER = "com.android.browser"

    const val LSPD_DB = "/data/adb/lspd/config/modules_config.db"
}
