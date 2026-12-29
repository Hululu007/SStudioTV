package dev.personal.tv.link

import dev.personal.tv.data.Progress
import dev.personal.tv.data.Title
import dev.personal.tv.source.ColdResume
import dev.personal.tv.source.Sources
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 电视 ↔ 手机局域网联动协议（v1，纯 JSON over HTTP + mDNS）。
 * 后续 iPhone SwiftUI 客户端可直接复用同一套接口，无需云端服务器。
 */
object LinkProtocol {
    const val PROTOCOL_VERSION = 1
    /** Android NSD & Apple Bonjour 通用的服务类型 */
    const val MDNS_SERVICE_TYPE = "_sstudiotv._tcp."
    val PORT_RANGE = 9981..9991
    const val DEFAULT_PORT = 9981
    const val QR_SCHEME = "sstudiotv"
    const val HEADER_TOKEN = "X-SStudio-Token"
}

/** 单条集合项（想看 / 不感兴趣）的最后变更记录，用于无冲突双向合并 */
data class SyncOp(
    val present: Boolean,
    val at: Long,
)

data class DeviceInfo(
    val protocolVersion: Int = LinkProtocol.PROTOCOL_VERSION,
    val deviceId: String,
    val name: String,
    val version: String,
    val mode: String,
    /** 可选的挑战-响应证明：HMAC-SHA256(token, "$deviceId:$nonce")，用于防 mDNS 伪造主机窃取令牌 */
    val proof: String? = null,
)

data class PairRequest(
    val code: String = "",
    val clientName: String = "",
)

data class PairResponse(
    val token: String,
    val deviceId: String,
    val name: String,
    val version: String,
    val protocolVersion: Int = LinkProtocol.PROTOCOL_VERSION,
)

data class VolumeState(
    val level: Int,
    val max: Int,
    val muted: Boolean,
)

data class LineSummary(
    val key: String,
    val siteName: String,
    val flag: String,
    val direct: Boolean,
    val epCount: Int,
    val failed: Boolean,
)

data class EpSummary(
    val index: Int,
    val name: String,
)

data class PlaybackState(
    val titleId: String,
    val titleName: String,
    val poster: String? = null,
    val ep: Int,
    val epName: String? = null,
    val epText: String,
    val episodeCount: Int,
    val posMs: Long,
    val durMs: Long,
    val playing: Boolean,
    val speed: Float,
    val phase: String,
    val status: String? = null,
    val fail: String? = null,
    val lineKey: String? = null,
    val lineName: String? = null,
    val nextName: String? = null,
    val lines: List<LineSummary> = emptyList(),
    val episodes: List<EpSummary> = emptyList(),
)

data class TvStatus(
    val route: String,
    val volume: VolumeState? = null,
    val playback: PlaybackState? = null,
)

data class CastRequest(
    val title: Title? = null,
    val titleId: String = "",
    val ep: Int = 1,
    val epName: String? = null,
    val posMs: Long = -1L,
    /** "play" = 直接起播（默认）；"detail" = 打开详情页 */
    val action: String = "play",
)

data class ControlRequest(
    val cmd: String = "",
    val posMs: Long? = null,
    val deltaSec: Int? = null,
    val ep: Int? = null,
    val epName: String? = null,
    val lineKey: String? = null,
    val speed: Float? = null,
    val query: String? = null,
    val volume: Int? = null,
    val bottomPct: Int? = null,
)

/** 手机端推送外挂字幕到电视（支持传 UTF-8/GBK 文本内容或直接传在线字幕 URL） */
data class PushSubtitleRequest(
    val name: String = "",
    val format: String = "",
    val url: String? = null,
    val content: String? = null,
)

data class SyncPayload(
    val progress: List<Progress> = emptyList(),
    val wish: List<String> = emptyList(),
    val wishOps: Map<String, SyncOp> = emptyMap(),
    val hidden: List<String> = emptyList(),
    val hiddenOps: Map<String, SyncOp> = emptyMap(),
    val titles: List<Title> = emptyList(),
)

