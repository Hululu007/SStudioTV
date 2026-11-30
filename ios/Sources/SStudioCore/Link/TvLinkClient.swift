import Foundation
import Network
import Security

public struct PairedTv: Codable, Sendable, Equatable, Hashable, Identifiable {
    public var id: String { deviceId }
    public var deviceId: String
    public var name: String
    public var host: String
    public var port: Int
    public var token: String
    public var lastConnectedAt: Int64

    public init(
        deviceId: String,
        name: String,
        host: String,
        port: Int,
        token: String,
        lastConnectedAt: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    ) {
        self.deviceId = deviceId
        self.name = name
        self.host = host
        self.port = port
        self.token = token
        self.lastConnectedAt = lastConnectedAt
    }

    public var baseUrl: String {
        "http://\(LinkAuth.formatHostForUrl(host)):\(port)"
    }
}

public struct DiscoveredTv: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { deviceId ?? "\(host):\(port)" }
    public var serviceName: String
    public var deviceId: String?
    public var name: String
    public var host: String
    public var port: Int
    public var version: String

    public init(
        serviceName: String,
        deviceId: String?,
        name: String,
        host: String,
        port: Int,
        version: String = ""
    ) {
        self.serviceName = serviceName
        self.deviceId = deviceId
        self.name = name
        self.host = host
        self.port = port
        self.version = version
    }
}

public struct SyncSummary: Sendable, Equatable {
    public var progressUpdated: Int
    public var wishChanged: Int

    public init(progressUpdated: Int, wishChanged: Int) {
        self.progressUpdated = progressUpdated
        self.wishChanged = wishChanged
    }
}

public enum TvLinkError: Error, LocalizedError, Sendable, Equatable {
    case invalidAddress(String)
    case missingPairCode
    case unauthorized
    case httpError(Int, String)
    case invalidResponse(String)
    case apiRejected(String)

    public var errorDescription: String? {
        switch self {
        case .invalidAddress(let msg): return msg
        case .missingPairCode: return "请输入 6 位配对码"
        case .unauthorized: return "配对已失效，请重新配对电视"
        case .httpError(let code, let msg): return msg.isEmpty ? "HTTP \(code)" : msg
        case .invalidResponse(let msg): return msg
        case .apiRejected(let msg): return msg
        }
    }
}

/// Async/await HTTP client for SStudioTV LAN Link Protocol v1.
public final class TvLinkClient: Sendable {
    private let session: URLSession
    private let encoder: JSONEncoder
    private let decoder: JSONDecoder

    public init(session: URLSession = .shared) {
        self.session = session
        self.encoder = JSONEncoder()
        self.decoder = JSONDecoder()
    }

