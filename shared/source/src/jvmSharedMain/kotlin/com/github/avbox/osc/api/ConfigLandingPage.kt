package com.github.avbox.osc.api

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.Locale

/**
 * 从 HTML 落地页（导航页）里提取真实配置地址。
 *
 * 顺序：先按出现顺序收集 `<a href>` 里像配置的链接（http/https 或相对路径，解析成绝对地址），
 * 再按出现顺序用正则兜底收集页面里的裸 URL；滤掉图片/静态资源与非 http(s) 协议；整体按出现顺序去重。
 */
fun extractConfigLinks(html: String, baseUrl: String): List<String> {
    if (html.isEmpty()) return emptyList()
    val links = LinkedHashSet<String>()
    for (href in anchorHrefs(html)) {
        addLink(href, baseUrl, links)
    }
    for (match in BARE_URL_REGEX.findAll(html)) {
        addLink(trimTrailingPunctuation(match.value), baseUrl, links)
    }
    return links.toList()
}

private val ANCHOR_HREF_REGEX = Regex(
    """<a\b[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'<>`]+))""",
    RegexOption.IGNORE_CASE,
)

private val BARE_URL_REGEX = Regex(
    """https?://[^\s"'<>`\\]+""",
    RegexOption.IGNORE_CASE,
)

private val AMP_ENTITY_REGEX = Regex("&amp;", RegexOption.IGNORE_CASE)

private val SKIP_SCHEMES = arrayOf("javascript:", "mailto:", "data:", "tel:", "ftp:", "blob:")

private val STATIC_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "bmp", "webp", "svg", "ico",
    "css", "js", "mjs", "map", "woff", "woff2", "ttf", "eot", "otf",
    "mp4", "mp3", "m3u8", "avi", "mkv", "flv", "ts", "wmv", "mov",
    "zip", "rar", "7z", "apk", "exe", "dmg", "iso", "pdf",
)

private fun anchorHrefs(html: String): List<String> {
    val hrefs = ArrayList<String>()
    for (match in ANCHOR_HREF_REGEX.findAll(html)) {
        val groups = match.groupValues
        val raw = groups[1].ifEmpty { groups[2].ifEmpty { groups[3] } }
        val href = decodeBasicEntities(raw).trim { it <= ' ' }
        if (href.isNotEmpty()) hrefs.add(href)
    }
    return hrefs
}

private fun addLink(rawLink: String, baseUrl: String, out: MutableSet<String>) {
    val link = decodeBasicEntities(rawLink).trim { it <= ' ' }
    if (link.isEmpty()) return
    if (link.startsWith("#") || link.startsWith("?")) return
    val lower = link.lowercase(Locale.ROOT)
    for (scheme in SKIP_SCHEMES) {
        if (lower.startsWith(scheme)) return
    }
    val resolved = resolveLink(baseUrl, link) ?: return
    if (!isHttpUrl(resolved)) return
    if (isStaticAsset(resolved)) return
    out.add(resolved)
}

private fun resolveLink(baseUrl: String, link: String): String? {
    val lower = link.lowercase(Locale.ROOT)
    if (lower.startsWith("http://") || lower.startsWith("https://")) return link
    val base = baseUrl.trim { it <= ' ' }
    if (base.isEmpty()) return null
    base.toHttpUrlOrNull()?.let { httpBase ->
        httpBase.resolve(link)?.let { return it.toString() }
    }
    return try {
        val resolved = URI(base).resolve(link).toString()
        if (isHttpUrl(resolved)) resolved else null
    } catch (ignored: Throwable) {
        null
    }
}

private fun isHttpUrl(url: String): Boolean {
    val lower = url.lowercase(Locale.ROOT)
    return lower.startsWith("http://") || lower.startsWith("https://")
}

private fun isStaticAsset(url: String): Boolean {
    var path = url
    val fragmentIndex = path.indexOf('#')
    if (fragmentIndex >= 0) path = path.substring(0, fragmentIndex)
    val queryIndex = path.indexOf('?')
    if (queryIndex >= 0) path = path.substring(0, queryIndex)
    val slashIndex = path.lastIndexOf('/')
    val name = (if (slashIndex >= 0) path.substring(slashIndex + 1) else path).lowercase(Locale.ROOT)
    val dotIndex = name.lastIndexOf('.')
    if (dotIndex < 0 || dotIndex == name.length - 1) return false
    return name.substring(dotIndex + 1) in STATIC_EXTENSIONS
}

private fun decodeBasicEntities(text: String): String {
    if (!text.contains('&')) return text
    return AMP_ENTITY_REGEX.replace(text, "&")
}

private fun trimTrailingPunctuation(url: String): String {
    var end = url.length
    while (end > 0) {
        val ch = url[end - 1]
        if (ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?' ||
            ch == ')' || ch == ']' || ch == '}' || ch == '\'' || ch == '"' || ch == '`'
        ) {
            end--
        } else {
            break
        }
    }
    return url.substring(0, end)
}
