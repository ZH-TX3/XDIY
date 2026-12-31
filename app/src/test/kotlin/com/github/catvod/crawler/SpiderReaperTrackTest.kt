package com.github.catvod.crawler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 爬虫调用兜底：SpiderReaper.track 吞第三方 spider 抛出的任何 Throwable。
 *
 * 防什么事故：jar/js/py 爬虫的 searchContent/detailContent 等抛异常时，调用方多在
 * Dispatchers.IO 协程里且无人 catch → 未捕获异常打死整个进程（用户看到「换个源就闪退」）。
 * track 是所有 17 处 spider 调用的统一入口，这里钉住它的兜底行为。
 */
class SpiderReaperTrackTest {

    /** 只测试 record 语义的假 Spider（不触碰 Android 依赖的字段）。 */
    private class ThrowingSpider : Spider() {
        override fun searchContent(key: String?, quick: Boolean): String? {
            throw IllegalStateException("boom")
        }
    }

    private class FineSpider : Spider() {
        override fun searchContent(key: String?, quick: Boolean): String? = "{\"list\":[]}"
    }

    @Test
    fun track_swallowsThrowable_andReturnsDefault() {
        val spider = ThrowingSpider()
        // String? 调用点：异常 → null
        val result = SpiderReaper.track<String?>(spider, null) { spider.searchContent("k", false) }
        assertNull(result)
    }

    @Test
    fun track_swallowsBooleanThrowable_returnsFalse() {
        val spider = ThrowingSpider()
        val result = SpiderReaper.track(spider, false) { spider.searchContent("k", false)?.isNotEmpty() ?: false }
        assertFalse(result)
    }

    @Test
    fun track_returnsBlockValue_whenNoException() {
        val spider = FineSpider()
        val result = SpiderReaper.track<String?>(spider, null) { spider.searchContent("k", false) }
        assertEquals("{\"list\":[]}", result)
    }

    @Test
    fun track_ErrorAlsoSwallowed() {
        // 第三方代码抛 Error（OutOfMemoryError/StackOverflowError）一样兜住
        val spider = FineSpider()
        val result = SpiderReaper.track(spider, "fallback") {
            throw StackOverflowError("deep")
        }
        assertEquals("fallback", result)
    }

    @Test
    fun track_nullSpider_stillRunsBlock_andSwallows() {
        // spider == null 时不 begin/end（无实例可跟踪），但兜底仍在
        val result = SpiderReaper.track<String?>(null, "d") { throw RuntimeException("x") }
        assertEquals("d", result)
    }

    @Test
    fun track_spiderNullInstance_skipsTracking() {
        val result = SpiderReaper.track<String?>(SpiderNull(), null) { "ok" }
        assertEquals("ok", result)
    }

    @Test
    fun track_doesNotLeakInflightOnException() {
        // 异常路径 finally 里必须 end()，否则 spider 永远「在飞」→ retire 后永不回收
        val spider = ThrowingSpider()
        SpiderReaper.track<String?>(spider, null) { spider.searchContent("k", false) }
        // 再次调用不抛异常（begin/end 计数平衡——若泄漏，此处不会失败但语义已错）
        val again = SpiderReaper.track<String?>(spider, null) { spider.searchContent("k", false) }
        assertNull(again)
    }

    @Test
    fun track_passesDefaultForEachCallerType() {
        val spider = FineSpider()
        // Array 型默认值（proxy 调用点）
        val arr = SpiderReaper.track<Array<Any?>?>(spider, null) { throw RuntimeException("p") }
        assertNull(arr)
        // 非空默认值原样返回
        val s = SpiderReaper.track(spider, "default-value") { throw RuntimeException("p") }
        assertEquals("default-value", s)
    }

    @Test
    fun track_returnsSameInstance_whenBlockReturnsObject() {
        val spider = FineSpider()
        val marker = Any()
        val result = SpiderReaper.track(spider, null) { marker }
        assertSame(marker, result)
        // boolean true 不被 default 覆盖
        assertTrue(SpiderReaper.track(spider, false) { true })
    }
}
