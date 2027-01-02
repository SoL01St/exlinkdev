package io.github.sol01st.nobrowser.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Browser

/**
 * 「用 Custom Tabs 打开」的唯一构造入口。
 *
 * Custom Tabs 不是另一个浏览器，而是递给同一个浏览器的一种 Intent：
 * 带上 [EXTRA_SESSION] 等 extras，支持的浏览器就收起地址栏、随滚动隐藏顶栏，
 * 返回时回到发起方；不支持的浏览器收到也只是普通打开一个网页，不会崩。
 *
 * 为什么不引 `androidx.browser`：这里只需要构造 Intent，不用它的
 * session / 预热 / 回调那一套。为了几个公开常量多一个依赖不划算，
 * 常量值与 AndroidX Browser 的 `CustomTabsIntent` 公开定义一致
 * （它们本来就是「给浏览器实现看的」公开协议）。
 *
 * 三条原则：
 *  1. **拿不到支持证据就回退**。[intent] 返回 null，调用方走原来的
 *     `ACTION_VIEW`，行为与开这个开关之前一致。判据是官方的：
 *     目标浏览器声明了 [ACTION_CUSTOM_TABS_SERVICE]。
 *  2. **指定浏览器优先**。调用方给了包名（胶囊里选的、指定浏览器手势、
 *     复制直达的浏览器）就只交给它，避免「设了夸克却弹去 Chrome」；
 *     它不支持 Custom Tabs 就回退普通打开，而不是换一个浏览器。
 *  3. **必须带防重复标记**。[Constants.EXTRA_GUARD] 免得我们自己发出去的
 *     Intent 再被 hook 拦一遍。
 *
 * 启动方式（要不要 `FLAG_ACTIVITY_NEW_TASK`、走不走小窗）不在这里决定：
 * 那是各出口自己的事，见 HookEngine.openExternal 等调用点。
 */
object CustomTabs {

    /** Custom Tabs 的 service action，浏览器声明支持时注册的就是它。 */
    private const val ACTION_CUSTOM_TABS_SERVICE =
        "android.support.customtabs.action.CustomTabsService"

    /**
     * 会话标记。浏览器靠「Intent 里有没有这个 extra」判断是不是 Custom Tab；
     * 没有绑定 service 时值是 null，但 key 本身必须在
     * （AndroidX 的 Builder 无 session 时也是这样写的）。
     */
    private const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"

    /** 顶栏显示页面标题（1 = SHOW_PAGE_TITLE），不然只显示域名。 */
    private const val EXTRA_TITLE_VISIBILITY =
        "android.support.customtabs.extra.TITLE_VISIBILITY"

    /** 随滚动隐藏顶栏。 */
    private const val EXTRA_ENABLE_URLBAR_HIDING =
        "android.support.customtabs.extra.ENABLE_URLBAR_HIDING"

    /** 菜单里带默认分享项，和普通浏览器打开时能分享保持一致。 */
    private const val EXTRA_DEFAULT_SHARE_MENU_ITEM =
        "android.support.customtabs.extra.SHARE_MENU_ITEM"

    /**
     * 构造「用 Custom Tabs 打开 [url]」的 Intent；不可用时返回 null。
     *
     * [browserPkg] 非空时只交给这个浏览器；为空时按系统默认浏览器解析，
     * 解析不出包名但机器上有浏览器声明支持时不固定包名、交给系统挑
     * （挑到不支持的也只是普通打开，不会出错）。
     */
    fun intent(context: Context, url: String, browserPkg: String? = null): Intent? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        // Custom Tabs 只处理 http(s)；其它 scheme 交回普通路径，别在这里改语义。
        if (uri.scheme != "http" && uri.scheme != "https") return null

        val target = resolveBrowser(context, url, browserPkg)
        if (!isSupported(context, target)) return null

        return Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            if (target != null) setPackage(target)
            // SESSION 的值是 binder（无 session 时为 null），必须走 Bundle.putBinder，
            // putExtra(String, IBinder) 没有这个重载，写成 Parcelable 会被浏览器忽略。
            putExtras(Bundle().apply { putBinder(EXTRA_SESSION, null) })
            putExtra(EXTRA_TITLE_VISIBILITY, 1)
            putExtra(EXTRA_ENABLE_URLBAR_HIDING, true)
            putExtra(EXTRA_DEFAULT_SHARE_MENU_ITEM, true)
            putExtra(Constants.EXTRA_GUARD, true)
            // 来源应用：浏览器据此决定「返回应用」的呈现。宿主进程里 context
            // 就是宿主应用；模块自己进程里是 ExLink 本身，同样如实写。
            putExtra(Browser.EXTRA_APPLICATION_ID, context.packageName)
            @Suppress("DEPRECATION")
            putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://${context.packageName}"))
        }
    }

    /**
     * 目标浏览器是不是声明了 Custom Tabs 支持。
     *
     * [pkg] 为空表示「只要有任意浏览器声明支持就算可用」；
     * 非空时必须是这个包自己声明。
     *
     * 注意宿主进程里查 service 受宿主 `<queries>` 限制，可能查不到
     * （模块进程有 QUERY_ALL_PACKAGES，不受影响）。查不到就回退普通打开，
     * 最坏是这个开关在某个宿主里不生效，不会把链接弄丢。
     */
    private fun isSupported(context: Context, pkg: String?): Boolean {
        val services = runCatching {
            context.packageManager.queryIntentServices(
                Intent(ACTION_CUSTOM_TABS_SERVICE),
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
        }.getOrDefault(emptyList())
        if (services.isEmpty()) return false
        if (pkg.isNullOrBlank()) return true
        return services.any { it.serviceInfo?.packageName == pkg }
    }

    /**
     * 真正要承接的浏览器：调用方指定的优先，其次系统默认。
     *
     * 指定的浏览器没装时当作没指定，免得 setPackage 一个不存在的包
     * 导致 ActivityNotFoundException——用户看到的就是点了没反应。
     */
    private fun resolveBrowser(context: Context, url: String, browserPkg: String?): String? {
        val preferred = browserPkg?.trim().orEmpty()
        if (preferred.isNotEmpty() &&
            preferred != Constants.SELF_PACKAGE &&
            runCatching { context.packageManager.getPackageInfo(preferred, 0) }.isSuccess
        ) {
            return preferred
        }
        return BrowserResolver.resolve(context, url)
            ?.takeIf { it != Constants.SELF_PACKAGE }
    }
}
