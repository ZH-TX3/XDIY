package com.github.avbox.osc.ui.page

import androidx.compose.runtime.Immutable
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys

data class SubscribeSource(val name: String, val url: String)

@Immutable
data class BuiltinSourceUi(
    val name: String,
    val url: String,
    val kind: String,
    val sites: Int,
    val status: String = "",
    val httpCode: Int? = null,
    val latencyMs: Long? = null,
    val note: String = "",
    val spiderGuard: Boolean? = null,
    val directSites: Int? = null,
    val usableSites: Int? = null,
)

@Immutable
data class ProbeResultUi(
    val ok: Boolean,
    val httpCode: Int,
    val latencyMs: Long,
    val kind: String,
    val sites: Int,
    val note: String,
)

data class PendingSwitch(val item: SubscribeSource, val vod: Boolean)

enum class ConfigMode { Vod, Tmdb, Live }

enum class SubscribeMode { Vod, Live }

const val SUBSCRIBE_SPLIT = "\t"

fun sanitizeConfigText(value: String): String =
    value.filterNot { it.isISOControl() }.trim()

fun parseSubscribe(value: String): SubscribeSource {
    val index = value.indexOf(SUBSCRIBE_SPLIT)
    return if (index < 0) {
        val cleaned = sanitizeConfigText(value)
        SubscribeSource(cleaned, cleaned)
    } else {
        SubscribeSource(
            sanitizeConfigText(value.substring(0, index)),
            sanitizeConfigText(value.substring(index + SUBSCRIBE_SPLIT.length)),
        )
    }
}

@Immutable
data class ConfigManageUiState(
    val vodItems: List<String> = emptyList(),
    val builtinSources: List<BuiltinSourceUi> = emptyList(),
    val probeResults: Map<String, ProbeResultUi> = emptyMap(),
    val probing: Set<String> = emptySet(),
    val liveItems: List<String> = emptyList(),
    val activeUrl: String = "",
    val liveActiveUrl: String = "",
    val liveFollow: Boolean = false,
    val disabledUrls: Set<String> = emptySet(),
    val selected: Set<String> = emptySet(),
    val manageMode: Boolean = false,
    val editTarget: SubscribeSource? = null,
    val pendingSwitch: PendingSwitch? = null,
    val toastEvent: String? = null,
    val tmdb: ConfigTmdbState = ConfigTmdbState(
        enabled = false,
        posterStyle = TmdbPosterStyle.Fixed,
        apiKey = "",
        apiBase = "",
        imageBase = "",
    ),
    val tmdbTesting: TmdbTest = TmdbTest.None,
    val liveApiLineMode: Boolean = false,
    /** 手动拖动排序记录（KV: source_order，VM 落定后回灌，mergedSources 派生消费）。 */
    val manualOrder: List<String> = emptyList(),
) {
    /** 点播 tab 单列表：builtin+订阅合并、手动排序优先，其余按自动规则（纯派生，desktop 无 builtin 时自然为订阅列表）。 */
    val mergedSources: List<MergedSourceUi> by lazy {
        mergeVodSources(builtinSources, vodItems, activeUrl, disabledUrls, manualOrder)
    }
}

@Immutable
data class ConfigManageUiActions(
    val clearToast: () -> Unit,
    val cancelPendingSwitch: () -> Unit,
    val openEdit: (SubscribeSource?) -> Unit,
    val closeEdit: () -> Unit,
    val onModeChanged: () -> Unit,
    val exitManageMode: () -> Unit,
    val toggleSelected: (String) -> Unit,
    val longPressSelect: (String) -> Unit,
    val requestSwitch: (SubscribeSource, Boolean) -> Unit,
    val enableAndSwitch: () -> Unit,
    val followLiveNow: () -> Unit,
    val deleteSelected: (SubscribeMode) -> Unit,
    val commitAdd: (Boolean, String, String) -> Unit,
    val commitEdit: (Boolean, SubscribeSource, String, String) -> Unit,
    val addBuiltin: (BuiltinSourceUi) -> Unit = {},
    val importAllBuiltin: () -> Unit = {},
    /** 拖动把手落定：把 url 挪到可见列表第 toIndex 位（手动排序持久化唯一入口）。 */
    val moveSource: (String, Int, List<String>) -> Unit = { _, _, _ -> },
    val probeOne: (String) -> Unit = {},
    val probeAll: () -> Unit = {},
    val tmdb: ConfigTmdbActions,
    val pickLocalFile: ((name: String, api: String) -> Unit) -> Unit,
)

/** 读取点播源手动排序记录（url 顺序），无记录时返回空列表。 */
fun manualOrderOf(): List<String> =
    KV.get(KVKeys.SOURCE_ORDER, ArrayList<String>()).toList()

