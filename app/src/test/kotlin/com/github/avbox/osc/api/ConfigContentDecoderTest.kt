package com.github.avbox.osc.api

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ConfigContentDecoderTest {

    private val configJson = "{\"sites\":[{\"key\":\"a\",\"name\":\"站点\",\"api\":\"https://example.com/api\"}]}"

    private fun fakeJpeg(json: String): ByteArray {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8)).toByteArray(Charsets.US_ASCII)
        return header + encoded + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun aesCbcEncrypt(plain: String, key: String, iv: String): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.padEnd(16, '0').toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(iv.padEnd(16, '0').toByteArray(Charsets.UTF_8))
        )
        return cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
    }

    /**
     * 合成 2423 样本：`hex("$#key#$") + hex(密文) + hex(iv 前 13 位)`。
     * `$#` 的 hex 是 `2423`，`$#key#$` 里末尾 `#$` 的 hex 是 `2324`。
     */
    private fun sample2423(json: String, key: String = "241", iv: String = "1798098677070"): String {
        val cipherBytes = aesCbcEncrypt(json, key, iv)
        val metaPrefix = "\$#$key#\$".toByteArray(Charsets.US_ASCII)
        val metaTail = iv.take(13).padEnd(13, '0').toByteArray(Charsets.US_ASCII)
        return hex(metaPrefix) + hex(cipherBytes) + hex(metaTail)
    }

    @Test
    fun decode_bytes_fakeJpeg() {
        val result = ConfigContentDecoder.decode(fakeJpeg(configJson))
        assertEquals(configJson, result)
    }

    @Test
    fun decode_text_fakeJpegLatin1() {
        val garbled = String(fakeJpeg(configJson), Charsets.ISO_8859_1)
        val result = ConfigContentDecoder.decode(garbled)
        assertEquals(configJson, result)
    }

    @Test
    fun decode_text_longBase64WithoutImageMagic() {
        val bigJson = "{\"sites\":[" + (1..40).joinToString(",") { "{\"key\":\"k$it\",\"api\":\"https://example.com/$it\"}" } + "]}"
        val encoded = Base64.getEncoder().encodeToString(bigJson.toByteArray(Charsets.UTF_8))
        assertTrue(encoded.length >= 500)
        assertEquals(bigJson, ConfigContentDecoder.decode("prefix " + encoded + " suffix"))
    }

    @Test
    fun decode_garbageReturnsNull() {
        assertNull(ConfigContentDecoder.decode("not a config at all"))
        assertNull(ConfigContentDecoder.decode("hello world".toByteArray()))
    }

    @Test
    fun stripComments_keepsUrlAndRemovesLineAndBlockComments() {
        val input = """
            {
              // 顶部注释
              "sites": [
                {"key": "a", "api": "https://example.com/api"} /* 块注释 */,
                {"key": "b", "api": "https://example.com/b"} // 尾注释
              ]
            }
        """.trimIndent()
        val stripped = ConfigContentDecoder.stripComments(input)
        assertTrue(stripped.contains("https://example.com/api"))
        assertTrue(stripped.contains("https://example.com/b"))
        assertFalse(stripped.contains("顶部注释"))
        assertFalse(stripped.contains("块注释"))
        assertFalse(stripped.contains("尾注释"))
        val normalized = ConfigContentDecoder.normalize(input)
        assertEquals(normalized, ConfigContentDecoder.normalize(normalized))
        assertTrue(normalized.contains("\"sites\""))
    }

    @Test
    fun stripComments_removesTrailingCommas() {
        val input = "{\"sites\":[{\"key\":\"a\",},{\"key\":\"b\"},],\"count\":1,}"
        val stripped = ConfigContentDecoder.stripComments(input)
        assertEquals("{\"sites\":[{\"key\":\"a\"},{\"key\":\"b\"}],\"count\":1}", stripped)
    }

    @Test
    fun normalize_commentedJsonBecomesValid() {
        val input = "{\n // x\n \"sites\": [{\"api\": \"https://a/b\"},],\n}"
        val normalized = ConfigContentDecoder.normalize(input)
        assertFalse(normalized.contains("// x"))
        assertTrue(normalized.contains("https://a/b"))
        assertFalse(normalized.contains("},]"))
        assertEquals(normalized, ConfigContentDecoder.normalize(normalized))
    }

    @Test
    fun normalize_validJsonUnchanged() {
        val input = "{\"sites\":[{\"key\":\"a\",\"api\":\"https://example.com/api\"}]}"
        assertEquals(input, ConfigContentDecoder.normalize(input))
    }

    @Test
    fun normalize_unrecognizedReturnsOriginal() {
        val input = "2423abcdef0123456789"
        assertEquals(input, ConfigContentDecoder.normalize(input))
    }

    @Test
    fun decode_validJsonReturnsNull() {
        assertNull(ConfigContentDecoder.decode(configJson))
        assertEquals(configJson, ConfigContentDecoder.normalize(configJson))
    }

    // ---- 2423 格式 ----

    @Test
    fun decode2423_syntheticSample() {
        val sample = sample2423(configJson)
        assertTrue(sample.startsWith("2423"))
        assertEquals(configJson, ConfigContentDecoder.decode2423(sample))
        assertEquals(configJson, ConfigContentDecoder.decode2423("  " + sample + "\n"))
    }

    @Test
    fun decode2423_customKeyAndIv() {
        val sample = sample2423(configJson, key = "98765", iv = "1112223334445")
        assertEquals(configJson, ConfigContentDecoder.decode2423(sample))
    }

    @Test
    fun decode2423_invalidYieldsNull() {
        assertNull(ConfigContentDecoder.decode2423("2423abcdef0123456789"))
        assertNull(ConfigContentDecoder.decode2423("not2423"))
        assertNull(ConfigContentDecoder.decode2423(""))
        // 密文 hex 少两个字符，块长不整 → CBC 解密失败
        val sample = sample2423(configJson)
        val cipherEnd = sample.length - 26
        val broken = sample.substring(0, cipherEnd - 2) + sample.substring(cipherEnd)
        assertNull(ConfigContentDecoder.decode2423(broken))
        assertEquals("2423abcdef0123456789", ConfigContentDecoder.normalize("2423abcdef0123456789"))
    }

    // ---- `8位+**` 标记 ----

    @Test
    fun decode_markerFollowedByBase64() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        assertEquals(configJson, ConfigContentDecoder.decode("ncNcarjJ**" + encoded))
    }

    @Test
    fun decode_markerBase64WithCrLf() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val wrapped = encoded.chunked(16).joinToString("\r\n")
        assertEquals(configJson, ConfigContentDecoder.decode("junk ncNcarjJ**" + wrapped + "\r\n"))
    }

    @Test
    fun decode_markerUrlSafeBase64() {
        val json = "{\"sites\":[{\"key\":\"a\",\"name\":\"站点~~~???\",\"api\":\"https://example.com/api\"}]}"
        val urlSafe = Base64.getUrlEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        assertTrue(urlSafe.contains('-') || urlSafe.contains('_'))
        assertEquals(json, ConfigContentDecoder.decode("ncNcarjJ**" + urlSafe))
    }

    @Test
    fun decode_markerAfterGarbageBytes() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val garbage = byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0xD9.toByte())
        val bytes = garbage + "ncNcarjJ**".toByteArray(Charsets.US_ASCII) + encoded.toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(bytes))
    }

    @Test
    fun decode_markerNonJsonTailRejected() {
        val encoded = Base64.getEncoder().encodeToString("hello, not a config".toByteArray(Charsets.UTF_8))
        assertNull(ConfigContentDecoder.decode("ncNcarjJ**" + encoded))
    }

    // ---- 纯 base64 配置 ----

    @Test
    fun decode_pureBase64() {
        val json = "{\"sites\":[{\"key\":\"a\",\"name\":\"测试站点\",\"api\":\"https://example.com/api\",\"extra\":\"" +
            "x".repeat(40) + "\"}]}"
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        assertTrue(encoded.length > 100 && encoded.length < 500)
        assertEquals(json, ConfigContentDecoder.decode(encoded))
        assertEquals(json, ConfigContentDecoder.decode("  " + encoded.chunked(76).joinToString("\r\n") + "\n"))
    }

    @Test
    fun decode_pureBase64NonJsonRejected() {
        val encoded = Base64.getEncoder().encodeToString("just some plain text ".repeat(8).toByteArray(Charsets.UTF_8))
        assertTrue(encoded.length > 100)
        assertNull(ConfigContentDecoder.decode(encoded))
    }

    @Test
    fun decode_base64SchemePrefix() {
        // dongguaTV tryBase64Payload 同款：base64:// 前缀的整段 base64
        val json = "{\"sites\":[{\"key\":\"a\",\"name\":\"测试站点\",\"api\":\"https://example.com/api\",\"extra\":\"" +
            "x".repeat(40) + "\"}]}"
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        assertTrue(encoded.length > 100)
        assertEquals(json, ConfigContentDecoder.decode("base64://" + encoded))
        assertEquals(json, ConfigContentDecoder.decode("BASE64://" + encoded))
    }

    // ---- UTF-8 BOM（真实样本：jiekou svip.json / szyyds x.json 都带 BOM） ----

    @Test
    fun normalize_stripsUtf8Bom() {
        assertEquals(configJson, ConfigContentDecoder.normalize("\uFEFF" + configJson))
    }

    @Test
    fun normalize_bomWithCommentsAndTrailingComma() {
        val input = "\uFEFF{\n // x\n \"sites\": [{\"api\": \"https://a/b\"},],\n}"
        val normalized = ConfigContentDecoder.normalize(input)
        assertFalse(normalized.contains("\uFEFF"))
        assertTrue(normalized.contains("https://a/b"))
    }

    @Test
    fun stripComments_stripsBom() {
        assertEquals(configJson, ConfigContentDecoder.stripComments("\uFEFF" + configJson))
    }

    @Test
    fun decode_bomBeforeMarkerBase64() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        assertEquals(configJson, ConfigContentDecoder.decode("\uFEFFncNcarjJ**" + encoded))
    }

    @Test
    fun decode_latin1MojibakeBomBeforeMarker() {
        // BOM 字节 EF BB BF 按 ISO_8859_1 读坏后是 ï»¿ 三字符
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "ncNcarjJ**$encoded".toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(bytes))
    }

    @Test
    fun decode2423_ignoresUtf8Bom() {
        assertEquals(configJson, ConfigContentDecoder.decode2423("\uFEFF" + sample2423(configJson)))
    }

    // ---- 字符串内裸控制字符修复（真实样本：jiekou svip.json 的「简介」字段直接折行） ----

    @Test
    fun normalize_repairsRawControlCharsInsideStrings() {
        val broken = "{\n\"spider\":\"./x.jar\",\n\"sites\":[\n" +
            "{\"key\":\"a\",\"desc\":\"喜欢热闹\n还是安静\",\"api\":\"https://a/b\"},\n],\n}"
        val normalized = ConfigContentDecoder.normalize(broken)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        val desc = parsed.get("sites").asJsonArray.get(0).asJsonObject.get("desc").asString
        assertEquals("喜欢热闹\n还是安静", desc)
    }

    @Test
    fun normalize_repairsRawControlCharsOnlyInsideStrings() {
        // 字符串外的裸换行是合法空白，不应被转成字面 \n
        val input = "{\n  \"key\": \"a\"\n}"
        assertEquals(input, ConfigContentDecoder.normalize(input))
    }

    @Test
    fun normalize_unparseableEvenAfterRepairReturnsOriginal() {
        val junk = "not a config\nwith lines\tand tabs"
        assertEquals(junk, ConfigContentDecoder.normalize(junk))
    }

    // ---- 嵌套：8位标记 base64 解出的仍是 2423 hex（影视仓 v6.1.7 同款形状） ----

    @Test
    fun decode_markerBase64Wrapping2423() {
        val inner = sample2423(configJson)
        val encoded = Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.US_ASCII))
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234**" + encoded))
    }

    @Test
    fun decode_markerFollowedByRaw2423() {
        // hex 字符也是合法 base64 字母表，会「成功」解出乱码；原文 tail 必须再试 2423
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234**" + sample2423(configJson)))
    }

    @Test
    fun decode_markerBase64WrappingNonJsonStillRejected() {
        val encoded = Base64.getEncoder().encodeToString("2423zzzz-not-hex".toByteArray(Charsets.UTF_8))
        assertNull(ConfigContentDecoder.decode("abcd1234**" + encoded))
    }

    // ---- 8~16 位可变标记（alist-tvbox ConfigPayloadExtractor 同款 {8,16}） ----

    @Test
    fun decode_markerLength12And16() {
        val encoded = Base64.getEncoder().encodeToString((" " + configJson).toByteArray(Charsets.UTF_8))
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234efgh**" + encoded))
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234efgh5678**" + encoded))
    }

    @Test
    fun decode_marker12Wrapping2423() {
        val inner = sample2423(configJson)
        val encoded = Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.US_ASCII))
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234efgh**" + encoded))
    }

    @Test
    fun decode_short7CharMarkerWithNonEyjPayloadRejected() {
        // 7 位不够标记长度；载荷也不以 eyJ 开头（前导空格），不应被任何分支捞回
        val encoded = Base64.getEncoder().encodeToString((" " + configJson).toByteArray(Charsets.UTF_8))
        assertNull(ConfigContentDecoder.decode("abcd123**" + encoded))
    }

    // ---- eyJ 前缀启发式（alist-tvbox 同款；base64("{\"") 必以 eyJ 开头） ----

    @Test
    fun decode_eyjRecoversJunkPrefixedBase64() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        assertEquals(configJson, ConfigContentDecoder.decode("abcd123**" + encoded))
        assertEquals(configJson, ConfigContentDecoder.decode("<p>请复制以下内容导入</p>\n$encoded"))
    }

    @Test
    fun decode_eyjJwtInsideHtmlRejected() {
        // JWT 头 eyJhbGciOiJIUzI1NiJ9 能解出 {"alg":"HS256"}，但后缀含非 base64 字符、
        // 且解出对象没有配置特征键 —— 双重门槛都要拦住
        val html = "<html><body>token: eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig</body></html>"
        assertNull(ConfigContentDecoder.decode(html))
    }

    @Test
    fun decode_eyjNonConfigJsonObjectRejected() {
        // 全程合法 base64、解出严格 JsonObject，但没有 sites/lives 等特征键 → 拒绝
        val encoded = Base64.getEncoder().encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".toByteArray(Charsets.UTF_8))
        assertNull(ConfigContentDecoder.decode(encoded))
    }

    // ---- 图片尾负载（JPEG/PNG/GIF/WEBP 结束标记之后的附加配置；真实样本 00.bin 同款形状） ----

    @Test
    fun decode_jpegPayloadAppendedAfterFfd9() {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x10)
        val noise = "AAECAwQFBgcICQoLDA0ODxAREhMU".toByteArray(Charsets.US_ASCII)
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val bytes = header + noise + byteArrayOf(0xFF.toByte(), 0xD9.toByte()) +
            "ncNcarjJ**".toByteArray(Charsets.US_ASCII) + encoded.toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(bytes))
    }

    @Test
    fun decode_pngPayloadAfterIend() {
        val head = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val iend = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val bytes = head + iend + "abcd1234**".toByteArray(Charsets.US_ASCII) + encoded.toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(bytes))
    }

    @Test
    fun decode_gifPayloadAfterTrailer() {
        val head = byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61)
        val trailer = byteArrayOf(0x00, 0x3B)
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val bytes = head + trailer + "abcd1234**".toByteArray(Charsets.US_ASCII) + encoded.toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(bytes))
    }

    @Test
    fun decode_webpPayloadAfterRiffSize() {
        val encoded = Base64.getEncoder().encodeToString(configJson.toByteArray(Charsets.UTF_8))
        val imagePart = "RIFF".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x14, 0x00, 0x00, 0x00) + // riffSize = 20 → 尾负载起点 = 28
            "WEBP".toByteArray(Charsets.US_ASCII) +
            ByteArray(16) { 0x12 }
        val payload = "abcd1234**".toByteArray(Charsets.US_ASCII) + encoded.toByteArray(Charsets.US_ASCII)
        assertEquals(configJson, ConfigContentDecoder.decode(imagePart + payload))
    }

    // ---- 2423 直解快路径（decode/normalize 直收 2423 文本，不再空跑 base64 扫描） ----

    @Test
    fun decode_pure2423TextDirect() {
        assertEquals(configJson, ConfigContentDecoder.decode(sample2423(configJson)))
        assertEquals(configJson, ConfigContentDecoder.normalize(sample2423(configJson)))
    }

    @Test
    fun decode2423_plaintextWithCommentedEntryStripped() {
        // 15.bin 同款：2423 解出的明文带整行注释条目，仍要严格JsonObject 才接受
        val plain = "{\n\"spider\":\"./x.jar\",\n//{\"key\":\"YGP\",\"name\":\"dead\"},\n\"sites\":[{\"key\":\"a\",\"api\":\"https://example.com/api\"}],\n}"
        val sample = sample2423(plain)
        val result = ConfigContentDecoder.decode(sample)
        assertTrue(result != null && JsonParser.parseString(result).asJsonObject.has("sites"))
        assertFalse(result!!.contains("YGP"))
    }

    @Test
    fun decode_bigInvalid2423HexReturnsNull() {
        val junk = "2423" + "ab".repeat(36000)
        assertNull(ConfigContentDecoder.decode(junk))
        assertEquals(junk, ConfigContentDecoder.normalize(junk))
    }

    // ---- base64 载荷 GBK 回退（UTF-8 解出 U+FFFD 时按 GBK 重试） ----

    @Test
    fun decode_base64GbkPayloadKeepsChinese() {
        val json = "{\"sites\":[{\"key\":\"a\",\"name\":\"中文站点名称测试\",\"api\":\"https://example.com/api\",\"extra\":\"" +
            "x".repeat(60) + "\"}]}"
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray(charset("GBK")))
        assertTrue(encoded.length > 100)
        val result = ConfigContentDecoder.decode(encoded)
        val parsed = JsonParser.parseString(result).asJsonObject
        assertEquals("中文站点名称测试", parsed.get("sites").asJsonArray.get(0).asJsonObject.get("name").asString)
    }

    // ---- 单引号字符串转双引号（LinPlayer parseJson5 同款子集） ----

    @Test
    fun normalize_singleQuotedJson5Config() {
        val input = "{'sites':[{'key':'a','name':'测试','api':'https://example.com/api',}],}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("a", parsed.get("sites").asJsonArray.get(0).asJsonObject.get("key").asString)
        assertEquals("测试", parsed.get("sites").asJsonArray.get(0).asJsonObject.get("name").asString)
        assertEquals(normalized, ConfigContentDecoder.normalize(normalized))
    }

    @Test
    fun normalize_doubleQuotedStringKeepsApostrophe() {
        val input = "{\"desc\":\"it's fine\",'sites':[],}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("it's fine", parsed.get("desc").asString)
        assertTrue(parsed.get("sites").isJsonArray)
    }

    @Test
    fun normalize_singleQuotedEscapeRewritten() {
        // Kotlin 源码里 \\+' → 文本 it\'s：单引号串内的 \' 应转成 "it's"
        val input = "{'desc':'it\\'s fine','n':1}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("it's fine", parsed.get("desc").asString)
        assertEquals(1, parsed.get("n").asInt)
    }

    @Test
    fun normalize_singleQuotedInnerDoubleQuoteEscaped() {
        val input = "{'desc':'说\"你好\"','n':1}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("说\"你好\"", parsed.get("desc").asString)
    }

    @Test
    fun normalize_singleQuotedConfigKeepsHttpsUrl() {
        // 单引号串里的 // 不是注释：'api':'https://example.com/api' 必须原样保留
        val input = "{'sites':[{'key':'a','api':'https://example.com/api'}],}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("https://example.com/api", parsed.get("sites").asJsonArray.get(0).asJsonObject.get("api").asString)
    }

    // ---- 真实缺陷回归：图片解出的 JSON 里带注释条目（饭太硬 JPEG 同款） ----

    @Test
    fun decode_imagePayloadWithCommentedEntry() {
        val payload = "{\n" +
            "\"spider\":\"./x.jar\",\n" +
            "//{\"key\":\"YGP\",\"name\":\"已下架\"},\n" +
            "\"sites\":[{\"key\":\"a\",\"api\":\"https://example.com/api\"}],\n" +
            "}"
        val result = ConfigContentDecoder.decode(fakeJpeg(payload))
        assertTrue(result != null && JsonParser.parseString(result).asJsonObject.has("sites"))
        assertFalse(result!!.contains("YGP"))
        assertTrue(result.contains("https://example.com/api"))
    }

    @Test
    fun decode_markerPayloadWithCommentedEntry() {
        val payload = "{\n//{\"key\":\"YGP\",\"name\":\"已下架\"},\n\"sites\":[{\"key\":\"a\",\"api\":\"https://example.com/api\"}],\n}"
        val encoded = Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8))
        val result = ConfigContentDecoder.decode("abcd1234**" + encoded)
        assertTrue(result != null && JsonParser.parseString(result).asJsonObject.has("sites"))
        assertFalse(result!!.contains("YGP"))
    }

    // ---- 真实缺陷回归：JSON 完好但尾部被注入垃圾页脚（拾光多仓 dc.txt 同款） ----

    @Test
    fun normalize_jsonWithTrailingHtmlFooter() {
        val footer = "\n<div class=\"footer\"><a href=\"//example.com/ad\">广告</a> 137 chars of junk</div>"
        assertEquals(configJson, ConfigContentDecoder.normalize(configJson + footer))
    }

    @Test
    fun normalize_jsonWithLeadingAndTrailingJunk() {
        assertEquals(configJson, ConfigContentDecoder.normalize("notice text before json " + configJson + "\nafter junk"))
    }

    @Test
    fun normalize_plainTextWithoutBracesUnaffected() {
        val text = "just a plain error page without braces"
        assertEquals(text, ConfigContentDecoder.normalize(text))
    }

    // ---- 多级嵌套解码（递归上限 3 层） ----

    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    @Test
    fun decode_base64InsideBase64() {
        // base64 里又是 base64：两层解包后出配置。
        // configJson 太短（67 字符），两层编码后只有 128 字符——递归内层门槛放宽
        // 就是为了让这种短载荷能穿透（depth>0 时下限 8 字符）。外层长度断言删掉。
        val inner = b64(configJson)
        val outer = b64(inner)
        assertEquals(configJson, ConfigContentDecoder.decode(outer))
    }

    @Test
    fun decode_base64InsideMarkerInsideBase64() {
        // base64 → 标记体 → base64 → 配置（三层）
        val leaf = b64(configJson)
        val markerBody = "ncNcarjJ**" + leaf
        val outer = b64(markerBody)
        assertEquals(configJson, ConfigContentDecoder.decode(outer))
    }

    @Test
    fun decode_markerPayloadBase64WrappingBase64() {
        // 标记 → base64 → base64 → 配置
        val inner = b64(configJson)
        val encoded = b64(inner)
        assertEquals(configJson, ConfigContentDecoder.decode("abcd1234**" + encoded))
    }

    @Test
    fun decode_pureBase64Wrapping2423() {
        // 纯 base64 载荷是 2423 hex 文本：递归内层走 2423 直解
        val inner = sample2423(configJson)
        val encoded = b64(inner)
        assertTrue(encoded.length > 100)
        assertEquals(configJson, ConfigContentDecoder.decode(encoded))
    }

    @Test
    fun decode_recursionDepthCapped() {
        // 5 层 base64 嵌套：超过 3 层上限必须放弃，返回 null（不抛异常不死循环）
        var text = configJson
        repeat(5) { text = b64(text) }
        assertNull(ConfigContentDecoder.decode(text))
    }

    @Test
    fun decode_nestedNonJsonLeafStillRejected() {
        // 两层 base64 里装的不是 JSON：递归解完仍要严格 JsonObject 门槛
        val leaf = b64("still not a config at all. ".repeat(6).trim())
        val outer = b64(leaf)
        assertTrue(outer.length > 100)
        assertNull(ConfigContentDecoder.decode(outer))
    }

    // ---- 解出 JSON 但不是配置（acceptConfigOnly 门槛，ApiConfig.FindResult 有 ;pk; 时启用） ----

    @Test
    fun normalize_acceptConfigOnly_rejectsNonConfigJsonFromDecode() {
        // 解码分支解出 {"foo":"bar"}：无配置键，acceptConfigOnly 下拒绝，normalize 回退原文
        val payload = b64("{\"foo\":\"bar\",\"baz\":1}")
        val body = "ncNcarjJ**" + payload
        assertEquals(body, ConfigContentDecoder.normalize(body, acceptConfigOnly = true))
    }

    @Test
    fun normalize_acceptConfigOnly_acceptsMultiDepotAndLives() {
        // 多仓 {"urls":[..]} 与直播 {"lives":[..]} 是合法配置
        val depot = b64("{\"urls\":[{\"name\":\"a\",\"url\":\"https://example.com/a.json\"}]}")
        assertEquals(
            "{\"urls\":[{\"name\":\"a\",\"url\":\"https://example.com/a.json\"}]}",
            ConfigContentDecoder.normalize("ncNcarjJ**" + depot, acceptConfigOnly = true)
        )
        val live = b64("{\"lives\":[{\"name\":\"live\",\"type\":0,\"url\":\"https://example.com/tv.txt\"}]}")
        assertEquals(
            "{\"lives\":[{\"name\":\"live\",\"type\":0,\"url\":\"https://example.com/tv.txt\"}]}",
            ConfigContentDecoder.normalize("ncNcarjJ**" + live, acceptConfigOnly = true)
        )
    }

    @Test
    fun normalize_acceptConfigOnly_rejectsEmptyObject() {
        val payload = b64("{}")
        val body = "ncNcarjJ**" + payload
        assertEquals(body, ConfigContentDecoder.normalize(body, acceptConfigOnly = true))
    }

    @Test
    fun normalize_acceptConfigOnly_plainJsonStillPassesThrough() {
        // 直接文本路径不受门槛约束：{"lives":[..]} 明文原样返回
        val live = "{\"lives\":[{\"name\":\"live\",\"type\":0,\"url\":\"https://example.com/tv.txt\"}]}"
        assertEquals(live, ConfigContentDecoder.normalize(live, acceptConfigOnly = true))
    }

    @Test
    fun normalize_acceptConfigOnly_rejects2423DecryptingToNonConfig() {
        // 2423 解出非配置 JSON：拒绝并继续（无其它分支可救时回退原文）
        val plain = "{\"foo\":\"bar\"}"
        val body = sample2423(plain)
        assertEquals(body, ConfigContentDecoder.normalize(body, acceptConfigOnly = true))
    }

    @Test
    fun normalize_acceptConfigOnly_accepts2423DecryptingToConfig() {
        assertEquals(configJson, ConfigContentDecoder.normalize(sample2423(configJson), acceptConfigOnly = true))
    }

    // ---- 一层行为锁死（无真实嵌套样本时的防退化） ----

    @Test
    fun decode_singleLayerMarkerUnchanged() {
        // 单层 marker→base64 行为与递归引入前一致
        val encoded = b64(configJson)
        assertEquals(configJson, ConfigContentDecoder.decode("ncNcarjJ**" + encoded))
    }

    @Test
    fun decode_singleLayer2423Unchanged() {
        assertEquals(configJson, ConfigContentDecoder.decode(sample2423(configJson)))
    }

    // ---- 真源实测回归（2026-12-30 扫描） ----

    @Test
    fun decode2423_emptyKeyMetaZeroPadded() {
        // zengchaoqun0625/movies ds/movies.txt 真样本：meta 只有 "$##$"（keyStart+2 == keyEnd），
        // key/iv 全 0 也解得出配置。原条件 keyEnd <= keyStart + 2 会拒掉。
        val cipherBytes = aesCbcEncrypt(configJson, "0000000000000000", "0000000000000")
        val metaPrefix = "\$##\$".toByteArray(Charsets.US_ASCII)
        val metaTail = "0000000000000".toByteArray(Charsets.US_ASCII)
        val sample = hex(metaPrefix) + hex(cipherBytes) + hex(metaTail)
        assertEquals(configJson, ConfigContentDecoder.decode2423(sample))
    }

    @Test
    fun normalize_repairsBackslashQuoteInsideDoubleQuotedString() {
        // fenghe 2423 真样本毒点：ext 嵌套串里 href=\\\'&&… 的 \' 是 fastjson 宽松转义，严格 JSON 拒解。
        // 修复语义：双引号串内 \' → '（与 fastjson 一致）；\\' 不受影响。
        val broken = "{\"sites\":[{\"key\":\"a\",\"ext\":\"{\\\"播放链接\\\":\\\"href=\\\\'&&\\\\'\\\"}\"}]}"
        val normalized = ConfigContentDecoder.normalize(broken)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        val ext = parsed.get("sites").asJsonArray.get(0).asJsonObject.get("ext").asString
        assertTrue(ext.contains("href='&&'"))
        assertFalse(ext.contains("\\'"))
    }

    @Test
    fun normalize_keepsEscapedBackslashBeforeQuote() {
        // \\'（转义反斜杠 + 字面单引号）不是宽松转义，必须保留反斜杠
        val input = "{\"desc\":\"back\\\\\\\\slash\\\\'quote\",\"sites\":[]}"
        val normalized = ConfigContentDecoder.normalize(input)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        assertEquals("back\\slash\\'quote", parsed.get("desc").asString)
    }

    @Test
    fun normalize_repairsRawControlsPlusBackslashQuoteCombined() {
        // fenghe 全形状：裸 \n 与 \' 同时存在，任一单修都过不了，合成修复才能严格解析
        val broken = "{\n\"sites\":[\n{\"key\":\"a\",\"ext\":\"{\\\"链接\\\":\\\"href=\\\\'&&\\\\'\\\",\\n\\\"标题\\\":\\\"t\\\"}\",\"api\":\"https://a/b\"},\n],\n}"
        val normalized = ConfigContentDecoder.normalize(broken)
        val parsed = JsonParser.parseString(normalized).asJsonObject
        val site = parsed.get("sites").asJsonArray.get(0).asJsonObject
        assertTrue(site.get("ext").asString.contains("href='&&'"))
        assertTrue(site.get("ext").asString.contains("\n"))
        assertEquals("https://a/b", site.get("api").asString)
    }

    @Test
    fun decode_2423WithRawControlsAndBackslashQuoteInside() {
        // 2423 解出带裸控制字符 + \' 的明文：直解分支里的合成修复兜底（fenghe 端到端形状）
        val plain = "{\n\"sites\":[\n{\"key\":\"a\",\"ext\":\"{\\\"链接\\\":\\\"href=\\\\'&&\\\\'\\\"}\",\"api\":\"https://a/b\"},\n],\n}"
        val sample = sample2423(plain)
        val result = ConfigContentDecoder.decode(sample)
        assertTrue(result != null && JsonParser.parseString(result).asJsonObject.has("sites"))
    }
}