data class SourcesResponse(
    val currentUrl: String? = null,
    val list: List<Sources.Entry> = emptyList(),
    val added: List<Sources.Entry>? = null,
)

data class AddSourceRequest(
    val url: String = "",
    val name: String? = null,
    val select: Boolean = false,
)

data class SelectSourceRequest(
    val url: String = "",
)

data class RemoveSourceRequest(
    val url: String = "",
)

data class ApiResult(
    val ok: Boolean,
    val message: String? = null,
    val error: String? = null,
)

data class PairTarget(
    val host: String,
    val port: Int,
    val code: String? = null,
    val name: String? = null,
    val deviceId: String? = null,
)

/** 二维码 URI 与手动输入地址的编解码 */
object LinkQr {
    fun buildUri(host: String, port: Int, code: String, name: String, deviceId: String): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "${LinkProtocol.QR_SCHEME}://pair?host=${enc(host)}&port=$port&code=${enc(code)}&name=${enc(name)}&id=${enc(deviceId)}"
    }

    /**
     * 支持：
     * - sstudiotv://pair?host=192.168.1.10&port=9981&code=123456&name=...&id=...
     * - http://192.168.1.10:9981
     * - 192.168.1.10:9981
     * - 192.168.1.10（默认端口 9981）
     */
    fun parseInput(raw: String): PairTarget? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("${LinkProtocol.QR_SCHEME}://", ignoreCase = true)) {
            val qIdx = s.indexOf('?')
            if (qIdx < 0) return null
            val params = HashMap<String, String>()
            s.substring(qIdx + 1).split('&').forEach { part ->
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = runCatching { URLDecoder.decode(part.substring(0, eq), "UTF-8") }.getOrDefault(part.substring(0, eq))
                    val v = runCatching { URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrDefault(part.substring(eq + 1))
                    params[k] = v
                }
            }
            val host = params["host"]?.trim().orEmpty()
            val port = params["port"]?.toIntOrNull() ?: LinkProtocol.DEFAULT_PORT
            if (!LinkAuth.isSafeHost(host) || port !in 1..65535) return null
            return PairTarget(
                host = host,
                port = port,
                code = params["code"]?.trim()?.takeIf { it.isNotEmpty() },
                name = params["name"]?.trim()?.takeIf { it.isNotEmpty() },
                deviceId = params["id"]?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        val stripped = s.removePrefix("http://").removePrefix("https://").substringBefore('/').trim()
        if (stripped.isEmpty()) return null
        val colon = stripped.lastIndexOf(':')
        val (host, port) = if (colon > 0 && stripped.indexOf(':') == colon) {
            val h = stripped.substring(0, colon).trim()
            val p = stripped.substring(colon + 1).trim().toIntOrNull() ?: return null
            h to p
        } else {
            stripped to LinkProtocol.DEFAULT_PORT
        }
        if (!LinkAuth.isSafeHost(host) || port !in 1..65535) return null
        return PairTarget(host = host, port = port)
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}

/** 局域网联动安全与地址工具（HMAC 身份证明、主机校验、IPv6 格式化） */
object LinkAuth {
    private val HEX = "0123456789abcdef".toCharArray()

    fun computeProof(token: String, deviceId: String, nonce: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val bytes = mac.doFinal("$deviceId:$nonce".toByteArray(Charsets.UTF_8))
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }

    fun verifyProof(token: String, deviceId: String, nonce: String, proof: String?): Boolean {
        if (proof.isNullOrEmpty() || token.isEmpty() || deviceId.isEmpty() || nonce.isEmpty()) return false
        val expected = computeProof(token, deviceId, nonce)
        return LinkQr.constantTimeEquals(expected, proof.lowercase())
    }

    /** 校验主机名 / IP，防 URL 注入字符（@ / ? # 空白等） */
    fun isSafeHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        return host.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == ':'
        }
    }

    fun formatHostForUrl(host: String): String =
        if (':' in host && !host.startsWith('[')) "[$host]" else host
}

