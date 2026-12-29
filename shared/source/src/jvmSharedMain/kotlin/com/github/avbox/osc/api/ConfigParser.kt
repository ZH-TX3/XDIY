package com.github.avbox.osc.api

import com.github.avbox.osc.bean.LiveSettingItem
import com.github.avbox.osc.bean.LiveSourceBean
import com.github.avbox.osc.bean.ParseBean
import com.github.avbox.osc.bean.SourceBean
import com.github.avbox.osc.bean.SourceDepot
import com.github.avbox.osc.util.ConfigDefaults
import com.github.avbox.osc.util.HeaderGuard
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.RegexUtils
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

import java.util.ArrayList
import java.util.HashMap
import java.util.function.Supplier

object ConfigParser {

    private val gson = Gson()

    private val DEPOT_URL_KEYS = arrayOf("url", "api", "url2")

    private fun isEmpty(text: String?): Boolean {
        return text == null || text.length == 0
    }

    @JvmStatic
    fun trimJsonObject(content: String?): String {
        if (content == null) {
            return ""
        }
        val trimContent = content.trim { it <= ' ' }
        val start = trimContent.indexOf("{")
        val end = trimContent.lastIndexOf("}")
        if (start >= 0 && end > start) {
            return trimContent.substring(start, end + 1)
        }
        return trimContent
    }

    @JvmStatic
    fun isLiveJsonContent(content: String?): Boolean {
        if (content == null) return false
        var text = content.trim { it <= ' ' }
        if (text.startsWith("\uFEFF")) text = text.substring(1).trim { it <= ' ' }
        return text.startsWith("{")
    }

    @JvmStatic
    fun extractLiveTextEpg(content: String?): String {
        if (content == null) return ""
        val text = content.replace("\r\n", "\n").replace('\r', '\n')
        val lines = RegexUtils.getPattern("\n").split(text)
        for (rawLine in lines) {
            var line = rawLine
            line = line.trim { it <= ' ' }
            if (line.startsWith("\uFEFF")) line = line.substring(1).trim { it <= ' ' }
            if (!line.startsWith("#EXTM3U")) continue
            var epg = extractQuotedAttr(line, "x-tvg-url")
            if (epg.isEmpty()) epg = extractQuotedAttr(line, "tvg-url")
            if (epg.isEmpty()) epg = extractQuotedAttr(line, "url-tvg")
            return epg
        }
        return ""
    }

    @JvmStatic
    fun extractQuotedAttr(line: String, key: String): String {
        val token = "$key=\""
        var start = line.indexOf(token)
        if (start < 0) return ""
        start += token.length
        val end = line.indexOf("\"", start)
        if (end < 0) return ""
        return line.substring(start, end).trim { it <= ' ' }
    }

    @JvmStatic
    fun parseSites(infoJson: JsonObject): List<SourceBean> {
        val sites: MutableList<SourceBean> = ArrayList()
        for (opt in infoJson.get("sites").asJsonArray) {
            val obj = opt as JsonObject
            if (!obj.has("key") || !obj.has("type") || !obj.has("api")) {
                AppLog.i("echo-skip incomplete site config: " + obj)
                continue
            }
            val sb = SourceBean()
            val siteKey = obj.get("key").asString.trim { it <= ' ' }
            sb.key = siteKey
            sb.name = if (obj.has("name")) obj.get("name").asString.trim { it <= ' ' } else siteKey
            sb.type = obj.get("type").asInt
            sb.api = obj.get("api").asString.trim { it <= ' ' }
            sb.searchable = ConfigDefaults.safeJsonInt(obj, "searchable", 1)
            sb.quickSearch = ConfigDefaults.safeJsonInt(obj, "quickSearch", 1)
            sb.changeable = ConfigDefaults.safeJsonInt(obj, "changeable", 1)
            if (siteKey.startsWith("py_")) {
                sb.filterable = 1
            } else {
                sb.filterable = ConfigDefaults.safeJsonInt(obj, "filterable", 1)
            }
            sb.playerUrl = ConfigDefaults.safeJsonString(obj, "playUrl", "")
            sb.ext = ConfigDefaults.safeJsonString(obj, "ext", "")
            sb.jar = ConfigDefaults.safeJsonString(obj, "jar", "")
            sb.playerType = ConfigDefaults.safeJsonInt(obj, "playerType", -1)
            sb.categories = ConfigDefaults.safeJsonStringList(obj, "categories")
            sb.timeout = ConfigDefaults.safeJsonInt(obj, "timeout", 0)
            sb.clickSelector = ConfigDefaults.safeJsonString(obj, "click", "")
            sb.style = ConfigDefaults.safeJsonString(obj, "style", "")
            sb.icon = ConfigDefaults.safeJsonString(obj, "icon", "")
            sb.hide = ConfigDefaults.safeJsonInt(obj, "hide", 0)
            sb.indexs = ConfigDefaults.safeJsonInt(obj, "indexs", 0)
            sb.danmaku = ConfigDefaults.safeJsonInt(obj, "danmaku", 1)
            sb.header = parseHeaderObject(obj, "header")
            val extPreview = sb.ext
            AppLog.i("echo-site:" + sb.name + " icon:" + sb.icon
                    + " ext:" + (if (extPreview != null && extPreview.length > 160) extPreview.substring(0, 160) else extPreview))
            sites.add(sb)
        }
        return sites
    }

