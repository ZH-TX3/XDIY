package com.github.avbox.osc.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigLandingPageTest {

    @Test
    fun extractConfigLinks_prefersAnchorsThenBareUrlsInOrder() {
        val html = """
            <html><body>
            <p>裸地址 in text: http://bare.example/cfg.json</p>
            <a href="./api/a.json">A</a>
            <A HREF='/root/b.json?t=1'>B</A>
            <a href="https://other.example/c.json#v">C</a>
            </body></html>
        """.trimIndent()

        val links = extractConfigLinks(html, "http://h.example/dir/page.html")

        assertEquals(
            listOf(
                "http://h.example/dir/api/a.json",
                "http://h.example/root/b.json?t=1",
                "https://other.example/c.json#v",
                "http://bare.example/cfg.json",
            ),
            links,
        )
    }

    @Test
    fun extractConfigLinks_resolvesRelativeAgainstBaseAndDedupes() {
        val html = """
            <a href="config.json">1</a>
            <a href="./config.json">2</a>
            <a href="http://h.example/dir/config.json">3</a>
            <div data-x="http://h.example/dir/config.json"></div>
        """.trimIndent()

        assertEquals(
            listOf("http://h.example/dir/config.json"),
            extractConfigLinks(html, "http://h.example/dir/page.html"),
        )
    }

    @Test
    fun extractConfigLinks_filtersStaticAssetsAndNonHttpSchemes() {
        val html = """
            <a href="http://a.example/logo.png">img</a>
            <a href="./style.css">css</a>
            <a href="app.js">js</a>
            <a href="http://a.example/favicon.ico">ico</a>
            <a href="javascript:void(0)">js</a>
            <a href="mailto:a@b.c">mail</a>
            <a href="data:text/plain,hi">data</a>
            <a href="#">top</a>
            <a href="?page=2">page</a>
            <a href="http://a.example/api.json?v=1">good</a>
            <p>http://a.example/pic.jpg and http://a.example/real.json</p>
        """.trimIndent()

        assertEquals(
            listOf("http://a.example/api.json?v=1", "http://a.example/real.json"),
            extractConfigLinks(html, "http://a.example/landing/index.html"),
        )
    }

    @Test
    fun extractConfigLinks_decodesAmpEntityAndHandlesUnquotedHref() {
        val html = """
            <a href="http://a.example/c.json?a=1&amp;b=2">A</a>
            <a href=/u/d.json>D</a>
        """.trimIndent()

        assertEquals(
            listOf("http://a.example/c.json?a=1&b=2", "http://a.example/u/d.json"),
            extractConfigLinks(html, "http://a.example"),
        )
    }

    @Test
    fun extractConfigLinks_trimsTrailingPunctuationOfBareUrls() {
        assertEquals(
            listOf("https://a.example/x.json"),
            extractConfigLinks("<p>see (https://a.example/x.json).</p>", "https://b.example/"),
        )
    }

    @Test
    fun extractConfigLinks_keepsAbsoluteLinksWhenBaseIsUnusable() {
        assertEquals(
            listOf("http://a.example/c.json"),
            extractConfigLinks("<a href=\"/rel.json\">rel</a><a href=\"http://a.example/c.json\">abs</a>", ""),
        )
    }

    @Test
    fun extractConfigLinks_emptyAndNoLinks() {
        assertTrue(extractConfigLinks("", "http://a.example/").isEmpty())
        assertTrue(extractConfigLinks("<html><body>no links</body></html>", "http://a.example/").isEmpty())
        assertTrue(extractConfigLinks("<a href=\"http://a.example/x.png\">img</a>", "http://a.example/").isEmpty())
    }
}
