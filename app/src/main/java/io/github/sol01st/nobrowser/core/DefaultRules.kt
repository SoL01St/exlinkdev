package io.github.sol01st.nobrowser.core

/**
 * 内置规则：首页默认接管的 9 个应用。
 *
 * 网易邮箱是唯一的例外：它的链接藏在对象里，系统侧拿到的 Intent 永远取不到 URL，
 * 只能靠 app 内 WebView 通道拦 —— 用户需要自己把它加进 LSPosed 作用域。
 * 系统侧 [io.github.sol01st.nobrowser.hook.SystemClickHook] 对它整包跳过。
 *
 * 判定思路是「默认放行，只拦登记过的入口」：
 * - scope=caller（入口白名单）：只有这些**发起方**页面里跳出去的链接才进入判定。
 *   扫一扫、钱包账单、服务栏/生活服务、小程序这些必须在应用内完成的，没有登记 → 天然放行，
 *   不需要再维护排除名单。
 * - scope=target（目标容器）：作为附加限制（配了就必须命中）或暂未录到发起方时的精确兜底。
 *   全部写具体类名，不使用 *WebView* / *WebActivity* 这类通配，避免把原生页面一起拦掉。
 *
 * 取值：ExDat = intent.data；ExAuto = data 优先，取不到时在网页容器里嗅探；
 * 其它值按 extras / bundle 的精确 key 取，取不到再退化到 intent.data。
 *
 * 白名单：`qq.com` 匹配自身与子域；`=mail.qq.com` 只匹配该域名本身。
 *
 * 改动本文件后记得提升 RuleStore.RULES_VERSION，老用户下次启动会自动刷新内置规则。
 */
object DefaultRules {

