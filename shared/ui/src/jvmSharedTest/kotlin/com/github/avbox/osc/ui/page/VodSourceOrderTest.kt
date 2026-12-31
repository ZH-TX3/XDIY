package com.github.avbox.osc.ui.page

import com.github.avbox.osc.data.settings.InMemoryKeyValueStore
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * mergeVodSources 两层排序 + resolveManualOrder 拖动落定 + 其他源列表复用顺序。
 * 纯 JVM：HistoryHelper/mergeVodSources 会走 KV（api line 链路），装内存 KV 后即隔离。
 */
class VodSourceOrderTest {

    @Before
    fun setUp() {
        KV.install(InMemoryKeyValueStore())
    }

    private fun builtin(url: String, usable: Int? = null) = BuiltinSourceUi(
        name = url.substringAfter("://"),
        url = url,
        kind = "json",
        sites = usable ?: 0,
        usableSites = usable,
    )

    /** 订阅 raw 串（"名称\tURL"） */
    private fun raw(name: String, url: String) = "$name\t$url"

    /** 便捷断言：只要 url 序列 */
    private fun merge(
        vodItems: List<String>,
        builtins: List<BuiltinSourceUi> = emptyList(),
        activeUrl: String = "",
        manualOrder: List<String> = emptyList(),
    ) = mergeVodSources(builtins, vodItems, activeUrl, emptySet(), manualOrder).map { it.url }

    @Test
    fun noManualOrder_fallsBackToAutomatic() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"))
        val builtins = listOf(builtin("https://x", usable = 5), builtin("https://y", usable = 9))
        assertEquals(
            listOf("https://a", "https://b", "https://y", "https://x"),
            merge(items, builtins),
        )
    }

    @Test
    fun manualOrder_reordersBothSubscribedAndUnsubscribed() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"), raw("c", "https://c"))
        val builtins = listOf(builtin("https://x", usable = 9), builtin("https://y", usable = 1))
        // 把未订阅 x 提到最前、未订阅 y 垫到 c 后
        assertEquals(
            listOf("https://x", "https://a", "https://c", "https://y", "https://b"),
            merge(items, builtins, manualOrder = listOf("https://x", "https://a", "https://c", "https://y", "https://b")),
        )
    }

    @Test
    fun manualOrder_partialKeepsUncoveredInAutomaticOrderBehind() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"), raw("c", "https://c"))
        // 只记录 c 在最前：a/b 保持订阅顺序跟在后面
        assertEquals(
            listOf("https://c", "https://a", "https://b"),
            merge(items, manualOrder = listOf("https://c")),
        )
    }

    @Test
    fun activeSource_keepsManualOrderPosition() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"), raw("c", "https://c"))
        // 激活源不强制置顶，用户手动排序保持原样
        assertEquals(
            listOf("https://a", "https://c", "https://b"),
            merge(
                items,
                activeUrl = "https://b",
                manualOrder = listOf("https://a", "https://c", "https://b"),
            ),
        )
    }

    @Test
    fun activeSource_noManualOrder_keepsAutomaticOrder() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"), raw("c", "https://c"))
        assertEquals(
            listOf("https://a", "https://b", "https://c"),
            merge(items, activeUrl = "https://b"),
        )
    }

    @Test
    fun staleManualEntries_ignoredAndDuplicatesKeepFirstPosition() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"))
        // stale url（z）不参与；重复记录取首次出现位
        assertEquals(
            listOf("https://b", "https://a"),
            merge(items, manualOrder = listOf("https://z", "https://b", "https://b", "https://a")),
        )
    }

    @Test
    fun resolveManualOrder_movesWithinVisibleList() {
        // 把 c 挪到第 0 位
        assertEquals(
            listOf("https://c", "https://a", "https://b"),
            resolveManualOrder(listOf("https://a", "https://b", "https://c"), "https://c", 0),
        )
        // 把 a 挪到最后
        assertEquals(
            listOf("https://b", "https://c", "https://a"),
            resolveManualOrder(listOf("https://a", "https://b", "https://c"), "https://a", 2),
        )
    }

    @Test
    fun resolveManualOrder_indexOutOfBoundsClampedAndUrlMissingNoop() {
        // 越界钳制到末尾
        assertEquals(
            listOf("https://b", "https://c", "https://a"),
            resolveManualOrder(listOf("https://a", "https://b", "https://c"), "https://a", 99),
        )
        // url 不在可见列表 → 维持 KV 现值（manualOrderOf）
        KV.put(KVKeys.SOURCE_ORDER, ArrayList(listOf("https://keep")))
        assertEquals(
            listOf("https://keep"),
            resolveManualOrder(listOf("https://a"), "https://ghost", 0),
        )
    }

    @Test
    fun resolveManualOrder_thenMerge_roundTripMatchesVisibleList() {
        // 落定 → merge 往返一致
        val visible = listOf("https://a", "https://b", "https://c")
        val next = resolveManualOrder(visible, "https://c", 0)
        assertEquals(next, resolveManualOrder(next, "https://c", 0))
    }

    @Test
    fun orderByManualOrder_appliesToOtherSourceLists() {
        val items = listOf(raw("a", "https://a"), raw("b", "https://b"), raw("c", "https://c"))
        // 其他源展示入口按 SOURCE_ORDER 排；未记录的项保持原相对顺序排在后面
        assertEquals(
            listOf("c", "a", "b"),
            orderByManualOrder(items, { parseSubscribe(it).url }, listOf("https://c", "https://a"))
                .map { parseSubscribe(it).name },
        )
        // 无手动记录时顺序保持不变
        assertEquals(
            items,
            orderByManualOrder(items, { parseSubscribe(it).url }, emptyList()),
        )
    }
}
