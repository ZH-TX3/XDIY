package com.github.avbox.osc.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放保护（防 guard jar 播放中 SIGKILL）两段纯逻辑：
 * 1. computePlaybackProtect —— 三信号 OR，8 种组合全覆盖。
 *    防什么事故：少认一个信号（如后台音频的媒体会话）就会在播放中放行新 jar → 进程被杀。
 * 2. jarLoadError —— guard 跳过时给固定文案，否则走资源文案。
 *    防什么事故：guard jar 失败被报成普通「加载失败」，用户以为是网络问题反复重试。
 */
class SpiderLoaderProtectTest {

    private fun protect(page: Int, live: Int, session: Int): Boolean =
        SpiderLoader.computePlaybackProtect(page == 1, live == 1, session == 1)

    @Test
    fun noSignal_notProtected() {
        assertFalse(protect(0, 0, 0))
    }

    @Test
    fun attachedPage_alone_isProtected() {
        assertTrue(protect(1, 0, 0))
    }

    @Test
    fun liveMode_alone_isProtected() {
        assertTrue(protect(0, 1, 0))
    }

    @Test
    fun mediaSession_alone_isProtected() {
        // 后台音频：页面已卸、非直播，只有会话在——这条是换源事故后最容易被漏掉的信号
        assertTrue(protect(0, 0, 1))
    }

    @Test
    fun pageAndLive_isProtected() {
        assertTrue(protect(1, 1, 0))
    }

    @Test
    fun pageAndSession_isProtected() {
        assertTrue(protect(1, 0, 1))
    }

    @Test
    fun liveAndSession_isProtected() {
        assertTrue(protect(0, 1, 1))
    }

    @Test
    fun allThree_isProtected() {
        assertTrue(protect(1, 1, 1))
    }

    @Test
    fun truthTableMatchesOr() {
        for (page in 0..1) for (live in 0..1) for (session in 0..1) {
            val expected = page == 1 || live == 1 || session == 1
            assertEquals("page=$page live=$live session=$session", expected, protect(page, live, session))
        }
    }

    // ---- jarLoadError 文案分支 ----

    @Test
    fun guardSkipped_usesGuardMessage_notResource() {
        var resourceCalled = false
        val msg = SpiderLoader.jarLoadError(guardSkipped = true) { resourceCalled = true; "普通失败" }
        assertEquals(SpiderLoader.GUARD_SKIPPED_MSG, msg)
        assertFalse(resourceCalled)
    }

    @Test
    fun noGuardSkip_usesResourceMessage() {
        val msg = SpiderLoader.jarLoadError(guardSkipped = false) { "普通失败" }
        assertEquals("普通失败", msg)
    }

    @Test
    fun guardMessage_mentionsGuardAndDirectOnly() {
        // 文案要能让用户明白「这个源只有直连站可用」，不是网络问题
        assertTrue(SpiderLoader.GUARD_SKIPPED_MSG.contains("Guard"))
        assertTrue(SpiderLoader.GUARD_SKIPPED_MSG.contains("直连"))
    }

    // ---- 弹幕关闭时跳过 Amns/嗷呜弹幕源 ----

    @Test
    fun danmuOff_skipsAmnsSources() {
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "csp_JuzhiAmns", "https://x/a.jar"))
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "csp_RbysAmns", ""))
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "csp_Amns", null))
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "csp_RbysAmns".lowercase(), null))
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "", "https://x/aowu-danmu.jar"))
        assertTrue(SpiderLoader.shouldSkipDanmuSource(false, "", "https://x/fooAmns.jar"))
    }

    @Test
    fun danmuOff_doesNotSkipNormalSources() {
        assertFalse(SpiderLoader.shouldSkipDanmuSource(false, "csp_Xbpq", "https://x/main.jar"))
        assertFalse(SpiderLoader.shouldSkipDanmuSource(false, "csp.douban", null))
        assertFalse(SpiderLoader.shouldSkipDanmuSource(false, null, null))
    }

    @Test
    fun danmuOn_doesNotSkipAmnsSource() {
        // 用户主动打开弹幕后不再在此处跳过；危险 native jar 仍由 JarLoader guard 兜底拦截
        assertFalse(SpiderLoader.shouldSkipDanmuSource(true, "csp_JuzhiAmns", "https://x/a.jar"))
    }
}
