package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.RuleMerge
import io.github.sol01st.nobrowser.core.RulesCodec
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全量配置快照。
 *
 * 5.0.5 之前备份里只有「应用规则 + 链接去向」两段 JSON，设置页上那些开关
 * （点击时询问、规则总开关、气泡、通知、主题、日志级别）全不在里面，
 * 重装后恢复出来是半份配置。这里改成把四个 SharedPreferences 文件整体打包：
 *
 *  - `nxb_config`          规则 + 分发规则 + 各开关 + 气泡/选择框位置
 *  - `nxb_ui`              界面偏好 + 通知设置
 *  - `nxb_theme`           深色模式
 *  - `nxb_user_templates`  用户改过的应用规则模板
 *
 * 每个值都带类型标记（`{"t":"s","v":"..."}`），恢复时按原类型写回；
 * 恢复是「先 clear 再写」，保证结果就是备份那一刻的状态。
 *
 * 旧格式文件（只有 `apps` 数组）仍然走 [RulesCodec] 那条老路，由调用方判断。
 */
object FullBackup {

    private const val KIND = "exlink-full-backup"

    /** 快照格式版本。加字段时加一，读旧文件时忽略缺失部分即可。 */
    const val SCHEMA = 4

    /** 参与备份的偏好文件；顺序固定，便于比对。 */
    private const val PREF_CONFIG = "nxb_config"
    private const val PREF_UI = "nxb_ui"
    private const val PREF_THEME = "nxb_theme"
    private const val PREF_TEMPLATES = "nxb_user_templates"
    private const val KEY_BUBBLE_OFFSET = Constants.PREFS_KEY_BUBBLE_OFFSET

    private val FILES = listOf(PREF_CONFIG, PREF_UI, PREF_THEME, PREF_TEMPLATES)

    /**
     * 备份/恢复时跳过的键。
     *
     * `clip_channel_at` 是系统剪贴板通道（A 通道）的心跳时间戳，属运行时状态：
     * 恢复一个旧值会让 App 侧误判「A 通道已装」而不装兜底 hook，复制气泡直接哑掉。
     */
    private val SKIP_KEYS = setOf("clip_channel_at", "chooser_pos")

    /** 恢复出来的配置。 */
    class Snapshot(
        val time: Long,
        val version: String,
        val prefs: Map<String, Map<String, Any>>,
    ) {
        /** 参与恢复的键总数，用于提示。 */
        val entryCount: Int get() = prefs.values.sumOf { it.size }
    }

    // ---------- 编码 ----------

    fun encode(context: Context): String {
        val root = JSONObject()
        root.put("kind", KIND)
        root.put("schema", SCHEMA)
        root.put("time", System.currentTimeMillis())
        root.put("version", BuildConfig.VERSION_NAME)
        root.put("versionCode", BuildConfig.VERSION_CODE)
        val prefs = JSONObject()
        FILES.forEach { name ->
            val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
            val obj = JSONObject()
            all.forEach { (key, value) ->
                if (key !in SKIP_KEYS) obj.put(key, encodeValue(value))
            }
            prefs.put(name, obj)
        }
        root.put("prefs", prefs)
        return root.toString()
    }

    private fun encodeValue(value: Any?): JSONObject = JSONObject().apply {
        when (value) {
            is String -> {
                put("t", "s")
                put("v", value)
            }
            is Boolean -> {
                put("t", "b")
                put("v", value)
            }
            is Int -> {
                put("t", "i")
                put("v", value)
            }
            is Long -> {
                put("t", "l")
                put("v", value)
            }
            is Float -> {
                put("t", "f")
                put("v", value.toDouble())
            }
            is Set<*> -> {
                put("t", "ss")
                put("v", JSONArray(value.map { it.toString() }))
            }
            else -> {
                put("t", "s")
                put("v", value?.toString() ?: "")
            }
        }
    }

    // ---------- 解码 ----------

    /** 判断一个文件是不是本模块的全量快照（旧格式返回 false）。 */
    fun isFull(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return runCatching { JSONObject(text).optString("kind") == KIND }.getOrDefault(false)
    }

