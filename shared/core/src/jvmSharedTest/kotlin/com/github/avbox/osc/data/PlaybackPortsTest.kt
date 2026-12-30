package com.github.avbox.osc.data

import com.github.avbox.osc.bean.VodInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放保护接线回归（防 ea984b3「换源必崩」事故重演）。
 *
 * 事故形态：PlaybackService.installDataPorts 的匿名对象里写了
 *     override fun hasActiveMediaSession(): Boolean = hasActiveMediaSession()
 * Kotlin 匿名对象内不带限定的同名调用解析到自身 override 而非外层 companion 函数
 * → 换源触发 isPlaybackProtectActive() 时无限递归 → StackOverflowError。
 *
 * 纯 JVM 没有 MediaSessionCompat，这里复刻同一接线结构：匿名 PlaybackDataPorts → 外层判定函数
 * → 服务实例状态。断言调用不栈溢出、返回值跟随服务实例、多次调用稳定。
 */
class PlaybackPortsTest {

    // 代替 PlaybackService 实例：mediaSession 字段可置空（对应 stopPlaybackSession 的 release）
    private class FakeService(@Volatile var session: Any?)

    // 生产对应 PlaybackService.Companion.isMediaSessionActive(instance, session)：纯判定
    private fun isMediaSessionActive(instance: Any?, session: Any?): Boolean = instance != null && session != null

    // 生产对应 PlaybackService.Companion.isMediaSessionActive()：读单例再走纯判定
    private var service: FakeService? = null
    private fun isMediaSessionActive(): Boolean {
        val current = service ?: return false
        return isMediaSessionActive(current, current.session)
    }

    /** 复刻 installDataPorts：匿名对象，接口方法体委托给外层判定函数（名字不同，不会解析到自身）。 */
    private fun installDataPorts(): PlaybackDataPorts = object : PlaybackDataPorts {
        override fun currentVod(): VodInfo? = null
        override fun isLiveMode(): Boolean = false
        override fun hasAttachedPage(): Boolean = false
        override fun hasActiveMediaSession(): Boolean = isMediaSessionActive()
        override fun discardStartedContentOf(owners: List<String>) = Unit
        override fun onProgressKeysCleared(keys: List<String>) = Unit
    }

    // ---- 纯判定：4 种组合 ----

    @Test
    fun purePredicate_instanceAndSessionBothRequired() {
        assertFalse(isMediaSessionActive(null, null))
        assertFalse(isMediaSessionActive(Any(), null))
        assertFalse(isMediaSessionActive(null, Any()))
        assertTrue(isMediaSessionActive(Any(), Any()))
    }

    // ---- 单例入口 ----

    @Test
    fun noServiceInstance_isNotActive() {
        service = null
        assertFalse(isMediaSessionActive())
    }

    @Test
    fun serviceWithoutSession_isNotActive() {
        service = FakeService(session = null)
        assertFalse(isMediaSessionActive())
    }

    @Test
    fun serviceWithSession_isActive() {
        service = FakeService(session = Any())
        assertTrue(isMediaSessionActive())
    }

    // ---- 核心回归：匿名对象委托不栈溢出，值来自服务实例 ----

    @Test
    fun portsDelegate_doesNotRecurse_andReturnsServiceState() {
        service = FakeService(session = null)
        assertFalse(installDataPorts().hasActiveMediaSession())

        service = FakeService(session = Any())
        assertTrue(installDataPorts().hasActiveMediaSession())
    }

    @Test
    fun portsDelegate_followsSessionRelease() {
        // stopPlaybackSession 置空 mediaSession 后信号必须变 false：退出播放后不误拦用户主动切源
        val fake = FakeService(session = Any())
        service = fake
        val ports = installDataPorts()
        assertTrue(ports.hasActiveMediaSession())
        fake.session = null
        assertFalse(ports.hasActiveMediaSession())
    }

    @Test
    fun portsDelegate_repeatedCallsStayStable() {
        // 换源链路会连续查询（loadJar 一次、getSpider 每站一次）：多次调用不能累积状态或递归
        service = FakeService(session = Any())
        val ports = installDataPorts()
        repeat(1000) { assertTrue(ports.hasActiveMediaSession()) }
        service = null
        repeat(1000) { assertFalse(ports.hasActiveMediaSession()) }
    }

    // ---- PlaybackPorts 单槽：安装后可读，清空后为 null ----

    @Test
    fun portsRegistry_installAndClear() {
        val previous = PlaybackPorts.ports
        try {
            PlaybackPorts.ports = null
            assertNull(PlaybackPorts.ports)
            val installed = installDataPorts()
            PlaybackPorts.ports = installed
            assertSame(installed, PlaybackPorts.ports)
        } finally {
            PlaybackPorts.ports = previous
        }
    }
}
