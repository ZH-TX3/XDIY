package com.github.avbox.osc.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigParserDepotVariantsTest {

    @Test
    fun parseApiCollection_mixedPrimitivesAndObjectsWithUrlFieldAliases() {
        val lines = ConfigParser.parseApiCollection(
            "{\"urls\":[" +
                "\"http://a/1\"," +
                "{\"url\":\"http://b/2\",\"name\":\"x\"}," +
                "{\"api\":\"http://c/3\",\"name\":\"y\"}," +
                "{\"url2\":\"http://d/4\"}]}",
        )

        assertEquals(
            listOf(
                "http://a/1\thttp://a/1",
                "x\thttp://b/2",
                "y\thttp://c/3",
                "http://d/4\thttp://d/4",
            ),
            lines,
        )
    }

    @Test
    fun parseApiCollection_readsStoreHouse() {
        val lines = ConfigParser.parseApiCollection(
            "{\"storeHouse\":[{\"name\":\"仓A\",\"url\":\"http://a/1\"},{\"name\":\"仓B\",\"url\":\"http://b/2\"}]}",
        )

        assertEquals(listOf("仓A\thttp://a/1", "仓B\thttp://b/2"), lines)
    }

    @Test
    fun parseApiCollection_mergesUrlsAndStoreHouseInDocumentOrder() {
        val urlsFirst = ConfigParser.parseApiCollection(
            "{\"urls\":[\"http://a/1\"],\"storeHouse\":[{\"name\":\"仓B\",\"url\":\"http://b/2\"}]}",
        )
        assertEquals(listOf("http://a/1\thttp://a/1", "仓B\thttp://b/2"), urlsFirst)

        val storeFirst = ConfigParser.parseApiCollection(
            "{\"storeHouse\":[{\"name\":\"仓B\",\"url\":\"http://b/2\"}],\"urls\":[\"http://a/1\"]}",
        )
        assertEquals(listOf("仓B\thttp://b/2", "http://a/1\thttp://a/1"), storeFirst)
    }

    @Test
    fun parseApiCollection_acceptsTopLevelArray() {
        val lines = ConfigParser.parseApiCollection(
            "[{\"name\":\"甲\",\"url\":\"http://a/1\"},{\"url\":\"http://b/2\"},\"http://c/3\"]",
        )
        assertEquals(listOf("甲\thttp://a/1", "http://b/2\thttp://b/2", "http://c/3\thttp://c/3"), lines)
    }

    @Test
    fun parseApiCollection_stillRejectsSingleConfigWithSites() {
        assertTrue(ConfigParser.parseApiCollection("{\"sites\":[],\"urls\":[\"http://a/1\"]}").isEmpty())
        assertTrue(
            ConfigParser.parseApiCollection(
                "{\"sites\":[{\"key\":\"a\",\"type\":1,\"api\":\"http://a\"}]," +
                    "\"storeHouse\":[{\"name\":\"仓B\",\"url\":\"http://b/2\"}]}",
            ).isEmpty(),
        )
        assertTrue(ConfigParser.parseApiCollection("{\"sites\":[]}").isEmpty())
    }

    @Test
    fun parseApiCollection_rejectsNonArrayCollectionsAndGarbage() {
        assertTrue(ConfigParser.parseApiCollection("{\"storeHouse\":\"http://a/1\"}").isEmpty())
        assertTrue(ConfigParser.parseApiCollection("{\"storeHouse\":{\"url\":\"http://a/1\"}}").isEmpty())
        assertTrue(ConfigParser.parseApiCollection("[]").isEmpty())
        assertTrue(ConfigParser.parseApiCollection("[1,2,null,{}]").isEmpty())
        assertTrue(ConfigParser.parseApiCollection("").isEmpty())
        assertTrue(ConfigParser.parseApiCollection("这不是 JSON").isEmpty())
    }

    @Test
    fun parseApiCollection_skipsEmptyUrlsAndFallsBackOnBadNames() {
        val lines = ConfigParser.parseApiCollection(
            "{\"storeHouse\":[" +
                "{\"name\":\"空地址\"}," +
                "{\"name\":\"x\",\"url\":\"  \"}," +
                "{\"name\":123,\"url\":\"http://a/1\"}," +
                "{\"name\":\"优先url\",\"url\":\"http://b/2\",\"url2\":\"http://backup/9\"}," +
                "{\"name\":\"空url取url2\",\"url\":\"\",\"url2\":\"http://c/3\"}]}",
        )

        assertEquals(
            listOf(
                "http://a/1\thttp://a/1",
                "优先url\thttp://b/2",
                "空url取url2\thttp://c/3",
            ),
            lines,
        )
    }
}
