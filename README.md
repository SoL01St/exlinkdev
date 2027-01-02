<div align="center">

# 不用内置浏览器打开

**ExLink** — 点开链接，由你决定去哪

[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)](https://developer.android.com)
[![LSPosed](https://img.shields.io/badge/LSPosed-API%20102-7c5cff)](https://github.com/libxposed/api)
[![License](https://img.shields.io/badge/license-MIT-2ea043)](LICENSE)

在微信、QQ、钉钉里点开的链接，不再被塞进又慢又难用的内置浏览器；复制到的网盘、商品、视频链接，也能一键直达对应的 App。

</div>

<p align="center">
  <img src="docs/screenshot-home.png" width="640" alt="界面" />
</p>

**点击链接默认接管：QQ、微信、酷安、闲鱼、钉钉、TIM、百度贴吧、QQ邮箱。**

**复制链接任意 app 触发，规则云仓库一键导入。**

## 三件事

**1. 点击拦截** — 应用内点链接弹出菜单，自己选去哪。关掉「先询问」就直接交给手机浏览器。只拦登记过的入口，扫码、钱包、服务页默认放行；闲鱼、QQ 邮箱、钉钉的外链中转会自动还原真实地址。

**2. 链接去向** — 按域名、精确、正则把链接改投指定 App：直接打开、走分享、自定义 scheme，或者只复制。官方云仓库内置一批常用规则（夸克、百度网盘、阿里云盘、淘宝、京东、B站、抖音、小红书、支付宝口令…），导入时可逐条勾选，只新增、不覆盖。

**3. 复制直达** — 复制一条带链接的文案，右下角浮出「打开 夸克网盘」气泡，长按可拖动、位置记忆、5 秒自动消失。  
```需授予「显示在其他应用上层」权限```


## 概况

| | |
| --- | --- |
| 包名 | `io.github.sol01st.nobrowser` |
| 运行环境 | Xiaomi HyperOS 4 · Android 17 |
| 系统 | Android 13+（minSdk 33 / targetSdk 34） |
| 界面 | [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) + [Miuix](https://github.com/compose-miuix-ui/miux) 0.9.5 |

## 其他

- **复制直达黑名单**：拉进去的应用复制内容时不弹气泡、也不发通知；列表为空时不过滤任何应用
- **点击跳转白名单**: 开启「每次询问」的应用，在弹出菜单勾选「记住」并选一种打开方式，即可记住「应用 + 规则」的跳转方式，下次直接打开
- **小窗打开**：跳转的应用改为系统小窗打开链接，可选仅点击、仅复制或两者都生效，默认保持全屏
- **Custom Tabs**：设置里开启后，最终交给浏览器的链接以 Custom Tabs 呈现（无地址栏、返回更快），浏览器不支持时自动普通打开；小窗打开时优先小窗，默认关闭
- **备份与恢复**：全量备份、WebDAV 云备份、定时自动备份、按分组恢复

## 安装

1. 从 [Releases](https://github.com/SoL01St/exlinkdev/releases) 下载 APK 安装
2. 在 LSPosed 中启用本模块，勾选「系统框架」（```system```)作用域，勾选后重启手机生效
3. 小米超级岛通知需勾选「系统界面」（```com.android.systemui```）  

## 致谢

- 拦截规则与原始思路：[xloger/ExLink](https://github.com/xloger/ExLink)
- 剪贴板规则与模板思路：[1812z/HyperCopy](https://github.com/1812z/HyperCopy)
- 模块框架：[libxposed/api](https://github.com/libxposed/api)
- 界面组件：[compose-miuix-ui/miux](https://github.com/compose-miuix-ui/miux)

## 仓库

规则仓库：[SoL01St/exlink-rules](https://github.com/SoL01St/exlink-rules)

本项目已上传 Lsposed 仓库  
搜索:不用内置浏览器打开  
(https://github.com/Xposed-Modules-Repo/io.github.sol01st.nobrowser)

## License

MIT