    @JvmStatic
    fun parseParseBeans(infoJson: JsonObject): List<ParseBean> {
        val parseBeans: MutableList<ParseBean> = ArrayList()
        if (!infoJson.has("parses")) return parseBeans
        val parses = infoJson.get("parses")
        if (parses == null || !parses.isJsonArray) return parseBeans
        for (opt in parses.asJsonArray) {
            if (opt == null || !opt.isJsonObject) continue
            val obj = opt.asJsonObject
            val pb = ParseBean()
            pb.name = ConfigDefaults.safeJsonString(obj, "name", "")
            pb.url = ConfigDefaults.safeJsonString(obj, "url", "")
            val ext = if (obj.has("ext") && obj.get("ext").isJsonObject) obj.getAsJsonObject("ext").toString() else ""
            pb.ext = ext
            pb.type = ConfigDefaults.safeJsonInt(obj, "type", 0)
            if (pb.name.isNullOrEmpty() && pb.url.isNullOrEmpty()) continue
            parseBeans.add(pb)
        }
        return parseBeans
    }

    @JvmStatic
    fun parseFlags(infoJson: JsonObject): List<String> = ConfigDefaults.safeJsonStringList(infoJson, "flags")

    @JvmStatic
    fun parseLiveSources(infoJson: JsonObject): List<LiveSourceBean> {
        val result: MutableList<LiveSourceBean> = ArrayList()
        if (!infoJson.has("lives")) return result
        val lives = infoJson.get("lives")
        if (lives == null || !lives.isJsonArray) return result
        for (opt in lives.asJsonArray) {
            if (opt == null || !opt.isJsonObject) continue
            val obj = opt.asJsonObject
            val bean = LiveSourceBean()
            bean.name = ConfigDefaults.safeJsonString(obj, "name", "")
            bean.api = ConfigDefaults.safeJsonString(obj, "api", "")
            bean.type = ConfigDefaults.safeJsonInt(obj, "type", 0)
            bean.url = ConfigDefaults.safeJsonString(obj, "url", "")
            bean.jar = ConfigDefaults.safeJsonString(obj, "jar", "")
            bean.ext = ConfigDefaults.safeJsonString(obj, "ext", "")
            bean.epg = ConfigDefaults.safeJsonString(obj, "epg", "")
            bean.ua = ConfigDefaults.safeJsonString(obj, "ua", "")
            bean.timeout = ConfigDefaults.safeJsonInt(obj, "timeout", 0)
            bean.group = ConfigDefaults.safeJsonString(obj, "group", "")
            bean.header = parseHeaderObject(obj, "header")
            result.add(bean)
        }
        return result
    }

