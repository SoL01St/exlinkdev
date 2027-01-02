package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * 界面类的小偏好（只影响模块 App 自己，不参与 Xposed 侧的规则判定）。
 * 规则相关的东西都在 RuleStore 里，别混进来。
 */
object UiPrefs {

    private const val FILE = "nxb_ui"
    private const val KEY_LOG_AUTO_REFRESH = "log_auto_refresh"
    private const val KEY_LOGGING = "logging_enabled"

    /**
     * 模块日志页是否自动刷新。
     *
     * 恒为 true：日志开关去掉后没有「关闭」这条路径，留着开关只会让页面看着像能停。
     */
    @Suppress("UNUSED_PARAMETER")
    fun autoRefresh(context: Context): Boolean = true

    /** 同步落盘：页面可能马上被销毁，apply() 有丢写风险。 */
    fun setAutoRefresh(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOG_AUTO_REFRESH, value)
            .commit()
    }

    /**
     * 日志总开关：恒为 true。
     *
     * 以前是个开关，默认开。但日志是「出了事才能建的现场」：关掉之后失效规则、异常堆栈、
     * 拦截原因全部消失，用户再想排查就得先想起来自己关过它。配置里的 logging 字段仍然
     * 照常下发布尔值（恒 true），宿主侧的 loggingEnabled 保持恒真。
     */
    @Suppress("UNUSED_PARAMETER")
    fun logging(context: Context): Boolean = true

    /** 兼容旧调用：日志已固定开启，这里什么也不写。 */
    @Suppress("UNUSED_PARAMETER")
    fun setLogging(context: Context, value: Boolean) {
        // 已固定开启
    }

    private const val KEY_HIDE_RECENTS = "hide_recents"
    /**
     * 隐藏后台卡片：让本应用不出现在最近任务里（进程照常跑，只是不在多任务界面露脸）。
     * 只影响模块 App 自己，和规则无关。
     */
    fun hideRecents(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_RECENTS, false)

    fun setHideRecents(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_RECENTS, value)
            .commit()
    }

    private const val KEY_CLICK_ALLOW_COLLAPSED = "click_allow_collapsed"

    /**
     * 点击跳转白名单页里被折叠起来的宿主应用包名。
     *
     * 只影响这个页面的呈现，不进配置文件、不下发给宿主。存「折叠的」而不是「展开的」：
     * 以后新记住一个应用，它默认就是展开的，不用额外写一条记录。
     */
    fun clickAllowCollapsed(context: Context): Set<String> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getStringSet(KEY_CLICK_ALLOW_COLLAPSED, null)?.toSet() ?: emptySet()

    fun setClickAllowCollapsed(context: Context, packages: Set<String>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_CLICK_ALLOW_COLLAPSED, packages)
            .commit()
    }

    private const val KEY_BUBBLE_Y = "bubble_overlay_y"
    /** 气泡上次被拖到的 Y 像素；-1 表示没拖过，用默认位置。 */
    fun bubbleY(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_BUBBLE_Y, -1)

    fun setBubbleY(context: Context, y: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BUBBLE_Y, y)
            .commit()
    }

    private const val KEY_BUBBLE_SHOW_SECONDS = "bubble_show_seconds"
    /**
     * 复制气泡自动消失时间（秒）。范围 2~10，默认 5。
     * 气泡服务跑在主进程，直接读这个文件即可生效，改完不用重启服务。
     */
    fun bubbleShowSeconds(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_BUBBLE_SHOW_SECONDS, 5).coerceIn(2, 10)

    fun setBubbleShowSeconds(context: Context, seconds: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BUBBLE_SHOW_SECONDS, seconds.coerceIn(2, 10))
            .commit()
    }

    private const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"

    /**
     * 自动检查更新：默认开。
     *
     * 关着的时候只有用户手动点「检查更新」才会联网查版本号；
     * 开着之后模块 App 每次启动都会在后台查一次，发现新版本时：
     *   - 首页顶部出现提示卡（主要手段，系统通知可能被用户关掉）
     *   - 同时发一条通知作为补充
     *
     * 只影响模块 App 自己，不参与 Xposed 侧的规则判定。
     *
     * 注意：改这里的默认值**不会**改写已经存进 prefs 的旧值 ——
     * 装过老版本的用户本地存着 false 还是 false。想让所有人统一变成开，
     * 得单独做一次「老版本迁移」。
     */
    fun autoCheckUpdate(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CHECK_UPDATE, true)

    fun setAutoCheckUpdate(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CHECK_UPDATE, value)
            .commit()
    }

    private const val KEY_UPDATE_IGNORED = "update_ignored_version"

    /**
     * 用户关掉「发现新版本」提示时记住的版本号。
     *
     * 记版本号而不是一个布尔开关：以后出了更新版本（5.1.3 ≠ 5.1.2）提示会重新出现，
     * 不用用户再去手动开一次。
     */
    fun updateIgnoredVersion(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_UPDATE_IGNORED, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun setUpdateIgnoredVersion(context: Context, version: String?) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .apply {
                if (version.isNullOrBlank()) remove(KEY_UPDATE_IGNORED)
                else putString(KEY_UPDATE_IGNORED, version)
            }
            .commit()
    }

    private const val KEY_APPS_ORDER = "apps_order"

    /**
     * 应用页的自定义顺序（包名列表）。
     *
     * 空表示「没手动排过」：那时按默认规则排（已接管 → 未开启接管 → 未安装，组内按名称）。
     * 一旦在排序模式里拖过，就以这里为准；新出现的应用追加在末尾。
     */
    fun appsOrder(context: Context): List<String> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_APPS_ORDER, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    fun setAppsOrder(context: Context, order: List<String>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APPS_ORDER, order.filter { it.isNotBlank() }.joinToString("\n"))
            .commit()
    }

    /** 恢复默认排序：清掉手动顺序。 */
    fun clearAppsOrder(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_APPS_ORDER)
            .commit()
    }

    private const val KEY_SORT_PRECISION = "dispatch_sort_precision"
    private const val KEY_SORT_ENABLED = "dispatch_sort_enabled"
    private const val KEY_SORT_NAME = "dispatch_sort_name"

    /**
     * 规则页「整理」用的排序维度。
     *
     * 记下来不只是为了弹窗回显：新增规则要按同一套顺序插到它该在的位置，
     * 否则整理成拼音序之后再加一条，它又跑到第一行去了。
     *
     * 默认只开「按名称」：列表天然是整齐的拼音序，新加的规则也自动落到
     * 拼音对应的位置，不需要用户先手动整理一次。
     */
    fun dispatchSort(context: Context): DispatchSort {
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return DispatchSort(
            precision = sp.getBoolean(KEY_SORT_PRECISION, false),
            enabled = sp.getBoolean(KEY_SORT_ENABLED, false),
            name = sp.getBoolean(KEY_SORT_NAME, true),
        )
    }

    fun setDispatchSort(context: Context, sort: DispatchSort) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SORT_PRECISION, sort.precision)
            .putBoolean(KEY_SORT_ENABLED, sort.enabled)
            .putBoolean(KEY_SORT_NAME, sort.name)
            .commit()
    }
}

/** 规则页整理用过的排序维度，见 [UiPrefs.dispatchSort]。 */
data class DispatchSort(
    val precision: Boolean,
    val enabled: Boolean,
    val name: Boolean,
) {
    /** 一个维度都没有时无法比较，新增规则只能插在最前面。 */
    val empty: Boolean get() = !precision && !enabled && !name
}
