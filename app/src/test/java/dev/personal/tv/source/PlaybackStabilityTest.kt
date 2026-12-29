package dev.personal.tv.source

import androidx.media3.common.PlaybackException
import dev.personal.tv.spider.SpiderClient
import dev.personal.tv.ui.screens.PlaySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStabilityTest {
    @Test fun localServerMergesRangeHeadersWithoutOverridingQueryParams() {
        val merged = LocalServer.mergeProxyParams(
            query = mapOf("do" to "pan", "url" to "https://cdn.test/a.mp4"),
            headers = mapOf(
                "Range" to "bytes=1048576-2097151",
                "User-Agent" to "ExoPlayer",
                "do" to "evil_override",
            ),
        )
        assertEquals("pan", merged["do"])
        assertEquals("bytes=1048576-2097151", merged["range"])
        assertEquals("ExoPlayer", merged["user-agent"])
        assertEquals("https://cdn.test/a.mp4", merged["url"])
    }

    @Test fun localServerParsesValidContentLengthOnly() {
        assertEquals(123456L, LocalServer.parseContentLength(mapOf("content-length" to " 123456 ")))
        assertEquals(0L, LocalServer.parseContentLength(mapOf("Content-Length" to "0")))
        assertNull(LocalServer.parseContentLength(mapOf("Content-Length" to "-5")))
        assertNull(LocalServer.parseContentLength(mapOf("Content-Length" to "abc")))
        assertNull(LocalServer.parseContentLength(emptyMap()))
    }

    @Test fun playSessionMidPlayRecoveryClassifiesExpiredTransientAndFatalErrors() {
        assertEquals(
            PlaySession.Companion.RecoveryAction.RE_RESOLVE,
            PlaySession.classifyRecovery(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403),
        )
        assertEquals(
            PlaySession.Companion.RecoveryAction.RE_RESOLVE,
            PlaySession.classifyRecovery(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, 410),
        )
        assertEquals(
            PlaySession.Companion.RecoveryAction.RETRY_IN_PLACE,
            PlaySession.classifyRecovery(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null),
        )
        assertEquals(
            PlaySession.Companion.RecoveryAction.RETRY_IN_PLACE,
            PlaySession.classifyRecovery(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null),
        )
        assertEquals(
            PlaySession.Companion.RecoveryAction.FAILOVER,
            PlaySession.classifyRecovery(PlaybackException.ERROR_CODE_DECODING_FAILED, null),
        )
    }

    @Test fun spiderClientDeadObjectRetrySkipsSideEffectfulActions() {
        assertTrue(SpiderClient.isRetryableOnDead("play"))
        assertTrue(SpiderClient.isRetryableOnDead("detail"))
        assertTrue(SpiderClient.isRetryableOnDead("search"))
        assertFalse(SpiderClient.isRetryableOnDead("action"))
    }

    @Test fun woggQuarkCodenamesOrderingAndEpisodeParsing() {
        // 1. 玩偶/饭太硬网盘谐音识别
        assertEquals("夸克", Lines.panOf("夸父原2"))
        assertEquals("夸克", Lines.panOf("夸父智3"))
        assertEquals("UC", Lines.panOf("优汐智1"))
        assertEquals("UC", Lines.panOf("优汐无限1"))
        assertEquals("百度", Lines.panOf("百渡4K"))
        assertNull(Lines.panOf("线路P1"))

        // 2. 玩偶实机抓到的剧集名：2160 01 与 K-39全集 01 必须正确认出第 1 集（不能当成第 2160 / 第 39 集）
        assertEquals(1, Eps.number("2160 01", "狂飙"))
        assertEquals(12, Eps.number("2160 12.mkv", "狂飙"))
        assertEquals(1, Eps.number("[669.57MB] K-39全集 01.mp4", "狂飙"))
        assertEquals(39, Eps.number("[669.57MB] K-39全集 39.mp4", "狂飙"))

        // 3. 夸父原画优先于夸父转码，已解锁夸克优先于已锁定优汐
        PanLogin.resetForTest()
        PanLogin.markUnlocked("夸克")
        PanLogin.markLocked("UC")
        assertFalse(Lines.panLocked("夸父原2"))
        assertTrue(Lines.panLocked("优汐智1"))
        val set = LineSet("t1", "狂飙")
        val eps = listOf(Episode("第01集", "u1"), Episode("第02集", "u2"))
        val directEps = listOf(Episode("第01集", "https://cdn.example/1.m3u8"), Episode("第02集", "https://cdn.example/2.m3u8"))
        set.lines.addAll(
            listOf(
                PlayLine("wogg", "玩偶哥哥", "优汐智1", "狂飙", "", eps),
                PlayLine("jp", "贱片秒播", "极速蓝光", "狂飙", "", directEps),
                PlayLine("wogg", "玩偶哥哥", "夸父智2", "狂飙", "", eps),
                PlayLine("wogg", "玩偶哥哥", "夸父原2", "狂飙", "", eps),
            ),
        )
        val ord = Lines.ordered(set, null, emptyList())
        // 已确认登录的夸克原画/转码优先于普通采集直链，未登录优汐排最后
        assertEquals(listOf("夸父原2", "夸父智2", "极速蓝光", "优汐智1"), ord.map { it.flag })
        PanLogin.resetForTest()

        // 4. 插件阻塞型扫码提示识别（排除正向有效提示）
        assertTrue(PluginNotes.isBlockingLogin("网盘源需使用UC浏览器APP扫码登录（扫了无反应的到设置里改下Doh或DNS）"))
        assertTrue(PluginNotes.isBlockingLogin("夸克Cookie已失效，请重新登录"))
        assertFalse(PluginNotes.isBlockingLogin("夸克Cookie有效"))

        // 5. 本地代理与夸克直链跳过 formatOf 探测
        assertTrue(PlaySession.isLocalProxy("http://127.0.0.1:9978/proxy?do=quark&id=123"))
        assertTrue(PlaySession.isPanDirectUrl("https://dl-pc-zb-cf.pds.quark.cn/download?fid=abc"))
        assertNull(PlaySession.formatOf(PlayInfo("http://127.0.0.1:9978/proxy?do=quark&id=123", emptyMap(), false, false)))
        assertEquals("hls", PlaySession.formatOf(PlayInfo("http://127.0.0.1:9978/proxy?do=quark&type=m3u8", emptyMap(), false, false)))
    }

    @Test fun mediaCacheBackBufferAndSeekParametersSupportInstantRewind() {
        val normal = dev.personal.tv.media.MediaCache.bufferSpec(lowEnd = false)
        val low = dev.personal.tv.media.MediaCache.bufferSpec(lowEnd = true)
        // 至少保留 >= 15s 回看内存以覆盖单击左键 -10s 后退
        assertTrue(normal.backMs >= 20_000)
        assertTrue(low.backMs >= 15_000)
        assertTrue(normal.targetBytes > low.targetBytes)
        // 关键帧吸附容差非零且小于单步 10s，避免 4K H.265 盲解卡顿或吸回原位
        val sp = dev.personal.tv.media.MediaCache.seekParameters
        assertTrue(sp.toleranceBeforeUs in 1_000_000L..5_000_000L)
        assertTrue(sp.toleranceAfterUs in 500_000L..3_000_000L)
    }

    @Test fun panLoginIsolatesStateAcrossSourcesAndSpiderResetIsSafe() {
        PanLogin.resetForTest()
        val wex = "http://new.example-wex.top"
        val fty = "http://www.example-fty.com/tv"

        PanLogin.onSourceChanged(wex)
        PanLogin.updateStatus(
            com.google.gson.JsonParser.parseString(
                """{"code":0,"quarkCookie":true,"quarkLoginText":"有效","ucCookie":false}""",
            ).asJsonObject,
        )
        assertTrue(PanLogin.isConfirmedUnlocked("夸克"))
        assertTrue(PanLogin.isConfirmedLocked("UC"))
        assertFalse(Lines.panLocked("夸父原2"))
        assertTrue(Lines.panLocked("优汐智1"))

        // 切到另一个片源：清空旧片源的配置中心 status，且不携带旧片源的 locked/unlocked 污染新片源
        PanLogin.onSourceChanged(fty)
        assertNull(PanLogin.last)
        assertFalse(PanLogin.isConfirmedUnlocked("夸克"))
        assertFalse(PanLogin.isConfirmedLocked("UC"))

        // 在新片源记录自己的网盘状态，切回原片源后仍各自独立保留
        PanLogin.markUnlocked("UC")
        assertTrue(PanLogin.isConfirmedUnlocked("UC"))
        PanLogin.onSourceChanged(wex)
        assertTrue(PanLogin.isConfirmedUnlocked("夸克"))
        assertTrue(PanLogin.isConfirmedLocked("UC"))

        // 未绑定/测试环境下重置插件进程应安全无异常
        SpiderClient.reset()
        PanLogin.resetForTest()
    }
}
