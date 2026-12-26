package dev.personal.tv.media

import dev.personal.tv.source.Channel
import dev.personal.tv.source.ChannelGroup
import dev.personal.tv.ui.screens.LiveZapLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PlaybackControlsTest {

    // ------------------------------------------------------------ 字幕时间轴偏移

    @Test
    fun subtitleOffsetShiftsAndClampsProperly() {
        // 延迟 +1.5s => 字幕渲染时钟回退 1.5s
        assertEquals(8_500_000L, SubtitleOffset.shiftPositionUs(10_000_000L, 1_500L))
        // 回退到负数时归零，不溢出
        assertEquals(0L, SubtitleOffset.shiftPositionUs(500_000L, 2_000L))
        // 提前 -1.0s => 字幕渲染时钟前进 1.0s
        assertEquals(11_000_000L, SubtitleOffset.shiftPositionUs(10_000_000L, -1_000L))
        // 零偏移原样返回
        assertEquals(10_000_000L, SubtitleOffset.shiftPositionUs(10_000_000L, 0L))

        assertEquals("0.0s", SubtitleOffset.format(0L))
        assertEquals("+0.5s", SubtitleOffset.format(500L))
        assertEquals("-1.5s", SubtitleOffset.format(-1_500L))
        assertEquals(SubtitleOffset.MAX_MS, SubtitleOffset.clamp(99_000L))
        assertEquals(SubtitleOffset.MIN_MS, SubtitleOffset.clamp(-99_000L))
    }

    // ------------------------------------------------------------ 片头 / 片尾跳过与防循环

    @Test
    fun skipIntroChecksDurationThresholdAndHandledFlag() {
        val dur = 2_400_000L // 40 min
        assertTrue(SkipLogic.shouldSkipIntro(posMs = 5_000L, durMs = dur, introSec = 90, handled = false))
        // 已越过片头临界
        assertFalse(SkipLogic.shouldSkipIntro(posMs = 89_000L, durMs = dur, introSec = 90, handled = false))
        // 本集已处理（含用户手动拖回片头触发防鬼畜抑制）
        assertFalse(SkipLogic.shouldSkipIntro(posMs = 5_000L, durMs = dur, introSec = 90, handled = true))
        // 短片不触发（总长仅比片头多 20s）
        assertFalse(SkipLogic.shouldSkipIntro(posMs = 2_000L, durMs = 110_000L, introSec = 90, handled = false))
        // 拖回片头区间判定
        assertTrue(SkipLogic.inIntroZone(targetMs = 30_000L, introSec = 90))
        assertFalse(SkipLogic.inIntroZone(targetMs = 95_000L, introSec = 90))
    }

    @Test
    fun skipOutroRequiresNextEpisodeAndRespectsAntiLoop() {
        val dur = 2_400_000L // 40 min
        // 剩余 100s <= 片尾 120s，且有下一集
        assertTrue(SkipLogic.shouldSkipOutro(posMs = dur - 100_000L, durMs = dur, outroSec = 120, hasNext = true, handled = false))
        // 没下一集不跳
        assertFalse(SkipLogic.shouldSkipOutro(posMs = dur - 100_000L, durMs = dur, outroSec = 120, hasNext = false, handled = false))
        // 还没到片尾
        assertFalse(SkipLogic.shouldSkipOutro(posMs = dur - 150_000L, durMs = dur, outroSec = 120, hasNext = true, handled = false))
        // 用户手动拖进片尾后置 handled=true 不再反复强跳
        assertTrue(SkipLogic.inOutroZone(targetMs = dur - 60_000L, durMs = dur, outroSec = 120))
        assertFalse(SkipLogic.shouldSkipOutro(posMs = dur - 60_000L, durMs = dur, outroSec = 120, hasNext = true, handled = true))
        // 格式化
        assertEquals("关", SkipLogic.formatSec(0))
        assertEquals("45秒", SkipLogic.formatSec(45))
        assertEquals("2分", SkipLogic.formatSec(120))
        assertEquals("1分30秒", SkipLogic.formatSec(90))
    }

    // ------------------------------------------------------------ 音轨/字幕标签与画面比例/缓存格式化

    @Test
    fun trackHelperFormatsLanguagesCodecsChannelsAndSubtitleFormats() {
        assertEquals("简体中文", TrackHelper.languageLabel("zh-CN"))
        assertEquals("繁体中文", TrackHelper.languageLabel("zh-Hant"))
        assertEquals("中文", TrackHelper.languageLabel("chi"))
        assertEquals("英语", TrackHelper.languageLabel("eng"))
        assertEquals("", TrackHelper.languageLabel("und"))

        assertEquals("EAC3 Atmos", TrackHelper.audioCodecLabel("audio/eac3-joc"))
        assertEquals("DTS-HD", TrackHelper.audioCodecLabel("audio/vnd.dts.hd"))
        assertEquals("TrueHD", TrackHelper.audioCodecLabel("audio/true-hd"))
        assertEquals("AAC", TrackHelper.audioCodecLabel("audio/mp4a-latm"))

        assertEquals("5.1", TrackHelper.channelLabel(6))
        assertEquals("7.1", TrackHelper.channelLabel(8))
        assertEquals("2.0", TrackHelper.channelLabel(2))

        assertEquals("SRT", TrackHelper.subtitleFormatLabel("application/x-subrip"))
        assertEquals("ASS", TrackHelper.subtitleFormatLabel("text/x-ssa"))
        assertEquals("VTT", TrackHelper.subtitleFormatLabel("text/vtt"))
    }

    @Test
    fun aspectModeAndByteFormattingHandleBoundaries() {
        assertEquals(AspectMode.FIT, AspectMode.of(-1))
        assertEquals(AspectMode.FIT, AspectMode.of(99))
        assertEquals(AspectMode.RATIO_4_3, AspectMode.of(4))

        assertEquals("512 B", MediaCache.formatBytes(512L))
        assertEquals("24 KB", MediaCache.formatBytes(24 * 1024L))
        assertEquals("12.5 MB", MediaCache.formatBytes((12.5 * 1024 * 1024).toLong()))
        assertEquals("1.50 GB", MediaCache.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    // ------------------------------------------------------------ 直播数字键选台映射

    @Test
    fun liveZapLogicMapsGlobalChannelNumbersAcrossGroups() {
        val groups = listOf(
            ChannelGroup("央视", listOf(Channel("CCTV-1", listOf("http://1"), null), Channel("CCTV-2", listOf("http://2"), null))),
            ChannelGroup("卫视", listOf(Channel("湖南卫视", listOf("http://3"), null), Channel("浙江卫视", listOf("http://4"), null))),
        )
        assertEquals(1, LiveZapLogic.channelNumber(groups, 0, 0))
        assertEquals(2, LiveZapLogic.channelNumber(groups, 0, 1))
        assertEquals(3, LiveZapLogic.channelNumber(groups, 1, 0))
        assertEquals(4, LiveZapLogic.channelNumber(groups, 1, 1))

        assertEquals(0 to 0, LiveZapLogic.resolveNumber(groups, 1))
        assertEquals(1 to 0, LiveZapLogic.resolveNumber(groups, 3))
        assertEquals(1 to 1, LiveZapLogic.resolveNumber(groups, 4))
        assertNull(LiveZapLogic.resolveNumber(groups, 0))
        assertNull(LiveZapLogic.resolveNumber(groups, 5))
    }

    // ------------------------------------------------------------ 连续字幕样式、倍速、媒体信息条、片头片尾微调

    @Test
    fun continuousSubtitleStyleSpeedAndSkipAdjustWorkCorrectly() {
        assertEquals(0.02f, SubtitleStyle.bottomFraction(SubtitleStyle.DEFAULT_BOTTOM_PCT), 1e-6f)
        assertEquals(0.00f, SubtitleStyle.bottomFraction(-5), 1e-6f)
        assertEquals(0.35f, SubtitleStyle.bottomFraction(99), 1e-6f)
        assertEquals("2%（黑边）", SubtitleStyle.formatBottom(2))
        assertEquals("10%", SubtitleStyle.formatBottom(10))

        assertEquals(0.054f, SubtitleStyle.sizeFraction(SubtitleStyle.DEFAULT_SIZE_PCT), 1e-6f)
        assertEquals(0.030f, SubtitleStyle.sizeFraction(10), 1e-6f)
        assertEquals(0.100f, SubtitleStyle.sizeFraction(120), 1e-6f)

        assertEquals(1.25f, PlaybackSpeeds.step(1f, 1), 1e-6f)
        assertEquals(0.5f, PlaybackSpeeds.step(0.5f, -3), 1e-6f)
        assertEquals(3f, PlaybackSpeeds.step(2.5f, 3), 1e-6f)
        assertEquals("1.25×", PlaybackSpeeds.format(1.25f))
        assertEquals("2×", PlaybackSpeeds.format(2f))

        assertEquals(95, SkipLogic.adjust(90, 5))
        assertEquals(0, SkipLogic.adjust(3, -5))
        assertEquals(600, SkipLogic.adjust(598, 5))

        assertTrue(TrackHelper.isSoftwareDecoderName("c2.android.hevc.decoder"))
        assertTrue(TrackHelper.isSoftwareDecoderName("OMX.google.h264.decoder"))
        assertFalse(TrackHelper.isSoftwareDecoderName("OMX.amlogic.hevc.decoder.awesome"))

        val stats = MediaStats(
            width = 3840,
            height = 1600,
            videoCodec = "HEVC",
            hdr = "HDR10",
            fps = 24f,
            audioCodec = "EAC3",
            audioChannels = "5.1",
            softwareDecode = false,
        )
        assertEquals("3840×1600 · HEVC · HDR10 · 24fps · EAC3 5.1 · 硬解 · 10.0 MB/s", stats.summary(10L * 1024 * 1024))
    }

    // ------------------------------------------------------------ 在线字幕搜索、排序、GB18030 转 UTF-8 与 ZIP 解包

    @Test
    fun subtitleSearchParsesRanksDecodesGb18030AndExtractsZip() {
        val queries = SubtitleSearch.buildQueries("三体", epNumber = 3, isEpisodic = true)
        assertEquals(listOf("三体 S01E03", "三体 第3集", "三体"), queries)

        val json = """
            {
              "code": 0,
              "data": [
                {"gcid":"1","url":"https://example.com/en.srt","ext":"srt","name":"Inception.en.srt","languages":["英文"],"duration":8880000},
                {"gcid":"2","url":"https://example.com/zh_far.ass","ext":"ass","name":"盗梦空间.解说.ass","languages":["简体"],"duration":600000},
                {"gcid":"3","url":"https://example.com/zh_exact.ass","ext":"ass","name":"盗梦空间.双语.ass","languages":["简体"],"duration":8882000}
              ]
            }
        """.trimIndent()
        val parsed = SubtitleSearch.parseXunleiJson(json)
        assertEquals(3, parsed.size)
        val ranked = SubtitleSearch.rankAndDedup(parsed, videoDurMs = 8_880_000L)
        assertEquals("3", ranked.first().id)

        // GB18030 自动转 UTF-8 不乱码
        val chineseSrt = "1\n00:00:01,000 --> 00:00:03,000\n盗梦空间\n"
        val gbBytes = chineseSrt.toByteArray(Charset.forName("GB18030"))
        assertEquals(chineseSrt, SubtitleSearch.decodeToUtf8(gbBytes))

        // UTF-8 BOM 剥离
        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + chineseSrt.toByteArray(Charsets.UTF_8)
        assertEquals(chineseSrt, SubtitleSearch.decodeToUtf8(bomBytes))

        // ZIP 自动提取优先 ASS 并解码 GB18030
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("readme.txt"))
            zos.write("ignore".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("movie/sub.ass"))
            zos.write("[Script Info]\nTitle: 测试字幕".toByteArray(Charset.forName("GB18030")))
            zos.closeEntry()
        }
        val (ext, text) = SubtitleSearch.extractAndDecodeUtf8(bos.toByteArray(), "bundle.zip")
        assertEquals("ass", ext)
        assertTrue(text.contains("测试字幕"))
    }
}
