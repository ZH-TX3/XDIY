package com.github.catvod.crawler

import com.github.avbox.osc.util.AppLog
import java.io.File
import java.util.zip.ZipFile

/**
 * 加固（Guard）爬虫 jar 的统一判定。
 *
 * 这类 jar 的 Init.init() 会校验宿主包名，不匹配就 Process.killProcess(SIG 9)；
 * 我们还没做绕过，只能识别后跳过，避免整个 app 被杀。
 *
 * 判定特征（三家人各写一份的时代结束了——JarLoader / JsLoader 共用这一份）：
 * - zip 内有 `*.guard` 加密载荷条目
 * - classes.dex 里含 guard 类签名：BaseSpiderGuard / DexNative / LoadNiMa / Amns 系列
 *
 * 带缓存：load 路径会对同一个 jar 反复调用（换源/预热/WarmQueue），
 * 结果按 absolutePath+lastModified 缓存，文件没变就不重读 zip。
 */
object GuardJarDetector {

    private val DEX_MARKERS = arrayOf(
        "BaseSpiderGuard",
        "Lcom/github/catvod/spider/DexNative;",
        "LoadNiMa",
        // 嗷呜弹幕 Amns 系列 native loader：Init.init() 从 assets 释放 .so 并 System.load，
        // 其防移植校验会直接结束进程（vivo exit-info: reason=UNKNOWN）。
        "Lcom/github/catvod/spider/NativeAmns;",
        "aowunnn.amns",
        "awdm-",
        ".aowuc",
    )

    private data class CacheKey(val path: String, val lastModified: Long)

    private val cache = java.util.concurrent.ConcurrentHashMap<CacheKey, Boolean>()

    fun isGuardJar(file: File): Boolean {
        val key = CacheKey(file.absolutePath, file.lastModified())
        cache[key]?.let { return it }
        val result = detect(file)
        cache[key] = result
        return result
    }

    private fun detect(file: File): Boolean {
        return try {
            ZipFile(file).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name.endsWith(".guard")) return true
                    if (entry.name == "classes.dex") {
                        val text = String(zip.getInputStream(entry).readBytes(), Charsets.ISO_8859_1)
                        if (DEX_MARKERS.any { text.contains(it) }) return true
                    }
                }
                false
            }
        } catch (th: Throwable) {
            AppLog.e("GuardJarDetector", th)
            false
        }
    }
}
