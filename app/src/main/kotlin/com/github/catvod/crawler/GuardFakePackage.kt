package com.github.catvod.crawler

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources

/**
 * guard（加固）jar 伪包名实验替身。
 *
 * 背景：fty / wex 系 guard jar 的 Init.init(Context) 会校验宿主包名，不匹配就
 * native 层 Process.sendSignal(SIG 9) 杀进程。JarLoader 现在只能整包跳过（137/49 站不可用）。
 *
 * 为什么是 Application 而不是 ContextWrapper：
 * dex 反汇编 cspx/classes.dex 的 Init.init 首条实质指令是
 *   check-cast v1, Landroid/app/Application   （classes.dex 006096）
 * 也就是它把入参直接当 Application 用（还要 iput 到 Init 的 Application 字段，
 * 后续 DexNative.getLoader 用的是这个字段）。ContextWrapper 不是 Application，
 * 会在这一行抛 ClassCastException，根本走不到 native 校验。
 * 所以替身必须继承 Application，只覆写 getPackageName() / getPackageManager()
 * 等少数几个与包名相关的方法，其余一律委托给真 Application。
 *
 * 注意：这里只改「java 层看到的包名」，拿不到真正的白名单（白名单常量在 .so 的
 * .mytext 段，是 OLLVM datadiv 加密字符串，运行时才解码）。因此候选包名靠试。
 */
object GuardFakePackage {

    /**
     * 常见 TVBox 壳包名候选。fty/wex guard 显然只对「它出声明的那些宿主」放行，
     * 开源 TVBox 系最常被引用的就是这三个。
     */
    val CANDIDATES: List<String> = listOf(
        "com.fongmi.android.tv",
        "com.tvbox.one",
        "com.github.catvod.tvbox",
    )

    /**
     * 造一个「包名是 fakePackage」的 Application 替身。
     *
     * 只覆写 Context 上与包名/安装信息相关的方法，其余请求全部转发给 delegate，
     * 避免破坏 guard 里其它对 getCacheDir / getFilesDir / getAssets 等的调用。
     */
    fun wrap(delegate: Application, fakePackage: String): Application {
        return FakePackageApplication(delegate, fakePackage)
    }

    private class FakePackageApplication(
        private val delegate: Application,
        private val fakePackage: String,
    ) : Application() {

        override fun getPackageName(): String = fakePackage

        override fun getApplicationContext(): Context = this

        override fun getResources(): Resources = delegate.resources

        override fun getAssets(): AssetManager = delegate.assets

        override fun getCacheDir() = delegate.cacheDir

        override fun getFilesDir() = delegate.filesDir

        override fun getCodeCacheDir() = delegate.codeCacheDir

        override fun getNoBackupFilesDir() = delegate.noBackupFilesDir

        override fun getExternalFilesDir(type: String?) = delegate.getExternalFilesDir(type)

        override fun getClassLoader(): ClassLoader = delegate.classLoader

    }
}
