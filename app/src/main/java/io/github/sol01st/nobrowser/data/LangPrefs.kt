package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * 界面语言。只有中英两档，默认简体中文。
 *
 * 不走系统语言：本模块的用户绝大多数是中文用户，跟随系统时英文 ROM 会突然变英文，
 * 反而要来回找设置。这里做成显式选项，默认中文。
 */
enum class AppLang(val key: String) {
    ZH("zh"),
    EN("en"),
}

object LangPrefs {

    private const val NAME = "nxb_lang"
    private const val KEY = "lang"

    fun load(context: Context): AppLang {
        val raw = context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(KEY, null)
        return AppLang.entries.firstOrNull { it.key == raw } ?: AppLang.ZH
    }

    fun save(context: Context, lang: AppLang) {
        // 用 commit() 同步落盘：切完语言进程被立刻回收时 apply() 的异步写会丢
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY, lang.key).commit()
    }
}
