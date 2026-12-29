package com.github.avbox.osc.sourcedata

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class SourceProbeTest {

    private fun fakeJpeg(json: String): ByteArray {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8)).toByteArray(Charsets.US_ASCII)
        return header + encoded + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun utf8(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    @Test
    fun detectKind_jsonBySitesArray() {
        val body = utf8("{\"sites\":[{\"key\":\"a\",\"api\":\"https://example.com/api\"}]}")
        assertEquals(SourceProbe.KIND_JSON, SourceProbe.detectKind("application/json", body))
    }

    @Test
    fun detectKind_multiByUrlsArray() {
        val body = utf8("{\"urls\":[\"https://example.com/a.json\",\"https://example.com/b.json\"]}")
        assertEquals(SourceProbe.KIND_MULTI, SourceProbe.detectKind("text/plain", body))
    }

    @Test
    fun detectKind_topLevelArrayIsMulti() {
        val body = utf8("[{\"url\":\"https://example.com/a.json\"}]")
        assertEquals(SourceProbe.KIND_MULTI, SourceProbe.detectKind(null, body))
    }

    @Test
    fun detectKind_jsonWithBomPrefix() {
        val body = utf8("\uFEFF{\"sites\":[]}")
        assertEquals(SourceProbe.KIND_JSON, SourceProbe.detectKind(null, body))
    }

    @Test
    fun detectKind_imageByContentTypeOrMagic() {
        val json = "{\"sites\":[]}"
        assertEquals(
            SourceProbe.KIND_IMAGE,
            SourceProbe.detectKind("image/jpeg", utf8(json)),
        )
        assertEquals(
            SourceProbe.KIND_IMAGE,
            SourceProbe.detectKind("application/json", fakeJpeg(json)),
        )
    }

    @Test
    fun detectKind_nonJsonIsUnknown() {
        assertEquals(SourceProbe.KIND_UNKNOWN, SourceProbe.detectKind("text/html", utf8("<html><body>502</body></html>")))
        assertEquals(SourceProbe.KIND_UNKNOWN, SourceProbe.detectKind(null, utf8("not a config at all")))
        assertEquals(SourceProbe.KIND_UNKNOWN, SourceProbe.detectKind(null, ByteArray(0)))
    }

    @Test
    fun countSites_countsSitesAndUrlsArrays() {
        val sites = "{\"sites\":[{\"key\":\"a\"},{\"key\":\"b\"},{\"key\":\"c\"}]}"
        assertEquals(3, SourceProbe.countSites(sites))
        val urls = "{\"urls\":[\"a\",\"b\"]}"
        assertEquals(2, SourceProbe.countSites(urls))
        val topLevel = "[{\"url\":\"a\"},{\"url\":\"b\"},{\"url\":\"c\"},{\"url\":\"d\"}]"
        assertEquals(4, SourceProbe.countSites(topLevel))
    }

    @Test
    fun countSites_toleratesCommentsAndTrailingCommas() {
        val commented = "{\n  // 注释\n  \"sites\": [{\"key\":\"a\"},{\"key\":\"b\"},]\n}"
        assertEquals(2, SourceProbe.countSites(commented))
    }

    @Test
    fun countSites_missingOrNonArrayIsZero() {
        assertEquals(0, SourceProbe.countSites("{\"sites\":\"oops\"}"))
        assertEquals(0, SourceProbe.countSites("{\"wallpaper\":\"x\"}"))
        assertEquals(0, SourceProbe.countSites("not json"))
        assertEquals(0, SourceProbe.countSites(""))
    }

    @Test
    fun countImageSites_unwrapsBase64Json() {
        val json = "{\"sites\":[{\"key\":\"a\"},{\"key\":\"b\"},{\"key\":\"c\"},{\"key\":\"d\"}]}"
        assertEquals(4, SourceProbe.countImageSites(fakeJpeg(json)))
    }

    @Test
    fun countImageSites_garbageIsZero() {
        assertEquals(0, SourceProbe.countImageSites(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x01)))
        assertEquals(0, SourceProbe.countImageSites(ByteArray(0)))
    }

    @Test
    fun countImageSites_zeroSitesStillImage() {
        val bytes = fakeJpeg("{\"sites\":[]}")
        assertEquals(SourceProbe.KIND_IMAGE, SourceProbe.detectKind(null, bytes))
        assertEquals(0, SourceProbe.countImageSites(bytes))
    }
}