/**
 * 纯函数双向同步合并引擎：
 * - 观看进度：按 lastWatched 较新者胜出；保留本机线路与冷启动线索（仅同集保留，跨集清空避免跨设备片源错配）。
 * - 想看 / 不感兴趣：按每条记录的 SyncOp(present, at) 较新者胜出；老数据没有时间戳时按 baseline(at=1) 兜底。
 */
object LinkSync {
    data class StoreSnapshot(
        val progress: Map<String, Progress>,
        val wish: List<String>,
        val wishOps: Map<String, SyncOp>,
        val hidden: List<String>,
        val hiddenOps: Map<String, SyncOp>,
        val titles: Map<String, Title>,
    )

    data class MergeResult(
        val progress: Map<String, Progress>,
        val wish: List<String>,
        val wishOps: Map<String, SyncOp>,
        val hidden: List<String>,
        val hiddenOps: Map<String, SyncOp>,
        val titlesToUpsert: List<Title>,
        val progressUpdated: Int,
        val wishAddedOrChanged: Int,
    )

    /** 发出同步包时剥离本机私有线路与冷启动线索，避免另一端设备套用不匹配的片源站点 */
    fun sanitizeForWire(p: Progress): Progress =
        p.copy(line = null, pinned = false, resume = null)

    /** 确定性全序比较：时间戳更新者胜；同毫秒冲突按 ep → finishedEp → positionSec 决定，保证双端合并交换律 */
    internal fun progressNewer(r: Progress, l: Progress): Boolean = when {
        r.lastWatched != l.lastWatched -> r.lastWatched > l.lastWatched
        r.ep != l.ep -> r.ep > l.ep
        r.finishedEp != l.finishedEp -> r.finishedEp && !l.finishedEp
        else -> r.positionSec > l.positionSec
    }

    fun merge(local: StoreSnapshot, remote: SyncPayload): MergeResult {
        val mergedTitles = HashMap(local.titles)
        val toUpsert = ArrayList<Title>()
        @Suppress("SENSELESS_COMPARISON")
        val remoteTitles = remote.titles ?: emptyList()
        for (t in remoteTitles) {
            @Suppress("SENSELESS_COMPARISON")
            if (t == null || !t.isValid()) continue
            val old = mergedTitles[t.id]
            val next = when {
                old == null -> t
                old.full && !t.full -> old.copy(
                    score = t.score ?: old.score,
                    ratingCount = maxOf(t.ratingCount, old.ratingCount),
                    poster = old.poster ?: t.poster,
                ).withEpsFrom(t)
                else -> t.copy(poster = t.poster ?: old.poster).withEpsFrom(old)
            }
            if (old == null || next != old) {
                mergedTitles[t.id] = next
                toUpsert += next
            }
        }

        // 1. 合并观看进度
        val mergedProgress = HashMap(local.progress)
        var progressUpdated = 0
        @Suppress("SENSELESS_COMPARISON")
        val remoteProgress = remote.progress ?: emptyList()
        for (rp in remoteProgress) {
            @Suppress("SENSELESS_COMPARISON")
            if (rp == null || rp.titleId == null || rp.titleId.isBlank()) continue
            val lp = mergedProgress[rp.titleId]
            if (lp == null) {
                mergedProgress[rp.titleId] = sanitizeForWire(rp)
                progressUpdated++
            } else if (progressNewer(rp, lp)) {
                val titleName = mergedTitles[rp.titleId]?.name.orEmpty()
                val sameEp = ColdResume.sameEpisode(lp, rp.ep, rp.epName, titleName)
                mergedProgress[rp.titleId] = rp.copy(
                    line = if (sameEp) lp.line else null,
                    pinned = if (sameEp) lp.pinned else false,
                    resume = if (sameEp) lp.resume else null,
                )
                progressUpdated++
            }
        }

        // 2. 合并想看
        @Suppress("SENSELESS_COMPARISON")
        val remoteWish = (remote.wish ?: emptyList()).filterNotNull()
        @Suppress("SENSELESS_COMPARISON")
        val remoteWishOps = (remote.wishOps ?: emptyMap()).filter { it.key != null && it.value != null }
        val (mergedWish, rawWishOps) = mergeList(
            localList = local.wish,
            localOps = local.wishOps,
            remoteList = remoteWish,
            remoteOps = remoteWishOps,
        )

        // 3. 合并「不感兴趣」
        @Suppress("SENSELESS_COMPARISON")
        val remoteHidden = (remote.hidden ?: emptyList()).filterNotNull()
        @Suppress("SENSELESS_COMPARISON")
        val remoteHiddenOps = (remote.hiddenOps ?: emptyMap()).filter { it.key != null && it.value != null }
        val (mergedHidden, rawHiddenOps) = mergeList(
            localList = local.hidden,
            localOps = local.hiddenOps,
            remoteList = remoteHidden,
            remoteOps = remoteHiddenOps,
        )

        // 保持「想看」与「不感兴趣」双向互斥：时间戳较新者胜出，并同步修正操作表
        val mergedWishOps = HashMap(rawWishOps)
        val mergedHiddenOps = HashMap(rawHiddenOps)
        val finalWish = mergedWish.filter { id ->
            val h = mergedHiddenOps[id]
            val w = mergedWishOps[id]
            val hiddenWins = h != null && h.present && (w == null || h.at >= w.at)
            if (hiddenWins) mergedWishOps[id] = SyncOp(present = false, at = h!!.at)
            !hiddenWins
        }
        val finalHidden = mergedHidden.filter { id ->
            val h = mergedHiddenOps[id]
            val w = mergedWishOps[id]
            val wishWins = w != null && w.present && (h == null || w.at > h.at)
            if (wishWins) mergedHiddenOps[id] = SyncOp(present = false, at = w!!.at)
            !wishWins
        }
        val localWishSet = local.wish.toHashSet()
        val finalWishSet = finalWish.toHashSet()
        val wishChanged = (localWishSet - finalWishSet).size + (finalWishSet - localWishSet).size

        return MergeResult(
            progress = mergedProgress,
            wish = finalWish,
            wishOps = mergedWishOps,
            hidden = finalHidden,
            hiddenOps = mergedHiddenOps,
            titlesToUpsert = toUpsert,
            progressUpdated = progressUpdated,
            wishAddedOrChanged = wishChanged,
        )
    }

