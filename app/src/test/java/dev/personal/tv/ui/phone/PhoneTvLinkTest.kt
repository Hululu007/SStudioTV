package dev.personal.tv.ui.phone

import dev.personal.tv.link.EpSummary
import dev.personal.tv.link.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTvLinkTest {
    private fun pb(
        ep: Int,
        epName: String?,
        episodes: List<EpSummary>,
        titleName: String = "测试剧",
    ) = PlaybackState(
        titleId = "t1",
        titleName = titleName,
        ep = ep,
        epName = epName,
        epText = epName ?: "第 $ep 集",
        episodeCount = episodes.size,
        posMs = 0L,
        durMs = 1_000_000L,
        playing = true,
        speed = 1f,
        phase = "PLAY",
        episodes = episodes,
    )

    @Test fun duplicateEpisodeNamesHighlightOnlyExactIndex() {
        val eps = listOf(
            EpSummary(1, "第1期"),
            EpSummary(2, "加更版"),
            EpSummary(3, "第2期"),
            EpSummary(4, "加更版"),
        )
        assertEquals(4, activeEpisodeIndex(pb(ep = 4, epName = "加更版", episodes = eps)))
        assertEquals(2, activeEpisodeIndex(pb(ep = 2, epName = "加更版", episodes = eps)))
    }

    @Test fun offsetNumberingMatchesExactEpisode() {
        // 片源前有先导片，第1集在第 2 位
        val withTrailer = listOf(
            EpSummary(1, "先导片"),
            EpSummary(2, "第1集"),
            EpSummary(3, "第2集"),
        )
        assertEquals(2, activeEpisodeIndex(pb(ep = 2, epName = "第1集", episodes = withTrailer)))
        // 兼容旧电视端发豆瓣集号 1 但 epName 是「第1集」：不能误高亮索引 1 的「先导片」
        assertEquals(2, activeEpisodeIndex(pb(ep = 1, epName = "第1集", episodes = withTrailer)))

        // 第二季从第 13 集开始编号
        val season2 = listOf(
            EpSummary(1, "第13集"),
            EpSummary(2, "第14集"),
        )
        assertEquals(1, activeEpisodeIndex(pb(ep = 1, epName = "第13集", episodes = season2)))
        assertEquals(1, activeEpisodeIndex(pb(ep = 13, epName = "第13集", episodes = season2)))
    }

    @Test fun normalizedAndFallbackMatching() {
        val eps = listOf(
            EpSummary(1, "第01集"),
            EpSummary(2, "第02集"),
        )
        assertEquals(2, activeEpisodeIndex(pb(ep = 2, epName = "第2集", episodes = eps)))
        // 跨线保留日期名时，仍按线路内序号高亮当前分集
        assertEquals(2, activeEpisodeIndex(pb(ep = 2, epName = "10.29 第2期", episodes = eps)))
        assertEquals(1, activeEpisodeIndex(pb(ep = 1, epName = null, episodes = eps)))
        assertNull(activeEpisodeIndex(pb(ep = 1, epName = "第1集", episodes = emptyList())))
    }

    @Test fun seekCaughtUpIgnoresBaselineAndAllowsTolerance() {
        // 服务端仍返回拖拽前的旧位置：不应提前清除乐观进度
        assertFalse(seekCaughtUp(serverPosMs = 10_000L, baselinePosMs = 10_000L, targetMs = 11_000L))
        // 在途轮询返回旧位置附近：远未到达目标，继续保持乐观进度
        assertFalse(seekCaughtUp(serverPosMs = 11_000L, baselinePosMs = 10_000L, targetMs = 120_000L))
        // 服务端追上目标（含关键帧 / 播放推进误差）：立即交回真实进度
        assertTrue(seekCaughtUp(serverPosMs = 118_500L, baselinePosMs = 10_000L, targetMs = 120_000L))
        assertTrue(seekCaughtUp(serverPosMs = 121_200L, baselinePosMs = 10_000L, targetMs = 120_000L))
    }
}
