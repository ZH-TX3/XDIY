package com.github.avbox.osc.api

import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Base64

import com.github.catvod.crawler.JarLoader
import com.github.catvod.crawler.JsLoader
import com.github.catvod.crawler.Spider
import com.github.catvod.crawler.SpiderNull
import com.github.catvod.crawler.python.IPyLoader
import com.github.avbox.osc.R
import com.github.avbox.osc.bean.SourceBean
import com.github.avbox.osc.data.PlaybackPorts
import com.github.avbox.osc.data.settings.DanmuSettingsStore
import com.github.avbox.osc.io.FileUtils
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.BootGuard
import com.github.avbox.osc.util.ConfigDefaults
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.LanguageManager
import com.github.avbox.osc.util.MD5
import com.github.avbox.osc.util.RegexUtils
import com.github.avbox.osc.util.AppContextHolder
import com.google.gson.JsonObject

import org.json.JSONObject

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.HashSet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class SpiderLoader {

    private fun str(resId: Int, vararg args: Any?): String {
        val app = AppContextHolder.context()
        return if (app == null) "" else LanguageManager.localized(app).getString(resId, *args)
    }

    private val jarLoader = JarLoader()
    private val jsLoader = JsLoader()
    private val pyLoader: IPyLoader = com.github.catvod.crawler.pyLoader()
    private val jarLoadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val jarLoadEpoch = LoadEpoch()

    @Volatile
    private var activeJarCall: okhttp3.Call? = null

    private val danmuSearchExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val warmedSearchSpiderKeys: MutableSet<String> = HashSet()

    var spider: String? = null
    var liveSpider: String = ""
    var currentLiveSpider: String? = null
        private set
    var currentPyKey: String? = ""
    var currentLivePyKey: String? = ""
        private set
    var jarCache: String = "true"

    suspend fun loadJar(useCache: Boolean, spider: String): String? = suspendCancellableCoroutine { cont ->
        loadJar(useCache, spider, object : ApiConfig.LoadConfigCallback {
            override fun success() {
                cont.resume(null)
            }

            override fun error(msg: String?) {
                cont.resume(msg)
            }
        }, 0, jarLoadEpoch.current())
    }

    fun invalidateJarLoads() {
        jarLoadEpoch.next()
        val call = activeJarCall
        if (call != null) {
            AppLog.debugI("echo-switch: cancel jar download")
            call.cancel()
        }
    }

    private fun isJarLoadStale(epoch: Long): Boolean = jarLoadEpoch.isStale(epoch)

    private interface JarLoadCallback {
        fun complete(success: Boolean)
    }

    private interface JarDownloadCallback {
        fun complete(file: File?, error: String?)
    }

    private fun jarLoadError(): String = jarLoadError(jarLoader.guardSkipped) { str(R.string.toast_jar_load_failed) }

    // 播放保护是否生效：三个信号任一为真即认为「正在消费内容」——
    // 前台播放页挂载 / 直播模式 / 媒体会话活跃（前台视频或后台音频，含暂停）。
    // 全部走 shared 层 PlaybackPorts，不直接依赖 player 包，避免 api→player 反向依赖。
    // 结果同步写进 jarLoader.playbackGuardActive：getSpider → parseJar 的 per-site jar
    // 路径不经过 loadJar，靠这个注入标志在爬虫层内自行拦截（爬虫层不反向依赖 api 包）。
    private fun isPlaybackProtectActive(): Boolean {
        val ports = PlaybackPorts.ports ?: return false
        val active = computePlaybackProtect(ports.hasAttachedPage(), ports.isLiveMode(), ports.hasActiveMediaSession())
        jarLoader.playbackGuardActive = active
        return active
    }

    private fun loadJarAsync(file: File?, callback: JarLoadCallback, epoch: Long) {
        jarLoadExecutor.execute(Runnable {
            if (isJarLoadStale(epoch)) {
                AppLog.debugI("echo-switch: drop stale jar load")
                mainHandler.post(Runnable {
                    callback.complete(false)
                })
                return@Runnable
            }
            if (file != null) BootGuard.onJarLoadStart(file.absolutePath, BootGuard.SCOPE_VOD)
            var success = false
            try {
                success = file != null && file.exists() && jarLoader.load(file.absolutePath)
            } catch (th: Throwable) {
                AppLog.e("echo---jar Loader threw exception: " + th.message)
            }
            if (success) BootGuard.scheduleStableRunReset()
            val result = success
            mainHandler.post(Runnable {
                callback.complete(result)
            })
        })
    }

    private fun downloadJarAsync(url: String, isJarInImg: Boolean, cache: File, callback: JarDownloadCallback, epoch: Long) {
        jarLoadExecutor.execute(Runnable {
            if (isJarLoadStale(epoch)) {
                AppLog.debugI("echo-switch: drop stale jar download")
                mainHandler.post(Runnable {
                    callback.complete(null, "stale")
                })
                return@Runnable
            }
            var result: File? = null
            var error: String? = ""
            var response: okhttp3.Response? = null
            var inputStream: InputStream? = null
            var outputStream: FileOutputStream? = null
            var call: okhttp3.Call? = null
            val temp = File(cache.absolutePath + ".tmp")
            try {
                val cacheDir = cache.parentFile
                if (cacheDir != null && !cacheDir.exists()) cacheDir.mkdirs()
                if (temp.exists()) temp.delete()
                val request = okhttp3.Request.Builder()
                        .url(url)
                        .build()
                var client: okhttp3.OkHttpClient? = HttpClients.defaultClient
                if (client == null) client = com.github.catvod.net.OkHttp.client()
                val jarCall = client.newCall(request)
                call = jarCall
                activeJarCall = jarCall
                response = jarCall.execute()
                if (!response.isSuccessful) {
                    error = "HTTP " + response.code
                } else if (response.body == null) {
                    error = "empty body"
                } else if (isJarInImg) {
                    val respData = response.body.string()
                    AppLog.i("echo---jar Response: " + respData)
                    val imgJar = getImgJar(respData)
                    if (imgJar == null || imgJar.size == 0) {
                        error = "empty img jar"
                    } else {
                        val output = FileOutputStream(temp)
                        outputStream = output
                        output.write(imgJar)
                        output.flush()
                        closeQuietly(output)
                        outputStream = null
                        result = replaceCache(temp, cache)
                    }
                } else {
                    val input = response.body.byteStream()
                    inputStream = input
                    val output = FileOutputStream(temp)
                    outputStream = output
                    val buffer = ByteArray(16384)
                    var bytesRead = input.read(buffer)
                    while (bytesRead != -1) {
                        output.write(buffer, 0, bytesRead)
                        bytesRead = input.read(buffer)
                    }
                    output.flush()
                    closeQuietly(output)
                    outputStream = null
                    result = replaceCache(temp, cache)
                }
            } catch (th: Throwable) {
                error = th.message
            } finally {
                if (call != null && activeJarCall === call) activeJarCall = null
                closeQuietly(inputStream)
                closeQuietly(outputStream)
                if (response != null) closeQuietly(response.body)
                if (result == null && temp.exists()) temp.delete()
            }
            if (isJarLoadStale(epoch)) {
                AppLog.debugI("echo-switch: discard stale jar download")
                result = null
                error = "stale"
            }
            val finalResult = result
            val finalError = error
            mainHandler.post(Runnable {
                callback.complete(finalResult, finalError)
            })
        })
    }

    private fun replaceCache(temp: File, cache: File): File {
        val parent = cache.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        if (cache.exists() && !cache.delete()) {
            AppLog.i("echo---delete old jar cache failed:" + cache.absolutePath)
        }
        if (!temp.renameTo(cache)) {
            FileUtils.copyFile(temp, cache)
            temp.delete()
        }
        return cache
    }

    private fun getImgJar(body: String): ByteArray? {
        val pattern = RegexUtils.getPattern("[A-Za-z0-9]{8}\\*\\*")
        val matcher = pattern.matcher(body)
        var body = body
        if (matcher.find()) {
            body = body.substring(body.indexOf(matcher.group()) + 10)
            return Base64.decode(body, Base64.DEFAULT)
        }
        return "".toByteArray(Charset.defaultCharset())
    }

    private fun loadJar(useCache: Boolean, spider: String, callback: ApiConfig.LoadConfigCallback, retryCount: Int, epoch: Long) {
        if (isJarLoadStale(epoch)) {
            AppLog.debugI("echo-switch: abort stale jar load")
            callback.error(jarLoadError())
            return
        }
        // 播放保护：播放中禁止装载「从未装载过的新 jar」。
        // 第三方 guard jar 的 Init.init() 校验宿主包名失败会 native 层 SIGKILL 整个进程，
        // 播放被杀的代价比「新源暂时用不了」高得多。这里只拦非用户主动路径：
        // 配置自动刷新（AppBootstrap.applyRefreshedConfig）走 useCache=false 的重载；
        // 用户在播放页主动切源时页面必然处于播放状态且意图明确，但切源走的是
        // clearLoader → loadJar 链，加载的仍是「新 jar」——为不堵死主动切源，
        // 以「该 jar 是否已在加载器缓存」为分界：已在缓存 → 放行（用户切回已知源不受影响）；
        // 不在缓存 → 挂起本次装载，下载动作也不做，配置缓存已落盘，退出播放后重新进页自动补载。
        if (isPlaybackProtectActive() && !jarLoader.hasJarLoaded(spider)) {
            AppLog.i("echo-playback-guard: defer jar load during playback url=" + RegexUtils.getPattern(";md5;").split(spider)[0])
            callback.error(PLAYBACK_DEFERRED_MSG)
            return
        }
        val urls = RegexUtils.getPattern(";md5;").split(spider)
        var jarUrl = urls[0]
        val md5 = if (urls.size > 1) urls[1].trim { it <= ' ' } else ""
        val cache = File(FileUtils.spiderJarDir(), MD5.string2MD5(jarUrl) + ".jar")

        if (cache.exists() && BootGuard.isJarDisabled(cache.absolutePath)) {
            AppLog.i("echo-boot-guard: skip disabled jar " + cache.absolutePath)
            callback.success()
            return
        }

        if (!md5.isEmpty() || useCache) {
            if (cache.exists() && (useCache || MD5.fileMd5(cache).equals(md5, ignoreCase = true))) {
                if (cache.exists()) {
                    loadJarAsync(cache, object : JarLoadCallback {
                        override fun complete(success: Boolean) {
                            if (success) {
                                callback.success()
                            } else {
                                callback.error(jarLoadError())
                            }
                        }
                    }, epoch)
                    return
                }
                if (jarLoader.load(cache.absolutePath)) {
                    callback.success()
                } else {
                    callback.error(jarLoadError())
                }
                return
            }
        } else {
            if (jarCache.toBoolean() && cache.exists() && !FileUtils.isWeekAgo(cache)) {
                AppLog.i("echo-load jar jarCache:" + jarUrl)
                if (cache.exists()) {
                    loadJarAsync(cache, object : JarLoadCallback {
                        override fun complete(success: Boolean) {
                            if (success) {
                                callback.success()
                            } else {
                                loadJar(false, spider, callback, retryCount, epoch)
                            }
                        }
                    }, epoch)
                    return
                }
                if (jarLoader.load(cache.absolutePath)) {
                    callback.success()
                    return
                }
            }
        }

        val isJarInImg = jarUrl.startsWith("img+")
        jarUrl = jarUrl.replace("img+", "")
        AppLog.i("echo-load jar start:" + jarUrl)
        val requestUrl = jarUrl
        downloadJarAsync(requestUrl, isJarInImg, cache, object : JarDownloadCallback {
            private fun retryLoad(reason: String): Boolean {
                // 加固 jar 重试也是白下，直接返回让上层拿到 guard 跳过文案
                if (jarLoader.guardSkipped) return false
                if (retryCount >= LOAD_JAR_MAX_RETRY) return false
                if (isJarLoadStale(epoch)) {
                    AppLog.debugI("echo-switch: abort stale jar retry")
                    return false
                }
                if (cache.exists() && !cache.delete()) {
                    AppLog.i("echo---delete bad jar cache failed:" + cache.absolutePath)
                }
                AppLog.i("echo---retry load jar reason:" + reason + " url:" + requestUrl + " retry:" + (retryCount + 1))
                loadJar(false, spider, callback, retryCount + 1, epoch)
                return true
            }

            override fun complete(file: File?, error: String?) {
                if (file == cache) {
                    loadJarAsync(file, object : JarLoadCallback {
                        override fun complete(success: Boolean) {
                            if (success) {
                                AppLog.i("echo---load-jar-success")
                                callback.success()
                            } else {
                                AppLog.e("echo---jar Loader returned false")
                                if (retryLoad("loader_false")) return
                                callback.error(jarLoadError())
                            }
                        }
                    }, epoch)
                    return
                }
                if (!TextUtils.isEmpty(error)) {
                    AppLog.i("echo---jar Request failed: " + error)
                }
                if (cache.exists()) {
                    loadJarAsync(cache, object : JarLoadCallback {
                        override fun complete(success: Boolean) {
                            if (success) {
                                callback.success()
                            } else {
                                if (retryLoad("request_error")) return
                                callback.error(str(R.string.toast_network_error))
                            }
                        }
                    }, epoch)
                    return
                }
                if (retryLoad("request_error")) return
                callback.error(str(R.string.toast_network_error))
            }
        }, epoch)
    }

    fun getCSP(sourceBean: SourceBean): Spider {
        val api = sourceBean.api ?: ""
        // 刷新播放保护闸门：getSpider → parseJar 的 per-site jar 加载靠这个标志拦截
        isPlaybackProtectActive()
        // 弹幕默认关闭：Amns/嗷呜弹幕壳 jar 的 Init.init 会释放 native .so 并 System.load，
        // 防移植校验失败会直接结束进程（换源预热加载即闪退）。关闭时不下载、不加载、不初始化。
        if (shouldSkipDanmuSource(DanmuSettingsStore.current.open, api, sourceBean.jar)) {
            AppLog.i("echo-danmu: skip amns source (danmaku off) key=" + sourceBean.key + " api=" + api)
            return SpiderNull()
        }
        if (api.endsWith(".js") || api.contains(".js?")) {
            currentPyKey = ""
            return jsLoader.getSpider(sourceBean.key, sourceBean.api, sourceBean.ext, sourceBean.jar)
        } else if (api.contains(".py")) {
            currentPyKey = sourceBean.key
            pyLoader.setRecentPyKey(currentPyKey)
            return pyLoader.getSpider(requireNotNull(sourceBean.key) { "source key missing" }, sourceBean.api, sourceBean.ext)
        } else {
            currentPyKey = ""
            return jarLoader.getSpider(sourceBean.key, sourceBean.api, sourceBean.ext, sourceBean.jar)
        }
    }

    fun pySpider(key: String?, api: String?, ext: String?): Spider {
        val keyValue = requireNotNull(key) { "py spider key missing" }
        val result = pyLoader.getSpider(keyValue, api, ext)
        pyLoader.setRecentPyKey(keyValue)
        return result
    }

    fun setLiveJar(liveJar: String) {
        if (liveJar.contains(".py")) {
            val key = requireNotNull(MD5.string2MD5(liveJar)) { "md5 of live jar failed" }
            currentLivePyKey = key
            pyLoader.getSpider(key, liveJar, "")
            pyLoader.setRecentPyKey(currentLivePyKey)
        } else if (liveJar.contains(".js")) {
            jsLoader.getSpider(MD5.string2MD5(liveJar), liveJar, "", "")
        } else {
            val jarUrl = if (!liveJar.isEmpty()) liveJar else liveSpider
            jarLoader.setRecentJarKey(MD5.string2MD5(jarUrl))
        }
        currentLiveSpider = liveJar
    }

    fun getPyCSP(url: String): Spider {
        val key = requireNotNull(MD5.string2MD5(url)) { "md5 of live url failed" }
        currentLivePyKey = key
        currentLiveSpider = url
        return pyLoader.getSpider(key, url, "")
    }

    fun getJsCSP(url: String): Spider {
        currentLiveSpider = url
        return jsLoader.getSpider(MD5.string2MD5(url), url, "", "")
    }

    fun getLiveCSP(url: String): Spider {
        return if (url.contains(".js")) getJsCSP(url) else getPyCSP(url)
    }

    fun loadLiveSpider(api: String, jarUrl: String, livesOBJ: JsonObject) {
        AppLog.i("echo-liveApi1" + api)
        if (api.contains(".py")) {
            AppLog.i("echo-pyLoader.getSpider")
            val ext = liveExt(livesOBJ)
            val key = requireNotNull(MD5.string2MD5(api)) { "md5 of live api failed" }
            currentLivePyKey = key
            currentLiveSpider = api
            pyLoader.getSpider(key, api, ext)
        } else if (api.contains(".js")) {
            AppLog.i("echo-jsLoader.getSpider")
            val ext = liveExt(livesOBJ)
            currentLiveSpider = api
            jsLoader.getSpider(MD5.string2MD5(api), api, ext, jarUrl)
        }
        if (!jarUrl.isEmpty() && !isLiveSpiderApi(api)) {
            jarLoader.loadLiveJar(jarUrl)
            if (TextUtils.isEmpty(currentLiveSpider)) {
                currentLiveSpider = jarUrl
            }
        } else if (!liveSpider.isEmpty() && !isLiveSpiderApi(api)) {
            jarLoader.loadLiveJar(liveSpider)
            if (TextUtils.isEmpty(currentLiveSpider)) {
                currentLiveSpider = liveSpider
            }
        }
    }

    private fun liveExt(livesOBJ: JsonObject): String {
        if (livesOBJ.has("ext") && (livesOBJ.get("ext").isJsonObject || livesOBJ.get("ext").isJsonArray)) {
            return livesOBJ.get("ext").toString()
        }
        return ConfigDefaults.safeJsonString(livesOBJ, "ext", "")
    }

    fun resetCurrentLiveSpider() {
        currentLiveSpider = ""
        currentLivePyKey = ""
    }

    fun markWarmed(warmKey: String): Boolean {
        synchronized(warmedSearchSpiderKeys) {
            return warmedSearchSpiderKeys.add(warmKey)
        }
    }

    fun proxyInvokeJar(param: Map<String, String>): Array<Any?>? {
        return jarLoader.proxyInvoke(param)
    }

    fun proxyInvokeJs(param: Map<String, String>): Array<Any?>? {
        return jsLoader.proxyInvoke(param)
    }

    fun proxyInvokePy(param: Map<String, String>, pyKey: String?): Array<Any?>? {
        return pyLoader.proxyInvoke(param, pyKey)
    }

    fun jsonExt(key: String, jxs: LinkedHashMap<String, String>, url: String): JSONObject? {
        return jarLoader.jsonExt(key, jxs, url)
    }

    fun jsonExtMix(flag: String, key: String, name: String, jxs: LinkedHashMap<String, HashMap<String, String>>, url: String): JSONObject? {
        return jarLoader.jsonExtMix(flag, key, name, jxs, url)
    }

    fun searchDanmuUi(name: String, episode: String, longClick: Boolean) {
        danmuSearchExecutor.execute(Runnable {
            try {
                jarLoader.searchDanmuUi(name, episode, longClick)
            } catch (th: Throwable) {
                AppLog.e("ApiConfig searchDanmuUi error: " + th.message)
                AppLog.e("SpiderLoader", th)
            }
        })
    }

    fun hasDanmuSearchUi(): Boolean {
        return jarLoader.hasDanmuSearchUi()
    }

    fun clearJarLoader() {
        jarLoader.clear()
    }

    fun clearLoader() {
        invalidateJarLoads()
        val startedAt = System.currentTimeMillis()
        jarLoader.clear()
        val jarDone = System.currentTimeMillis()
        pyLoader.clear()
        val pyDone = System.currentTimeMillis()
        jsLoader.clear()
        val jsDone = System.currentTimeMillis()
        synchronized(warmedSearchSpiderKeys) {
            warmedSearchSpiderKeys.clear()
        }
        AppLog.debugI(
            "echo-switch: clear jar=" + (jarDone - startedAt) + "ms py=" + (pyDone - jarDone) +
                "ms js=" + (jsDone - pyDone) + "ms"
        )
    }

    fun clearSpiderCache() {
        currentPyKey = ""
        currentLivePyKey = ""
        currentLiveSpider = ""
        clearLoader()
    }

    companion object {
        private const val LOAD_JAR_MAX_RETRY = 1

        const val GUARD_SKIPPED_MSG = "该源使用加固爬虫（Guard），已跳过加载（仅直连站点可用）"

        // 三信号 OR 的纯逻辑（companion 形态，单测不实例化 SpiderLoader——构造器里有 Handler/Executor）。
        // SpiderLoaderProtectTest 钉死 8 种组合：少任何一个信号都会漏拦「播放中装新 jar」。
        fun computePlaybackProtect(hasPage: Boolean, isLive: Boolean, hasSession: Boolean): Boolean =
            hasPage || isLive || hasSession

        // 弹幕关闭时是否跳过「Amns/嗷呜弹幕」壳源：csp_XXXAmns 的 jar 会加载 native 弹幕库，
        // 且 native 防移植校验失败会杀死整个进程（vivo exit-info: reason=UNKNOWN）。
        fun shouldSkipDanmuSource(danmakuOpen: Boolean, api: String?, jar: String?): Boolean {
            if (danmakuOpen) return false
            val apiValue = api ?: ""
            if (apiValue.endsWith("Amns", ignoreCase = true)) return true
            val jarValue = jar ?: ""
            return jarValue.contains("aowu", ignoreCase = true) || jarValue.contains("Amns", ignoreCase = true)
        }

        // jar 失败文案分支：guard 跳过 → 固定文案；否则取 fallback（资源文案）
        fun jarLoadError(guardSkipped: Boolean, fallback: () -> String): String =
            if (guardSkipped) GUARD_SKIPPED_MSG else fallback()

        // 播放保护挂起时的提示文案：上层把它当普通 jar 失败 toast，用户能感知到「播放中没换源」
        const val PLAYBACK_DEFERRED_MSG = "播放中暂不加载新爬虫源，退出播放后重试" // i18n: keep

        @JvmStatic
        fun closeQuietly(closeable: Closeable?) {
            try {
                if (closeable != null) closeable.close()
            } catch (ignored: Throwable) {
                AppLog.d("ApiConfig", "close failed")
            }
        }

        @JvmStatic
        fun isLiveSpiderApi(api: String): Boolean {
            return api.contains(".py") || api.contains(".js")
        }
    }
}
