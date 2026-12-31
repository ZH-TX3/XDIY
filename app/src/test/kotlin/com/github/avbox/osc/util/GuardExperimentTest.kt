package com.github.avbox.osc.util

import com.github.avbox.shared.core.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * guard 伪包名实验开关的 intent 入口。
 *
 * 防什么事故：这个开关原本只有读没有写 —— 真机上根本打不开，实验做不了。
 * 现在是 adb `am start --ez/--ei` 写 KV，所以最怕的是「只传了一个参数却把另一个顺手改了」：
 * 传 index 找候选包名时把 enable 关掉，或传 enable 时把 index 归零，都会让实验白跑一轮。
 */
class GuardExperimentTest {

    private val store = object : KeyValueStore {
        private val values = LinkedHashMap<String, String>()
        override fun encode(key: String, value: String): Boolean {
            values[key] = value
            return true
        }

        override fun decodeString(key: String): String? = values[key]

        override fun containsKey(key: String): Boolean = values.containsKey(key)

        override fun removeValueForKey(key: String) {
            values.remove(key)
        }

        override fun allKeys(): Array<String>? = values.keys.toTypedArray()
    }

    @Before
    fun setUp() {
        KV.install(store)
    }

    @Test
    fun noExtras_writesNothing() {
        assertFalse(GuardExperiment.apply(enable = null, index = null))
        assertFalse(store.containsKey(KVKeys.GUARD_FAKE_PACKAGE))
        assertFalse(store.containsKey(KVKeys.GUARD_FAKE_PACKAGE_INDEX))
    }

    @Test
    fun enableOnly_writesEnableAndLeavesIndexAlone() {
        KV.put(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 2)
        assertTrue(GuardExperiment.apply(enable = true, index = null))
        assertEquals(true, KV.get(KVKeys.GUARD_FAKE_PACKAGE, false))
        assertEquals(2, KV.get(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 0))
    }

    @Test
    fun indexOnly_writesIndexAndLeavesEnableAlone() {
        KV.put(KVKeys.GUARD_FAKE_PACKAGE, true)
        assertTrue(GuardExperiment.apply(enable = null, index = 1))
        assertEquals(true, KV.get(KVKeys.GUARD_FAKE_PACKAGE, false))
        assertEquals(1, KV.get(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 0))
    }

    @Test
    fun both_writtenTogether() {
        assertTrue(GuardExperiment.apply(enable = true, index = 1))
        assertEquals(true, KV.get(KVKeys.GUARD_FAKE_PACKAGE, false))
        assertEquals(1, KV.get(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 0))
    }

    @Test
    fun disable_keepsIndexForNextRun() {
        // 关掉开关排查完，下次再开还是同一个候选包名，不用重传 index
        KV.put(KVKeys.GUARD_FAKE_PACKAGE, true)
        KV.put(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 2)
        assertTrue(GuardExperiment.apply(enable = false, index = null))
        assertEquals(false, KV.get(KVKeys.GUARD_FAKE_PACKAGE, true))
        assertEquals(2, KV.get(KVKeys.GUARD_FAKE_PACKAGE_INDEX, 0))
    }

    @Test
    fun enableOnly_doesNotCreateIndexKey() {
        assertNull(store.decodeString(KVKeys.GUARD_FAKE_PACKAGE))
        assertTrue(GuardExperiment.apply(enable = true, index = null))
        assertFalse(store.containsKey(KVKeys.GUARD_FAKE_PACKAGE_INDEX))
    }
}
