package com.github.avbox.osc.api

import com.github.avbox.osc.util.AES
import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

/**
 * TVBox 配置内容预处理：图片配置（JPEG/PNG/GIF/WEBP 内藏 base64 JSON）解包、
 * UTF-8 BOM 剥离、JSON 注释与尾逗号剥离、字符串内裸控制字符转义修复、
 * 单引号字符串转双引号（JSON5/fastjson 子集）、「标记 base64 → 2423」嵌套解包。
 * 所有解包分支都要求解出严格 JsonObject 才接受，失败一律回退原文。
 */
object ConfigContentDecoder {

    private const val MIN_TEXT_BASE64_RUN = 500
    private const val MIN_IMAGE_BASE64_RUN = 16
    private const val MIN_PURE_BASE64_LENGTH = 100
    private val BASE64_RUN_REGEX = Regex("[A-Za-z0-9+/=]{$MIN_IMAGE_BASE64_RUN,}")
    /** 标记长度 8~16 位可变（alist-tvbox ConfigPayloadExtractor 同款；固定 8 位会漏 9~16 位的变体）。 */
    private val MARKER_REGEX = Regex("[A-Za-z0-9]{8,16}\\*\\*")
    private val PURE_BASE64_REGEX = Regex("[A-Za-z0-9+/_-]+={0,2}")
    private val BASE64_SCHEME_PREFIX_REGEX = Regex("^(?i)base64://")
    /** base64("{\") 以 eyJ 开头：带垃圾前缀、短于 run 阈值的裸 base64 配置靠它捞回（alist-tvbox 同款）。 */
    private const val EYJ_PREFIX = "eyJ"
    private const val EYJ_MAX_ATTEMPTS = 4
    /** eyJ 分支的配置特征键：解出的 JsonObject 至少含一个才接受（防 JWT/HTML 误判）。 */
    private val CONFIG_KEYS = arrayOf(
        "sites", "lives", "parses", "urls", "storeHouse", "spider", "wallpaper", "rules", "warning"
    )
    /** 解码分支递归层数上限（base64 里再套 base64/标记/2423 的配置）；每层都过严格 JsonObject 门槛。 */
    private const val MAX_DECODE_DEPTH = 3
    private const val LOG_TAG = "echo-decode"

    /** UTF-8 BOM：okhttp body.string() 解码后是 U+FEFF；按 ISO_8859_1 读坏后是 ï»¿ 三字符。 */
    private const val BOM_UTF8 = "\uFEFF"
    private const val BOM_LATIN1_MOJIBAKE = "\u00EF\u00BB\u00BF"
    /** 2423 格式：整体是 hex 文本，元信息与末 13 位 iv 分别位于两端。 */
    private const val FORMAT_2423_HEAD = "2423"
    private const val FORMAT_2423_DATA_MARK = "2324"
    private const val FORMAT_2423_TAIL_HEX_LEN = 26
    private const val FORMAT_2423_IV_LEN = 13

    /** 从文本形式（可能已按 charset 读坏）的图片配置中解出 JSON 文本。 */
    fun decode(text: String, acceptConfigOnly: Boolean = false): String? {
        val imageMagic = hasImageMagicText(text)
        return decodeFromText(text, imageMagic, 0, acceptConfigOnly)
    }

    /** 从原始字节形式的图片配置中解出 JSON 文本；优先取图片结束标记之后的负载。 */
    fun decode(bytes: ByteArray, acceptConfigOnly: Boolean = false): String? {
        val magic = hasImageMagic(bytes)
        if (magic) {
            val tailStart = imageTailStart(bytes)
            if (tailStart != null && tailStart < bytes.size) {
                val tail = String(bytes, tailStart, bytes.size - tailStart, Charsets.ISO_8859_1)
                decodeFromText(tail, true, 0, acceptConfigOnly)?.let { return it }
            }
        }
        return decodeFromText(String(bytes, Charsets.ISO_8859_1), magic, 0, acceptConfigOnly)
    }

