package io.github.sol01st.nobrowser.data

import android.content.Context
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * 界面语言选项。
 *
 * 三档：跟随系统 / 中文 / English。默认跟随系统。
 *
 * [key] 是写进偏好与远程配置的稳定值；
 * 跟随系统这一档下发给宿主进程时会被解析成具体的 zh / en，
 * 宿主那边永远拿到确定的语言，不用自己判断系统语言。
 */
enum class AppLang(val key: String) {
    /** 跟随系统语言：系统是中文就中文，是英文就英文。 */
    SYSTEM("system"),
    ZH("zh"),
    EN("en"),
    ;

    /** 这一档是不是「跟随系统」。 */
    val isSystem: Boolean get() = this == SYSTEM

    companion object {
        /**
         * 把「用户选的那一档」解析成实际生效的语言。
         *
         * 跟随系统时看系统 locale：英文（含 en-US 这类变体）算英文，其余一律中文——
         * 本模块只做了中英两套文案，其它语言落到中文比落到空白好。
         */
        fun resolve(pref: AppLang, systemLocales: List<Locale>): AppLang {
            if (!pref.isSystem) return pref
            return if (systemLocales.any { it.language.equals("en", ignoreCase = true) }) {
                EN
            } else {
                ZH
            }
        }

        /** 按当前系统语言解析跟随系统这一档。 */
        fun resolveSystem(): AppLang = resolve(SYSTEM, LangPrefs.defaultSystemLocales())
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
