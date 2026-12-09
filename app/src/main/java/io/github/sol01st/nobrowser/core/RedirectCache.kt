package io.github.sol01st.nobrowser.core

/**
 * 短链展开结果缓存。
 *
 * 为什么只放内存：hook 代码跑在宿主进程里（微信 / QQ / 闲鱼 …），UID 就是宿主应用，
 * 读不到模块自己的 /data/data；要跨进程共享得额外开 provider，投入远大于收益。
 * 而真正高频的场景是「同一个宿主进程里反复点同一条分享」（实测同一条 m.tb.cn
 * 被连点 9 次、每次都要重新联网展开），内存缓存正好覆盖它：
 * 点一次联网，之后半小时内都是瞬时命中，图标也不会再在淘宝 / 闲鱼之间跳。
 */
object RedirectCache {

    /** 最多记多少条。短链分享是低频数据，128 条够撑很久。 */
    private const val MAX = 128

    /** 短链的目标不会变（分享内容固定），半小时只为「点错链接再点回来」这类场景兜底。 */
    private const val TTL_MS = 30 * 60 * 1000L

    private data class Entry(val target: String, val at: Long)

    private val lock = Any()

    /** 访问顺序 LRU：`accessOrder = true` 让 get 也算一次使用。 */
    private val map = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > MAX
    }

    /** 命中返回展开后的真实地址，未命中 / 过期返回 null。 */
    fun get(url: String): String? = synchronized(lock) {
        val entry = map[url]
        when {
            entry == null -> null
            System.currentTimeMillis() - entry.at > TTL_MS -> {
                map.remove(url)
                null
            }
            entry.target.isEmpty() -> null
            else -> entry.target
        }
    }

    /** 记一条展开结果；目标跟来源相同时不记（那是展开失败，存下来只会让下次更错）。 */
    fun put(url: String, target: String) {
        if (url.isEmpty() || target.isEmpty() || target == url) return
        synchronized(lock) { map[url] = Entry(target, System.currentTimeMillis()) }
    }
}
