package com.github.avbox.osc.sourcedata

import com.github.avbox.osc.api.ConfigContentDecoder
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.UserAgentPool
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

data class ProbeResult(
    val ok: Boolean,
    val httpCode: Int,
    val latencyMs: Long,
    val kind: String,
    val sites: Int,
    val note: String,
)

object SourceProbe {

    const val KIND_JSON = "json"
    const val KIND_MULTI = "multi"
    const val KIND_IMAGE = "image"
    const val KIND_UNKNOWN = "unknown"

    private const val FAIL_TIMEOUT = "超时" // i18n: keep
    private const val FAIL_CONNECT = "连接失败" // i18n: keep
    private const val FAIL_PARSE = "解析失败" // i18n: keep

    suspend fun probe(url: String, timeoutMs: Int = 12000): ProbeResult = withContext(Dispatchers.IO) {
        val startNs = System.nanoTime()
        fun elapsed(): Long = (System.nanoTime() - startNs) / 1_000_000
        var httpCode = 0
        try {
            val base = HttpClients.defaultClient ?: OkHttpClient()
            val client = base.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", UserAgentPool.random())
                .build()
            client.newCall(request).execute().use { response ->
                httpCode = response.code
                if (!response.isSuccessful) {
                    return@withContext ProbeResult(false, httpCode, elapsed(), "", 0, "HTTP $httpCode")
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                val kind = detectKind(response.header("Content-Type"), bytes)
                if (kind == KIND_UNKNOWN) {
                    return@withContext ProbeResult(false, httpCode, elapsed(), "", 0, FAIL_PARSE)
                }
                val sites = if (kind == KIND_IMAGE) {
                    countImageSites(bytes)
                } else {
                    countSites(String(bytes, Charsets.UTF_8))
                }
                ProbeResult(true, httpCode, elapsed(), kind, sites, "")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedIOException) {
            ProbeResult(false, httpCode, elapsed(), "", 0, FAIL_TIMEOUT)
        } catch (e: Exception) {
            ProbeResult(false, httpCode, elapsed(), "", 0, FAIL_CONNECT)
        }
    }

    /** 按 content-type 与内容判定源类型：image / multi(多仓) / json / unknown。 */
    fun detectKind(contentType: String?, bytes: ByteArray): String {
        val ct = contentType?.lowercase().orEmpty()
        if (ct.startsWith("image/") || ConfigContentDecoder.hasImageMagic(bytes)) return KIND_IMAGE
        val element = parseJson(String(bytes, Charsets.UTF_8)) ?: return KIND_UNKNOWN
        if (element.isJsonArray) return KIND_MULTI
        if (!element.isJsonObject) return KIND_UNKNOWN
        val obj = element.asJsonObject
        if (obj.has("sites")) return KIND_JSON
        if (obj.has("urls")) return KIND_MULTI
        return KIND_JSON
    }

    /** 数 JSON 配置里的站点数（sites 数组）或多仓数（urls 数组）。 */
    fun countSites(text: String): Int {
        val element = parseJson(text) ?: return 0
        if (element.isJsonArray) return element.asJsonArray.size()
        if (!element.isJsonObject) return 0
        val obj = element.asJsonObject
        obj.get("sites")?.takeIf { it.isJsonArray }?.let { return it.asJsonArray.size() }
        obj.get("urls")?.takeIf { it.isJsonArray }?.let { return it.asJsonArray.size() }
        return 0
    }

    /** 图片配置：解包内藏 base64 JSON 再数站点，解不出按 0（仍算可用）。 */
    fun countImageSites(bytes: ByteArray): Int {
        val json = ConfigContentDecoder.decode(bytes) ?: return 0
        return countSites(json)
    }

    private fun parseJson(text: String): JsonElement? {
        val body = text.trim().removePrefix("\uFEFF")
        if (body.isEmpty()) return null
        // \u5148\u8FC7 stripComments\uFF08\u53BB\u6CE8\u91CA + \u53BB\u5C3E\u9017\u53F7\uFF09\u518D\u89E3\u6790\uFF1AGson \u5BBD\u677E\u6A21\u5F0F\u9047\u5230\u5C3E\u9017\u53F7\u4F1A\u591A\u8865\u4E00\u4E2A null \u5143\u7D20
        parseLenient(ConfigContentDecoder.stripComments(body))?.let { return it }
        return parseLenient(body)
    }

    private fun parseLenient(text: String): JsonElement? = try {
        JsonParser.parseString(text)
    } catch (e: Exception) {
        null
    }
}
