package dev.personal.tv.source

import dev.personal.tv.ui.screens.SiteFilterLogic
import okio.ByteString.Companion.decodeBase64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteFilterTest {

    @Test fun parseStandardTvboxFiltersAndTolerance() {
        val json = """
            {
              "class": [
                {"type_id": "1", "type_name": "电影"},
                {"type_id": "2", "type_name": "剧集"}
              ],
              "filters": {
                "1": [
                  {
                    "key": "area",
                    "name": "地区",
                    "value": [
                      {"n": "全部", "v": ""},
                      {"n": "中国大陆", "v": "大陆"},
                      {"n": "重复大陆", "v": "大陆"},
                      {"n": "美国", "v": "美国"}
                    ]
                  },
                  {
                    "key": "year",
                    "name": "年份",
                    "value": [
                      {"name": "全部", "value": ""},
                      {"name": "2026", "value": 2026},
                      {"title": "2025", "value": "2025"}
                    ]
                  },
                  {
                    "key": "by",
                    "name": "排序",
                    "init": "hits",
                    "value": [
                      {"n": "最新", "v": "time"},
                      {"n": "最热", "v": "hits"},
                      {"n": "评分", "v": "score"}
                    ]
                  },
                  {
                    "key": "empty_only",
                    "name": "占位",
                    "value": [{"n": "全部", "v": ""}]
                  }
                ],
                "2": {
                  "key": "lang",
                  "name": "语言",
                  "value": [
                    {"n": "全部", "v": ""},
                    {"n": "国语", "v": "国语"}
                  ]
                }
              },
              "list": []
            }
        """.trimIndent()

        val page = VodJson.page(json)
        assertEquals(2, page.classes.size)
        val movieFilters = page.filters["1"]!!
        assertEquals(3, movieFilters.size) // empty_only skipped

        assertEquals("area", movieFilters[0].key)
        assertEquals(listOf("" to "全部", "大陆" to "中国大陆", "美国" to "美国"), movieFilters[0].values.map { it.value to it.name })
        assertEquals(0, movieFilters[0].defaultIndex)

        assertEquals("year", movieFilters[1].key)
        assertEquals(listOf("", "2026", "2025"), movieFilters[1].values.map { it.value })

        assertEquals("by", movieFilters[2].key)
        assertEquals(1, movieFilters[2].defaultIndex) // init = "hits"

        val tvFilters = page.filters["2"]!!
        assertEquals(1, tvFilters.size)
        assertEquals("lang", tvFilters[0].key)
    }

    @Test fun parseStringifiedFiltersJson() {
        val raw = """
            {
              "class": [{"type_id": "10", "type_name": "短剧"}],
              "filters": "{\"10\":[{\"key\":\"class\",\"name\":\"分类\",\"value\":[{\"n\":\"全部\",\"v\":\"\"},{\"n\":\"逆袭\",\"v\":\"逆袭\"}]}]}",
              "list": []
            }
        """.trimIndent()
        val page = VodJson.page(raw)
        val fs = page.filters["10"]!!
        assertEquals(1, fs.size)
        assertEquals("class", fs[0].key)
        assertEquals(listOf("全部", "逆袭"), fs[0].values.map { it.name })
    }

    @Test fun encodeAndDecodeExtendRoundTripDropsBlankAndSortsKeys() {
        val encoded = VodJson.encodeExtend(mapOf("year" to "2026", "area" to "大陆", "empty" to "", " " to "x"))
        assertEquals("""{"area":"大陆","year":"2026"}""", encoded)

        val decoded = VodJson.decodeExtend(encoded)
        assertEquals(mapOf("area" to "大陆", "year" to "2026"), decoded)
        assertTrue(VodJson.decodeExtend(null).isEmpty())
        assertTrue(VodJson.decodeExtend("not-json").isEmpty())
    }

    @Test fun cmsFilterParamsPreservesProtocolAndEncodesBase64Ext() {
        val plain = VodJson.cmsFilterParams("1", 2, emptyMap())
        assertEquals(listOf("ac" to "detail", "t" to "1", "pg" to "2"), plain)

        val filtered = VodJson.cmsFilterParams(
            tid = "1",
            page = 3,
            extend = mapOf("year" to "2026", "area" to "大陆", "ac" to "hijack", "pg" to "99"),
            ac = "detail",
        ).toMap()
        assertEquals("detail", filtered["ac"])
        assertEquals("1", filtered["t"])
        assertEquals("3", filtered["pg"])
        assertEquals("大陆", filtered["area"])
        assertEquals("2026", filtered["year"])
        val decodedExt = filtered["ext"]!!.decodeBase64()!!.utf8()
        assertEquals("""{"area":"大陆","year":"2026"}""", decodedExt)

        // Sub-category override when filter key is "t"
        val subCat = VodJson.cmsFilterParams("1", 1, mapOf("t" to "6", "by" to "score"), ac = "videolist").toMap()
        assertEquals("videolist", subCat["ac"])
        assertEquals("6", subCat["t"])
        assertEquals("score", subCat["by"])
    }

    @Test fun siteFilterLogicStateTransitionsSummaryAndCacheKey() {
        val filters = listOf(
            VodFilter("area", "地区", listOf(VodFilterOption("全部", ""), VodFilterOption("大陆", "cn"), VodFilterOption("日本", "jp"))),
            VodFilter("by", "排序", listOf(VodFilterOption("最新", "time"), VodFilterOption("最热", "hits")), init = "time"),
            VodFilter("year", "年份", listOf(VodFilterOption("全部", ""), VodFilterOption("2026", "2026"))),
        )

        val empty = emptyMap<String, String>()
        assertEquals("筛选 · 地区 / 排序 / 年份", SiteFilterLogic.buttonLabel(filters, empty))
        assertTrue(SiteFilterLogic.effectiveExtend(filters, empty).isEmpty())
        assertEquals("", SiteFilterLogic.cacheSuffix(empty))

        val s1 = SiteFilterLogic.select(filters, empty, "area", 1)
        val s2 = SiteFilterLogic.select(filters, s1, "by", 1)
        assertEquals(mapOf("area" to "cn", "by" to "hits"), SiteFilterLogic.effectiveExtend(filters, s2))
        assertEquals(listOf("大陆", "最热"), SiteFilterLogic.activeSummary(filters, s2))
        assertEquals("筛选 · 大陆 · 最热", SiteFilterLogic.buttonLabel(filters, s2))

        // Cache key order-independent
        val keyA = SiteFilterLogic.cacheSuffix(mapOf("by" to "hits", "area" to "cn"))
        val keyB = SiteFilterLogic.cacheSuffix(mapOf("area" to "cn", "by" to "hits"))
        assertEquals("|e:area=cn&by=hits", keyA)
        assertEquals(keyA, keyB)

        // Selecting default option clears the override
        val s3 = SiteFilterLogic.select(filters, s2, "by", 0)
        assertNull(s3["by"])
        assertEquals(mapOf("area" to "cn"), SiteFilterLogic.effectiveExtend(filters, s3))

        val s4 = SiteFilterLogic.select(filters, s3, "area", 0)
        assertFalse(SiteFilterLogic.effectiveExtend(filters, s4).isNotEmpty())
    }

    @Test fun parseFiltersSupportsTopLevelArrayInlineClassFiltersAndResolveFallback() {
        // 1. categoryContent 顶层数组 filters 归入 "*"
        val arrJson = """{"list":[],"filters":[{"key":"area","name":"地区","value":[{"n":"全部","v":""},{"n":"香港","v":"hk"}]}]}"""
        val arrPage = VodJson.page(arrJson)
        assertEquals(1, arrPage.filters["*"]?.size)

        // 2. class 分类项内联自带 filters
        val inlineJson = """{"class":[{"type_id":"10","type_name":"电影","filters":[{"key":"year","name":"年份","value":[{"n":"全部","v":""},{"n":"2026","v":"2026"}]}]}],"list":[]}"""
        val inlinePage = VodJson.page(inlineJson)
        assertEquals("year", inlinePage.filters["10"]?.single()?.key)

        // 3. SiteFilterLogic.resolveFilters 按 tid -> name -> "*" 逐级回落
        val byName = mapOf("电影" to arrPage.filters["*"]!!)
        assertEquals("area", SiteFilterLogic.resolveFilters(byName, emptyMap(), "1", "电影").single().key)
        assertEquals("area", SiteFilterLogic.resolveFilters(emptyMap(), arrPage.filters, "1", "电影").single().key)
    }
}
