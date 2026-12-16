package io.github.sol01st.nobrowser.data.notice

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import io.github.sol01st.nobrowser.core.Str
import io.github.sol01st.nobrowser.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小米超级岛的参数构造。
 *
 * 全部走 `miui.focus.*` 这一组 extras，不需要任何权限；能不能真的显示成卡片，
 * 取决于小米那边的白名单（见设置页的说明）。
 *
 * 这套结构是按系统 `miui.focus.*` extras 协议实测出来的，不是猜的：
 *  - Bundle 侧：`miui.focus.version=2`、`miui.focus.type=1`、
 *    `miui.focus.actions`（里面是 `miui.focus.action_jump_0` → Notification.Action）、
 *    `miui.focus.pics`（`pic_app_icon` / `pic_arrow_right` 两张图）。
 *  - JSON 侧：`protocol=3`，写进 `miui.focus.param` 和 `miui.focus.param_v2`，
 *    两个值完全一样。
 *
 * 大卡右侧那个按钮不是图片，是系统按 JSON 里的 `actions` 渲染出来的：
 * 一个按钮时字段名是 `actions`（数组，但只放 1 个），多于一个才是 `textButton`。
 * 只塞图片（我们改版前就是这么干的）系统不会画按钮，只把那枚图贴上去。
 *
 * 布局按系统渲染要求：图标 + 文字都塞在 `bigIslandArea.imageTextInfoLeft`，
 * 右侧图片走 `bigIslandArea.picInfo`。两行文字里 `frontTitle` 是小字（上行）、
 * `title` 是大字（下行）。
 */
object IslandNotice {

    private const val KEY_APP_ICON = "miui.focus.pic_app_icon"
    private const val KEY_ARROW = "miui.focus.pic_arrow_right"
    private const val KEY_ACTION = "miui.focus.action_jump_0"

    /** 右侧按钮上的字。 */
    private val ACTION_TITLE: String get() = Str.t("前往")

    /**
     * @param appName 大卡上行的小字，直接用应用名
     * @param body 大卡下行的大字，形如「前往夸克网盘查看内容」
     * @param taskId 每条链接一个，写进 notifyId，避免被当成上一条的更新
     */
    fun extras(
        ctx: Context,
        appName: String,
        body: String,
        appIcon: Bitmap?,
        glow: Boolean,
        taskId: String,
        timeoutSec: Int,
        contentIntent: PendingIntent?,
    ): Bundle {
        val icon = appIcon?.let { Icon.createWithBitmap(it) }
            ?: Icon.createWithResource(ctx, R.drawable.ic_notice_link)
        val arrow = Icon.createWithResource(ctx, R.drawable.ic_notice_arrow)

        val bundle = Bundle()
        bundle.putInt("miui.focus.version", 2)
        bundle.putInt("miui.focus.type", 1)

        // 按钮的点击目标：系统按 JSON 里的 action 名到这个 Bundle 里找 PendingIntent
        if (contentIntent != null) {
            val action = Notification.Action.Builder(arrow, ACTION_TITLE, contentIntent).build()
            val actions = Bundle()
            actions.putParcelable(KEY_ACTION, action)
            bundle.putBundle("miui.focus.actions", actions)
        }

        val pics = Bundle()
        pics.putParcelable(KEY_APP_ICON, icon)
        pics.putParcelable(KEY_ARROW, arrow)
        bundle.putBundle("miui.focus.pics", pics)

        val json = json(appName, body, glow, taskId, timeoutSec).toString()
        bundle.putString("miui.focus.param", json)
        bundle.putString("miui.focus.param_v2", json)
        return bundle
    }

    private fun json(
        appName: String,
        body: String,
        glow: Boolean,
        taskId: String,
        timeoutSec: Int,
    ): JSONObject {
        val island = JSONObject()
            .put("islandProperty", 1)
            .put("islandPriority", 2)
            .put("islandOrder", false)
            .put("dismissIsland", false)
            .put("maxSize", false)
            .put("needCloseAnimation", true)
        // 不设 islandTimeout / timeout：这两个会让系统在大卡底部画一条倒计时条，
        // 就是那条划不掉的短横条。通知本身仍然靠 setTimeoutAfter 到时收回。

        val left = JSONObject()
            .put("type", 1)
            .put("picInfo", pic(KEY_APP_ICON))
        island.put(
            "bigIslandArea",
            JSONObject()
                .put("imageTextInfoLeft", left)
                .put(
                    "imageTextInfoRight",
                    JSONObject()
                        .put("type", 3)
                        .put(
                            "textInfo",
                            JSONObject()
                                .put("title", appName)
                                .put("useHighLight", false),
                        ),
                ),
        )
        island.put(
            "smallIslandArea",
            JSONObject().put(
                "picInfo",
                pic(KEY_APP_ICON).put("autoplay", false).put("number", 0),
            ),
        )
        island.put("shareData", JSONObject().put("title", appName))

        val param = JSONObject()
            .put("protocol", 3)
            .put("business", "code")
            .put("updatable", true)
            .put("ticker", appName)
            .put("enableFloat", true)
            .put("isShowNotification", true)
            .put("islandFirstFloat", true)
            .put("tickerPic", KEY_APP_ICON)
            .put("param_island", island)
        if (glow) param.put("outEffectSrc", "outer_glow")

        param.put(
            "iconTextInfo",
            JSONObject()
                .put(
                    "animIconInfo",
                    JSONObject().put("type", 0).put("src", KEY_APP_ICON).put("autoplay", true),
                )
                .put("title", appName)
                .put("content", body),
        )
        param.put(
            "baseInfo",
            // 大卡第二行来自这里：放「前往 xx 查看内容」
            JSONObject().put("title", appName).put("content", body).put("type", 2),
        )
        // 顶层 picInfo 决定收缩胶囊的形态：有它，胶囊才是「左图标 | 摄像头 | 右文字」
        // 那种撑开的长条；没有它，系统把图标和文字挤成一坨短胶囊。
        param.put("picInfo", pic(KEY_ARROW))

        // 只有一个按钮，字段名是 actions；textButton 是多个按钮时用的
        val act = JSONObject()
            .put("type", 2)
            .put("action", KEY_ACTION)
            .put("actionTitle", ACTION_TITLE)
            .put("actionIntentType", 1)
        // 用 actions：系统会把它画成右侧那个小按钮。
        // （textButton 会画成整条文字按钮，而且只有一个按钮时没必要。）
        param.put("actions", JSONArray().put(act))

        return JSONObject().put("isShowNotification", true).put("param_v2", param)
    }

    private fun pic(key: String): JSONObject = JSONObject().put("type", 1).put("pic", key)
}