    fun decode(text: String): Snapshot? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (root.optString("kind") != KIND) return null
        val obj = root.optJSONObject("prefs") ?: return null
        val result = LinkedHashMap<String, Map<String, Any>>()
        FILES.forEach fileLoop@{ name ->
            val file = obj.optJSONObject(name) ?: return@fileLoop
            val values = LinkedHashMap<String, Any>()
            file.keys().forEach keyLoop@{ key ->
                if (key in SKIP_KEYS) return@keyLoop
                val item = file.optJSONObject(key) ?: return@keyLoop
                decodeValue(item)?.let { values[key] = it }
            }
            result[name] = values
        }
        if (result.isEmpty()) return null
        return Snapshot(root.optLong("time", 0L), root.optString("version", ""), result)
    }

    private fun decodeValue(item: JSONObject): Any? = when (item.optString("t", "s")) {
        "b" -> item.optBoolean("v", false)
        "i" -> item.optInt("v", 0)
        "l" -> item.optLong("v", 0L)
        "f" -> item.optDouble("v", 0.0).toFloat()
        "ss" -> {
            val arr = item.optJSONArray("v") ?: JSONArray()
            (0 until arr.length()).map { arr.optString(it) }.toSet()
        }
        else -> item.optString("v", "")
    }

    // ---------- 恢复 ----------

    /**
     * 把快照写回偏好。先 `clear()` 再写，语义就是「回到备份那一刻」。
     *
     * 写完后还必须让 Xposed 侧看到新规则：调用方负责再走一次
     * `ScopeManager.publishConfig(...)`，并且把内置规则版本钉成当前值。
     */
    fun restore(context: Context, snap: Snapshot) {
        snap.prefs.forEach { (file, values) -> writePrefs(context, file, values) }
    }

    /**
     * 按分组恢复：只把勾选的那几块写回去，没勾的保持本机现状。
     *
     * 规则数据集中在一个 `rules_json` 字符串里（应用列表 / 链接去向 / 各开关都在这一个 JSON），
     * 所以不能用「整文件覆盖」的做法分块；这里改成从两边的 JSON 里各取所需，
     * 再用 [RulesCodec.encode] 重新组装一份，保证字段不会漏。
     */
    fun restoreGroups(context: Context, snap: Snapshot, groups: Set<RestoreGroup>) {
        if (groups.containsAll(RestoreGroup.ALL)) {
            restore(context, snap)
            return
        }
        if (groups.isEmpty()) return

        val snapConfig = snap.prefs[PREF_CONFIG] ?: emptyMap()

        // 界面组先写：里面的日志开关会参与下面 rules_json 的组装
        if (RestoreGroup.UI in groups) {
            listOf(PREF_UI, PREF_THEME, PREF_TEMPLATES).forEach { name ->
                snap.prefs[name]?.let { writePrefs(context, name, it) }
            }
        }

        val configSp = context.getSharedPreferences(PREF_CONFIG, Context.MODE_PRIVATE)
        val currentRules = configSp.getString(Constants.PREFS_KEY_RULES, null)
        val snapRules = snapConfig[Constants.PREFS_KEY_RULES] as? String

        val apps = if (RestoreGroup.APPS in groups) {
            RulesCodec.decode(snapRules)
        } else {
            RulesCodec.decode(currentRules)
        }
        val dispatch = if (RestoreGroup.DISPATCH in groups) {
            // 只新增不覆盖：备份里的直达规则并进本机，本机已有的（同目标 + 同匹配）原样保留；
            // 名字撞车的由 RuleMerge 自动补 ①②③，两条都留得住。
            // 整包「全部恢复」不走这里——那条路语义就是回到备份那一刻，仍然整体覆盖。
            RuleMerge.mergeDispatch(
                RulesCodec.decodeDispatch(currentRules),
                RulesCodec.decodeDispatch(snapRules),
                appendOnly = true,
            ).list
        } else {
            RulesCodec.decodeDispatch(currentRules)
        }
        val switchSource = if (RestoreGroup.SWITCHES in groups) snapRules else currentRules
        val json = RulesCodec.encode(
            apps,
            UiPrefs.logging(context),
            dispatch,
            RulesCodec.fixBrowserOf(switchSource),
            RulesCodec.browserPkgOf(switchSource),
            RulesCodec.rulesEnabledOf(switchSource),
            RulesCodec.rootBoostOf(switchSource),
            RulesCodec.copyBlocklistOf(switchSource),
            RulesCodec.smallWindowModeOf(switchSource).value,
            RulesCodec.gesturesOf(switchSource),
            // 语言不跟着备份走：界面语言存在 nxb_lang（不在备份范围内），
            // 跟着备份恢复会让界面语言和下发给宿主的语言对不上。
            // 下发的是「实际生效」的语言，不是用户选的那一档：
            // 宿主进程拿到 system 自己没法用，必须是具体的 zh / en。
            LangPrefs.loadEffective(context).key,
            // 白名单跟「行为开关」一起走：它和「点击链接先询问」是配套的
            RulesCodec.clickAllowlistOf(switchSource),
            // Custom Tabs 开关跟「行为开关」一起走，理由同白名单
            RulesCodec.customTabsOf(switchSource),
        )
        val editor = configSp.edit().putString(Constants.PREFS_KEY_RULES, json)
        if (RestoreGroup.UI in groups) {
            // 偏移键留在 nxb_config 里，但它属于「界面」而不是规则
            (snapConfig[KEY_BUBBLE_OFFSET] as? String)?.let { editor.putString(KEY_BUBBLE_OFFSET, it) }
        }
        editor.commit()
    }

    private fun writePrefs(context: Context, file: String, values: Map<String, Any>) {
        val sp = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        val editor = sp.edit().clear()
        values.forEach valueLoop@{ (key, value) ->
            if (key in SKIP_KEYS) return@valueLoop
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.map { it.toString() }.toSet())
            }
        }
        editor.commit()
    }

    // ---------- 文件名 ----------

    /**
     * `backup_20261128_153012_4821.json`：本地和云端用同一个名字，便于对照。
     *
     * 结尾这 4 位随机数是为了防止「同一秒内连点两次」写到同一个文件上互相覆盖
     * —— 覆盖本身不致命，但会让上一次的内容无声消失。
     */
    fun fileName(now: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val salt = (1000..9999).random()
        return "backup_${stamp}_$salt.json"
    }

    /**
     * 从文件名解析时间戳，兼容旧的 `rules_` / `exlink_` 前缀和结尾的随机后缀；解析失败返回 0。
     *
     * 时间戳固定 15 位（`yyyyMMdd_HHmmss`），直接截前 15 位就能忽略后面的 `_4821`。
     */
    fun timeOf(name: String): Long {
        val stamp = name.substringAfterLast('/')
            .removeSuffix(".json")
            .removePrefix("backup_")
            .removePrefix("rules_")
            .removePrefix("exlink_")
            .take(15)
        return runCatching {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(stamp)?.time
        }.getOrNull() ?: 0L
    }
}