/**
 * 按手动拖动顺序（SOURCE_ORDER）重排源展示列表；未记录的项保持原相对顺序并排在后面。
 * 供点播源列表之外的其他源展示入口复用，保证与配置管理页顺序一致。
 */
fun <T> orderByManualOrder(
    items: List<T>,
    urlOf: (T) -> String,
    manualOrder: List<String> = manualOrderOf(),
): List<T> {
    if (manualOrder.isEmpty() || items.size < 2) return items
    val rank = HashMap<String, Int>(manualOrder.size)
    manualOrder.forEachIndexed { index, url -> if (url !in rank) rank[url] = index }
    return items.sortedBy { rank[urlOf(it)] ?: Int.MAX_VALUE }
}

/**
 * 拖动落定：把 [url] 在可见列表里挪到 [toIndex]，返回新的 manualOrder（持久化用）。
 * - 越界钳制到列表末尾
 * - url 不在可见列表时不动 KV，返回当前 manualOrder
 */
fun resolveManualOrder(
    visibleUrls: List<String>,
    url: String,
    toIndex: Int,
): List<String> {
    val from = visibleUrls.indexOf(url)
    if (from < 0) return manualOrderOf()
    val ordered = visibleUrls.toMutableList()
    ordered.removeAt(from)
    ordered.add(toIndex.coerceIn(0, ordered.size), url)
    return ordered
}

/** 合并后的单列表条目：builtin + 订阅去重，一卡一源。 */
@Immutable
data class MergedSourceUi(
    val name: String,
    val url: String,
    /** 命中 builtin 资产时携带原条目（未订阅条目恒非空），测活/类型/站数等从它读。 */
    val builtin: BuiltinSourceUi? = null,
    val subscribed: Boolean = false,
    val active: Boolean = false,
    val disabled: Boolean = false,
    /** 已订阅条目的原始订阅串（manageMode 选择/删除用）。 */
    val raw: String = "",
    /** 资产/探测的备注（guard 提示、失败原因等），展开卡片时显示。 */
    val note: String = "",
)

/**
 * 推荐源与订阅合并为单一展示列表。排序两层：
 * 1. manualOrder 里有记录的按其相对顺序排（订阅、未订阅都参与，激活源也不强制置顶）；
 * 2. 未覆盖的按自动规则跟在后面：已订阅按订阅顺序在前，未订阅按 usableSites 降序在后。
 */
fun mergeVodSources(
    builtinSources: List<BuiltinSourceUi>,
    vodItems: List<String>,
    activeUrl: String,
    disabledUrls: Set<String>,
    manualOrder: List<String> = emptyList(),
): List<MergedSourceUi> {
    val automatic = mergeVodSourcesAutomatic(builtinSources, vodItems, activeUrl, disabledUrls)
    if (manualOrder.isEmpty()) return automatic
    val byUrl = automatic.associateBy { it.url }
    val placed = HashSet<String>(automatic.size)
    val out = ArrayList<MergedSourceUi>(automatic.size)
    manualOrder.forEach { url ->
        val entry = byUrl[url] ?: return@forEach
        if (placed.add(url)) out.add(entry)
    }
    automatic.forEach { entry -> if (placed.add(entry.url)) out.add(entry) }
    return out
}

/** 自动排序（无手动记录时的基线）：已订阅按订阅顺序在前，未订阅按 usableSites 降序垫后。 */
private fun mergeVodSourcesAutomatic(
    builtinSources: List<BuiltinSourceUi>,
    vodItems: List<String>,
    activeUrl: String,
    disabledUrls: Set<String>,
): List<MergedSourceUi> {
    val byUrl = builtinSources.associateBy { it.url }
    val subscribed = ArrayList<MergedSourceUi>(vodItems.size)
    val seen = HashSet<String>(vodItems.size)
    vodItems.forEach { raw ->
        val item = parseSubscribe(raw)
        if (item.url.isEmpty() || !seen.add(item.url)) return@forEach
        val builtinEntry = byUrl[item.url]
        subscribed.add(
            MergedSourceUi(
                name = item.name,
                url = item.url,
                builtin = builtinEntry,
                subscribed = true,
                active = item.url == activeUrl || HistoryHelper.isApiLineSourceOf(item.url, activeUrl),
                disabled = item.url in disabledUrls,
                raw = raw,
                note = builtinEntry?.note.orEmpty(),
            ),
        )
    }
    val rest = builtinSources.asSequence()
        .filter { it.url.isNotEmpty() && it.url !in seen }
        .distinctBy { it.url }
        .sortedByDescending { it.usableSites ?: -1 }
        .map {
            MergedSourceUi(
                name = it.name,
                url = it.url,
                builtin = it,
                disabled = it.url in disabledUrls,
                note = it.note,
            )
        }
        .toList()
    return subscribed + rest
}
