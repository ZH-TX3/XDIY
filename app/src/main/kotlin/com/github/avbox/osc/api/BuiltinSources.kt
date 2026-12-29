package com.github.avbox.osc.api

import android.content.Context
import com.github.avbox.osc.util.AppLog
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName

data class BuiltinSource(
    val name: String,
    val url: String,
    val kind: String,
    val sites: Int,
    val mirror: String?,
    val status: String? = null,
    val httpCode: Int? = null,
    val latencyMs: Long? = null,
    val checkedAt: String? = null,
    val note: String? = null,
    val spiderGuard: Boolean? = null,
    val directSites: Int? = null,
    val usableSites: Int? = null,
)

object BuiltinSources {

    private const val ASSET_NAME = "builtin_sources.json"

    private data class Raw(
        val name: String? = null,
        val url: String? = null,
        val kind: String? = null,
        val sites: Int = 0,
        val count: Int = 0,
        val mirror: String? = null,
        val status: String? = null,
        @SerializedName("http_code") val httpCode: Int? = null,
        @SerializedName("latency_ms") val latencyMs: Long? = null,
        @SerializedName("checked_at") val checkedAt: String? = null,
        val note: String? = null,
        @SerializedName("spider_guard") val spiderGuard: Boolean? = null,
        @SerializedName("direct_sites") val directSites: Int? = null,
        @SerializedName("usable_sites") val usableSites: Int? = null,
    )

    fun load(context: Context): List<BuiltinSource> = try {
        val json = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
        val raw = Gson().fromJson(json, Array<Raw>::class.java) ?: emptyArray()
        raw.mapNotNull { item ->
            val url = item.url?.trim().orEmpty()
            if (url.isEmpty()) return@mapNotNull null
            BuiltinSource(
                name = item.name?.trim().orEmpty().ifEmpty { url },
                url = url,
                kind = item.kind?.trim().orEmpty().ifEmpty { "json" },
                sites = if (item.sites > 0) item.sites else item.count,
                mirror = item.mirror?.trim()?.takeIf { it.isNotEmpty() },
                status = item.status?.trim()?.takeIf { it.isNotEmpty() },
                httpCode = item.httpCode,
                latencyMs = item.latencyMs,
                checkedAt = item.checkedAt?.trim()?.takeIf { it.isNotEmpty() },
                note = item.note?.trim()?.takeIf { it.isNotEmpty() },
                spiderGuard = item.spiderGuard,
                directSites = item.directSites,
                usableSites = item.usableSites,
            )
        }
    } catch (e: Exception) {
        AppLog.e("builtin-sources load failed", e)
        emptyList()
    }
}