    const val JSON = """
{
  "list": [
    {
      "appName": "QQ",
      "packageName": "com.tencent.mobileqq",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserDelegationActivity", "extrasKey": "url", "scope": "target" },
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserActivity", "extrasKey": "url", "scope": "target" },
        { "activityName": "com.tencent.mobileqq.activity.ChatActivity", "extrasKey": "url", "scope": "caller" },
        { "activityName": "com.tencent.mobileqq.activity.miniaio.MiniChatActivity", "extrasKey": "url", "scope": "caller" },
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserDelegationActivity", "extrasKey": "ExAuto", "scope": "caller" }
      ],
      "whiteUrl": [ "qzone.qq.com", "qun.qq.com", "jq.qq.com", "mqq.tenpay.com", "mp.qq.com", "yundong.qq.com", "ptlogin2.qq.com", "docs.qq.com", "pay.qq.com", "qqai.qq.com", "qfile.qq.com", "gamecenter.qq.com", "qm.qq.com", "weixin.qq.com", "wx.mail.qq.com", "vip.qq.com", "tencentwm.com", "q.qq.com", "openmobile.qq.com", "wpa.qq.com", "graph.qq.com", "accounts.qq.com", "ti.qq.com", "aq.qq.com" ]
    },
    {
      "appName": "微信",
      "packageName": "com.tencent.mm",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.tencent.mm.ui.chatting.ChattingUI", "extrasKey": "rawUrl", "scope": "caller" },
        { "activityName": "com.tencent.mm.plugin.sns.ui.improve.ImproveSnsTimelineUI", "extrasKey": "rawUrl", "scope": "caller" },
        { "activityName": "com.tencent.mm.plugin.sns.ui.SnsCommentDetailUI", "extrasKey": "rawUrl", "scope": "caller" },
        { "activityName": "com.tencent.mm.plugin.sns.ui.SnsBrowseUI", "extrasKey": "rawUrl", "scope": "caller" },
        { "activityName": "com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI", "extrasKey": "rawUrl", "scope": "caller" },
        { "activityName": "*WebViewUI", "extrasKey": "ExDat", "scope": "target" }
      ],
      "whiteUrl": [ "open.weixin.qq.com", "weixin.qq.com", "tenpay.com", "servicewechat.com", "wechatpay.cn", "wecity.qq.com", "tencentwm.com", "q.qq.com" ]
    },
    {
      "appName": "QQ邮箱",
      "packageName": "com.tencent.androidqqmail",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.tencent.qqmail.activity.readmail.ReadMailActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.tencent.qqmail.activity.webviewexplorer.*", "extrasKey": "ExAuto", "scope": "target" },
        { "activityName": "com.tencent.qqmail.attachment.activity.QQBrowserHandleActivity", "extrasKey": "ExAuto", "scope": "target" },
        { "activityName": "com.tencent.qqmail.attachment.activity.WebViewPreviewActivity", "extrasKey": "ExAuto", "scope": "target" },
        { "activityName": "com.tencent.qqmail.ftn.activity.FtnWebViewActivity", "extrasKey": "ExAuto", "scope": "target" }
      ],
      "whiteUrl": [ "=mail.qq.com", "exmail.qq.com", "w.mail.qq.com" ]
    },
    {
      "appName": "网易邮箱",
      "packageName": "com.netease.mobimail",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.netease.mobimail.module.conversation.ConversationActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.netease.mobimail.module.notificationbar.handler.NotificationActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.netease.mail.inappbrowser.InAppBrowser", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.netease.mail.inappbrowser.InAppBrowser", "extrasKey": "ExDat", "scope": "target" }
      ],
      "whiteUrl": [ "mail.163.com", "mail.126.com", "mail.yeah.net", "mail.188.com", "webmail.163.com", "id.163.com", "reg.163.com", "mailtech.163.com", "126.net", "127.net", "netease.com", "163yun.com" ]
    },
    {
      "appName": "百度贴吧",
      "packageName": "com.baidu.tieba",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.baidu.tieba.pb.pb.main.PbActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.baidu.tieba.imMessageCenter.im.chat.PersonalChatActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.baidu.tieba.immessagecenter.chatgroup.grouppage.GroupChatActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.baidu.tieba.im.biz.aibot.AibotChatActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.baidu.tbadk.browser.TBWebContainerActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.baidu.tbadk.browser.TBWebContainerActivity", "extrasKey": "ExDat", "scope": "caller" }
      ],
      "whiteUrl": [ "tieba.baidu.com", "tiebac.baidu.com", "im.tieba.baidu.com", "passport.baidu.com", "wappass.baidu.com" ]
    },
    {
      "appName": "钉钉",
      "packageName": "com.alibaba.android.rimet",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.alibaba.android.dingtalkim.activities.ChatMsgActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.alibaba.alimei.mail.activity.MailDetailActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.alibaba.alimei.mail.activity.MailDetailV6Activity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.alibaba.lightapp.runtime.activity.CommonWebViewActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.alibaba.android.dingtalkim.views.immerse.ImmerseContainerActivityV2", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.alibaba.android.userkit.userbrowser.activity.UserBrowserActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.alibaba.android.userkit.userbrowser.activity.UserBrowserActivity", "extrasKey": "ExDat", "scope": "caller" },
        { "activityName": "com.alibaba.lightapp.runtime.activity.CommonWebViewActivity", "extrasKey": "ExDat", "scope": "caller" }
      ],
      "whiteUrl": [ "aliwork.com", "dingtalk.com" ]
    },
    {
      "appName": "TIM",
      "packageName": "com.tencent.tim",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserDelegationActivity", "extrasKey": "url", "scope": "target" },
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserActivity", "extrasKey": "url", "scope": "target" },
        { "activityName": "com.tencent.mobileqq.activity.ChatActivity", "extrasKey": "url", "scope": "caller" },
        { "activityName": "com.tencent.mobileqq.activity.miniaio.MiniChatActivity", "extrasKey": "url", "scope": "caller" },
        { "activityName": "com.tencent.mobileqq.activity.QQBrowserDelegationActivity", "extrasKey": "ExAuto", "scope": "caller" }
      ],
      "whiteUrl": [ "qzone.qq.com", "qun.qq.com", "jq.qq.com", "mqq.tenpay.com", "mp.qq.com", "yundong.qq.com", "ptlogin2.qq.com", "docs.qq.com", "pay.qq.com", "qqai.qq.com", "qfile.qq.com", "gamecenter.qq.com", "qm.qq.com", "weixin.qq.com", "vip.qq.com", "tencentwm.com", "q.qq.com", "openmobile.qq.com", "wpa.qq.com", "graph.qq.com", "accounts.qq.com", "ti.qq.com", "aq.qq.com" ]
    },
    {
      "appName": "闲鱼",
      "packageName": "com.taobao.idlefish",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "com.idlefish.flutterbridge.flutterboost.boost.FishFlutterBoostActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.taobao.fleamarket.detail.activity.ItemDetailActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.taobao.fleamarket.detail.activity.FullScreenDetailActivity", "extrasKey": "ExAuto", "scope": "caller" },
        { "activityName": "com.taobao.idlefish.webview.WebHybridActivity", "extrasKey": "ExDat", "scope": "caller" },
        { "activityName": "com.taobao.idlefish.webview.WebHybridPopActivity", "extrasKey": "ExDat", "scope": "caller" },
        { "activityName": "com.taobao.idlefish.webview.SystemWebViewActivity", "extrasKey": "ExDat", "scope": "caller" },
        { "activityName": "com.taobao.idlefish.goosefish.GooseFishWebActivity", "extrasKey": "ExDat", "scope": "caller" },
        { "activityName": "com.taobao.idlefish.webview.WebHybridActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.taobao.idlefish.webview.WebHybridPopActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.taobao.idlefish.webview.SystemWebViewActivity", "extrasKey": "ExDat", "scope": "target" },
        { "activityName": "com.taobao.idlefish.goosefish.GooseFishWebActivity", "extrasKey": "ExDat", "scope": "target" }
      ],
      "whiteUrl": [ "goofish.com", "2.taobao.com", "h5.m.goofish.com", "m.tb.cn" ]
    },
    {
      "appName": "酷安",
      "packageName": "com.coolapk.market",
      "isUse": true, "isTest": false, "isUserBuild": false, "frequent": true,
      "askEachTime": true,
      "rules": [
        { "activityName": "*", "extrasKey": "ExAuto", "scope": "caller" }
      ],
      "whiteUrl": [ "coolapk.com" ]
    }
  ]
}
"""
}
