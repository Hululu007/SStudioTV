package dev.personal.tv.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigStabilityTest {

    @Test fun duplicateSiteKeysAreDeduplicated() {
        val json = """
            {
              "sites": [
                {"key": "dup", "name": "A", "type": 1, "api": "https://a.example/api"},
                {"key": "dup", "name": "B", "type": 1, "api": "https://b.example/api"},
                {"key": "dup", "name": "C", "type": 1, "api": "https://c.example/api"},
                {"key": "", "name": "", "type": 1, "api": "https://d.example/api"}
              ]
            }
        """.trimIndent()
        val cfg = ConfigLoader.parse("https://example.com/cfg.json", json)
        assertEquals(listOf("dup", "dup#2", "dup#3", "site_3"), cfg.sites.map { it.key })
        assertEquals(4, cfg.sites.map { it.key }.distinct().size)
    }

    @Test fun malformedEncryptedConfigThrowsIllegalArgumentNotIndexOutOfBounds() {
        val err = runCatching { ConfigLoader.decode("242300") }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $err", err is IllegalArgumentException)
    }

    @Test fun panSearchSitesAreNotBlockedAsNonVideo() {
        val json = """
            {
              "sites": [
                {"key": "SoAiHaiYin", "name": "🎠盘搜┃综合🎠", "type": 3, "api": "csp_SoAiHaiYinGuard", "searchable": 1},
                {"key": "SoAiQuanPan", "name": "🎠全盘┃综合🎠", "type": 3, "api": "csp_SoAiQuanPanGuard", "searchable": 1},
                {"key": "YiSo", "name": "易搜", "type": 3, "api": "csp_YiSo", "searchable": 1},
                {"key": "Wexconfig", "name": "🐮配置┃中心🐮", "type": 3, "api": "csp_PanConfigGuard", "searchable": 0},
                {"key": "MyPan", "name": "🐮我的┃网盘🐮", "type": 3, "api": "csp_MyPanGuard", "searchable": 0}
              ]
            }
        """.trimIndent()
        val cfg = ConfigLoader.parse("https://example.com/cfg.json", json)
        val byKey = cfg.sites.associateBy { it.key }
        assertEquals(null, byKey.getValue("SoAiHaiYin").notVideo)
        assertTrue(byKey.getValue("SoAiHaiYin").isPanSearch)
        assertEquals(null, byKey.getValue("SoAiQuanPan").notVideo)
        assertTrue(byKey.getValue("SoAiQuanPan").isPanSearch)
        assertEquals(null, byKey.getValue("YiSo").notVideo)
        assertTrue(byKey.getValue("YiSo").isPanSearch)
        assertEquals("工具", byKey.getValue("Wexconfig").notVideo)
        assertEquals("工具", byKey.getValue("MyPan").notVideo)
        assertEquals("UC", Lines.panOf("uc原画"))
        assertEquals("移动", Lines.panOf("和彩云4K"))
        assertEquals(null, Lines.panOf("Focus线路"))
    }
}
