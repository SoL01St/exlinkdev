package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.glass.GlassIconButton

/** 关于应用：常见问题与隐私开源，从首页「关于应用」入口进入。 */
@Composable
fun AboutAppScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior(state = rememberTopAppBarState())

    /** 打开外部链接：交给系统浏览器，失败就静默跳过。 */
    fun openUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    NxbPageScaffold(
        title = "关于应用",
        largeTitle = "关于应用",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
    ) { barHeight ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = 0.dp,
                end = 0.dp,
                top = barHeight + 10.dp,
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SmallTitle("说明") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "未命中的链接不受影响",
                        summary = "按原方式打开，通常是系统浏览器",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "规则与接管相互独立",
                        summary = "「应用」页管拦截，「规则」页管去向",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "点击与复制相互独立",
                        summary = "接管决定点击时是否弹胶囊，复制黑名单决定复制后是否弹气泡，两者独立。",
                    )
                }
            }

            item { SmallTitle("常见问题") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "点击无响应",
                        summary = "确认应用已重启且勾选 LSPosed 作用域；扫码、分享页主动放行",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "复制不弹气泡",
                        summary = "检查「显示在其他应用上层」授权，或应用是否命中复制黑名单",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "框架服务未连接",
                        summary = "模块未激活，需在 LSPosed 启用后重启设备",
                    )
                }
            }

            item { SmallTitle("隐私与开源") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "本地处理",
                        summary = "拦截、分发全程本机完成，无账号体系、无遥测上报",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "本地存储",
                        summary = "规则与配置默认仅存本机；WebDAV 备份需手动启用",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "规则来源",
                        summary = "跳转到 ExLink 规则仓库 · 规则数据 CC0 许可",
                        endActions = { NxbArrow() },
                        onClick = {
                            openUrl("https://github.com/SoL01St/exlink-rules")
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "开源许可",
                        summary = "ExLink 本体采用 MIT 许可",
                        endActions = { NxbArrow() },
                        onClick = {
                            openUrl("https://github.com/SoL01St/exlinkdev/blob/main/LICENSE")
                        },
                    )
                }
            }
        }
    }
}
