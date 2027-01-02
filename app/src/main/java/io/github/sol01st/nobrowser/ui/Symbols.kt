package io.github.sol01st.nobrowser.ui

import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close2
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.DrawerListHandle
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Merge
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.OuterScreenApps
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector

/**
 * 全项目统一的图标层。
 *
 * Miuix 0.9.5-rc03 起图标体系换成 miuix-icons-symbol：HyperOS Symbols 可变字体符号，
 * 字重（wght）在 150..700 之间连续可调。旧的 miuix-icons（静态矢量）停更在 rc02，
 * 而且它依赖已被删掉的 MiuixIcons$Medium / $Basic 等嵌套类，没有混用的余地。
 *
 * 之前这个项目里同时混着三套图标：Miuix 静态图标（底栏）、Material Icons（顶栏与拖拽把手）、
 * 手抄的 Material Round 空心矢量（状态卡的圆圈），实心空心、笔形、圆角全不对齐。
 * 现在统一到这一套，粗细靠字重拉齐：
 *
 * · [WeightRegular]  常规控件（返回、关闭、行内动作），330
 * · [WeightStrong]   顶栏动作（锁、删除、更多），500
 * · [WeightNav]      底栏，430
 * · [WeightChevron]  列表右侧箭头，250（细，和「点进去看看」的低干扰语义一致）
 *
 * toImageVector 要把符号轮廓解析成路径，有成本；这里按「符号 + 字重」缓存一份，
 * 同一个符号全项目只解析一次。
 */
object NxbIcons {

    /** 常规控件字重。 */
    val WeightRegular = SymbolWeights.Regular

    /** 顶栏动作字重。 */
    val WeightStrong = SymbolWeights.Demibold

    /** 底栏字重。 */
    val WeightNav = SymbolWeights.Medium

    /** 列表箭头字重。 */
    val WeightChevron = SymbolWeights.Light

    private val cache = HashMap<String, ImageVector>()

    private fun vec(symbol: VariableSymbol, weight: Float): ImageVector =
        cache.getOrPut(symbol.name + "@" + weight.toInt()) {
            symbol.toImageVector(weight = weight)
        }

    /** 返回箭头（二级页左上角）。 */
    val back: ImageVector get() = vec(MiuixIcons.Symbol.ChevronBackward, WeightRegular)

    /** 列表行右侧箭头。 */
    val chevronForward: ImageVector get() = vec(MiuixIcons.Symbol.ChevronForward, WeightChevron)

    /** 关闭叉。 */
    val close: ImageVector get() = vec(MiuixIcons.Symbol.Close2, WeightRegular)

    /** 勾（已完成、已选中）。 */
    val check: ImageVector get() = vec(MiuixIcons.Symbol.Ok, WeightStrong)

    /** 排序 / 整理。 */
    val sort: ImageVector get() = vec(MiuixIcons.Symbol.Sort1, WeightRegular)

    /** 拖拽把手。 */
    val drag: ImageVector get() = vec(MiuixIcons.Symbol.DrawerListHandle, WeightRegular)

    /** 删除。 */
    val delete: ImageVector get() = vec(MiuixIcons.Symbol.Delete, WeightRegular)

    /** 播放 / 测试。 */
    val play: ImageVector get() = vec(MiuixIcons.Symbol.Play, WeightRegular)

    /** 更多（竖三点）。 */
    val more: ImageVector get() = vec(MiuixIcons.Symbol.More, WeightRegular)

    /** 锁定。 */
    val lock: ImageVector get() = vec(MiuixIcons.Symbol.Lock, WeightRegular)

    /** 加号。 */
    val add: ImageVector get() = vec(MiuixIcons.Symbol.Add, WeightStrong)

    /** 刷新。 */
    val refresh: ImageVector get() = vec(MiuixIcons.Symbol.Refresh, WeightRegular)

    /** 展开箭头（向下）。 */
    val expandMore: ImageVector get() = vec(MiuixIcons.Symbol.ExpandMore1, WeightRegular)

    /** 收起箭头（向上）。 */
    val expandLess: ImageVector get() = vec(MiuixIcons.Symbol.ExpandLess, WeightRegular)

    /** 底栏：首页。 */
    val home: ImageVector get() = vec(MiuixIcons.Symbol.HomeScreen, WeightNav)

    /** 底栏：应用。 */
    val grid: ImageVector get() = vec(MiuixIcons.Symbol.OuterScreenApps, WeightNav)

    /** 底栏：规则。 */
    val link: ImageVector get() = vec(MiuixIcons.Symbol.Merge, WeightNav)

    /** 底栏：设置。 */
    val settings: ImageVector get() = vec(MiuixIcons.Symbol.AppSettings, WeightNav)
}