    /**
     * 图片尾负载起点（alist-tvbox ConfigPayloadExtractor 同款）：
     * JPEG 取最后一个 FFD9 之后、PNG 取 IEND 块（含 4 字节 CRC）之后、
     * GIF 取最后一个 00 3B 之后、WEBP 按 RIFF 尺寸字段边界。取不到返回 null。
     */
    private fun imageTailStart(bytes: ByteArray): Int? {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            for (i in bytes.size - 2 downTo 0) {
                if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) return i + 2
            }
            return null
        }
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) {
            val idx = indexOfBytes(bytes, byteArrayOf(0x49, 0x45, 0x4E, 0x44), 0)
            return if (idx >= 0) idx + 8 else null
        }
        if (bytes.size >= 3 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) {
            for (i in bytes.size - 2 downTo 0) {
                if (bytes[i] == 0x00.toByte() && bytes[i + 1] == 0x3B.toByte()) return i + 2
            }
            return null
        }
        if (bytes.size >= 12 &&
            String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
            String(bytes, 8, 4, Charsets.ISO_8859_1) == "WEBP"
        ) {
            val riffSize = (bytes[4].toInt() and 0xFF) or
                ((bytes[5].toInt() and 0xFF) shl 8) or
                ((bytes[6].toInt() and 0xFF) shl 16) or
                ((bytes[7].toInt() and 0xFF) shl 24)
            val end = riffSize + 8
            return if (end in 12 until bytes.size) end else null
        }
        return null
    }

    private fun indexOfBytes(source: ByteArray, target: ByteArray, from: Int): Int {
        outer@ for (i in from..source.size - target.size) {
            for (j in target.indices) {
                if (source[i + j] != target[j]) continue@outer
            }
            return i
        }
        return -1
    }

    /** 去掉字符串字面量之外的 // 与 /* */ 注释，以及 } / ] 前多余的尾逗号。 */
    fun stripComments(input: String): String {
        val text = stripBom(input)
        if (parseJsonObject(text) != null) return text
        return removeTrailingCommas(removeComments(text))
    }

    /**
     * 统一入口：已是合法 JSON 原样返回；否则头尾垃圾截取 → 图片解包 → 注释剥离 → 裸控制字符修复 → 单引号转双引号 → 返回原串。
     * [acceptConfigOnly] 只约束「解码分支」（decode 解包出的内容）：解出 JSON 但缺配置特征键（sites/urls/
     * lives/storeHouse…）时不接受、继续走后续分支；空对象 {} 同样拒绝。直接文本路径
     * （extract/strip/repair）不受此门槛约束——多仓直链、纯 live 列表本来就该原样通过。
     */
    fun normalize(input: String, acceptConfigOnly: Boolean = false): String {
        val text = stripBom(input)
        if (parseJsonObject(text) != null) return text
        // 头尾注入的垃圾页脚（拾光多仓真样本：JSON 完好、末个 } 之后跟着 137 字符 <div> 广告）：
        // 截取首个 { 到末个 }，截完必须严格解析通过才采纳，纯文本非 JSON 不会被误截
        extractJsonObjectText(text)?.let { return it }
        decode(text, acceptConfigOnly)?.let { return it }
        val stripped = stripComments(text)
        if (parsedJsonObjectOrNull(stripped)) return stripped
        val repaired = escapeRawControlCharsInStrings(stripped)
        if (parsedJsonObjectOrNull(repaired)) return repaired
        // 控制字符修复 + \' 剥离的合成修复（fenghe 2423 真样本：ext 嵌套串同时有裸 \n 与 \'，
        // 两个独立修复各自通过不了，串起来才严格解析通过）
        val both = singleQuotedStringsToDouble(repaired)
        if (both !== repaired && parsedJsonObjectOrNull(both)) return both
        val repaired2 = escapeRawControlCharsInStrings(singleQuotedStringsToDouble(stripped))
        if (repaired2 !== stripped && parsedJsonObjectOrNull(repaired2)) return repaired2
        val singleQuoted = singleQuotedStringsToDouble(repaired)
        if (singleQuoted !== repaired && parsedJsonObjectOrNull(singleQuoted)) return singleQuoted
        return input
    }

    fun hasImageMagic(bytes: ByteArray): Boolean {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return true
        if (bytes.size >= 4 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) return true
        if (bytes.size >= 3 &&
            bytes[0] == 0x47.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x46.toByte()
        ) return true
        if (bytes.size >= 12 &&
            String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
            String(bytes, 8, 4, Charsets.ISO_8859_1) == "WEBP"
        ) return true
        return false
    }

    private fun hasImageMagicText(text: String): Boolean {
        if (text.length < 4) return false
        val head = ByteArray(minOf(12, text.length))
        for (i in head.indices) head[i] = text[i].code.toByte()
        return hasImageMagic(head)
    }

    /**
     * 解码主链。递归深度 [depth] 有限（[MAX_DECODE_DEPTH]）防死循环：base64 解出的载荷可能又是一层
     * base64 / 标记体 / 2423 hex（myBox 的 decode(raw, depth) 同款处理）。
     * [acceptConfigOnly] = true 时解出的 JsonObject 必须含配置特征键才接受（解码分支门槛，见 normalize）；
     * 递归内层始终按 true 处理——解包出来的东西要继续当配置用，JWT/HTML 片段不允许穿透。
     */
    private fun decodeFromText(rawText: String, imageMagic: Boolean, depth: Int, acceptConfigOnly: Boolean): String? {
        val text = stripBom(rawText)
        if (depth >= MAX_DECODE_DEPTH) {
            AppLog.d(LOG_TAG, "depth limit $depth reached, inputLen=${text.length}")
            return null
        }
        // 2423 hex 体先走直解：hex 字符也是合法 base64 字母表，落进下面的 base64 扫描会把
        // 30~72KB 的密文整体当 base64 解 2~3 遍纯做无用功（真实样本 15/32.bin 同款）。
        // 解出的明文同样过「严格 JsonObject（注释剥离兜底）」门槛（15.bin 真实解出带 // 注释的配置）。
        if (!imageMagic && text.trimStart().startsWith(FORMAT_2423_HEAD)) {
            acceptDecode(decode2423(text), acceptConfigOnly || depth > 0)?.let { return it }
            // 2423 直解被拒后做合成修复再试（fenghe 真样本：ext 嵌套串内裸 \n + \' 双毒，只修一个仍非严格 JSON）
            decode2423(text)?.let { plain ->
                val repaired = escapeRawControlCharsInStrings(plain)
                if (repaired !== plain) {
                    acceptDecode(repaired, acceptConfigOnly || depth > 0)?.let { return it }
                }
                val both = singleQuotedStringsToDouble(repaired)
                if (both !== repaired) {
                    acceptDecode(both, acceptConfigOnly || depth > 0)?.let { return it }
                }
            }
            AppLog.d(LOG_TAG, "2423 decrypt fail/rejected depth=$depth inputLen=${text.length}")
        }
        val minLength = if (imageMagic) MIN_IMAGE_BASE64_RUN else MIN_TEXT_BASE64_RUN
        val candidates = BASE64_RUN_REGEX.findAll(text)
            .map { it.value }
            .filter { it.length >= minLength }
            .sortedByDescending { it.length }
            .take(16)
        for (run in candidates) {
            val decoded = decodeBase64Lenient(run) ?: continue
            // 内层递归：载荷可能还是一层 base64/标记/2423
            if (!decoded.trimStart().startsWith("{") && depth + 1 < MAX_DECODE_DEPTH) {
                decodeFromText(decoded, hasImageMagicText(decoded), depth + 1, true)?.let { return it }
            }
            val json = acceptDecode(extractJsonObjectText(decoded), acceptConfigOnly || depth > 0) ?: continue
            return json
        }
        decodeFromMarker(text, depth, acceptConfigOnly)?.let { return it }
        if (!imageMagic) decodePureBase64(text, depth, acceptConfigOnly)?.let { return it }
        decodeFromEyjPrefix(text)?.let { return it }
        return null
    }

    /**
     * 解码分支的接受门槛：解出文本必须是严格 JsonObject（注释剥离兜底，与 strictJsonObjectText 同门槛）；
     * [configOnly] 时还要求含配置特征键（多仓 {"urls":[..]}、直播 {"lives":[..]} 都算；空对象 {} 拒绝）。
     * 失败返回 null 让上层继续尝试其它分支，并记 echo-decode 日志（真机排查用）。
     */
    private fun acceptDecode(json: String?, configOnly: Boolean): String? {
        if (json == null) return null
        val strict = strictJsonObjectText(json) ?: return null
        if (!configOnly) return strict
        val obj = parseJsonObject(strict) ?: return null
        if (obj.entrySet().isEmpty()) {
            AppLog.d(LOG_TAG, "decoded empty JsonObject rejected, len=${json.length}")
            return null
        }
        if (CONFIG_KEYS.any { obj.has(it) }) return strict
        AppLog.d(LOG_TAG, "decoded non-config JsonObject rejected, keys=${obj.keySet().take(5)}")
        return null
    }

    /** `XXXXXXXX**` 标记之后是 base64（可能带换行/空白）；只有解出严格 JsonObject 才接受。 */
    private fun decodeFromMarker(text: String, depth: Int, acceptConfigOnly: Boolean): String? {
        for (match in MARKER_REGEX.findAll(text)) {
            val tail = text.substring(match.range.last + 1)
            if (tail.isBlank()) continue
            val inner = decodeBase64Stripped(tail)
            // 标记载荷也可能又是一层 base64/2423/标记体：先递归，再走直接的 JSON 截取
            if (inner != null && !inner.trimStart().startsWith("{") && depth + 1 < MAX_DECODE_DEPTH) {
                decodeFromText(inner, hasImageMagicText(inner), depth + 1, true)?.let { return it }
            }
            // 常规：标记后是 base64（其载荷可能是 JSON，也可能再套一层 2423 hex，影视仓 v6.1.7 同款形状）；
            // hex 字符本身也是合法 base64 字母表，会「成功」解出乱码，所以原文 tail 也要作为候补再试一遍。
            for (candidate in listOfNotNull(inner, tail)) {
                acceptDecode(extractJsonObjectText(candidate), acceptConfigOnly || depth > 0)?.let { return it }
                acceptDecode(decode2423(candidate), acceptConfigOnly || depth > 0)?.let { return it }
            }
        }
        return null
    }

    /** 整段文本本身就是 base64（可夹空白，可带 base64:// 前缀）时解出 JSON；长度太短或含其它字符直接放弃。 */
    private fun decodePureBase64(text: String, depth: Int, acceptConfigOnly: Boolean): String? {
        val cleaned = BASE64_SCHEME_PREFIX_REGEX.replace(text.trimStart(), "").filterNot { it.isWhitespace() }
        // 深度 > 0 时是递归内层：外层已确认整串可解，这里只放宽长度门槛（嵌套的中间层可能不足 100 字符）
        val minLen = if (depth > 0) 8 else MIN_PURE_BASE64_LENGTH
        if (cleaned.length < minLen) return null
        if (!PURE_BASE64_REGEX.matches(cleaned)) return null
        val decoded = decodeBase64Lenient(cleaned)
        if (decoded == null) {
            AppLog.d(LOG_TAG, "pure base64 decode fail len=" + cleaned.length)
            return null
        }
        // 载荷又是一层 base64/标记体（递归）
        if (!decoded.trimStart().startsWith("{") && depth + 1 < MAX_DECODE_DEPTH) {
            decodeFromText(decoded, hasImageMagicText(decoded), depth + 1, true)?.let { return it }
        }
        if (!decoded.trimStart().startsWith("{")) {
            AppLog.d(LOG_TAG, "pure base64 payload not JSON, len=" + decoded.length)
            return null
        }
        return acceptDecode(extractJsonObjectText(decoded), acceptConfigOnly || depth > 0)
    }

    /**
     * eyJ 前缀启发式（alist-tvbox 同款）：`{"` 的 base64 以 eyJ 开头。
     * 只认「eyJ 之后（去空白）到串尾全是 base64 字符」且解出的 JsonObject 含配置特征键的，
     * 双重门槛防止把 HTML 里的 JWT（解出 {"alg":...}）误判成配置。
     */
    private fun decodeFromEyjPrefix(text: String): String? {
        var idx = text.indexOf(EYJ_PREFIX)
        var attempts = 0
        while (idx >= 0 && attempts < EYJ_MAX_ATTEMPTS) {
            val cleaned = text.substring(idx).filterNot { it.isWhitespace() }
            if (cleaned.length >= MIN_IMAGE_BASE64_RUN && PURE_BASE64_REGEX.matches(cleaned)) {
                val json = decodeBase64Lenient(cleaned)?.let { extractJsonObjectText(it) }
                if (json != null) {
                    val obj = parseJsonObject(json)
                    if (obj != null && CONFIG_KEYS.any { obj.has(it) }) return json
                }
            }
            attempts++
            idx = text.indexOf(EYJ_PREFIX, idx + EYJ_PREFIX.length)
        }
        return null
    }

    /**
     * 解码 2423 格式：`2423` + `2324` + hex(AES-128-CBC 密文) + 末尾 26 位 hex。
     * 全串 hex 解码后的小写文本以 `$#key#$` 开头，末 13 位为 iv；key/iv 均右补 '0' 到 16 位。
     * 空密钥变体（zengchaoqun ds/movies.txt 真样本：meta 只有 "$##$"）解出的 key 为空串，
     * rightPadding 空串得 16 个 '0'，密钥即全 0 —— AES.CBC 正常解出配置。
     */
    fun decode2423(input: String): String? {
        val compact = stripBom(input).trim { it <= ' ' }.replace(Regex("\\s+"), "")
        if (!compact.startsWith(FORMAT_2423_HEAD)) return null
        val markIndex = compact.indexOf(FORMAT_2423_DATA_MARK)
        if (markIndex < 0) return null
        val dataStart = markIndex + FORMAT_2423_DATA_MARK.length
        val dataEnd = compact.length - FORMAT_2423_TAIL_HEX_LEN
        if (dataEnd <= dataStart) return null
        return try {
            val data = compact.substring(dataStart, dataEnd)
            val meta = String(AES.toBytes(compact), Charset.defaultCharset()).lowercase(Locale.getDefault())
            val keyStart = meta.indexOf("\$#")
            val keyEnd = meta.indexOf("#\$")
            // 空密钥变体（zengchaoqun ds/movies.txt 真样本：meta 只有 "$##$"，key/iv 全 0 也能解）：
            // 原条件 keyEnd <= keyStart + 2 会把它拒掉；只要求两端标记都存在。
            if (keyStart < 0 || keyEnd < 0 || meta.length < FORMAT_2423_IV_LEN) return null
            val key = AES.rightPadding(meta.substring(keyStart + 2, keyEnd), "0", 16)
            val iv = AES.rightPadding(meta.substring(meta.length - FORMAT_2423_IV_LEN), "0", 16)
            AES.CBC(data, key, iv)
        } catch (e: Exception) {
            null
        }
    }

    /** 去掉文本开头的 UTF-8 BOM（U+FEFF 或按 ISO_8859_1 读坏的 ï»¿）。 */
    private fun stripBom(text: String): String {
        var t = text
        if (t.startsWith(BOM_UTF8)) t = t.substring(BOM_UTF8.length)
        if (t.startsWith(BOM_LATIN1_MOJIBAKE)) t = t.substring(BOM_LATIN1_MOJIBAKE.length)
        return t
    }

    /**
     * 修复字符串字面量内部的裸控制字符（真实样本里「简介」等字段直接折行）。
     * 只在字符串内替换，字符串外控制字符本就是合法空白；带引号状态机（双/单引号都可开串，
     * 单引号串是 fastjson/JSON5 风格），替换后必须能严格解析才被 normalize 采纳。
     */
    private fun escapeRawControlCharsInStrings(input: String): String {
        val sb = StringBuilder(input.length + 16)
        var quote = ' '
        var escaped = false
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            if (quote != ' ') {
                if (escaped) {
                    escaped = false
                    sb.append(c)
                } else if (c == '\\') {
                    // 双引号串里的 \' 是 fastjson 宽松转义（fenghe 2423 真样本毒点：href=\\'&&…），严格 JSON 拒解；
                    // 剥掉反斜杠后 \ -> ' 与 fastjson 语义一致。\\'（转义反斜杠+字面单引号）走正常路径不受影响。
                    if (quote == '"' && i + 1 < n && input[i + 1] == '\'') {
                        sb.append('\'')
                        i++
                    } else {
                        escaped = true
                        sb.append(c)
                    }
                    i++
                    continue
                } else if (c == quote) {
                    quote = ' '
                    sb.append(c)
                } else if (c < ' ') {
                    when (c) {
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        '\b' -> sb.append("\\b")
                        '\u000C' -> sb.append("\\f")
                        else -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    }
                } else {
                    sb.append(c)
                }
                i++
                continue
            }
            if (c == '"' || c == '\'') quote = c
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * 把单引号字符串转成双引号（LinPlayer parseJson5 同款子集：真实配置里 fastjson 风格的
     * `{'key':'value'}`）。双引号字符串原样保留（内部的单引号是普通字符）；单引号字符串内的
     * 转义按目标语法重写。无单引号时原串返回（normalize 借此跳过无谓的严格解析）。
     */
    private fun singleQuotedStringsToDouble(input: String): String {
        if (!input.contains('\'')) return input
        val sb = StringBuilder(input.length + 8)
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            when {
                c == '"' -> {
                    // 双引号字符串逐字保留
                    sb.append(c)
                    i++
                    while (i < n) {
                        val d = input[i]
                        sb.append(d)
                        if (d == '\\' && i + 1 < n) {
                            sb.append(input[i + 1])
                            i += 2
                            continue
                        }
                        i++
                        if (d == '"') break
                    }
                }
                c == '\'' -> {
                    // 单引号字符串 → 双引号
                    sb.append('"')
                    i++
                    while (i < n) {
                        val d = input[i]
                        when {
                            d == '\\' && i + 1 < n -> {
                                val e = input[i + 1]
                                sb.append('\\')
                                when (e) {
                                    '\'' -> sb.append('\'')
                                    '"' -> sb.append('\\').append('"')
                                    '\\' -> sb.append('\\')
                                    else -> sb.append(e)
                                }
                                i += 2
                            }
                            d == '"' -> {
                                sb.append('\\').append('"')
                                i++
                            }
                            d == '\'' -> {
                                sb.append('"')
                                i++
                                break
                            }
                            else -> {
                                sb.append(d)
                                i++
                            }
                        }
                    }
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun decodeBase64Stripped(value: String): String? {
        val cleaned = value.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return null
        return decodeBase64Lenient(cleaned)
    }

    private fun decodeBase64Lenient(value: String): String? {
        val bytes = decodeBase64BytesLenient(value) ?: return null
        return base64PayloadText(bytes)
    }

    private fun decodeBase64BytesLenient(value: String): ByteArray? {
        val padded = padBase64(value)
        try {
            return Base64.getDecoder().decode(padded)
        } catch (e: Exception) {
        }
        try {
            return Base64.getUrlDecoder().decode(padded)
        } catch (e: Exception) {
        }
        try {
            return Base64.getMimeDecoder().decode(padded)
        } catch (e: Exception) {
        }
        return null
    }

    /** base64 载荷文本：UTF-8 解出 U+FFFD（配置是 GB2312/GBK 内嵌中文的常见症状）时按 GBK 重试。 */
    private fun base64PayloadText(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        if (!utf8.contains('\uFFFD')) return utf8
        return try {
            val gbk = String(bytes, Charset.forName("GBK"))
            if (gbk.contains('\uFFFD')) utf8 else gbk
        } catch (e: Exception) {
            utf8
        }
    }

    private fun padBase64(value: String): String {
        val rem = value.length % 4
        return if (rem == 0) value else value + "=".repeat(4 - rem)
    }

    private fun extractJsonObjectText(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return strictJsonObjectText(text.substring(start, end + 1))
    }

    /**
     * 严格 JsonObject 文本：直接解析不过时先剥注释/尾逗号再试（图片/密文解出的 JSON 常被
     * 源塞注释条目——饭太硬 JPEG 真样本解出文本第 9 行有整行注释的站点条目）。
     * 都失败返回 null。
     */
    private fun strictJsonObjectText(text: String): String? {
        if (parseJsonObject(text) != null) return text
        val stripped = stripComments(text)
        return if (stripped != text && parseJsonObject(stripped) != null) stripped else null
    }

    private fun parsedJsonObjectOrNull(text: String): Boolean = parseJsonObject(text) != null

    private fun parseJsonObject(text: String): JsonObject? {
        return try {
            val reader = JsonReader(StringReader(text))
            reader.setStrictness(Strictness.STRICT)
            val element = JsonParser.parseReader(reader)
            if (reader.peek() != JsonToken.END_DOCUMENT) return null
            element as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    private fun removeComments(input: String): String {
        val sb = StringBuilder(input.length)
        var quote = ' '
        var escaped = false
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            if (quote != ' ') {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    quote = ' '
                }
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                // 单引号串也按字符串对待：'api':'https://…' 里的 // 不是注释
                quote = c
                sb.append(c)
                i++
                continue
            }
            if (c == '/' && i + 1 < n && input[i + 1] == '/') {
                i += 2
                while (i < n && input[i] != '\n' && input[i] != '\r') i++
                continue
            }
            if (c == '/' && i + 1 < n && input[i + 1] == '*') {
                i += 2
                while (i + 1 < n && !(input[i] == '*' && input[i + 1] == '/')) i++
                i = if (i + 1 < n) i + 2 else n
                sb.append(' ')
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun removeTrailingCommas(input: String): String {
        val sb = StringBuilder(input.length)
        var quote = ' '
        var escaped = false
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            if (quote != ' ') {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    quote = ' '
                }
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                quote = c
                sb.append(c)
                i++
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < n && input[j].isWhitespace()) j++
                if (j < n && (input[j] == '}' || input[j] == ']')) {
                    i++
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}
