package io.github.sol01st.nobrowser.data

import android.content.Context
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * 界面语言选项。
 *
 * 四档：跟随系统 / 简体中文 / 繁體中文 / English。默认跟随系统。
 *
 * [key] 是写进偏好与远程配置的稳定值；
 * 跟随系统这一档下发给宿主进程时会被解析成具体的 zh / zh-TW / en，
 * 宿主那边永远拿到确定的语言，不用自己判断系统语言。
 */
enum class AppLang(val key: String) {
    /** 跟随系统语言：系统是中文就中文，是繁体就繁体，是英文就英文。 */
    SYSTEM("system"),
    /** 简体中文（大陆习惯用词）。 */
    ZH("zh"),
    /** 繁體中文（保留简体原词，只转换字形）。 */
    ZH_TW("zh-TW"),
    EN("en"),
    ;

    /** 这一档是不是「跟随系统」。 */
    val isSystem: Boolean get() = this == SYSTEM

    companion object {
        /**
         * 把「用户选的那一档」解析成实际生效的语言。
         *
         * 跟随系统时看系统 locale：英文（含 en-US 这类变体）算英文；
         * 中文里带 TW / HK / MO 地区码的算繁体，其余一律简体——
         * 本模块只做了中英繁三套文案，其它语言落到中文比落到空白好。
         */
        fun resolve(pref: AppLang, systemLocales: List<Locale>): AppLang {
            if (!pref.isSystem) return pref
            val locales = systemLocales.ifEmpty { listOf(Locale.getDefault()) }
            if (locales.any { it.language.equals("en", ignoreCase = true) }) {
                return EN
            }
            val traditional = locales.any {
                it.language.equals("zh", ignoreCase = true) &&
                    (
                        setOf("TW", "HK", "MO").contains(it.country.uppercase()) ||
                            it.script.equals("Hant", ignoreCase = true)
                        )
            }
            return if (traditional) ZH_TW else ZH
        }

        /** 按当前系统语言解析跟随系统这一档。 */
        fun resolveSystem(): AppLang = resolve(SYSTEM, LangPrefs.defaultSystemLocales())

        /** 解析下发给宿主进程的语言串；不认识的一律当简体。 */
        fun ofKey(key: String?): AppLang = when (key) {
            "en" -> EN
            "zh-TW", "zh_TW", "zh-Hant", "hant" -> ZH_TW
            "system" -> resolveSystem()
            else -> ZH
        }
    }
}

object LangPrefs {

    private const val NAME = "nxb_lang"
    private const val KEY = "lang"

    /** 读用户选的那一档（可能是 SYSTEM）。 */
    fun load(context: Context): AppLang {
        val raw = context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(KEY, null)
        return AppLang.entries.firstOrNull { it.key == raw } ?: AppLang.SYSTEM
    }

    /** 读实际生效的语言：跟随系统时按系统 locale 解析。 */
    fun loadEffective(context: Context): AppLang =
        AppLang.resolve(load(context), systemLocales(context))

    /** 存用户选的那一档。 */
    fun save(context: Context, lang: AppLang) {
        // 用 commit() 同步落盘：切完语言进程被立刻回收时 apply() 的异步写会丢
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY, lang.key).commit()
    }

    /** 系统语言列表（进程级默认值，不依赖 Context）。 */
    fun defaultSystemLocales(): List<Locale> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val list = LocaleList.getDefault()
            if (list.isEmpty) listOf(Locale.getDefault())
            else (0 until list.size()).map { list[it] }
        } else {
            @Suppress("DEPRECATION")
            listOf(Locale.getDefault())
        }

    /** 当前系统的语言列表（Configuration 的 locale 列表）。 */
    fun systemLocales(context: Context): List<Locale> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val locales = context.resources.configuration.locales
            if (locales.isEmpty) listOf(Locale.getDefault())
            else (0 until locales.size()).map { locales[it] }
        } else {
            @Suppress("DEPRECATION")
            listOf(context.resources.configuration.locale ?: Locale.getDefault())
        }
}
