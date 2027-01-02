package io.github.sol01st.nobrowser.data

/**
 * 恢复时可选的数据分组。
 *
 * 备份文件本身是全量的（四个偏好文件整体打包），但恢复时不一定想全盘覆盖：
 * 常见需求是「只把规则搬过来，保留本机的通知和主题」。
 *
 * 分组与数据的对应关系见 [FullBackup.restoreGroups]。
 */
enum class RestoreGroup(val label: String, val hint: String) {
    /** 接管哪些应用、每个应用的拦截规则与白名单。 */
    APPS("应用规则", "接管的应用与各自的规则"),

    /** 复制 / 点击命中的直达规则。 */
    DISPATCH("规则", "链接打开哪个应用"),

    /** 点击时询问、规则总开关、气泡、root 加速、浏览器修正。 */
    SWITCHES("行为开关", "询问、总开关、气泡、加速"),

    /** 主题、通知样式、日志、位置记忆、应用模板。 */
    UI("界面与通知", "主题、通知、位置记忆"),
    ;

    companion object {
        val ALL: Set<RestoreGroup> = entries.toSet()
    }
}