    @JvmStatic
    fun parseApiCollection(jsonStr: String?): ArrayList<String> {
        val apiLines = ArrayList<String>()
        try {
            if (jsonStr == null) return apiLines
            var text = jsonStr.trim { it <= ' ' }
            if (text.startsWith("\uFEFF")) text = text.substring(1).trim { it <= ' ' }
            if (text.isEmpty()) return apiLines
            if (text.startsWith("[")) {
                val arrayJson = trimJsonArray(text)
                if (arrayJson.isEmpty()) return apiLines
                appendDepotItems(gson.fromJson(arrayJson, JsonArray::class.java), apiLines)
                return apiLines
            }
            val json = trimJsonObject(text)
            if (isEmpty(json)) {
                return apiLines
            }
            val infoJson = try {
                gson.fromJson(json, JsonObject::class.java)
            } catch (ignored: Throwable) {
                null
            }
            if (infoJson == null || infoJson.has("sites")) {
                return apiLines
            }
            for (entry in infoJson.entrySet()) {
                if (entry.key != "urls" && entry.key != "storeHouse") continue
                val value = entry.value
                if (value != null && value.isJsonArray) {
                    appendDepotItems(value.asJsonArray, apiLines)
                }
            }
        } catch (ignored: Throwable) {
            AppLog.d("ApiConfig", "api lines parse failed, keep lines so far")
        }
        return apiLines
    }

