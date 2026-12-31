package com.github.avbox.osc.ui.page

import androidx.compose.runtime.Immutable
import com.github.avbox.osc.util.HistoryHelper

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
    /** 点播 tab 单列表：builtin+订阅合并、已订阅排前（纯派生，desktop 无 builtin 时自然为订阅列表）。 */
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
    val probeOne: (String) -> Unit = {},
    val probeAll: () -> Unit = {},
    val moveSource: (String, Int, List<String>) -> Unit = { _, _, _ -> },
    val tmdb: ConfigTmdbActions,
    val pickLocalFile: ((name: String, api: String) -> Unit) -> Unit,
)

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
 * 推荐源与订阅合并为单一展示列表：
 * 已订阅的按订阅顺序排最前，未订阅的按 builtin 顺序（usableSites 降序）跟在后面。
 */
fun mergeVodSources(
    builtinSources: List<BuiltinSourceUi>,
    vodItems: List<String>,
    activeUrl: String,
    disabledUrls: Set<String>,
    manualOrder: List<String> = emptyList(),
): List<MergedSourceUi> {
    val merged = mergeVodSourcesAutomatic(builtinSources, vodItems, activeUrl, disabledUrls)
    if (manualOrder.isEmpty()) return merged
    val byUrl = merged.associateBy { it.url }
    val out = ArrayList<MergedSourceUi>(merged.size)
    val placed = HashSet<String>()
    // 手动记录的顺序优先（stale url 跳过、重复记录取首次出现位）
    manualOrder.forEach { url ->
        val entry = byUrl[url] ?: return@forEach
        if (!placed.add(url)) return@forEach
        out.add(entry)
    }
    // 激活源钉顶（压过手动排序——用户切源后立即可见）
    if (activeUrl.isNotEmpty()) {
        val active = out.firstOrNull { it.active }
        if (active != null && out.remove(active)) out.add(0, active)
    }
    // 手动没覆盖的源按自动顺序垫后
    merged.forEach { if (it.url !in placed) out.add(it) }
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

/**
 * 拖动落定：把 [url] 在可见列表里挪到 [toIndex]，返回新的 manualOrder（持久化用）。
 * - 越界钳制到列表末尾
 * - url 不在可见列表 → 返回现值（manualOrderOf 语义：维持 KV 现值不动）
 */
fun resolveManualOrder(
    visibleUrls: List<String>,
    url: String,
    toIndex: Int,
): List<String> {
    val existing = visibleUrls
    if (!existing.contains(url)) return existing
    val clamped = toIndex.coerceIn(0, existing.size - 1)
    val next = existing.toMutableList()
    next.remove(url)
    next.add(clamped, url)
    return next
}
