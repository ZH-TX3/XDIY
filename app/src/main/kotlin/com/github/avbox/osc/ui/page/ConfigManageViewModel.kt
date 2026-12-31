package com.github.avbox.osc.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.avbox.osc.R
import com.github.avbox.osc.boot.AppBootstrap
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.api.BuiltinSource
import com.github.avbox.osc.api.BuiltinSources
import com.github.avbox.osc.api.ConfigRepository
import com.github.avbox.osc.io.removeLocalCopy
import com.github.avbox.osc.sourcedata.ProbeResult
import com.github.avbox.osc.sourcedata.SourceProbe
import com.github.avbox.osc.util.ApiLineSignal
import com.github.avbox.osc.util.BootGuard
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.KVKeys
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.LanguageManager
import com.github.avbox.osc.util.TmdbImages
import com.github.avbox.osc.api.TmdbApi
import com.github.avbox.osc.api.TmdbPoster
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal fun vodSubscribes(): List<SubscribeSource> =
    KV.get(KVKeys.SUBSCRIBE_LIST, ArrayList<String>()).map { parseSubscribe(it) }

class ConfigManageViewModel(
    private val tmdbClientFactory: () -> TmdbApi.TmdbClient,
) : ViewModel() {

    private val _vodItems = MutableStateFlow(loadSubscribes(SubscribeMode.Vod))
    val isLiveApiLineMode: Boolean get() = ApiConfig.get().isLiveApiLineMode()

    val vodItems = _vodItems.asStateFlow()
    private val _builtinSources = MutableStateFlow(emptyList<BuiltinSourceUi>())
    val builtinSources = _builtinSources.asStateFlow()
    private val _probeResults = MutableStateFlow(emptyMap<String, ProbeResultUi>())
    val probeResults = _probeResults.asStateFlow()
    private val _probing = MutableStateFlow(emptySet<String>())
    val probing = _probing.asStateFlow()
    private val _manualOrder = MutableStateFlow<List<String>>(KV.get(KVKeys.SOURCE_ORDER, ArrayList<String>()))
    val manualOrder = _manualOrder.asStateFlow()
    private val _liveItems = MutableStateFlow(loadSubscribes(SubscribeMode.Live))
    val liveItems = _liveItems.asStateFlow()
    private val _activeUrl = MutableStateFlow(KV.get(KVKeys.API_URL, ""))
    val activeUrl = _activeUrl.asStateFlow()
    private val _liveActiveUrl = MutableStateFlow(KV.get(KVKeys.LIVE_API_URL, ""))
    val liveActiveUrl = _liveActiveUrl.asStateFlow()
    private val _liveFollow = MutableStateFlow(ApiConfig.isLiveFollowVod())
    val liveFollow = _liveFollow.asStateFlow()
    private val _disabledUrls = MutableStateFlow(BootGuard.disabledSources().toSet())
    val disabledUrls = _disabledUrls.asStateFlow()
    private val _selected = MutableStateFlow(emptySet<String>())
    val selected = _selected.asStateFlow()
    private val _manageMode = MutableStateFlow(false)
    val manageMode = _manageMode.asStateFlow()
    private val _editTarget = MutableStateFlow<SubscribeSource?>(null)
    val editTarget: StateFlow<SubscribeSource?> = _editTarget.asStateFlow()
    private val _pendingSwitch = MutableStateFlow<PendingSwitch?>(null)
    val pendingSwitch = _pendingSwitch.asStateFlow()
    private val _toastEvent = MutableStateFlow<String?>(null)
    val toastEvent = _toastEvent.asStateFlow()
    private val _manualOrder = MutableStateFlow(loadManualOrder())
    val manualOrder = _manualOrder.asStateFlow()
    private val tmdbState = MutableStateFlow(
        ConfigTmdbState(
            enabled = TmdbImages.isEnabled(),
            posterStyle = TmdbPosterStyle.of(KV.get(KVKeys.TMDB_POSTER_STYLE, 0)),
            apiKey = TmdbImages.configuredApiKey(),
            apiBase = KV.get(KVKeys.TMDB_API_BASE, ""),
            imageBase = KV.get(KVKeys.TMDB_IMAGE_BASE, ""),
        ),
    )
    private val tmdbTesting = MutableStateFlow(TmdbTest.None)
    private val copyCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        viewModelScope.launch {
            ApiLineSignal.version.collect { refreshActiveSnapshot() }
        }
        viewModelScope.launch {
            AppBootstrap.state.collect { boot ->
                if (boot is AppBootstrap.Boot.Ready) refreshActiveSnapshot()
            }
        }
        viewModelScope.launch {
            val context = AppContextHolder.context()
            val sources = withContext(Dispatchers.IO) {
                if (context == null) emptyList() else BuiltinSources.load(context)
            }
            _builtinSources.value = sources.map {
                BuiltinSourceUi(
                    name = it.name,
                    url = it.url,
                    kind = it.kind,
                    sites = it.sites,
                    status = it.status.orEmpty(),
                    httpCode = it.httpCode,
                    latencyMs = it.latencyMs,
                    note = it.note.orEmpty(),
                    spiderGuard = it.spiderGuard,
                    directSites = it.directSites,
                    usableSites = it.usableSites,
                )
            }
        }
    }

    fun tmdbState(): StateFlow<ConfigTmdbState> = tmdbState.asStateFlow()

    fun tmdbTesting(): StateFlow<TmdbTest> = tmdbTesting.asStateFlow()

    fun tmdbActions(): ConfigTmdbActions = ConfigTmdbActions(
        setEnabled = { value -> updateTmdbEnabled(value) },
        setPosterStyle = { style -> updateTmdbPosterStyle(style) },
        setApiKey = { value -> updateTmdbApiKey(value) },
        setApiBase = { value -> updateTmdbApiBase(value) },
        setImageBase = { value -> updateTmdbImageBase(value) },
        commitApiBase = { commitTmdbApiBase() },
        commitImageBase = { commitTmdbImageBase() },
        testApi = { testTmdbApi() },
        testImage = { testTmdbImage() },
    )

    private fun updateTmdbEnabled(enabled: Boolean) {
        KV.put(KVKeys.TMDB_ENABLE, enabled)
        tmdbState.value = tmdbState.value.copy(enabled = enabled)
        TmdbPoster.notifyConfigChanged()
    }

    private fun updateTmdbPosterStyle(style: TmdbPosterStyle) {
        KV.put(KVKeys.TMDB_POSTER_STYLE, style.ordinal)
        tmdbState.value = tmdbState.value.copy(posterStyle = style)
        TmdbPoster.notifyConfigChanged()
    }

    private fun updateTmdbApiKey(value: String) {
        KV.put(KVKeys.TMDB_API_KEY, value)
        tmdbState.value = tmdbState.value.copy(apiKey = value)
        TmdbPoster.notifyConfigChanged()
    }

    private fun updateTmdbApiBase(value: String) {
        tmdbState.value = tmdbState.value.copy(apiBase = value, apiBaseError = false)
    }

    private fun updateTmdbImageBase(value: String) {
        tmdbState.value = tmdbState.value.copy(imageBase = value, imageBaseError = false)
    }

    private fun commitTmdbApiBase() {
        val normalized = TmdbApi.normalizeBaseUrl(tmdbState.value.apiBase)
        KV.put(KVKeys.TMDB_API_BASE, normalized)
        tmdbState.value = tmdbState.value.copy(
            apiBase = normalized,
            apiBaseError = normalized.isNotEmpty() && !TmdbApi.isValidBaseUrl(normalized),
        )
        TmdbPoster.notifyConfigChanged()
    }

    private fun commitTmdbImageBase() {
        val normalized = TmdbApi.normalizeBaseUrl(tmdbState.value.imageBase)
        KV.put(KVKeys.TMDB_IMAGE_BASE, normalized)
        tmdbState.value = tmdbState.value.copy(
            imageBase = normalized,
            imageBaseError = normalized.isNotEmpty() && !TmdbApi.isValidBaseUrl(normalized),
        )
        TmdbPoster.notifyConfigChanged()
    }

    private fun testTmdbApi() {
        if (!beginTmdbTest(TmdbTest.Api)) return
        tmdbState.value = tmdbState.value.copy(apiBaseError = false)
        val apiKey = TmdbImages.effectiveApiKey()
        viewModelScope.launch {
            val result = try {
                tmdbClientFactory().testApi(apiKey, tmdbState.value.apiBase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("TmdbApi", e)
                false
            }
            _toastEvent.value = str(
                if (result) R.string.tmdb_test_api_ok else R.string.tmdb_test_api_fail,
            )
            endTmdbTest(TmdbTest.Api)
        }
    }

    private fun testTmdbImage() {
        if (!beginTmdbTest(TmdbTest.Image)) return
        tmdbState.value = tmdbState.value.copy(imageBaseError = false)
        viewModelScope.launch {
            val result = try {
                tmdbClientFactory().testImage(tmdbState.value.imageBase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("TmdbApi", e)
                false
            }
            _toastEvent.value = str(
                if (result) R.string.tmdb_test_image_ok else R.string.tmdb_test_image_fail,
            )
            endTmdbTest(TmdbTest.Image)
        }
    }

    private fun beginTmdbTest(test: TmdbTest): Boolean {
        if (tmdbTesting.value != TmdbTest.None) return false
        tmdbTesting.value = test
        return true
    }

    private fun endTmdbTest(test: TmdbTest) {
        if (tmdbTesting.value == test) tmdbTesting.value = TmdbTest.None
    }

    private fun str(resId: Int, vararg args: Any): String {
        val context = AppContextHolder.context() ?: return ""
        return LanguageManager.localized(context).getString(resId, *args)
    }

    fun clearToast() {
        _toastEvent.value = null
    }

    fun cancelPendingSwitch() {
        _pendingSwitch.value = null
    }

    private fun refreshActiveSnapshot() {
        _activeUrl.value = KV.get(KVKeys.API_URL, "")
        _liveActiveUrl.value = KV.get(KVKeys.LIVE_API_URL, "")
        _liveFollow.value = ApiConfig.isLiveFollowVod()
    }

    fun openEdit(target: SubscribeSource?) {
        _editTarget.value = target
    }

    fun closeEdit() {
        _editTarget.value = null
    }

    fun onModeChanged() {
        _manageMode.value = false
        _selected.value = emptySet()
        closeEdit()
    }

    fun exitManageMode() {
        onModeChanged()
    }

    private fun loadManualOrder(): List<String> = manualOrderOf(emptyList())

    /**
     * 拖动落定：把 url 挪到可见列表第 toIndex 位，重建 manualOrder、写 KV、重建展示顺序。
     * 可见顺序 = 当前 mergedSources（含激活源钉顶），落定语义与用户所见严格一致。
     */
    fun moveSource(url: String, toIndex: Int) {
        val next = resolveManualOrder(mergedSources().map { it.url }, url, toIndex)
        KV.put(KVKeys.SOURCE_ORDER, ArrayList(next))
        _manualOrder.value = next
    }

    private fun mergedSources(): List<MergedSourceUi> = mergeVodSources(
        _builtinSources.value,
        _vodItems.value,
        _activeUrl.value,
        _disabledUrls.value,
        _manualOrder.value,
    )

    fun toggleSelected(value: String) {
        val cur = _selected.value
        setSelected(if (value in cur) cur - value else cur + value)
    }

    fun longPressSelect(value: String) {
        _selected.value = setOf(value)
        _manageMode.value = true
    }

    private fun setSelected(next: Set<String>) {
        _selected.value = next
        if (next.isEmpty()) _manageMode.value = false
    }

    private fun isInUse(url: String, vod: Boolean): Boolean =
        if (vod) {
            url == _activeUrl.value || HistoryHelper.isApiLineSourceOf(url, _activeUrl.value)
        } else {
            (!_liveFollow.value && url == _liveActiveUrl.value) ||
                (!_liveFollow.value && HistoryHelper.isLiveApiLineSourceOf(url, _liveActiveUrl.value))
        }

    private fun activeInEitherMode(url: String): Boolean {
        val vodApi = KV.get(KVKeys.API_URL, "")
        val liveApi = KV.get(KVKeys.LIVE_API_URL, "")
        return url == vodApi || url == liveApi ||
            HistoryHelper.isApiLineSourceOf(url, vodApi) ||
            HistoryHelper.isLiveApiLineSourceOf(url, liveApi)
    }

    private fun referencedBySubscribes(url: String): Boolean =
        loadSubscribes(SubscribeMode.Vod).any { parseSubscribe(it).url == url } ||
            loadSubscribes(SubscribeMode.Live).any { parseSubscribe(it).url == url }

    private fun referencedByRepo(url: String): Boolean =
        (HistoryHelper.getApiLines().orEmpty() + HistoryHelper.liveApiLines().orEmpty())
            .any { HistoryHelper.apiLineUrl(it) == url }

    private fun switchToVod(item: SubscribeSource) {
        if (_activeUrl.value == item.url) return
        val followLive = applyVodSource(item)
        _activeUrl.value = item.url
        if (followLive) {
            _liveActiveUrl.value = ""
            _liveFollow.value = true
        }
    }

    private fun switchToLive(item: SubscribeSource) {
        if (!_liveFollow.value && _liveActiveUrl.value == item.url) return
        applyLiveSource(item)
        _liveActiveUrl.value = item.url
        _liveFollow.value = false
    }

    fun requestSwitch(item: SubscribeSource, vod: Boolean) {
        if (item.url in _disabledUrls.value) {
            _pendingSwitch.value = PendingSwitch(item, vod)
        } else if (vod) {
            switchToVod(item)
        } else {
            switchToLive(item)
        }
    }

    fun enableAndSwitch() {
        val pending = _pendingSwitch.value ?: return
        _pendingSwitch.value = null
        BootGuard.enableSource(pending.item.url)
        _disabledUrls.value = _disabledUrls.value - pending.item.url
        if (pending.vod) switchToVod(pending.item) else switchToLive(pending.item)
    }

    fun followLiveNow() {
        applyLiveFollowVod()
        _liveActiveUrl.value = ""
        _liveFollow.value = true
        _toastEvent.value = str(R.string.toast_live_follow_vod)
    }

    fun deleteSelected(mode: SubscribeMode) {
        val vod = mode == SubscribeMode.Vod
        val items = if (vod) _vodItems.value else _liveItems.value
        val target = _selected.value.filterNot { isInUse(parseSubscribe(it).url, vod) }
        if (target.size != _selected.value.size) {
            _toastEvent.value = str(R.string.toast_source_in_use)
        }
        val remaining = items.filterNot { it in target }
        KV.put(subscribeKeyOf(mode), ArrayList(remaining))
        val removedUrls = target.map { parseSubscribe(it).url }
        BootGuard.forgetSources(removedUrls)
        _disabledUrls.value = _disabledUrls.value - removedUrls
        val copyUrls = removedUrls.filterNot {
            activeInEitherMode(it) || referencedBySubscribes(it) || referencedByRepo(it)
        }
        if (copyUrls.isNotEmpty()) {
            copyCleanupScope.launch { copyUrls.forEach { removeLocalCopy(it) } }
        }
        if (vod) {
            _vodItems.value = remaining
            if (remaining.isEmpty()) {
                ApiConfig.get().clearVodConfig()
                _activeUrl.value = ""
                AppBootstrap.retry()
            }
        } else {
            _liveItems.value = remaining
            if (remaining.isEmpty()) {
                applyLiveFollowVod()
                _liveActiveUrl.value = ""
                _liveFollow.value = true
            }
        }
        setSelected(emptySet())
    }

    fun commitAdd(vod: Boolean, name: String, url: String) {
        val mode = if (vod) SubscribeMode.Vod else SubscribeMode.Live
        val newItems = saveSubscribe(mode, name, url)
        if (vod) _vodItems.value = newItems else _liveItems.value = newItems
        if (newItems.size == 1) {
            val item = parseSubscribe(newItems.first())
            if (vod) switchToVod(item) else switchToLive(item)
        }
    }

    fun addLocalSource(name: String, url: String): Boolean {
        val existed = loadSubscribes(SubscribeMode.Vod).any { parseSubscribe(it).url == url }
        _vodItems.value = saveSubscribe(SubscribeMode.Vod, name, url)
        return existed
    }

    /** 拖动落定：经 shared 层纯函数算新顺序，持久化 + 回灌状态（单次落盘，非循环写）。 */
    fun moveSource(url: String, toIndex: Int, visibleUrls: List<String>) {
        val newOrder = resolveManualOrder(visibleUrls, url, toIndex)
        KV.put(KVKeys.SOURCE_ORDER, ArrayList(newOrder))
        _manualOrder.value = newOrder
    }

    fun addBuiltin(item: BuiltinSourceUi) {
        val added = appendBuiltinToVod(listOf(item))
        _toastEvent.value = if (added > 0) {
            "已添加推荐源「${item.name}」" // i18n: keep
        } else {
            "「${item.name}」已在订阅列表中" // i18n: keep
        }
    }

    fun importAllBuiltin() {
        val sources = _builtinSources.value
        if (sources.isEmpty()) {
            _toastEvent.value = "推荐源尚未加载" // i18n: keep
            return
        }
        val added = appendBuiltinToVod(sources)
        _toastEvent.value = if (added > 0) {
            "已导入 $added 个推荐源" // i18n: keep
        } else {
            "推荐源已全部在订阅列表中" // i18n: keep
        }
    }

    fun probeOne(url: String) {
        if (url.isBlank() || url in _probing.value) return
        viewModelScope.launch { runProbe(url, null) }
    }

    fun probeAll() {
        val urls = probeTargets()
        if (urls.isEmpty()) return
        val gate = Semaphore(MAX_PROBE_CONCURRENCY)
        urls.forEach { url ->
            viewModelScope.launch { runProbe(url, gate) }
        }
    }

    private fun probeTargets(): List<String> {
        val urls = LinkedHashSet<String>()
        _builtinSources.value.forEach { urls.add(it.url) }
        (_vodItems.value + _liveItems.value).forEach { urls.add(parseSubscribe(it).url) }
        urls.remove("")
        return urls.toList()
    }

    private suspend fun runProbe(url: String, gate: Semaphore?) {
        if (!beginProbe(url)) return
        try {
            val result = if (gate == null) {
                SourceProbe.probe(url)
            } else {
                gate.withPermit { SourceProbe.probe(url) }
            }
            _probeResults.value = _probeResults.value + (url to result.toProbeUi())
        } finally {
            _probing.value = _probing.value - url
        }
    }

    private fun beginProbe(url: String): Boolean {
        if (url in _probing.value) return false
        _probing.value = _probing.value + url
        return true
    }

    private fun ProbeResult.toProbeUi(): ProbeResultUi = ProbeResultUi(
        ok = ok,
        httpCode = httpCode,
        latencyMs = latencyMs,
        kind = kind,
        sites = sites,
        note = note,
    )

    private fun appendBuiltinToVod(sources: List<BuiltinSourceUi>): Int {
        val list = ArrayList(loadSubscribes(SubscribeMode.Vod))
        val existing = list.mapTo(HashSet()) { parseSubscribe(it).url }
        var added = 0
        sources.forEach { source ->
            if (source.url.isEmpty() || !existing.add(source.url)) return@forEach
            list.add(subscribeValue(source.name, source.url))
            added++
        }
        if (added > 0) {
            KV.put(KVKeys.SUBSCRIBE_LIST, list)
            _vodItems.value = list
        }
        return added
    }

    private fun subscribeValue(name: String, url: String): String =
        (name.ifEmpty { url }) + SUBSCRIBE_SPLIT + url

    fun commitEdit(vod: Boolean, target: SubscribeSource, name: String, url: String) {
        if (url.isEmpty()) return
        val mode = if (vod) SubscribeMode.Vod else SubscribeMode.Live
        val newValue = (name.ifEmpty { url }) + SUBSCRIBE_SPLIT + url
        val oldValue = _selected.value.firstOrNull { parseSubscribe(it).url == target.url }
        val updated = updateSubscribe(mode, target, name, url)
        if (vod) _vodItems.value = updated else _liveItems.value = updated
        if (oldValue != null) _selected.value = _selected.value - oldValue + newValue
        closeEdit()
        val item = parseSubscribe(newValue)
        if (vod) {
            if (target.url == _activeUrl.value && url != _activeUrl.value) switchToVod(item)
        } else if (!_liveFollow.value && target.url == _liveActiveUrl.value && url != _liveActiveUrl.value) {
            switchToLive(item)
        }
    }

    private fun applyVodSource(item: SubscribeSource): Boolean =
        AppBootstrap.switchVodSubscription(item.url)

    private fun applyLiveSource(item: SubscribeSource) {
        ConfigRepository.switchLiveSource(item.url)
    }

    private fun applyLiveFollowVod() {
        ConfigRepository.switchLiveSource("")
    }

    private fun subscribeKeyOf(mode: SubscribeMode): String = when (mode) {
        SubscribeMode.Vod -> KVKeys.SUBSCRIBE_LIST
        SubscribeMode.Live -> KVKeys.LIVE_SUBSCRIBE_LIST
    }

    private fun loadSubscribes(mode: SubscribeMode): List<String> =
        KV.get(subscribeKeyOf(mode), ArrayList<String>()).toList()

    private fun saveSubscribe(mode: SubscribeMode, name: String, url: String): List<String> {
        val value = (name.ifEmpty { url }) + SUBSCRIBE_SPLIT + url
        val list = ArrayList(loadSubscribes(mode))
        val existIndex = list.indexOfFirst { parseSubscribe(it).url == url }
        if (existIndex >= 0) list[existIndex] = value else list.add(value)
        KV.put(subscribeKeyOf(mode), list)
        return list
    }

    private fun updateSubscribe(mode: SubscribeMode, original: SubscribeSource, name: String, url: String): List<String> {
        val value = (name.ifEmpty { url }) + SUBSCRIBE_SPLIT + url
        val list = ArrayList(loadSubscribes(mode))
        val index = list.indexOfFirst { parseSubscribe(it).url == original.url }
        if (index < 0) return list
        list[index] = value
        val dupIndex = list.indexOfFirst { it != value && parseSubscribe(it).url == url }
        if (dupIndex >= 0) list.removeAt(dupIndex)
        KV.put(subscribeKeyOf(mode), list)
        return list
    }

    companion object {
        private const val MAX_PROBE_CONCURRENCY = 6

        fun defaultFactory(): ViewModelProvider.Factory = viewModelFactory {
            initializer { ConfigManageViewModel { TmdbApi.DefaultTmdbClient() } }
        }
    }
}