    private fun trimJsonArray(content: String?): String {
        if (content == null) return ""
        val text = content.trim { it <= ' ' }
        val start = text.indexOf("[")
        val end = text.lastIndexOf("]")
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1)
        }
        return ""
    }

    private fun appendDepotItems(array: JsonArray?, out: ArrayList<String>) {
        if (array == null) return
        for (element in array) {
            if (element == null || element.isJsonNull) continue
            var name = ""
            var url = ""
            if (element.isJsonObject) {
                val obj = element.asJsonObject
                name = SourceDepot.string(obj, "name")
                url = firstDepotUrl(obj)
            } else if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                url = element.asString
            }
            if (url.trim { it <= ' ' }.isEmpty()) continue
            out.add(HistoryHelper.buildApiLine(name, url))
        }
    }

    private fun firstDepotUrl(obj: JsonObject): String {
        for (key in DEPOT_URL_KEYS) {
            val value = SourceDepot.string(obj, key)
            if (value.trim { it <= ' ' }.isNotEmpty()) return value
        }
        return ""
    }

    @JvmStatic
    fun isDepotJson(infoJson: JsonObject?): Boolean {
        if (infoJson == null || infoJson.has("sites")) return false
        if (!infoJson.has("urls")) return false
        val urls = infoJson.get("urls")
        return urls != null && urls.isJsonArray && urls.asJsonArray.size() > 0
    }

    @JvmStatic
    fun parseLiveSettingItems(livesGroups: JsonArray): ArrayList<LiveSettingItem> {
        val liveSettingItemList = ArrayList<LiveSettingItem>()
        for (i in 0 until livesGroups.size()) {
            val jsonObject = livesGroups.get(i).asJsonObject
            val name = if (jsonObject.has("name")) jsonObject.get("name").asString else "线路" + (i + 1) // i18n: keep(数据默认名,进 bean 且被 ConfigParserTest 锁定)
            val liveSettingItem = LiveSettingItem()
            liveSettingItem.itemIndex = i
            liveSettingItem.itemName = name
            liveSettingItemList.add(liveSettingItem)
        }
        return liveSettingItemList
    }

    @JvmStatic
    fun parseHosts(hostsArray: JsonArray): MutableMap<String, String> {
        val hosts: MutableMap<String, String> = HashMap()
        for (i in 0 until hostsArray.size()) {
            val entry = hostsArray.get(i).asString
            val parts = RegexUtils.getPattern("=").split(entry, 2)
            if (parts.size == 2) {
                hosts[parts[0]] = parts[1]
            }
        }
        return hosts
    }

    @JvmStatic
    fun parseHeaderObject(obj: JsonObject?, key: String): MutableMap<String, String>? {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject) {
            return null
        }
        val header: MutableMap<String, String> = HashMap()
        for (entry in obj.getAsJsonObject(key).entrySet()) {
            if (entry.value == null || !entry.value.isJsonPrimitive) continue
            val name = entry.key
            val value = entry.value.asString
            if (!HeaderGuard.isSendable(name, value)) {
                AppLog.i("echo-site-header-skip:" + name)
                continue
            }
            header[name] = value
        }
        return if (header.isEmpty()) null else header
    }

    @JvmStatic
    fun parseLiveChannelName(obj: JsonObject?, sourceUrls: ArrayList<String>): String {
        if (obj != null && obj.has("name")) {
            val name = obj.get("name")
            if (name != null && name.isJsonPrimitive) {
                val text = name.asString.trim { it <= ' ' }
                if (text.isNotEmpty()) return text
            }
        }
        for (url in sourceUrls) {
            if (url.isNotEmpty()) return url
        }
        return ""
    }

    @JvmStatic
    fun parseLiveCatchup(obj: JsonObject?): JsonObject? {
        if (obj == null || !obj.has("catchup")) return null
        val catchup = obj.get("catchup")
        if (catchup == null || catchup.isJsonNull) return null
        if (catchup.isJsonObject) return catchup.asJsonObject
        if (!catchup.isJsonPrimitive) return null
        val catchupObj = JsonObject()
        catchupObj.addProperty("type", catchup.asString)
        val source = ConfigDefaults.safeJsonString(obj, "catchup-source", "")
        if (source.isNotEmpty()) catchupObj.addProperty("source", source)
        val replace = ConfigDefaults.safeJsonString(obj, "catchup-replace", "")
        if (replace.isNotEmpty()) catchupObj.addProperty("replace", replace)
        return catchupObj
    }

    @JvmStatic
    fun clanToAddress(lanLink: String, localFileBase: Supplier<String>): String {
        if (lanLink.startsWith("clan://localhost/")) {
            return lanLink.replace("clan://localhost/", localFileBase.get() + "file/")
        } else {
            val link = lanLink.substring(7)
            val end = link.indexOf('/')
            return "http://" + link.substring(0, end) + "/file/" + link.substring(end + 1)
        }
    }

    @JvmStatic
    fun clanContentFix(lanLink: String, content: String): String {
        val fix = lanLink.substring(0, lanLink.indexOf("/file/") + 6)
        return content.replace("clan://localhost/", fix).replace("file://", fix)
    }

    @JvmStatic
    fun fixContentPath(url: String, content: String, localFileBase: Supplier<String>): String {
        var url = url
        var content = content
        if (content.contains("\"./") || content.contains("\"../")) {
            url = url.replace("file://", "clan://localhost/")
            if (!url.startsWith("http") && !url.startsWith("clan://")) {
                url = "http://" + url
            }
            if (url.startsWith("clan://")) url = clanToAddress(url, localFileBase)
            content = content.replace("../", resolveRelative(url, "../"))
            content = content.replace("./", resolveRelative(url, "./"))
        }
        return content
    }

    @JvmStatic
    fun configUrl(apiUrl: String, localFileBase: Supplier<String>): ConfigUrl {
        var key: String? = null
        var configUrl = ""
        val pk = ";pk;"
        var apiUrl = apiUrl
        apiUrl = apiUrl.replace("file://", "clan://localhost/")
        if (apiUrl.contains(pk)) {
            val a = RegexUtils.getPattern(pk).split(apiUrl)
            key = a[1]
            if (apiUrl.startsWith("clan")) {
                configUrl = clanToAddress(a[0], localFileBase)
            } else if (apiUrl.startsWith("http")) {
                configUrl = a[0]
            } else {
                configUrl = "http://" + a[0]
            }
        } else if (apiUrl.startsWith("clan")) {
            configUrl = clanToAddress(apiUrl, localFileBase)
        } else if (!apiUrl.startsWith("http")) {
            configUrl = "http://" + apiUrl
        } else {
            configUrl = apiUrl
        }
        return ConfigUrl(configUrl, key)
    }

    private fun resolveRelative(baseUri: String, referenceUri: String): String {
        baseUri.toHttpUrlOrNull()?.resolve(referenceUri)?.let { return it.toString() }
        return try {
            java.net.URI(baseUri).resolve(referenceUri).toString()
        } catch (th: Throwable) {
            baseUri
        }
    }

    class ConfigUrl(@JvmField val url: String, @JvmField val key: String?)
}