    private fun mergeList(
        localList: List<String>,
        localOps: Map<String, SyncOp>,
        remoteList: List<String>,
        remoteOps: Map<String, SyncOp>,
    ): Pair<List<String>, Map<String, SyncOp>> {
        val lOps = HashMap<String, SyncOp>(localOps)
        localList.forEach { id -> if (!lOps.containsKey(id)) lOps[id] = SyncOp(present = true, at = 1L) }

        val rOps = HashMap<String, SyncOp>(remoteOps)
        remoteList.forEach { id -> if (!rOps.containsKey(id)) rOps[id] = SyncOp(present = true, at = 1L) }

        val allIds = LinkedHashSet<String>()
        allIds.addAll(localList)
        allIds.addAll(remoteList)
        allIds.addAll(lOps.keys)
        allIds.addAll(rOps.keys)

        val mergedOps = HashMap<String, SyncOp>()
        for (id in allIds) {
            val lo = lOps[id]
            val ro = rOps[id]
            val chosen = when {
                lo == null -> ro!!
                ro == null -> lo
                ro.at > lo.at -> ro
                lo.at > ro.at -> lo
                // 同一毫秒冲突：保留 present = true，不误删
                else -> if (lo.present || ro.present) SyncOp(true, lo.at) else lo
            }
            mergedOps[id] = chosen
        }

        val orderIndex = HashMap<String, Int>()
        localList.forEachIndexed { i, id -> orderIndex[id] = i }
        remoteList.forEachIndexed { i, id -> if (!orderIndex.containsKey(id)) orderIndex[id] = localList.size + i }

        val presentList = mergedOps.entries
            .filter { it.value.present }
            .sortedWith(compareByDescending<Map.Entry<String, SyncOp>> { it.value.at }.thenBy { orderIndex[it.key] ?: Int.MAX_VALUE })
            .map { it.key }

        return presentList to mergedOps
    }
}
