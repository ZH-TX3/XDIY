package com.github.avbox.osc.boot

import com.github.avbox.osc.api.BuiltinSource
import com.github.avbox.osc.bean.SourceBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 换源回退（AppBootstrap.startInit 循环）的纯逻辑部分。
 *
 * 防什么事故：
 * - hasDirectSites 判错 → guard jar 跳过后首页空白却不上报失败 / 或有直连站还白换一次源；
 * - 排序错 → 先试坏源再试好源，多绕 MAX_FALLBACK_SWITCHES 圈；
 * - 去重漏 → 同一坏源被反复选中，循环打满 3 次才停，用户看 3 条同样的 toast。
 */
class AppBootstrapFallbackTest {

    private fun source(url: String, status: String? = "ok", sites: Int = 0, usable: Int? = null, name: String = "") =
        BuiltinSource(name = name, url = url, kind = "vod", sites = sites, mirror = null, status = status, usableSites = usable)

    // ---- hasDirectSites：type 0/1 直连，3 仅 spider ----

    @Test
    fun directSites_type0_or_1_count() {
        assertTrue(AppBootstrap.hasDirectSites(listOf(SourceBean().apply { type = 0 })))
        assertTrue(AppBootstrap.hasDirectSites(listOf(SourceBean().apply { type = 1 })))
        assertTrue(AppBootstrap.hasDirectSites(listOf(SourceBean().apply { type = 3 }, SourceBean().apply { type = 0 })))
    }

    @Test
    fun spiderOnlySites_areNotDirect() {
        assertFalse(AppBootstrap.hasDirectSites(listOf(SourceBean().apply { type = 3 })))
        assertFalse(AppBootstrap.hasDirectSites(emptyList()))
    }

    // ---- rankFallbackCandidates：ok 优先、usable_sites 降序、再非 ok、再订阅原序 ----

    @Test
    fun ranking_okStatusFirst_thenByUsableSitesDesc() {
        val builtin = listOf(
            source("u:a", sites = 900),
            source("u:b", sites = 10, usable = 50),
            source("u:c", status = "fail", sites = 999),
            source("u:d", sites = 10, usable = 300),
        )
        val ranked = AppBootstrap.rankFallbackCandidates(builtin, listOf("u:a", "u:b", "u:c", "u:d"))
        // usable_sites 优先于 sites：d(300) > b(50) > a(sites 900 但无 usable)；fail 的 c 垫底
        assertEquals(listOf("u:d", "u:b", "u:a", "u:c"), ranked)
    }

    @Test
    fun ranking_nonBuiltinSubscriptions_keepSubscribeOrder_afterBuiltin() {
        val builtin = listOf(source("u:b", sites = 1), source("u:a", sites = 5))
        val subs = listOf("u:x", "u:b", "u:y", "u:a")
        val ranked = AppBootstrap.rankFallbackCandidates(builtin, subs)
        assertEquals(listOf("u:a", "u:b", "u:x", "u:y"), ranked)
    }

    @Test
    fun ranking_dedupesRepeatedSubscriptions() {
        val ranked = AppBootstrap.rankFallbackCandidates(emptyList(), listOf("u:a", "u:a", "u:b", "u:a"))
        assertEquals(listOf("u:a", "u:b"), ranked)
    }

    @Test
    fun ranking_ignoresBuiltinNotSubscribed() {
        val builtin = listOf(source("u:not-sub", sites = 999), source("u:sub", sites = 1))
        assertEquals(listOf("u:sub"), AppBootstrap.rankFallbackCandidates(builtin, listOf("u:sub")))
    }

    // ---- pickFallback：排除刚失败的 + disabled + 已试过 ----

    @Test
    fun pick_skipsFailedAndExcluded() {
        val builtin = listOf(source("u:a", sites = 9), source("u:b", sites = 5), source("u:c", sites = 1))
        val subs = listOf("u:a", "u:b", "u:c")
        assertEquals("u:b", AppBootstrap.pickFallback(builtin, subs, bad = "u:a", excluded = emptyList()))
        assertEquals("u:c", AppBootstrap.pickFallback(builtin, subs, bad = "u:a", excluded = listOf("u:b")))
    }

    @Test
    fun pick_triedSet_neverReselected() {
        // startInit 每轮 markTriedFallback(failedUrl)：已试过的 URL 不能再被选中
        val builtin = listOf(source("u:a", sites = 9), source("u:b", sites = 5), source("u:c", sites = 1))
        val subs = listOf("u:a", "u:b", "u:c")
        val tried = LinkedHashSet<String>()
        var pick = AppBootstrap.pickFallback(builtin, subs, bad = "u:origin", excluded = tried.toList())
        assertEquals("u:a", pick)
        tried += pick
        pick = AppBootstrap.pickFallback(builtin, subs, bad = "u:a", excluded = tried.toList())
        assertEquals("u:b", pick)
        tried += pick
        pick = AppBootstrap.pickFallback(builtin, subs, bad = "u:b", excluded = tried.toList())
        assertEquals("u:c", pick)
        tried += pick
        // 全试过：返回空串，startInit 据 fallback.first.isEmpty() 跳出循环
        assertEquals("", AppBootstrap.pickFallback(builtin, subs, bad = "u:c", excluded = tried.toList()))
    }

    @Test
    fun pick_trimsWhitespaceAndSkipsBlank() {
        val ranked = AppBootstrap.pickFallback(emptyList(), listOf("  u:a  ", "", "u:b"), bad = "u:a", excluded = emptyList())
        assertEquals("u:b", ranked)
        val first = AppBootstrap.pickFallback(emptyList(), listOf(" u:a "), bad = "u:a", excluded = emptyList())
        assertEquals("", first)
    }

    @Test
    fun pick_emptyInputs_returnEmpty() {
        assertEquals("", AppBootstrap.pickFallback(emptyList(), emptyList(), bad = "", excluded = emptyList()))
    }
}
