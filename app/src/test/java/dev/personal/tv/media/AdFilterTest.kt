package dev.personal.tv.media

import dev.personal.tv.source.AdRule
import dev.personal.tv.source.ConfigLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdFilterTest {

    private fun vodPlaylist(vararg blocks: Pair<String, List<Pair<Double, String>>>, key: String? = null): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n")
        if (key != null) sb.append(key).append('\n')
        blocks.forEachIndexed { idx, (extraTag, segs) ->
            if (idx > 0) sb.append("#EXT-X-DISCONTINUITY\n")
            if (extraTag.isNotEmpty()) sb.append(extraTag).append('\n')
            for ((dur, uri) in segs) {
                sb.append("#EXTINF:%.6f,\n".format(java.util.Locale.US, dur))
                sb.append(uri).append('\n')
            }
        }
        sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    @Test fun stripsDurationMatchedDiscontinuityAdBlock() {
        val main1 = (1..20).map { 10.0 to "seg_%03d.ts".format(it) }
        val ad = listOf(8.02 to "ad_1.ts", 10.0 to "ad_2.ts", 7.0466 to "ad_3.ts") // sum = 25.0666 (非凡)
        val main2 = (21..40).map { 10.0 to "seg_%03d.ts".format(it) }
        val raw = vodPlaylist("" to main1, "" to ad, "" to main2)

        val cleaned = AdFilter.cleanM3u8("https://vip.ffzy-play.com/2026/index.m3u8", raw)
        assertFalse(cleaned.contains("ad_1.ts"))
        assertFalse(cleaned.contains("ad_2.ts"))
        assertFalse(cleaned.contains("ad_3.ts"))
        assertTrue(cleaned.contains("seg_001.ts"))
        assertTrue(cleaned.contains("seg_040.ts"))
        assertTrue(cleaned.contains("#EXT-X-ENDLIST"))
    }

    @Test fun stripsCustomConfigRuleAndPreservesAesKeyContinuity() {
        val mainKey = """#EXT-X-KEY:METHOD=AES-128,URI="enc.key""""
        val main1 = (1..12).map { 10.0 to "movie_%03d.ts".format(it) }
        val ad = listOf(5.0 to "sponsor_1.ts", 5.0099 to "sponsor_2.ts") // sum = 10.0099 (海外看)
        val main2 = (13..24).map { 10.0 to "movie_%03d.ts".format(it) }
        val raw = vodPlaylist(
            "" to main1,
            "#EXT-X-KEY:METHOD=NONE" to ad,
            mainKey to main2,
            key = mainKey,
        )
        val rules = listOf(AdRule("海外看", listOf("haiwaikan"), listOf("10.0099")))
        val cleaned = AdFilter.cleanM3u8("https://cdn.haiwaikan.com/vod/index.m3u8", raw, rules)
        assertFalse(cleaned.contains("sponsor_1.ts"))
        assertFalse(cleaned.contains("METHOD=NONE"))
        assertTrue(cleaned.contains("enc.key"))
        assertTrue(cleaned.contains("movie_001.ts"))
        assertTrue(cleaned.contains("movie_024.ts"))
    }

    @Test fun stripsHeuristicForeignDirAdSpliceOnUnknownHost() {
        val main1 = (1..20).map { 10.0 to "https://cdn.movie.test/ep1/chunk_%03d.ts".format(it) }
        val ad = (1..4).map { 6.0 to "https://promo.other.test/insert/p%d.ts".format(it) } // 24s foreign host/dir
        val main2 = (21..40).map { 10.0 to "https://cdn.movie.test/ep1/chunk_%03d.ts".format(it) }
        val raw = vodPlaylist("" to main1, "" to ad, "" to main2)

        val cleaned = AdFilter.cleanM3u8("https://unknown-site.test/ep1/index.m3u8", raw)
        assertFalse(cleaned.contains("promo.other.test"))
        assertTrue(cleaned.contains("chunk_001.ts"))
        assertTrue(cleaned.contains("chunk_040.ts"))
    }

    @Test fun neverStripsMasterPlaylistOrLiveStreamOrExcessiveSegments() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
            1080p/index.m3u8
        """.trimIndent()
        assertEquals(master, AdFilter.cleanM3u8("https://vip.ffzy.test/index.m3u8", master))

        // 无 ENDLIST 的直播流不做启发式剔除
        val live = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://live.test/a/1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://live.test/b/2.ts
        """.trimIndent()
        assertEquals(live, AdFilter.cleanM3u8("https://live.test/ch1.m3u8", live))

        // 安全护栏：超过 30% 切片被命中时必须原样回退，绝不误伤正片
        val shortVideo = vodPlaylist(
            "" to (1..3).map { 10.0 to "seg_%d.ts".format(it) },
            "" to (1..3).map { 8.355533 to "other_%d.ts".format(it) }, // sum = 25.0666, 占 50%
        )
        assertEquals(shortVideo, AdFilter.cleanM3u8("https://vip.ffzy.test/short.m3u8", shortVideo))
    }

    @Test fun configLoaderExtractsOnlyAdRulesAndIgnoresSniffOrProxyRules() {
        val json = """
            {
              "sites": [],
              "ads": ["ad.custom.test"],
              "rules": [
                {"name": "proxy", "hosts": ["youtube.com"]},
                {"name": "海外看", "hosts": ["haiwaikan"], "regex": ["10.0099", "16.0599"]},
                {"name": "量子广告", "hosts": ["vip.lz"], "regex": ["#EXT-X-DISCONTINUITY\\n#EXTINF:6.433333,[\\s\\S]*?#EXT-X-DISCONTINUITY"]},
                {"name": "火山嗅探", "hosts": ["huoshan.com"], "regex": ["item_id="]},
                {"name": "夜市点击", "hosts": ["yeslivetv.com"], "script": ["click()"]}
              ]
            }
        """.trimIndent()
        val cfg = ConfigLoader.parse("https://example.com/cfg.json", json)
        assertEquals(listOf("海外看", "量子广告"), cfg.rules.map { it.name })
        assertEquals(listOf("10.0099", "16.0599"), cfg.rules[0].regex)

        val mergedHosts = AdFilter.adHosts(cfg.ads, enabled = true)
        assertTrue("ad.custom.test" in mergedHosts)
        assertTrue("doubleclick.net" in mergedHosts)
        assertTrue(AdFilter.adHosts(cfg.ads, enabled = false).isEmpty())
    }
}
