package dev.personal.tv.link

import com.google.gson.Gson
import java.util.ArrayDeque

/**
 * 纯 JVM 可测的电视端 API 路由器：负责鉴权、配对限流、请求反序列化与分发。
 * 由 [TvLinkServer] 接入 NanoHTTPD 和 Android 宿主实现。
 */
interface LinkHost {
    fun deviceInfo(): DeviceInfo
    fun currentPairCode(): String
    fun currentAuthToken(): String
    fun onPaired(clientName: String) {}
    fun status(): TvStatus
    fun cast(req: CastRequest): ApiResult
    fun control(req: ControlRequest): ApiResult
    fun sync(payload: SyncPayload): SyncPayload
    fun listSources(): SourcesResponse
    fun addSource(req: AddSourceRequest): SourcesResponse
    fun selectSource(url: String): SourcesResponse
    fun removeSource(url: String): SourcesResponse
    fun pushSubtitle(req: PushSubtitleRequest): ApiResult = ApiResult(false, error = "unsupported")
}

data class HttpReply(
    val status: Int,
    val body: String,
    val contentType: String = "application/json; charset=utf-8",
)

class LinkRouter(
    private val host: LinkHost,
    private val gson: Gson = Gson(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val failedLock = Any()
    private val failedByIp = HashMap<String, ArrayDeque<Long>>()
    private val failedGlobal = ArrayDeque<Long>()

    fun handle(
        method: String,
        rawUri: String,
        headers: Map<String, String>,
        body: String,
        clientIp: String = "",
    ): HttpReply {
        val m = method.uppercase()
        val path = rawUri.substringBefore('?').trimEnd('/').ifEmpty { "/" }

        if (m == "OPTIONS") return HttpReply(204, "")

        return try {
            if (m == "GET" && path == "/api/v1/info") {
                val info = host.deviceInfo()
                val nonce = extractQueryParam(rawUri, "nonce")?.takeIf { it.length in 8..128 }
                val out = if (nonce != null) {
                    info.copy(proof = LinkAuth.computeProof(host.currentAuthToken(), info.deviceId, nonce))
                } else info
                return json(200, out)
            }

            if (m == "POST" && path == "/api/v1/pair") {
                return handlePair(body, clientIp.ifBlank { "default" })
            }

            // 其余 /api/v1/* 均需已配对的令牌
            if (!path.startsWith("/api/v1/")) {
                return json(404, ApiResult(false, error = "not_found"))
            }
            val token = extractToken(headers)
            if (token.isNullOrEmpty() || !LinkQr.constantTimeEquals(token, host.currentAuthToken())) {
                return json(401, ApiResult(false, error = "unauthorized"))
            }

            when {
                m == "GET" && path == "/api/v1/status" -> json(200, host.status())
                m == "POST" && path == "/api/v1/cast" -> {
                    val req = parseBody<CastRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    val tid = req.titleId.orEmpty()
                    if (tid.isBlank() && req.title == null) {
                        return json(400, ApiResult(false, error = "missing_title_id"))
                    }
                    val res = host.cast(req)
                    json(if (res.ok) 200 else 400, res)
                }
                m == "POST" && path == "/api/v1/control" -> {
                    val req = parseBody<ControlRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    if (req.cmd.isNullOrBlank()) return json(400, ApiResult(false, error = "missing_cmd"))
                    val res = host.control(req)
                    json(if (res.ok) 200 else 400, res)
                }
                m == "POST" && path == "/api/v1/sync" -> {
                    val payload = if (body.isBlank()) SyncPayload() else (parseBody<SyncPayload>(body)
                        ?: return json(400, ApiResult(false, error = "invalid_json")))
                    json(200, host.sync(payload))
                }
                m == "GET" && path == "/api/v1/sources" -> json(200, host.listSources())
                m == "POST" && path == "/api/v1/sources/add" -> {
                    val req = parseBody<AddSourceRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    if (req.url.isNullOrBlank()) return json(400, ApiResult(false, error = "missing_url"))
                    json(200, host.addSource(req))
                }
                m == "POST" && path == "/api/v1/sources/select" -> {
                    val req = parseBody<SelectSourceRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    if (req.url.isNullOrBlank()) return json(400, ApiResult(false, error = "missing_url"))
                    json(200, host.selectSource(req.url))
                }
                m == "POST" && path == "/api/v1/sources/remove" -> {
                    val req = parseBody<RemoveSourceRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    if (req.url.isNullOrBlank()) return json(400, ApiResult(false, error = "missing_url"))
                    json(200, host.removeSource(req.url))
                }
                m == "POST" && path == "/api/v1/subtitle" -> {
                    val req = parseBody<PushSubtitleRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
                    @Suppress("SENSELESS_COMPARISON")
                    if (req.content.isNullOrBlank() && req.url.isNullOrBlank()) {
                        return json(400, ApiResult(false, error = "missing_subtitle_payload"))
                    }
                    val res = host.pushSubtitle(req)
                    json(if (res.ok) 200 else 400, res)
                }
                else -> json(404, ApiResult(false, error = "not_found"))
            }
        } catch (e: IllegalArgumentException) {
            json(400, ApiResult(false, error = e.message ?: "bad_request"))
        } catch (e: Throwable) {
            json(500, ApiResult(false, error = e.message?.take(160) ?: "internal_error"))
        }
    }

    private fun handlePair(body: String, ipKey: String): HttpReply {
        val req = parseBody<PairRequest>(body) ?: return json(400, ApiResult(false, error = "invalid_json"))
        @Suppress("SENSELESS_COMPARISON")
        val code = req.code.orEmpty().replace(" ", "").trim()
        @Suppress("SENSELESS_COMPARISON")
        val client = req.clientName.orEmpty().trim()
        val now = clock()
        // 单把锁覆盖窗口清理、限流校验、比对与失败记账，避免并发突发请求绕过 5 次/分限制
        val ok = synchronized(failedLock) {
            while (failedGlobal.isNotEmpty() && now - failedGlobal.first() > 60_000L) failedGlobal.removeFirst()
            val bucket = failedByIp.getOrPut(ipKey) { ArrayDeque() }
            while (bucket.isNotEmpty() && now - bucket.first() > 60_000L) bucket.removeFirst()
            if (bucket.size >= 5 || failedGlobal.size >= 20) {
                return json(429, ApiResult(false, error = "配对码输错次数过多，请 1 分钟后再试"))
            }
            val expected = host.currentPairCode()
            val matched = code.isNotEmpty() && LinkQr.constantTimeEquals(code, expected)
            if (!matched) {
                bucket.addLast(now)
                failedGlobal.addLast(now)
                if (failedByIp.size > 64) {
                    val it = failedByIp.entries.iterator()
                    while (it.hasNext()) {
                        val entry = it.next()
                        if (entry.value.isEmpty() || now - entry.value.last() > 60_000L) it.remove()
                    }
                }
            }
            matched
        }
        if (!ok) {
            return json(403, ApiResult(false, error = "配对码不对"))
        }
        host.onPaired(client)
        val info = host.deviceInfo()
        return json(
            200,
            PairResponse(
                token = host.currentAuthToken(),
                deviceId = info.deviceId,
                name = info.name,
                version = info.version,
                protocolVersion = info.protocolVersion,
            ),
        )
    }

    private fun extractQueryParam(rawUri: String, key: String): String? {
        val qIdx = rawUri.indexOf('?')
        if (qIdx < 0) return null
        val q = rawUri.substring(qIdx + 1)
        for (part in q.split('&')) {
            val eq = part.indexOf('=')
            if (eq > 0 && part.substring(0, eq) == key) {
                val raw = part.substring(eq + 1)
                return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim()
            }
        }
        return null
    }

    private fun extractToken(headers: Map<String, String>): String? {
        val lower = headers.entries.associate { it.key.lowercase() to it.value }
        lower["authorization"]?.trim()?.let { auth ->
            if (auth.startsWith("Bearer ", ignoreCase = true)) {
                return auth.substring(7).trim().takeIf { it.isNotEmpty() }
            }
        }
        return lower[LinkProtocol.HEADER_TOKEN.lowercase()]?.trim()?.takeIf { it.isNotEmpty() }
    }

    private inline fun <reified T> parseBody(raw: String): T? =
        runCatching { gson.fromJson(raw, T::class.java) }.getOrNull()

    private fun json(status: Int, data: Any): HttpReply =
        HttpReply(status, gson.toJson(data))
}