    public static func randomNonce(byteCount: Int = 16) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        let status = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        if status != errSecSuccess {
            for i in 0..<byteCount {
                bytes[i] = UInt8.random(in: 0...255)
            }
        }
        let hex: [Character] = Array("0123456789abcdef")
        var out = ""
        out.reserveCapacity(byteCount * 2)
        for b in bytes {
            out.append(hex[Int(b >> 4)])
            out.append(hex[Int(b & 0x0F)])
        }
        return out
    }

    public func fetchInfo(host: String, port: Int, nonce: String? = nil) async throws -> DeviceInfo {
        guard LinkAuth.isSafeHost(host), (1...65535).contains(port) else {
            throw TvLinkError.invalidAddress("电视地址格式不对")
        }
        var urlString = "http://\(LinkAuth.formatHostForUrl(host)):\(port)/api/v1/info"
        if let nonce, !nonce.isEmpty {
            let encoded = nonce.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? nonce
            urlString += "?nonce=\(encoded)"
        }
        guard let url = URL(string: urlString) else {
            throw TvLinkError.invalidAddress("电视地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 8)
        req.httpMethod = "GET"
        return try await execute(req, decode: DeviceInfo.self)
    }

    /// Verifies that a newly discovered `(host, port)` holds the same auth token as a known `PairedTv`
    /// via HMAC-SHA256 challenge-response before ever sending the Bearer token to the new address.
    public func verifyHostOwnership(for paired: PairedTv, host: String, port: Int) async -> DeviceInfo? {
        let nonce = Self.randomNonce()
        guard let info = try? await fetchInfo(host: host, port: port, nonce: nonce) else {
            return nil
        }
        guard info.deviceId == paired.deviceId,
              LinkAuth.verifyProof(token: paired.token, deviceId: paired.deviceId, nonce: nonce, proof: info.proof) else {
            return nil
        }
        return info
    }

    public func pair(
        host: String,
        port: Int,
        code: String,
        clientName: String = "iPhone"
    ) async throws -> PairedTv {
        guard LinkAuth.isSafeHost(host), (1...65535).contains(port) else {
            throw TvLinkError.invalidAddress("电视地址格式不对")
        }
        let cleanCode = code.replacingOccurrences(of: " ", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanCode.isEmpty else {
            throw TvLinkError.missingPairCode
        }
        guard let url = URL(string: "http://\(LinkAuth.formatHostForUrl(host)):\(port)/api/v1/pair") else {
            throw TvLinkError.invalidAddress("电视地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 8)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(PairRequest(code: cleanCode, clientName: clientName))

        let resp = try await execute(req, decode: PairResponse.self)
        guard !resp.deviceId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !resp.token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw TvLinkError.invalidResponse("配对响应缺少设备标识或令牌")
        }
        let name = resp.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return PairedTv(
            deviceId: resp.deviceId,
            name: name.isEmpty ? "SStudioTV" : name,
            host: host,
            port: port,
            token: resp.token
        )
    }

    public func pairWithInput(
        _ rawAddressOrQr: String,
        codeOverride: String? = nil,
        clientName: String = "iPhone"
    ) async throws -> PairedTv {
        guard let target = LinkQr.parseInput(rawAddressOrQr) else {
            throw TvLinkError.invalidAddress("地址格式不对，请输入如 192.168.1.10:9981 或粘贴配对链接")
        }
        let trimmedOverride = codeOverride?.trimmingCharacters(in: .whitespacesAndNewlines)
        let code = (trimmedOverride?.isEmpty == false ? trimmedOverride : nil) ?? target.code
        guard let code, !code.isEmpty else {
            throw TvLinkError.missingPairCode
        }
        return try await pair(host: target.host, port: target.port, code: code, clientName: clientName)
    }

    public func refreshStatus(tv: PairedTv) async throws -> TvStatus {
        try await authedGet(tv: tv, path: "/api/v1/status", decode: TvStatus.self)
    }

    public func cast(
        tv: PairedTv,
        title: Title,
        ep: Int = 1,
        epName: String? = nil,
        posMs: Int64 = -1,
        action: String = "play"
    ) async throws -> String {
        let body = CastRequest(
            title: title,
            titleId: title.id,
            ep: max(ep, 1),
            epName: epName,
            posMs: posMs,
            action: action
        )
        let res = try await authedPost(tv: tv, path: "/api/v1/cast", payload: body, timeout: 10, decode: ApiResult.self)
        guard res.ok else {
            throw TvLinkError.apiRejected(res.error ?? "投屏失败")
        }
        return res.message ?? "已投到 \(tv.name)"
    }

    public func control(tv: PairedTv, request: ControlRequest) async throws -> String {
        let timeout: TimeInterval = request.cmd == "search" ? 45 : 10
        let res = try await authedPost(tv: tv, path: "/api/v1/control", payload: request, timeout: timeout, decode: ApiResult.self)
        guard res.ok else {
            throw TvLinkError.apiRejected(res.error ?? "操作失败")
        }
        return res.message ?? ""
    }

    public func sync(tv: PairedTv, payload: SyncPayload) async throws -> SyncPayload {
        try await authedPost(tv: tv, path: "/api/v1/sync", payload: payload, timeout: 45, decode: SyncPayload.self)
    }

    public func listSources(tv: PairedTv) async throws -> SourcesResponse {
        try await authedGet(tv: tv, path: "/api/v1/sources", decode: SourcesResponse.self)
    }

    public func addSource(
        tv: PairedTv,
        url: String,
        name: String? = nil,
        select: Bool = false
    ) async throws -> SourcesResponse {
        let trimmedName = name?.trimmingCharacters(in: .whitespacesAndNewlines)
        let body = AddSourceRequest(
            url: url.trimmingCharacters(in: .whitespacesAndNewlines),
            name: trimmedName?.isEmpty == false ? trimmedName : nil,
            select: select
        )
        return try await authedPost(tv: tv, path: "/api/v1/sources/add", payload: body, timeout: 45, decode: SourcesResponse.self)
    }

    public func selectSource(tv: PairedTv, url: String) async throws -> SourcesResponse {
        try await authedPost(tv: tv, path: "/api/v1/sources/select", payload: SelectSourceRequest(url: url), timeout: 10, decode: SourcesResponse.self)
    }

    public func removeSource(tv: PairedTv, url: String) async throws -> SourcesResponse {
        try await authedPost(tv: tv, path: "/api/v1/sources/remove", payload: RemoveSourceRequest(url: url), timeout: 10, decode: SourcesResponse.self)
    }

    // MARK: - Private HTTP Helpers

    private func authedGet<T: Decodable>(tv: PairedTv, path: String, decode type: T.Type) async throws -> T {
        guard let url = URL(string: tv.baseUrl + path) else {
            throw TvLinkError.invalidAddress("电视地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 8)
        req.httpMethod = "GET"
        req.setValue("Bearer \(tv.token)", forHTTPHeaderField: "Authorization")
        return try await execute(req, decode: type)
    }

    private func authedPost<Body: Encodable, T: Decodable>(
        tv: PairedTv,
        path: String,
        payload: Body,
        timeout: TimeInterval,
        decode type: T.Type
    ) async throws -> T {
        guard let url = URL(string: tv.baseUrl + path) else {
            throw TvLinkError.invalidAddress("电视地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: timeout)
        req.httpMethod = "POST"
        req.setValue("Bearer \(tv.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(payload)
        return try await execute(req, decode: type)
    }

    private func execute<T: Decodable>(_ request: URLRequest, decode type: T.Type) async throws -> T {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw TvLinkError.invalidResponse("无有效 HTTP 响应")
        }
        if http.statusCode == 401 {
            throw TvLinkError.unauthorized
        }
        guard (200...299).contains(http.statusCode) else {
            let apiErr = (try? decoder.decode(ApiResult.self, from: data))?.error
            throw TvLinkError.httpError(http.statusCode, apiErr ?? "HTTP \(http.statusCode)")
        }
        do {
            return try decoder.decode(type, from: data)
        } catch {
            throw TvLinkError.invalidResponse("响应解析失败：\(error.localizedDescription)")
        }
    }
}

/// Bonjour (`_sstudiotv._tcp.`) LAN discovery actor using Apple `Network.NWBrowser`.
/// Resolves discovered services and verifies HMAC-SHA256 ownership before reporting address updates for paired TVs.
public actor TvDiscoveryManager {
    public struct DiscoveryEvent: Sendable, Equatable {
        public var discovered: [DiscoveredTv]
        public var verifiedUpdates: [PairedTv]
    }

    private let client: TvLinkClient
    private let queue = DispatchQueue(label: "dev.personal.tv.bonjour", qos: .userInitiated)
    private var browser: NWBrowser?
    private var discoveredByKey: [String: DiscoveredTv] = [:]
    private var pairedSnapshot: [PairedTv] = []
    private var onUpdate: (@Sendable (DiscoveryEvent) -> Void)?

    public init(client: TvLinkClient = TvLinkClient()) {
        self.client = client
    }

    public func updatePairedTvs(_ paired: [PairedTv]) {
        self.pairedSnapshot = paired
    }

    public func start(
        pairedTvs: [PairedTv],
        onUpdate: @escaping @Sendable (DiscoveryEvent) -> Void
    ) {
        stop()
        self.pairedSnapshot = pairedTvs
        self.onUpdate = onUpdate

        let params = NWParameters.tcp
        params.includePeerToPeer = true
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(
            type: LinkProtocol.bonjourServiceType,
            domain: nil
        )
        let newBrowser = NWBrowser(for: descriptor, using: params)
        newBrowser.browseResultsChangedHandler = { [weak self] results, _ in
            guard let self else { return }
            Task {
                await self.handleBrowseResults(results)
            }
        }
        newBrowser.start(queue: queue)
        self.browser = newBrowser
    }

    public func stop() {
        browser?.cancel()
        browser = nil
        discoveredByKey.removeAll()
        onUpdate = nil
    }

    private func handleBrowseResults(_ results: Set<NWBrowser.Result>) async {
        var activeServices = Set<String>()
        for result in results {
            guard case .service(let name, _, _, _) = result.endpoint else { continue }
            activeServices.insert(name)
            var txtId: String?
            var txtName: String?
            var txtVer: String?
            if case .bonjour(let txt) = result.metadata {
                txtId = txt["id"]
                txtName = txt["name"]
                txtVer = txt["ver"]
            }
            guard let (host, port) = await resolveEndpoint(result.endpoint) else { continue }
            guard LinkAuth.isSafeHost(host), (1...65535).contains(port) else { continue }

            let existingPaired = txtId.flatMap { id in pairedSnapshot.first { $0.deviceId == id } }
            let nonce = existingPaired != nil ? TvLinkClient.randomNonce() : nil
            let probed = try? await client.fetchInfo(host: host, port: port, nonce: nonce)

            let devId = (probed?.deviceId.isEmpty == false ? probed?.deviceId : nil) ?? txtId
            let displayName = (probed?.name.isEmpty == false ? probed?.name : nil) ?? txtName ?? name
            let ver = probed?.version ?? txtVer ?? ""

            let matchedPaired = existingPaired ?? devId.flatMap { id in pairedSnapshot.first { $0.deviceId == id } }
            var verifiedUpdate: PairedTv?
            if let matchedPaired, let devId {
                let verified: Bool
                if matchedPaired.host == host && matchedPaired.port == port {
                    verified = (probed != nil)
                } else if let nonce, let probed {
                    verified = LinkAuth.verifyProof(token: matchedPaired.token, deviceId: devId, nonce: nonce, proof: probed.proof)
                } else {
                    verified = (await client.verifyHostOwnership(for: matchedPaired, host: host, port: port)) != nil
                }
                if verified && (matchedPaired.host != host || matchedPaired.port != port || matchedPaired.name != displayName) {
                    var updated = matchedPaired
                    updated.host = host
                    updated.port = port
                    updated.name = displayName
                    verifiedUpdate = updated
                }
            }

            let tv = DiscoveredTv(
                serviceName: name,
                deviceId: devId,
                name: displayName,
                host: host,
                port: port,
                version: ver
            )
            discoveredByKey[name] = tv
            if let verifiedUpdate {
                if let idx = pairedSnapshot.firstIndex(where: { $0.deviceId == verifiedUpdate.deviceId }) {
                    pairedSnapshot[idx] = verifiedUpdate
                }
                onUpdate?(DiscoveryEvent(discovered: sortedDiscovered(), verifiedUpdates: [verifiedUpdate]))
            } else {
                onUpdate?(DiscoveryEvent(discovered: sortedDiscovered(), verifiedUpdates: []))
            }
        }

        // Prune vanished services
        let removedKeys = discoveredByKey.keys.filter { !activeServices.contains($0) }
        if !removedKeys.isEmpty {
            for k in removedKeys { discoveredByKey.removeValue(forKey: k) }
            onUpdate?(DiscoveryEvent(discovered: sortedDiscovered(), verifiedUpdates: []))
        }
    }

    private func sortedDiscovered() -> [DiscoveredTv] {
        discoveredByKey.values.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private final class EndpointResolver: @unchecked Sendable {
        private let lock = NSLock()
        private var finished = false
        private let conn: NWConnection
        private let continuation: CheckedContinuation<(String, Int)?, Never>

        init(conn: NWConnection, continuation: CheckedContinuation<(String, Int)?, Never>) {
            self.conn = conn
            self.continuation = continuation
        }

        func finish(_ value: (String, Int)?) {
            lock.lock()
            let shouldResume = !finished
            finished = true
            lock.unlock()
            if shouldResume {
                conn.stateUpdateHandler = nil
                conn.cancel()
                continuation.resume(returning: value)
            }
        }
    }

    private func resolveEndpoint(_ endpoint: NWEndpoint) async -> (String, Int)? {
        await withCheckedContinuation { continuation in
            let conn = NWConnection(to: endpoint, using: .tcp)
            let resolver = EndpointResolver(conn: conn, continuation: continuation)

            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if let remote = conn.currentPath?.remoteEndpoint,
                       case .hostPort(let nwHost, let nwPort) = remote {
                        let rawHost: String
                        switch nwHost {
                        case .ipv4(let v4):
                            rawHost = v4.debugDescription
                        case .ipv6(let v6):
                            rawHost = v6.debugDescription.components(separatedBy: "%").first ?? ""
                        case .name(let hostname, _):
                            rawHost = hostname
                        @unknown default:
                            rawHost = ""
                        }
                        if !rawHost.isEmpty {
                            resolver.finish((rawHost, Int(nwPort.rawValue)))
                            return
                        }
                    }
                    resolver.finish(nil)
                case .failed, .cancelled:
                    resolver.finish(nil)
                default:
                    break
                }
            }
            conn.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 3.0) {
                resolver.finish(nil)
            }
        }
    }
}
