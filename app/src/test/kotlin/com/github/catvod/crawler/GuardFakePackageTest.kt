package com.github.catvod.crawler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * guard 伪包名替身（GuardFakePackage）。
 *
 * 防什么事故：这个替身是 new 出来的 Application，没走过 attachBaseContext ——
 * ContextWrapper 的 mBase 是 null，任何没被 override 的方法都会 NPE。
 * guard 的 Init.init 拿到替身后会调一堆 Context 方法，NPE 是 Java 层异常，
 * 看起来跟「包名不对被 native 杀」完全一样（都表现为加载失败），
 * 会把实验结论直接带偏。
 *
 * 所以这里不实例化（实例化要真 Android 运行时），只钉住两件事：
 * 替身类自己声明了那些 override；候选包名越界能回落。
 */
class GuardFakePackageTest {

    private fun fakeClass(): Class<*> =
        Class.forName("com.github.catvod.crawler.GuardFakePackage\$FakePackageApplication")

    private fun declared(): Set<String> =
        fakeClass().declaredMethods.map { it.name }.toSet()

    @Test
    fun packageNameRelatedMethods_areOverriddenInFakeClass() {
        val declared = declared()
        for (name in arrayOf("getPackageName", "getOpPackageName", "getApplicationInfo", "getPackageManager")) {
            assertTrue("FakePackageApplication 必须自己覆写 $name（不覆写会走 mBase=null）", name in declared)
        }
    }

    @Test
    fun contextMethods_areOverriddenInFakeClass() {
        // guard 侧会调这些；漏一个就是一次 NPE
        val declared = declared()
        for (name in arrayOf(
            "getSystemService",
            "getContentResolver",
            "getResources",
            "getAssets",
            "getCacheDir",
            "getFilesDir",
            "getCodeCacheDir",
            "getNoBackupFilesDir",
            "getExternalFilesDir",
            "getClassLoader",
            "getApplicationContext",
            "getBaseContext",
        )) {
            assertTrue("FakePackageApplication 必须自己覆写 $name（不覆写会走 mBase=null）", name in declared)
        }
    }

    @Test
    fun fakeClass_extendsApplication() {
        // Init.init 首条实质指令是 check-cast Application；不是 Application 子类会在那行
        // 抛 ClassCastException，根本走不到 native 校验
        assertEquals(android.app.Application::class.java, fakeClass().superclass)
    }

    // ---- candidateAt：越界回落，脏值不能让实验整体失效 ----

    @Test
    fun candidateAt_inRange_returnsThatCandidate() {
        GuardFakePackage.CANDIDATES.forEachIndexed { index, expected ->
            assertEquals(expected, GuardFakePackage.candidateAt(index))
        }
    }

    @Test
    fun candidateAt_outOfRange_fallsBackToFirst() {
        assertEquals(GuardFakePackage.CANDIDATES.first(), GuardFakePackage.candidateAt(-1))
        assertEquals(GuardFakePackage.CANDIDATES.first(), GuardFakePackage.candidateAt(999))
    }
}
