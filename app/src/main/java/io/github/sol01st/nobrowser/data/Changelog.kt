package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * 应用内更新日志。
 *
 * 内容取自 assets/changelog.md（与仓库里的 CHANGELOG.md 同一份），
 * 离线可看，不依赖网络。解析只认两种结构：
 *   - `## x.y.z`  一个版本标题
 *   - `- 内容`   一条更新说明；缩进的续行并入上一条
 */
object Changelog {

    private const val ASSET = "changelog.md"

    data class Entry(
        val version: String,
        val items: List<String>,
    )

    /** 解析失败时返回空列表，页面显示「暂无日志」而不是崩掉。 */
    fun load(ctx: Context): List<Entry> = runCatching {
        ctx.assets.open(ASSET).bufferedReader().use { it.readText() }
    }.getOrNull().orEmpty().let(::parse)

    fun parse(text: String): List<Entry> {
        val entries = mutableListOf<Entry>()
        var version: String? = null
        val items = mutableListOf<String>()

        fun flush() {
            val v = version ?: return
            entries += Entry(v, items.toList())
        }

        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("## ")) {
                flush()
                version = line.removePrefix("## ").trim()
                items.clear()
                continue
            }
            if (version == null) continue
            val trimmed = line.trim()
            if (trimmed.startsWith("- ")) {
                items += trimmed.removePrefix("- ").trim()
            } else if (trimmed.isEmpty()) {
                // 空行只是分隔，不结束当前条目
                continue
            } else if (items.isNotEmpty()) {
                // 缩进续行：并入上一条
                items[items.lastIndex] = items.last() + "\n" + trimmed
            }
        }
        flush()
        return entries
    }
}
