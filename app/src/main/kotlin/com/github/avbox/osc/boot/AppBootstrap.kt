package com.github.avbox.osc.boot

import android.widget.Toast
import com.github.catvod.Proxy
import com.github.avbox.osc.R
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.api.BootGeneration
import com.github.avbox.osc.api.BuiltinSource
import com.github.avbox.osc.api.BuiltinSources
import com.github.avbox.osc.player.danmu.DanmakuApi
import com.github.avbox.osc.player.danmu.DanmakuEnv
import com.github.avbox.osc.player.danmu.DanmakuMessage
import com.github.avbox.osc.api.SearchSourcesState
import com.github.avbox.osc.api.ConfigRepository
import com.github.avbox.osc.api.SpiderLoader
import com.github.avbox.osc.bean.SourceBean
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.data.CurrentSubscription
import com.github.avbox.osc.data.PlaybackPorts
import com.github.avbox.osc.io.FileUtils
import com.github.avbox.osc.server.ControlManager
import com.github.avbox.osc.server.ServerQueryPort
import com.github.avbox.osc.server.ServerQueryPorts
import com.github.avbox.osc.util.BootGuard
import com.github.avbox.osc.player.PlaybackService
import com.github.avbox.osc.player.PlayerTextFormat
import com.github.avbox.osc.player.thirdparty.PlayerCatalog
import com.github.avbox.osc.ui.platform.DanmuSource
import com.github.avbox.osc.ui.platform.PlaySettingsPort
import com.github.avbox.osc.data.settings.DanmuSettingsStore
import com.github.avbox.osc.data.settings.PlaybackSettingsStore
import com.github.avbox.osc.util.KVKeys

