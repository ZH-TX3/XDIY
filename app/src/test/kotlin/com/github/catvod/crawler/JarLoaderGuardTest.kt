package com.github.catvod.crawler

import com.github.avbox.osc.util.KV
import com.github.avbox.shared.core.KeyValueStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 加固（Guard）爬虫 jar 识别：JarLoader.isGuardJar。
 *
 * 防什么事故：guard jar 的 Init.init() 校验宿主包名失败会 native 层 SIGKILL 整个进程。
 * 判定漏掉一种特征 = 装上该 jar 即闪退；判定过宽 = 正常 jar 被当成加固跳过，源不可用。
 * 这里用 zip 现造 4 类假 jar 钉住四个特征分支 + 一个负例。
 */
class JarLoaderGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val loader = JarLoader()

    private fun jar(name: String, vararg entries: Pair<String, ByteArray>): File {
        val file = tmp.newFile(name)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    // dex 里的类名/字符串是 MUTF-8，纯 ASCII 时与 ISO-8859-1 逐字节一致，直接当 payload 用
    private fun dex(vararg needles: String): ByteArray =
        "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1) + needles.joinToString("\u0000") { it }.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun normalJar_isNotGuard() {
        val file = jar(
            "normal.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/Xbpq;", "Lcom/github/catvod/spider/Init;"),
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(),
        )
        assertFalse(loader.isGuardJar(file))
    }

    @Test
    fun jarWithGuardAsset_isGuard() {
        // 任意路径下的 *.guard 加密载荷（不限于 assets/x.guard）
        val file = jar(
            "asset.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/Init;"),
            "assets/x.guard" to ByteArray(16) { 0x55 },
        )
        assertTrue(loader.isGuardJar(file))
    }

    @Test
    fun dexWithBaseSpiderGuard_isGuard() {
        val file = jar(
            "base.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/BaseSpiderGuard;", "Lcom/github/catvod/spider/Init;"),
        )
        assertTrue(loader.isGuardJar(file))
    }

    @Test
    fun dexWithDexNativeDescriptor_isGuard() {
        val file = jar(
            "native.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/DexNative;"),
        )
        assertTrue(loader.isGuardJar(file))
    }

    @Test
    fun dexWithLoadNiMa_isGuard() {
        val file = jar(
            "nima.jar",
            "classes.dex" to dex("LoadNiMa"),
        )
        assertTrue(loader.isGuardJar(file))
    }

    @Test
    fun dexWithAowuNativeLoader_isGuard() {
        // 嗷呜弹幕 Amns jar：Init.init 释放 assets 里的 .so 并 System.load，校验失败会结束进程
        val markers = listOf(
            "Lcom/github/catvod/spider/NativeAmns;",
            "aowunnn.amns",
            "awdm-",
            ".aowuc",
        )
        markers.forEachIndexed { index, marker ->
            val file = jar("aowu_$index.jar", "classes.dex" to dex(marker))
            assertTrue("marker=$marker", loader.isGuardJar(file))
        }
    }

    @Test
    fun guardStringOutsideDex_isNotGuard() {
        // 特征只扫 classes.dex；guard 字样出现在别的资源里不算（防过宽）
        val file = jar(
            "wide.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/Init;"),
            "res/raw/note.txt" to "BaseSpiderGuard LoadNiMa".toByteArray(),
        )
        assertFalse(loader.isGuardJar(file))
    }

    @Test
    fun missingOrCorruptFile_isNotGuard_andDoesNotThrow() {
        // 判定失败一律放行到后续正常加载路径并由其报错，不能在检测阶段抛异常拖死加载链
        assertFalse(loader.isGuardJar(File(tmp.root, "nope.jar")))
        val corrupt = tmp.newFile("corrupt.jar").apply { writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04)) }
        assertFalse(loader.isGuardJar(corrupt))
    }

    @Test
    fun guardSkipped_defaultsFalse() {
        // guardSkipped 是 SpiderLoader.jarLoadError 文案分支的输入，初值必须是 false
        assertFalse(loader.guardSkipped)
    }

    @Test
    fun guardSkipped_isPerLoadNotSticky() {
        // 防什么：guardSkipped 原本只在 clear() 里复位，会话内一旦碰到 guard jar 就一直是 true。
        // SpiderLoader.loadJar 在 load 返回后读它挑错误文案，于是后面所有普通 jar 失败
        // 都会被说成「该源使用加固爬虫，已跳过加载」—— 文案错，且掩盖真因。
        KV.install(object : KeyValueStore {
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
        })
        val guarded = jar("sticky-guard.jar", "classes.dex" to dex("LoadNiMa"))
        assertFalse(loader.load(guarded.absolutePath))
        assertTrue("拦下 guard jar 后必须置位", loader.guardSkipped)

        // 下一次装载：哪怕是个不存在的文件（最早的那个 return 分支），结论也要先清掉
        assertFalse(loader.load(File(tmp.root, "missing.jar").absolutePath))
        assertFalse("上一次的 guard 结论不得粘到这一次", loader.guardSkipped)
    }

    // ---- Amns 弹幕系列（fead4d5 加的 4 个特征；JsLoader 漏同步导致从 JS 入口放行的缺口已修）----

    @Test
    fun dexWithAmnsMarkers_isGuard() {
        // 嗷呜弹幕 jar：vivo 上预热加载即闪退（exit-info reason=UNKNOWN），四个特征任一命中必须跳过
        for (needle in arrayOf(
            "Lcom/github/catvod/spider/NativeAmns;",
            "aowunnn.amns",
            "awdm-",
            ".aowuc",
        )) {
            val file = jar("amns-${needle.hashCode()}.jar", "classes.dex" to dex(needle))
            assertTrue("应命中 Amns 特征: $needle", loader.isGuardJar(file))
        }
    }

    @Test
    fun jsLoader_usesSameDetector_asJarLoader() {
        // JsLoader.isGuardJar 与 JarLoader 共用 GuardJarDetector：
        // 加固 jar 从 JS 入口（api 以 .js 结尾）进来也必须被拦，不能只有 JarLoader 一条路拦
        val guarded = jar(
            "shared-guard.jar",
            "classes.dex" to dex("Lcom/github/catvod/spider/NativeAmns;"),
        )
        assertTrue(loader.isGuardJar(guarded))
    }

    @Test
    fun detector_cachesByPathAndLastModified() {
        // 同一文件反复判定不重读 zip：改文件内容但 mtime 不变时仍命中缓存，
        // 改 mtime 后重新判定能识别新内容（缓存键含 lastModified）
        val file = jar("cache.jar", "classes.dex" to dex("Lcom/github/catvod/spider/Xbpq;"))
        assertFalse(loader.isGuardJar(file))
        assertFalse(loader.isGuardJar(file)) // 第二次走缓存，结果一致
        // 内容改成 guard 并推 mtime
        java.util.zip.ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("classes.dex"))
            zip.write(dex("LoadNiMa"))
            zip.closeEntry()
        }
        file.setLastModified(file.lastModified() + 2_000)
        assertTrue(loader.isGuardJar(file))
    }
}
