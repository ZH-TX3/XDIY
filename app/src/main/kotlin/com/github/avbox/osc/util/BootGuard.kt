package com.github.avbox.osc.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.KVKeys
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList

object BootGuard {

    private const val QUICK_CRASH_MS = 10_000L

    private const val ATTEMPT_WINDOW_MS = 10 * 60_000L

    private const val STABLE_RUN_MS = 10 * 60_000L

    private const val MAX_LOAD_ATTEMPTS = 3

    private const val EXIT_CRASH_WINDOW_MS = 8_000L

    private const val ENTRY_SEPARATOR = '\t'

    private const val CRASH_MARKER_NAME = "boot_crash.marker"

    const val SCOPE_VOD = "vod"

    const val SCOPE_LIVE = "live"

    private val IGNORABLE_FRAME_PREFIXES = arrayOf(
            "android.", "androidx.", "java.", "javax.", "kotlin.", "kotlinx.", "dalvik.", "libcore.",
            "com.google.android.", "com.android.internal.", "com.github.avbox.osc.",
            "okhttp3.", "okio.", "coil3."
    )

    private const val MAX_THROWABLE_CHAIN = 32

    @JvmStatic
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (looksSourceRelatedSafely(throwable)) {
                writeCrashMarker()
            } else {
                AppLog.i("echo-boot-guard: crash unrelated to source, marker skipped")
            }
            if (previous != null) previous.uncaughtException(thread, throwable)
        }
    }

    // 爬虫 jar 的防移植逻辑会直接 System.exit(0)（logcat: "System.exit called, status: 0"），
    // 进程自杀的 exit reason 是 REASON_EXIT_SELF，Java 层 catch 不到，Android 也不让装 SecurityManager。
    // 所以只能靠下一次启动时从 exit-info 认出它，停用该源 + 自动换到可用源。
    @JvmStatic
    fun isAbnormalExitReason(reason: Int): Boolean {
        return when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR -> true
            else -> false
        }
    }

    @JvmStatic
    fun pickFallbackUrl(disabledUrl: String?, history: List<String>, subscribes: List<String>, disabled: List<String>): String {
        val bad = (disabledUrl ?: "").trim { it <= ' ' }
        for (raw in history) {
            val url = (raw ?: "").trim { it <= ' ' }
            if (isUsableFallback(url, bad, disabled)) return url
        }
        for (line in subscribes) {
            val url = HistoryHelper.apiLineUrl(line)
            if (isUsableFallback(url, bad, disabled)) return url
        }
        return ""
    }

    private fun isUsableFallback(url: String, bad: String, disabled: List<String>): Boolean {
        if (url.isEmpty() || url == bad) return false
        return !disabled.contains(url)
    }

    @JvmStatic
    fun pickFallbackSource(disabledUrl: String?): String {
        try {
            val subscribes: List<String> = KV.get(KVKeys.SUBSCRIBE_LIST, ArrayList<String>())
            val history: List<String> = KV.get(KVKeys.API_HISTORY, ArrayList<String>())
            return pickFallbackUrl(disabledUrl, history, subscribes, disabledSources())
        } catch (th: Throwable) {
            return ""
        }
    }

    private fun writeCrashMarker() {
        try {
            val file = crashMarkerFile()
            if (file == null) return
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            FileOutputStream(file).use { out ->
                out.write(java.lang.String.valueOf(SystemClock.elapsedRealtime()).toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun looksSourceRelated(throwable: Throwable?): Boolean {
        if (throwable == null) return true
        val chain = ArrayList<Throwable>()
        collectThrowables(throwable, chain)
        var sawFrame = false
        for (item in chain) {
            val frames = item.stackTrace
            if (frames == null) continue
            for (frame in frames) {
                if (frame == null) continue
                sawFrame = true
                val className = frame.className
                if (className == null || !isIgnorableFrame(className)) return true
            }
        }
        return !sawFrame
    }

    private fun looksSourceRelatedSafely(throwable: Throwable?): Boolean {
        try {
            return looksSourceRelated(throwable)
        } catch (ignored: Throwable) {
            return true
        }
    }

    private fun collectThrowables(throwable: Throwable?, out: ArrayList<Throwable>) {
        if (throwable == null || out.size >= MAX_THROWABLE_CHAIN || out.contains(throwable)) return
        out.add(throwable)
        try {
            for (suppressed in throwable.suppressed) collectThrowables(suppressed, out)
        } catch (ignored: Throwable) {
        }
        collectThrowables(throwable.cause, out)
    }

    private fun isIgnorableFrame(className: String): Boolean {
        for (prefix in IGNORABLE_FRAME_PREFIXES) {
            if (className.startsWith(prefix)) return true
        }
        return false
    }

    private fun crashMarkerFile(): File? {
        try {
            return File(requireNotNull(AppContextHolder.context()) { "app context not initialized" }.filesDir, CRASH_MARKER_NAME)
        } catch (e: Throwable) {
            return null
        }
    }

    private fun takeCrashMarkerElapsed(): Long {
        try {
            val file = crashMarkerFile()
            if (file == null || !file.exists()) return -1L
            val buf = ByteArray(32)
            var len = 0
            FileInputStream(file).use { input ->
                len = input.read(buf)
            }
            var value = -1L
            if (len > 0) {
                try {
                    value = java.lang.Long.parseLong(String(buf, 0, len, StandardCharsets.UTF_8).trim { it <= ' ' })
                } catch (ignored: NumberFormatException) {
                    value = -1L
                }
            }
            //noinspection ResultOfMethodCallIgnored
            file.delete()
            return value
        } catch (e: Throwable) {
            return -1L
        }
    }

    @JvmStatic
    fun onJarLoadStart(jarUrl: String, scope: String?) {
        try {
            if (isEmpty(jarUrl)) return
            if (!isEmpty(scope)) KV.put(KVKeys.BOOT_LOADING_SCOPE, scope)
            recordCurrentSource()
            val now = System.currentTimeMillis()
            KV.put(KVKeys.BOOT_LOAD_START_ELAPSED, SystemClock.elapsedRealtime())
            // 看门狗归因锚点：记录「最后一个发起装载的 jar」。与 BOOT_LOADING_JAR 不同，
            // 稳定运行复位不清掉——播放中途被 use-time guard 杀死时，装载可能已过去几分钟，
            // 归因只能靠这个持久锚点 + exit-info 时间窗。
            KV.put(KVKeys.BOOT_LAST_LOADED_JAR, jarUrl)
            val previous = KV.get(KVKeys.BOOT_LOADING_JAR, "")
            val lastAttemptAt = KV.get(KVKeys.BOOT_LAST_ATTEMPT_AT, 0L)
            val stale = lastAttemptAt > 0 && now - lastAttemptAt > ATTEMPT_WINDOW_MS
            val count = if (previous == jarUrl && !stale) KV.get(KVKeys.BOOT_LOADING_COUNT, 0L) + 1L else 1L
            KV.put(KVKeys.BOOT_LOADING_COUNT, count)
            KV.put(KVKeys.BOOT_LOADING_JAR, jarUrl)
            KV.put(KVKeys.BOOT_LAST_ATTEMPT_AT, now)
        } catch (ignored: Throwable) {
        }
    }

    // 播放心跳：播放内核每 5 秒采样进度时调用（PlaybackProgressSampler.sample）。
    // 每次都写 mmkv——进程被 SIGKILL 后时间戳留在盘上，下次启动与 ApplicationExitInfo
    // 的死亡时间比对：死亡时刻若落在心跳活跃窗口内 → 「播放中被杀」实锤。
    // 注意只有「真正在播」才跳（PLAYING 态才写进度），暂停/后台音频不跳——
    // 后台音频不算「正在消费内容」，误判会把切后台的锅栽给 jar。
    @JvmStatic
    fun onPlaybackHeartbeat() {
        try {
            KV.put(KVKeys.BOOT_PLAYING_TICK_AT, System.currentTimeMillis())
        } catch (ignored: Throwable) {
        }
    }

    private const val HEARTBEAT_ACTIVE_WINDOW_MS = 15_000L

    // 播放中被杀判定（guard SIGKILL / System.exit 场景）：
    // 证据链 = ApplicationExitInfo 里的异常退出记录（REASON_EXIT_SELF / SIGNALED /
    // CRASH / CRASH_NATIVE / ANR）+ 最后播放心跳距死亡时间戳 < 15 秒（心跳 5 秒一跳，
    // 15 秒容下两次丢失 + 时钟偏差）。
    // SIGKILL 不留任何 Java 层痕迹，这套持久化证据是唯一的归因手段。
    // 心跳在播放停止/暂停后不再更新，死亡时间若超出心跳窗口即判为「非播放期死亡」，不误杀。
    private fun killedDuringPlayback(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val context = AppContextHolder.context() ?: return false
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val exits = try {
                manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            } catch (e: Throwable) {
                return false
            }
            if (exits == null || exits.isEmpty()) return false
            val tickAt = KV.get(KVKeys.BOOT_PLAYING_TICK_AT, 0L)
            if (tickAt <= 0) return false
            for (exit in exits) {
                if (exit == null) continue
                // 只认「最近一次」异常退出（列表按时间倒序）：归因必须针对本次进程的死亡
                if (!isAbnormalExitReason(exit.reason)) continue
                // 死亡时刻落在最后一次播放心跳的活跃窗口内 → 播放中被杀；
                // 时间戳偏早 15 秒内也认（exit.timestamp 精度粗，且采样间隔 5 秒）
                val delta = exit.timestamp - tickAt
                return delta >= -HEARTBEAT_ACTIVE_WINDOW_MS && delta <= HEARTBEAT_ACTIVE_WINDOW_MS * 2
            }
            false
        } catch (ignored: Throwable) {
            false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val stableReset = Runnable {
        try {
            KV.put(KVKeys.BOOT_LOADING_JAR, "")
            KV.put(KVKeys.BOOT_LOADING_COUNT, 0L)
            KV.put(KVKeys.BOOT_LOADING_SCOPE, "")
            // 稳定运行满 10 分钟：清掉播放心跳。 BOOT_LAST_LOADED_JAR 保留——
            // 播放中被杀的归因窗口长于稳定运行间隔，锚点不能清。
            KV.put(KVKeys.BOOT_PLAYING_TICK_AT, 0L)
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun scheduleStableRunReset() {
        try {
            mainHandler.removeCallbacks(stableReset)
            mainHandler.postDelayed(stableReset, STABLE_RUN_MS)
        } catch (ignored: Throwable) {
        }
    }

    private fun recordCurrentSource() {
        val vod = KV.get(KVKeys.API_URL, "")
        val live = KV.get(KVKeys.LIVE_API_URL, "")
        KV.put(KVKeys.BOOT_VOD_SOURCE, resolveSourceUrl(
                vod, KV.get(KVKeys.API_LINE_SOURCE, ""), HistoryHelper.isApiLineUrl(vod)))
        KV.put(KVKeys.BOOT_LIVE_SOURCE, resolveSourceUrl(
                live, KV.get(KVKeys.LIVE_API_LINE_SOURCE, ""), HistoryHelper.isLiveApiLineUrl(live)))
    }

    @JvmStatic
    fun resolveSourceUrl(active: String?, lineSource: String?, activeIsLine: Boolean): String {
        val value = active ?: ""
        val source = lineSource ?: ""
        if (!activeIsLine || source.isEmpty()) return value
        return source
    }

    @JvmStatic
    fun disableBootLoopingSource(): String {
        try {
            // 播放死亡检查放在 BOOT_LOADING_JAR 早退之前：
            // 稳定运行复位会把 BOOT_LOADING_JAR 清空，但播放中被杀可能发生在清空之后
            // （看视频超过 10 分钟），归因只能靠 BOOT_LAST_LOADED_JAR 锚点 + 心跳证据。
            val playbackKill = killedDuringPlayback()
            val loading = KV.get(KVKeys.BOOT_LOADING_JAR, "")
            if (isEmpty(loading) && !playbackKill) {
                KV.put(KVKeys.BOOT_LOADING_COUNT, 0L)
                return ""
            }
            val jar = if (isEmpty(loading)) KV.get(KVKeys.BOOT_LAST_LOADED_JAR, "") ?: "" else loading
            if (isEmpty(jar)) return ""
            val crashElapsed = takeCrashMarkerElapsed()
            val count = KV.get(KVKeys.BOOT_LOADING_COUNT, 0L)
            val loadStartElapsed = KV.get(KVKeys.BOOT_LOAD_START_ELAPSED, 0L)
            val startupCrash = crashedDuringStartup(crashElapsed, loadStartElapsed)
            val nativeCrash = crashElapsed <= 0 && exitedWithCrashSinceJarLoad()
            // 播放中被杀优先判定：不等 MAX_LOAD_ATTEMPTS 循环计数，播放期死一次即拉黑。
            // 归因 jar 用 BOOT_LAST_LOADED_JAR（锚点），它可能是几天前装载的，
            // 与 BOOT_LOADING_JAR（本次启动的循环计数对象）职责不同。
            val looping = playbackKill || startupCrash || nativeCrash || (crashElapsed > 0 && count >= MAX_LOAD_ATTEMPTS)
            if (!looping) return ""
            val blameJar = if (playbackKill) KV.get(KVKeys.BOOT_LAST_LOADED_JAR, jar) ?: jar else jar
            AppLog.i("echo-boot-guard: disable looping jar attempt=" + count
                    + " startupCrash=" + startupCrash + " nativeCrash=" + nativeCrash
                    + " playbackKill=" + playbackKill + " jar=" + blameJar)
            val disabled = disableRecordedSource(blameJar)
            KV.put(KVKeys.BOOT_LOADING_JAR, "")
            KV.put(KVKeys.BOOT_LOADING_COUNT, 0L)
            KV.put(KVKeys.BOOT_LOAD_START_ELAPSED, 0L)
            KV.put(KVKeys.BOOT_LOADING_SCOPE, "")
            KV.put(KVKeys.BOOT_PLAYING_TICK_AT, 0L)
            // 归因完成，清掉锚点，避免同一路径 jar 被后续启动反复拉黑
            KV.put(KVKeys.BOOT_LAST_LOADED_JAR, "")
            return if (disabled) blameJar else ""
        } catch (e: Throwable) {
            AppLog.i("echo-boot-guard failed: " + e.message)
            return ""
        }
    }

    private fun exitedWithCrashSinceJarLoad(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val lastAttempt = KV.get(KVKeys.BOOT_LAST_ATTEMPT_AT, 0L)
        if (lastAttempt <= 0) return false
        val context = AppContextHolder.context() ?: return false
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val exits = try {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
        } catch (e: Throwable) {
            return false
        }
        if (exits == null) return false
        for (exit in exits) {
            if (exit == null) continue
            if (!withinLoadWindow(exit.timestamp, lastAttempt)) continue
            if (isAbnormalExitReason(exit.reason)) return true
        }
        return false
    }

    @JvmStatic
    fun shouldDisable(jar: String?, count: Long, crashElapsed: Long, startupCrash: Boolean): Boolean {
        if (isEmpty(jar) || crashElapsed <= 0) return false
        return startupCrash || count >= MAX_LOAD_ATTEMPTS
    }

    @JvmStatic
    fun crashedDuringStartup(crashElapsed: Long, loadStartElapsed: Long): Boolean {
        return loadStartElapsed > 0 && crashElapsed >= loadStartElapsed
                && crashElapsed - loadStartElapsed <= QUICK_CRASH_MS
    }

    @JvmStatic
    fun withinLoadWindow(exitedAt: Long, lastAttempt: Long): Boolean {
        if (lastAttempt <= 0 || exitedAt < lastAttempt) return false
        return exitedAt - lastAttempt <= EXIT_CRASH_WINDOW_MS
    }

    @JvmStatic
    fun pickSource(scope: String?, liveSource: String?, vodSource: String?): String {
        val live = liveSource ?: ""
        val vod = vodSource ?: ""
        return when {
            scope == SCOPE_LIVE -> if (!live.isEmpty()) live else vod
            scope == SCOPE_VOD -> if (!vod.isEmpty()) vod else live
            !live.isEmpty() -> live
            else -> vod
        }
    }

    private fun isEmpty(text: String?): Boolean {
        return text == null || text.length == 0
    }

    private fun disableRecordedSource(jar: String): Boolean {
        val scope = KV.get(KVKeys.BOOT_LOADING_SCOPE, "")
        val liveSource = KV.get(KVKeys.BOOT_LIVE_SOURCE, "")
        val vodSource = KV.get(KVKeys.BOOT_VOD_SOURCE, "")
        val source = pickSource(scope, liveSource, vodSource)
        val recorded = !isEmpty(source)
        if (recorded) {
            rememberDisabled(source, jar)
            KV.put(KVKeys.BOOT_SAFE_DISABLED, source)
            applyBootFallback(source)
        } else {
            AppLog.i("echo-boot-guard: no source recorded, jar stays enabled")
        }
        KV.put(KVKeys.BOOT_VOD_SOURCE, "")
        KV.put(KVKeys.BOOT_LIVE_SOURCE, "")
        return recorded
    }

    private fun applyBootFallback(disabledSource: String) {
        try {
            val next = pickFallbackSource(disabledSource)
            if (next.isEmpty()) {
                AppLog.i("echo-boot-guard: no fallback source")
                return
            }
            val vod = KV.get(KVKeys.API_URL, "")
            if (vod == disabledSource) {
                KV.put(KVKeys.API_URL, next)
                HistoryHelper.setApiHistory(next)
                HistoryHelper.clearApiLineList()
            }
            val live = KV.get(KVKeys.LIVE_API_URL, "")
            if (live == disabledSource) {
                KV.put(KVKeys.LIVE_API_URL, next)
                HistoryHelper.setLiveApiHistory(next)
                HistoryHelper.clearLiveApiLineList()
            }
            AppLog.i("echo-boot-guard: fallback source=" + next)
        } catch (th: Throwable) {
            AppLog.i("echo-boot-guard: fallback failed " + th.message)
        }
    }

    @JvmStatic
    fun takeSafeDisabledNotice(): String {
        try {
            val url = KV.get(KVKeys.BOOT_SAFE_DISABLED, "")
            if (!url.isEmpty()) KV.put(KVKeys.BOOT_SAFE_DISABLED, "")
            return url
        } catch (ignored: Throwable) {
            return ""
        }
    }

    @JvmStatic
    fun isDisabledSource(url: String?): Boolean {
        if (isEmpty(url)) return false
        val value = url ?: return false
        try {
            return disabledSources().contains(value.trim { it <= ' ' })
        } catch (ignored: Throwable) {
            return false
        }
    }

    @JvmStatic
    fun disabledSources(): ArrayList<String> {
        try {
            return ArrayList<String>(KV.get(KVKeys.BOOT_DISABLED_SOURCES, ArrayList<String>()))
        } catch (ignored: Throwable) {
            return ArrayList()
        }
    }

    @JvmStatic
    fun disabledJars(): ArrayList<String> {
        val jars = ArrayList<String>()
        try {
            for (entry in disabledJarEntries()) {
                val jar = entryJar(entry)
                if (!jar.isEmpty() && !jars.contains(jar)) jars.add(jar)
            }
        } catch (ignored: Throwable) {
        }
        return jars
    }

    @JvmStatic
    fun isJarDisabled(path: String?): Boolean {
        if (isEmpty(path)) return false
        val value = path ?: return false
        return disabledJars().contains(value.trim { it <= ' ' })
    }

    @JvmStatic
    fun enableSource(url: String?) {
        if (isEmpty(url)) return
        try {
            KV.put(KVKeys.BOOT_DISABLED_SOURCES, removeDisabledSource(disabledSources(), url))
            KV.put(KVKeys.BOOT_DISABLED_JARS, removeDisabledJar(disabledJarEntries(), url))
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun dropJarsUnder(prefix: String?) {
        if (isEmpty(prefix)) return
        val raw = prefix?.trim { it <= ' ' } ?: return
        val value = if (raw.endsWith(File.separator)) raw else raw + File.separator
        try {
            val kept = ArrayList<String>()
            for (entry in disabledJarEntries()) {
                val jar = entryJar(entry)
                if (jar.isNotEmpty() && jar.startsWith(value)) continue
                kept.add(entry)
            }
            KV.put(KVKeys.BOOT_DISABLED_JARS, kept)
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun forgetSources(urls: Collection<String>?) {
        if (urls == null || urls.isEmpty()) return
        try {
            var list = disabledSources()
            var jars = disabledJarEntries()
            for (url in urls) {
                list = removeDisabledSource(list, url)
                jars = removeDisabledJar(jars, url)
            }
            KV.put(KVKeys.BOOT_DISABLED_SOURCES, list)
            KV.put(KVKeys.BOOT_DISABLED_JARS, jars)
        } catch (ignored: Throwable) {
        }
    }

    private fun rememberDisabled(url: String?, jar: String?) {
        try {
            if (!isEmpty(url)) KV.put(KVKeys.BOOT_DISABLED_SOURCES, addDisabledSource(disabledSources(), url))
            if (!isEmpty(jar)) KV.put(KVKeys.BOOT_DISABLED_JARS, addDisabledJar(disabledJarEntries(), url, jar))
        } catch (ignored: Throwable) {
        }
    }

    private fun disabledJarEntries(): ArrayList<String> {
        try {
            return ArrayList<String>(KV.get(KVKeys.BOOT_DISABLED_JARS, ArrayList<String>()))
        } catch (ignored: Throwable) {
            return ArrayList()
        }
    }

    private fun entryJar(entry: String?): String {
        if (entry == null) return ""
        val index = entry.indexOf(ENTRY_SEPARATOR)
        return if (index < 0) "" else entry.substring(index + 1).trim { it <= ' ' }
    }

    private fun entryUrl(entry: String?): String {
        if (entry == null) return ""
        val index = entry.indexOf(ENTRY_SEPARATOR)
        return if (index < 0) entry.trim { it <= ' ' } else entry.substring(0, index).trim { it <= ' ' }
    }

    @JvmStatic
    fun addDisabledJar(list: ArrayList<String>?, url: String?, jar: String?): ArrayList<String> {
        val next = ArrayList<String>(if (list == null) ArrayList<String>() else list)
        if (isEmpty(jar)) return next
        val path = jar?.trim { it <= ' ' } ?: return next
        val entry = (url ?: "").trim { it <= ' ' } + ENTRY_SEPARATOR + path
        if (!next.contains(entry)) next.add(entry)
        return next
    }

    @JvmStatic
    fun removeDisabledJar(list: ArrayList<String>?, url: String?): ArrayList<String> {
        if (list == null) return ArrayList()
        if (isEmpty(url)) return ArrayList<String>(list)
        val target = url?.trim { it <= ' ' } ?: return ArrayList<String>(list)
        val next = ArrayList<String>()
        for (entry in list) {
            if (entryUrl(entry) == target) continue
            next.add(entry)
        }
        return next
    }

    @JvmStatic
    fun addDisabledSource(list: ArrayList<String>?, url: String?): ArrayList<String> {
        val next = ArrayList<String>(if (list == null) ArrayList<String>() else list)
        if (isEmpty(url)) return next
        val value = url?.trim { it <= ' ' } ?: return next
        if (!next.contains(value)) next.add(value)
        return next
    }

    @JvmStatic
    fun removeDisabledSource(list: ArrayList<String>?, url: String?): ArrayList<String> {
        val next = ArrayList<String>(if (list == null) ArrayList<String>() else list)
        if (isEmpty(url)) return next
        next.remove(url?.trim { it <= ' ' } ?: return next)
        return next
    }
}