import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.MD5
import com.github.avbox.osc.util.Probe
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.player.PlaybackDashSlot
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object AppBootstrap {

    sealed interface Boot {
        data object Loading : Boot
        data class Ready(val epoch: Long) : Boot
        data class Error(val msg: String) : Boot
    }

    private val _state = MutableStateFlow<Boot>(Boot.Loading)
    val state: StateFlow<Boot> = _state

    private val subscriptionCidFlow: MutableStateFlow<String> by lazy {
        MutableStateFlow(CurrentSubscription.cid())
    }

    val subscriptionCid: StateFlow<String> get() = subscriptionCidFlow

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val settingsScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val bootGeneration = BootGeneration()
    private val initMutex = Mutex()
    private var started = false

    private fun installServerPorts() {
        ServerQueryPorts.ports = object : ServerQueryPort {
            override fun dashData(): String? = PlaybackDashSlot.data

            override fun proxyLocal(params: MutableMap<String, String>): Array<Any?>? =
                ApiConfig.get().proxyLocal(params)
        }
        ControlManager.onProxyPortReady = { Proxy.set(it) }
        val startedPort = ControlManager.get().startedPort()
        if (startedPort > 0) Proxy.set(startedPort)
    }

    private fun installUiPorts() {
        DanmakuApi.env = object : DanmakuEnv {
            override fun enabled(): Boolean = DanmuSettingsStore.current.open

            override fun configApi(): String = ApiConfig.get().getDanmaku()

            override fun message(key: DanmakuMessage): String {
                val resId = when (key) {
                    DanmakuMessage.SEARCH_API_EMPTY -> R.string.danmu_search_api_empty
                    DanmakuMessage.URL_EMPTY -> R.string.danmu_url_empty
                    DanmakuMessage.CONTENT_EMPTY -> R.string.danmu_content_empty
                    DanmakuMessage.SEARCH_FAILED -> R.string.danmu_search_failed
                }
                return AppContextHolder.context()?.getString(resId).orEmpty()
            }
        }
        DanmuSource.search = { word, episode ->
            runCatching { DanmakuApi.searchList(word, episode) }
        }
        DanmuSource.load = { item -> runCatching { DanmakuApi.loadSearchResult(item) } }
        DanmuSource.cancel = { DanmakuApi.cancel() }
        PlaySettingsPort.playerTypes = { PlayerCatalog.all() }
        PlaySettingsPort.playerName = { PlayerCatalog.name(it) }
        PlaySettingsPort.renderName = { PlayerTextFormat.renderName(it) }
        PlaySettingsPort.scaleName = { PlayerTextFormat.scaleName(it) }
    }

    private fun installSettingsEffects() {
        settingsScope.launch {
            PlaybackSettingsStore.state
                .map { it.kernelPrewarm }
                .drop(1)
                .distinctUntilChanged()
                .collect { enabled ->
                    AppContextHolder.context()?.let { PlaybackService.onPrewarmPreferenceChanged(it, enabled) }
                }
        }
    }

    fun start() {
        if (started) return
        started = true
        installServerPorts()
        installUiPorts()
        installSettingsEffects()
        val generation = bootGeneration.next()
        scope.launch {
            Probe.trace("boot:bootstrapRepair") { FileUtils.repairBogusNativeLibs() }
            Probe.trace("boot:bootstrapBootGuard") { BootGuard.disableBootLoopingSource() }
            Probe.trace("boot:bootstrapServer") { ControlManager.get().startServer() }
            Probe.trace("boot:seedBuiltinSources") { seedBuiltinSourcesIfNeeded() }
            startInit(forceFresh = false, offline = false, generation = generation)
        }
    }

    fun retry() {
        ApiConfig.get().cancelPendingLoads()
        _state.value = Boot.Loading
        startInit(forceFresh = true, offline = false)
    }

    fun continueOffline() {
        _state.value = Boot.Loading
        startInit(forceFresh = false, offline = true)
    }

    fun onApiUrlChanged() {
        val generation = bootGeneration.next()
        ApiConfig.get().cancelPendingLoads()
        _state.value = Boot.Loading
        AppLog.debugI("echo-switch: request")
        scope.launch {
            val startedAt = System.currentTimeMillis()
            ApiConfig.get().invalidateVodConfig()
            AppLog.debugI("echo-switch: invalidate dt=" + (System.currentTimeMillis() - startedAt) + "ms")
            SearchSourcesState.refresh()
            subscriptionCidFlow.value = CurrentSubscription.cid()
            startInit(forceFresh = true, offline = false, generation = generation)
        }
    }

    fun switchVodSubscription(url: String): Boolean {
        val followLive = ApiConfig.isLiveFollowVod()
        if (ConfigRepository.switchVodSource(url)) {
            ApiConfig.get().invalidateLiveConfig()
            return followLive
        }
        onApiUrlChanged()
        return followLive
    }

    private fun startInit(forceFresh: Boolean, offline: Boolean, generation: Long = bootGeneration.next()) {
        scope.launch {
            initMutex.withLock {
                if (!offline && !bootGeneration.isLatest(generation)) {
                    return@withLock
                }
                if (offline) {
                    finishReady(generation, offline = true, forceFresh = forceFresh)
                    return@withLock
                }
                var switches = 0
                var configFailure: String? = null
                var jarFailure: String? = null
                while (true) {
                    val configErr = awaitLoadConfig(forceFresh)
                    if (!bootGeneration.isLatest(generation)) return@withLock
                    if (configErr == "-1") {
                        configFailure = null
                        jarFailure = null
                        break
                    }
                    if (configErr == null) {
                        val spider = ApiConfig.get().getSpider()
                        if (spider.isNullOrEmpty()) {
                            configFailure = null
                            jarFailure = null
                            break
                        }
                        val jarErr = awaitLoadJar()
                        if (!bootGeneration.isLatest(generation)) return@withLock
                        if (jarErr.isNullOrEmpty()) {
                            configFailure = null
                            jarFailure = null
                            break
                        }
                        if (jarErr == SpiderLoader.GUARD_SKIPPED_MSG) {
                            // 加固 jar 被跳过：若该配置仍有直连站可用则照常继续；
                            // 若全是 spider 站（直连 0），首页会空白，按加载失败走换源兜底
                            toast(jarErr, long = true)
                            if (hasDirectSites()) {
                                configFailure = null
                                jarFailure = null
                                break
                            }
                            configFailure = null
                            jarFailure = jarErr
                        }
                        configFailure = null
                        jarFailure = jarErr
                    } else {
                        configFailure = configErr
                        jarFailure = null
                    }
                    val failedUrl = KV.get(KVKeys.API_URL, "")
                    markTriedFallback(failedUrl)
                    if (switches >= MAX_FALLBACK_SWITCHES) break
                    val fallback = pickFallbackSource(failedUrl)
                    if (fallback.first.isEmpty()) break
                    switches++
                    switchToFallback(fallback.first, fallback.second)
                }
                if (configFailure != null) {
                    _state.value = Boot.Error(configFailure)
                    return@withLock
                }
                // jar 单独失败且已无可切换的源：保持原行为，提示后继续（直连站点仍可用）
                if (jarFailure != null) toast(jarFailure, long = true)
                finishReady(generation, offline = false, forceFresh = forceFresh)
            }
        }
    }

    private fun finishReady(generation: Long, offline: Boolean, forceFresh: Boolean) {
        ApiConfig.get().warmSearchSpiders()
        SearchSourcesState.refresh()
        _state.value = Boot.Ready(generation)
        if (!offline && !forceFresh) {
            scheduleConfigRefresh(generation)
            scheduleLiveConfigRefresh(generation)
        }
    }

    private const val MAX_FALLBACK_SWITCHES = 3

    // 运行中换源回退的已试 URL（会话内）：只在 initMutex 内读写，同一坏源不重复试，防死循环

    // guard jar 被跳过后，判断当前配置是否还有直连站（type 0/1）可用；全空则首页会空白，需要换源
    private fun hasDirectSites(): Boolean = hasDirectSites(ApiConfig.get().getSourceBeanList())
    private val triedFallbackUrls = LinkedHashSet<String>()

    private fun markTriedFallback(url: String) {
        val value = url.trim { it <= ' ' }
        if (value.isNotEmpty()) triedFallbackUrls.add(value)
    }

    private fun pickFallbackSource(badUrl: String): Pair<String, String> {
        val bad = badUrl.trim { it <= ' ' }
        val context = AppContextHolder.context() ?: return "" to ""
        val subscribes: List<String> = KV.get(KVKeys.SUBSCRIBE_LIST, ArrayList<String>())
        val subUrls = ArrayList<String>(subscribes.size)
        for (line in subscribes) {
            val url = HistoryHelper.apiLineUrl(line)
            if (url.isNotEmpty() && !subUrls.contains(url)) subUrls.add(url)
        }
        if (subUrls.isEmpty()) return "" to ""
        val builtin = BuiltinSources.load(context)
        val excluded = ArrayList<String>(BootGuard.disabledSources())
        excluded.addAll(triedFallbackUrls)
        val pick = pickFallback(builtin, subUrls, bad, excluded)
        if (pick.isEmpty()) return "" to ""
        val builtinName = builtin.firstOrNull { it.url == pick }?.name.orEmpty()
        val subscribeName = subscribes.firstOrNull { HistoryHelper.apiLineUrl(it) == pick }
            ?.let { HistoryHelper.apiLineName(it) }
            .orEmpty()
        val name = builtinName.ifEmpty { subscribeName }.ifEmpty { pick }
        return pick to name
    }

    // 直连站判定（type 0/1 = 直连，3 = 仅 spider）：纯函数，单测 AppBootstrapFallbackTest
    fun hasDirectSites(sites: List<SourceBean>): Boolean = sites.any { it.type == 0 || it.type == 1 }

    // 回退候选排序（纯逻辑，不碰 KV）：订阅内、status=ok 的内置源优先（usable_sites 降序，
    // 缺省用 sites），其次非 ok 内置源按原序，最后是没进内置表的订阅 URL（按订阅顺序）。
    fun rankFallbackCandidates(builtin: List<BuiltinSource>, subUrls: List<String>): List<String> {
        val ranked = ArrayList<String>(subUrls.size)
        builtin.filter { it.status == "ok" }
            .sortedWith(
                compareByDescending<BuiltinSource> { it.usableSites ?: -1 }
                    .thenByDescending { it.sites },
            )
            .forEach { item -> if (subUrls.contains(item.url) && !ranked.contains(item.url)) ranked.add(item.url) }
        builtin.filter { it.status != "ok" }
            .forEach { item -> if (subUrls.contains(item.url) && !ranked.contains(item.url)) ranked.add(item.url) }
        subUrls.forEach { if (!ranked.contains(it)) ranked.add(it) }
        return ranked
    }

    // 从排序后的候选里挑第一个：排除刚失败的 bad 与 disabled+已试过（tried）的 URL。
    // 与 BootGuard.pickFallbackUrl(history=ranked, subscribes=[]) 等价，纯函数可直接测「同一坏源不重试」。
    fun pickFallback(builtin: List<BuiltinSource>, subUrls: List<String>, bad: String, excluded: List<String>): String {
        val badTrimmed = bad.trim { it <= ' ' }
        for (raw in rankFallbackCandidates(builtin, subUrls)) {
            val url = raw.trim { it <= ' ' }
            if (url.isNotEmpty() && url != badTrimmed && !excluded.contains(url)) return url
        }
        return ""
    }

    private fun switchToFallback(url: String, name: String) {
        val previous = KV.get(KVKeys.API_URL, "")
        markTriedFallback(previous)
        markTriedFallback(url)
        ConfigRepository.switchVodSource(url)
        ApiConfig.get().invalidateVodConfig()
        subscriptionCidFlow.value = CurrentSubscription.cid()
        AppLog.i("echo-boot-fallback: switch " + previous + " -> " + url)
        val context = AppContextHolder.context() ?: return
        toast(context.getString(R.string.toast_source_load_failed_switched, name), long = true)
    }

    private const val CONFIG_CACHE_TTL_MS = 12 * 60 * 60 * 1000L

    private const val CONFIG_REFRESH_DELAY_MS = 4_000L

    private fun scheduleConfigRefresh(generation: Long) {
        scope.launch {
            delay(CONFIG_REFRESH_DELAY_MS)
            if (!bootGeneration.isLatest(generation)) return@launch
            ApiConfig.get().refreshConfigIfChanged { newBody, oldBody ->
                applyRefreshedConfig(newBody, oldBody, generation)
            }
        }
    }

    private fun scheduleLiveConfigRefresh(generation: Long) {
        scope.launch {
            delay(CONFIG_REFRESH_DELAY_MS)
            if (!bootGeneration.isLatest(generation)) return@launch
            ApiConfig.get().refreshLiveConfigIfChanged()
        }
    }

    private fun applyRefreshedConfig(newBody: String, oldBody: String, generation: Long) {
        scope.launch {
            initMutex.withLock {
                if (!bootGeneration.isLatest(generation)) return@withLock
                if (PlaybackPorts.ports?.hasAttachedPage() == true) {
                    AppLog.debugI("echo-config-refresh: deferred")
                    return@withLock
                }
                if (oldBody.isEmpty()) {
                    AppLog.debugI("echo-config-refresh: no baseline")
                    return@withLock
                }
                val apiUrl = KV.get(KVKeys.API_URL, "")
                try {
                    ApiConfig.get().applyRefreshedConfig(apiUrl, newBody)
                } catch (th: Throwable) {
                    AppLog.e("AppBootstrap", th)
                    rollbackConfig(apiUrl, oldBody)
                    return@withLock
                }
                if (!ApiConfig.get().getSpider().isNullOrEmpty()) {
                    val jarErr = try {
                        awaitLoadJar()
                    } catch (th: Throwable) {
                        AppLog.e("AppBootstrap", th)
                        "jar load failed"
                    }
                    if (jarErr != null) {
                        rollbackConfig(apiUrl, oldBody)
                        return@withLock
                    }
                }
                ApiConfig.get().warmSearchSpiders()
                SearchSourcesState.refresh()
                AppLog.debugI("echo-config-refresh: applied")
                _state.value = Boot.Ready(bootGeneration.next())
            }
        }
    }

    private fun rollbackConfig(apiUrl: String, oldBody: String) {
        if (oldBody.isEmpty()) return
        try {
            ApiConfig.get().restoreConfigCache(apiUrl, oldBody)
            ApiConfig.get().applyRefreshedConfig(apiUrl, oldBody)
            AppLog.debugI("echo-config-refresh: rollback")
        } catch (th: Throwable) {
            AppLog.e("AppBootstrap", th)
        }
    }

    private fun useCachedConfig(): Boolean {
        val apiUrl = KV.get(KVKeys.API_URL, "")
        if (!apiUrl.startsWith("http://") && !apiUrl.startsWith("https://")) return false
        val app = AppContextHolder.context() ?: return false
        val cache = File(app.filesDir, requireNotNull(MD5.encode(apiUrl)) { "md5 of api url failed" })
        return cache.exists() &&
            System.currentTimeMillis() - cache.lastModified() < CONFIG_CACHE_TTL_MS
    }

    private suspend fun awaitLoadConfig(forceFresh: Boolean): String? {
        return ApiConfig.get().loadConfig(!forceFresh && useCachedConfig())
    }

    private suspend fun awaitLoadJar(): String? {
        return ApiConfig.get().loadJar(false, ApiConfig.get().getSpider())
    }

    private const val KEY_BUILTIN_SEEDED = "builtin_sources_seeded"

    // 首启默认加载源只给一次：用户主动删空所有源后不能再自动塞回去。
    private const val KEY_DEFAULT_SOURCE_SEEDED = "default_source_seeded"

    private const val SUBSCRIBE_SPLIT = "\t"

    // 首次启动且订阅列表为空时灌入内置源，并给出一个默认加载源（写 API_URL）。
    // 在 scope(Dispatchers.IO) 的启动序列里、startInit 之前同步执行，保证配置加载前落盘。
    // 两个标记分开判：老装机升级上来订阅列表已经灌过，但 API_URL 可能是空的，仍要给默认源。
    private fun seedBuiltinSourcesIfNeeded() {
        val seeded = KV.get(KEY_BUILTIN_SEEDED, false)
        val defaultSeeded = KV.get(KEY_DEFAULT_SOURCE_SEEDED, false)
        if (seeded && defaultSeeded) return
        val context = AppContextHolder.context() ?: return
        val sources = BuiltinSources.load(context)
        if (sources.isEmpty()) return
        if (!seeded) {
            val existing = KV.get(KVKeys.SUBSCRIBE_LIST, ArrayList<String>())
            if (existing.isEmpty()) {
                val list = ArrayList<String>(sources.size)
                sources.forEach { list.add((it.name.ifEmpty { it.url }) + SUBSCRIBE_SPLIT + it.url) }
                KV.put(KVKeys.SUBSCRIBE_LIST, list)
            }
            KV.put(KEY_BUILTIN_SEEDED, true)
        }
        if (!defaultSeeded) seedDefaultSource(sources)
    }

    // 首启默认加载源：只有当前没有任何源时才写，用户已经选过的源一个字都不动。
    // 走 ConfigRepository.switchVodSource 而不是裸 KV.put —— 它同时落历史、并在
    // LIVE_API_URL 为空时保持「直播跟随点播」，这两件事首启后都要成立。
    // 独立的一次性标记（不是复用 KEY_BUILTIN_SEEDED）：老装机升级上来同样要拿到默认源，
    // 但用户自己删空所有源之后不能再偷偷塞回去。
    private fun seedDefaultSource(sources: List<BuiltinSource>) {
        if (KV.get(KEY_DEFAULT_SOURCE_SEEDED, false)) return
        val pick = pickDefaultSource(sources, KV.get(KVKeys.API_URL, ""))
        if (pick == null) {
            KV.put(KEY_DEFAULT_SOURCE_SEEDED, true)
            return
        }
        ConfigRepository.switchVodSource(pick.url)
        subscriptionCidFlow.value = CurrentSubscription.cid()
        KV.put(KEY_DEFAULT_SOURCE_SEEDED, true)
        AppLog.i("echo-boot-default-source: " + pick.name + " " + pick.url)
    }

    // 默认源挑选（纯逻辑，单测 AppBootstrapFallbackTest）。
    // 必须开箱能看到内容，所以排除三类：非 ok（拉不到）、加固 jar（加载被跳过）、
    // 直连站为 0（首页空白）。排序口径与 rankFallbackCandidates 一致：
    // usable_sites 降序 → sites 降序 → 延迟升序。
    fun pickDefaultSource(builtin: List<BuiltinSource>, currentApiUrl: String): BuiltinSource? {
        if (currentApiUrl.isNotEmpty()) return null
        return builtin
            .filter { it.status == "ok" && it.spiderGuard != true && (it.directSites ?: 1) > 0 }
            .sortedWith(
                compareByDescending<BuiltinSource> { it.usableSites ?: -1 }
                    .thenByDescending { it.sites }
                    .thenBy { it.latencyMs ?: Long.MAX_VALUE },
            )
            .firstOrNull()
    }

    private fun toast(msg: String?, long: Boolean = false) {
        if (msg.isNullOrEmpty()) return
        val context = AppContextHolder.context() ?: return
        val duration = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(context, msg, duration).show()
        }
    }
}
