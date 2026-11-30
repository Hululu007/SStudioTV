import CryptoKit
import Foundation

/// Constants for SStudioTV LAN Link Protocol v1.
public enum LinkProtocol {
    public static let protocolVersion: Int = 1
    /// Android NSD & Apple Bonjour service type.
    public static let mdnsServiceType: String = "_sstudiotv._tcp."
    /// Service type string expected by Apple `NWBrowser` / Info.plist `NSBonjourServices`.
    public static let bonjourServiceType: String = "_sstudiotv._tcp"
    public static let portRange: ClosedRange<Int> = 9981...9991
    public static let defaultPort: Int = 9981
    public static let qrScheme: String = "sstudiotv"
    public static let headerToken: String = "X-SStudio-Token"
}

/// Tombstone operation record for bidirectional `wish` / `hidden` list merging.
public struct SyncOp: Codable, Sendable, Equatable, Hashable {
    public var present: Bool
    public var at: Int64

    public init(present: Bool, at: Int64) {
        self.present = present
        self.at = at
    }
}

public struct DeviceInfo: Codable, Sendable, Equatable {
    public var protocolVersion: Int
    public var deviceId: String
    public var name: String
    public var version: String
    public var mode: String
    /// Optional challenge-response proof: `HMAC-SHA256(token, "\(deviceId):\(nonce)")` lowercase hex.
    public var proof: String?

    public init(
        protocolVersion: Int = LinkProtocol.protocolVersion,
        deviceId: String,
        name: String,
        version: String,
        mode: String,
        proof: String? = nil
    ) {
        self.protocolVersion = protocolVersion
        self.deviceId = deviceId
        self.name = name
        self.version = version
        self.mode = mode
        self.proof = proof
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        protocolVersion = try c.decodeIfPresent(Int.self, forKey: .protocolVersion) ?? LinkProtocol.protocolVersion
        deviceId = try c.decodeIfPresent(String.self, forKey: .deviceId) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        version = try c.decodeIfPresent(String.self, forKey: .version) ?? ""
        mode = try c.decodeIfPresent(String.self, forKey: .mode) ?? "tv"
        proof = try c.decodeIfPresent(String.self, forKey: .proof)
    }
}

public struct PairRequest: Codable, Sendable, Equatable {
    public var code: String
    public var clientName: String

    public init(code: String = "", clientName: String = "") {
        self.code = code
        self.clientName = clientName
    }
}

public struct PairResponse: Codable, Sendable, Equatable {
    public var token: String
    public var deviceId: String
    public var name: String
    public var version: String
    public var protocolVersion: Int

    public init(
        token: String,
        deviceId: String,
        name: String,
        version: String,
        protocolVersion: Int = LinkProtocol.protocolVersion
    ) {
        self.token = token
        self.deviceId = deviceId
        self.name = name
        self.version = version
        self.protocolVersion = protocolVersion
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        token = try c.decodeIfPresent(String.self, forKey: .token) ?? ""
        deviceId = try c.decodeIfPresent(String.self, forKey: .deviceId) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        version = try c.decodeIfPresent(String.self, forKey: .version) ?? ""
        protocolVersion = try c.decodeIfPresent(Int.self, forKey: .protocolVersion) ?? LinkProtocol.protocolVersion
    }
}

public struct VolumeState: Codable, Sendable, Equatable {
    public var level: Int
    public var max: Int
    public var muted: Bool

    public init(level: Int, max: Int, muted: Bool) {
        self.level = level
        self.max = max
        self.muted = muted
    }
}

public struct LineSummary: Codable, Sendable, Equatable, Identifiable {
    public var id: String { key }
    public var key: String
    public var siteName: String
    public var flag: String
    public var direct: Bool
    public var epCount: Int
    public var failed: Bool

    public init(key: String, siteName: String, flag: String, direct: Bool, epCount: Int, failed: Bool) {
        self.key = key
        self.siteName = siteName
        self.flag = flag
        self.direct = direct
        self.epCount = epCount
        self.failed = failed
    }
}

public struct EpSummary: Codable, Sendable, Equatable, Identifiable {
    public var id: Int { index }
    public var index: Int
    public var name: String

    public init(index: Int, name: String) {
        self.index = index
        self.name = name
    }
}

public struct PlaybackState: Codable, Sendable, Equatable {
    public var titleId: String
    public var titleName: String
    public var poster: String?
    public var ep: Int
    public var epName: String?
    public var epText: String
    public var episodeCount: Int
    public var posMs: Int64
    public var durMs: Int64
    public var playing: Bool
    public var speed: Float
    public var phase: String
    public var status: String?
    public var fail: String?
    public var lineKey: String?
    public var lineName: String?
    public var nextName: String?
    public var lines: [LineSummary]
    public var episodes: [EpSummary]

    public init(
        titleId: String,
        titleName: String,
        poster: String? = nil,
        ep: Int,
        epName: String? = nil,
        epText: String,
        episodeCount: Int,
        posMs: Int64,
        durMs: Int64,
        playing: Bool,
        speed: Float,
        phase: String,
        status: String? = nil,
        fail: String? = nil,
        lineKey: String? = nil,
        lineName: String? = nil,
        nextName: String? = nil,
        lines: [LineSummary] = [],
        episodes: [EpSummary] = []
    ) {
        self.titleId = titleId
        self.titleName = titleName
        self.poster = poster
        self.ep = ep
        self.epName = epName
        self.epText = epText
        self.episodeCount = episodeCount
        self.posMs = posMs
        self.durMs = durMs
        self.playing = playing
        self.speed = speed
        self.phase = phase
        self.status = status
        self.fail = fail
        self.lineKey = lineKey
        self.lineName = lineName
        self.nextName = nextName
        self.lines = lines
        self.episodes = episodes
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        titleId = try c.decodeIfPresent(String.self, forKey: .titleId) ?? ""
        titleName = try c.decodeIfPresent(String.self, forKey: .titleName) ?? ""
        poster = try c.decodeIfPresent(String.self, forKey: .poster)
        ep = try c.decodeIfPresent(Int.self, forKey: .ep) ?? 1
        epName = try c.decodeIfPresent(String.self, forKey: .epName)
        epText = try c.decodeIfPresent(String.self, forKey: .epText) ?? ""
        episodeCount = try c.decodeIfPresent(Int.self, forKey: .episodeCount) ?? 1
        posMs = try c.decodeIfPresent(Int64.self, forKey: .posMs) ?? 0
        durMs = try c.decodeIfPresent(Int64.self, forKey: .durMs) ?? 0
        playing = try c.decodeIfPresent(Bool.self, forKey: .playing) ?? false
        speed = try c.decodeIfPresent(Float.self, forKey: .speed) ?? 1.0
        phase = try c.decodeIfPresent(String.self, forKey: .phase) ?? ""
        status = try c.decodeIfPresent(String.self, forKey: .status)
        fail = try c.decodeIfPresent(String.self, forKey: .fail)
        lineKey = try c.decodeIfPresent(String.self, forKey: .lineKey)
        lineName = try c.decodeIfPresent(String.self, forKey: .lineName)
        nextName = try c.decodeIfPresent(String.self, forKey: .nextName)
        lines = try c.decodeIfPresent([LineSummary].self, forKey: .lines) ?? []
        episodes = try c.decodeIfPresent([EpSummary].self, forKey: .episodes) ?? []
    }
}

public struct TvStatus: Codable, Sendable, Equatable {
    public var route: String
    public var volume: VolumeState?
    public var playback: PlaybackState?

    public init(route: String, volume: VolumeState? = nil, playback: PlaybackState? = nil) {
        self.route = route
        self.volume = volume
        self.playback = playback
    }
}

public struct CastRequest: Codable, Sendable, Equatable {
    public var title: Title?
    public var titleId: String
    public var ep: Int
    public var epName: String?
    public var posMs: Int64
    /// `"play"` = direct playback (default); `"detail"` = open detail page.
    public var action: String

    public init(
        title: Title? = nil,
        titleId: String = "",
        ep: Int = 1,
        epName: String? = nil,
        posMs: Int64 = -1,
        action: String = "play"
    ) {
        self.title = title
        self.titleId = titleId
        self.ep = ep
        self.epName = epName
        self.posMs = posMs
        self.action = action
    }
}

public struct ControlRequest: Codable, Sendable, Equatable {
    public var cmd: String
    public var posMs: Int64?
    public var deltaSec: Int?
    public var ep: Int?
    public var epName: String?
    public var lineKey: String?
    public var speed: Float?
    public var query: String?
    public var volume: Int?

    public init(
        cmd: String = "",
        posMs: Int64? = nil,
        deltaSec: Int? = nil,
        ep: Int? = nil,
        epName: String? = nil,
        lineKey: String? = nil,
        speed: Float? = nil,
        query: String? = nil,
        volume: Int? = nil
    ) {
        self.cmd = cmd
        self.posMs = posMs
        self.deltaSec = deltaSec
        self.ep = ep
        self.epName = epName
        self.lineKey = lineKey
        self.speed = speed
        self.query = query
        self.volume = volume
    }
}

/// Lossy decoding helper so a single malformed or null array element does not break sync decoding.
private struct LossyDecodable<Element: Decodable>: Decodable {
    let value: Element?

    init(from decoder: Decoder) {
        value = try? Element(from: decoder)
    }
}

public struct SyncPayload: Codable, Sendable, Equatable {
    public var progress: [Progress]
    public var wish: [String]
    public var wishOps: [String: SyncOp]
    public var hidden: [String]
    public var hiddenOps: [String: SyncOp]
    public var titles: [Title]

    public init(
        progress: [Progress] = [],
        wish: [String] = [],
        wishOps: [String: SyncOp] = [:],
        hidden: [String] = [],
        hiddenOps: [String: SyncOp] = [:],
        titles: [Title] = []
    ) {
        self.progress = progress
        self.wish = wish
        self.wishOps = wishOps
        self.hidden = hidden
        self.hiddenOps = hiddenOps
        self.titles = titles
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        progress = (try? c.decodeIfPresent([LossyDecodable<Progress>].self, forKey: .progress))?.compactMap(\.value) ?? []
        wish = (try? c.decodeIfPresent([LossyDecodable<String>].self, forKey: .wish))?.compactMap(\.value) ?? []
        wishOps = (try? c.decodeIfPresent([String: LossyDecodable<SyncOp>].self, forKey: .wishOps))?.compactMapValues(\.value) ?? [:]
        hidden = (try? c.decodeIfPresent([LossyDecodable<String>].self, forKey: .hidden))?.compactMap(\.value) ?? []
        hiddenOps = (try? c.decodeIfPresent([String: LossyDecodable<SyncOp>].self, forKey: .hiddenOps))?.compactMapValues(\.value) ?? [:]
        titles = (try? c.decodeIfPresent([LossyDecodable<Title>].self, forKey: .titles))?.compactMap(\.value) ?? []
    }
}

public struct SourceEntry: Codable, Sendable, Equatable, Hashable, Identifiable {
    public var id: String { url }
    public var name: String
    public var url: String

    public init(name: String, url: String) {
        self.name = name
        self.url = url
    }
}

public struct SourcesResponse: Codable, Sendable, Equatable {
    public var currentUrl: String?
    public var list: [SourceEntry]
    public var added: [SourceEntry]?

    public init(currentUrl: String? = nil, list: [SourceEntry] = [], added: [SourceEntry]? = nil) {
        self.currentUrl = currentUrl
        self.list = list
        self.added = added
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        currentUrl = try c.decodeIfPresent(String.self, forKey: .currentUrl)
        list = try c.decodeIfPresent([SourceEntry].self, forKey: .list) ?? []
        added = try c.decodeIfPresent([SourceEntry].self, forKey: .added)
    }
}

public struct AddSourceRequest: Codable, Sendable, Equatable {
    public var url: String
    public var name: String?
    public var select: Bool

    public init(url: String = "", name: String? = nil, select: Bool = false) {
        self.url = url
        self.name = name
        self.select = select
    }
}

public struct SelectSourceRequest: Codable, Sendable, Equatable {
    public var url: String

    public init(url: String = "") {
        self.url = url
    }
}

public struct RemoveSourceRequest: Codable, Sendable, Equatable {
    public var url: String

    public init(url: String = "") {
        self.url = url
    }
}

public struct ApiResult: Codable, Sendable, Equatable {
    public var ok: Bool
    public var message: String?
    public var error: String?

    public init(ok: Bool, message: String? = nil, error: String? = nil) {
        self.ok = ok
        self.message = message
        self.error = error
    }
}

public struct PairTarget: Sendable, Equatable {
    public var host: String
    public var port: Int
    public var code: String?
    public var name: String?
    public var deviceId: String?

    public init(
        host: String,
        port: Int,
        code: String? = nil,
        name: String? = nil,
        deviceId: String? = nil
    ) {
        self.host = host
        self.port = port
        self.code = code
        self.name = name
        self.deviceId = deviceId
    }
}

/// QR URI and manual address encoder/decoder matching Android `LinkQr`.
public enum LinkQr {
    private static let queryValueAllowed: CharacterSet = {
        var set = CharacterSet.alphanumerics
        set.insert(charactersIn: "-._~")
        return set
    }()

    public static func buildUri(
        host: String,
        port: Int,
        code: String,
        name: String,
        deviceId: String
    ) -> String {
        func enc(_ s: String) -> String {
            s.addingPercentEncoding(withAllowedCharacters: queryValueAllowed) ?? s
        }
        return "\(LinkProtocol.qrScheme)://pair?host=\(enc(host))&port=\(port)&code=\(enc(code))&name=\(enc(name))&id=\(enc(deviceId))"
    }

    /// Parses:
    /// - `sstudiotv://pair?host=192.168.1.10&port=9981&code=123456&name=...&id=...`
    /// - `http://192.168.1.10:9981`
    /// - `192.168.1.10:9981`
    /// - `192.168.1.10` (default port 9981)
    public static func parseInput(_ raw: String) -> PairTarget? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }

        let schemePrefix = "\(LinkProtocol.qrScheme)://"
        if s.lowercased().hasPrefix(schemePrefix) {
            guard let qIdx = s.firstIndex(of: "?") else { return nil }
            let queryStr = s[s.index(after: qIdx)...]
            var params: [String: String] = [:]
            for part in queryStr.split(separator: "&", omittingEmptySubsequences: false) {
                guard let eq = part.firstIndex(of: "="), eq > part.startIndex else { continue }
                let rawKey = String(part[..<eq])
                let rawVal = String(part[part.index(after: eq)...])
                let key = decodeFormComponent(rawKey)
                let val = decodeFormComponent(rawVal)
                params[key] = val
            }
            let host = (params["host"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let port = params["port"].flatMap { Int($0.trimmingCharacters(in: .whitespacesAndNewlines)) } ?? LinkProtocol.defaultPort
            guard LinkAuth.isSafeHost(host), (1...65535).contains(port) else { return nil }
            return PairTarget(
                host: host,
                port: port,
                code: nonEmptyTrimmed(params["code"]),
                name: nonEmptyTrimmed(params["name"]),
                deviceId: nonEmptyTrimmed(params["id"])
            )
        }

        var stripped = s
        if stripped.hasPrefix("http://") {
            stripped = String(stripped.dropFirst("http://".count))
        } else if stripped.hasPrefix("https://") {
            stripped = String(stripped.dropFirst("https://".count))
        }
        if let slash = stripped.firstIndex(of: "/") {
            stripped = String(stripped[..<slash])
        }
        stripped = stripped.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !stripped.isEmpty else { return nil }

        let host: String
        let port: Int
        if let firstColon = stripped.firstIndex(of: ":"),
           let lastColon = stripped.lastIndex(of: ":"),
           firstColon == lastColon,
           firstColon > stripped.startIndex {
            host = String(stripped[..<firstColon]).trimmingCharacters(in: .whitespacesAndNewlines)
            guard let parsedPort = Int(String(stripped[stripped.index(after: firstColon)...]).trimmingCharacters(in: .whitespacesAndNewlines)) else {
                return nil
            }
            port = parsedPort
        } else {
            host = stripped
            port = LinkProtocol.defaultPort
        }

        guard LinkAuth.isSafeHost(host), (1...65535).contains(port) else { return nil }
        return PairTarget(host: host, port: port)
    }

    public static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        LinkAuth.constantTimeEquals(a, b)
    }

    private static func decodeFormComponent(_ s: String) -> String {
        let withSpaces = s.replacingOccurrences(of: "+", with: " ")
        return withSpaces.removingPercentEncoding ?? withSpaces
    }

    private static func nonEmptyTrimmed(_ s: String?) -> String? {
        guard let trimmed = s?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }
}

/// LAN security and address helpers matching Android `LinkAuth`.
public enum LinkAuth {
    private static let hexDigits: [Character] = Array("0123456789abcdef")

    /// Computes lowercase hex `HMAC-SHA256(key: UTF8(token), message: UTF8("\(deviceId):\(nonce)"))`.
    public static func computeProof(token: String, deviceId: String, nonce: String) -> String {
        let key = SymmetricKey(data: Data(token.utf8))
        let message = Data("\(deviceId):\(nonce)".utf8)
        let mac = HMAC<SHA256>.authenticationCode(for: message, using: key)
        var out = ""
        out.reserveCapacity(64)
        for byte in mac {
            out.append(hexDigits[Int(byte >> 4)])
            out.append(hexDigits[Int(byte & 0x0F)])
        }
        return out
    }

    /// Verifies a peer's HMAC-SHA256 proof in constant time.
    public static func verifyProof(token: String, deviceId: String, nonce: String, proof: String?) -> Bool {
        guard let proof, !proof.isEmpty, !token.isEmpty, !deviceId.isEmpty, !nonce.isEmpty else {
            return false
        }
        let expected = computeProof(token: token, deviceId: deviceId, nonce: nonce)
        return constantTimeEquals(expected, proof.lowercased())
    }

    /// Constant-time UTF-8 string comparison.
    public static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let aBytes = Array(a.utf8)
        let bBytes = Array(b.utf8)
        guard aBytes.count == bBytes.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<aBytes.count {
            diff |= (aBytes[i] ^ bBytes[i])
        }
        return diff == 0
    }

    /// Validates hostnames / IP addresses against URL injection (`@`, `/`, `?`, `#`, whitespace, etc.).
    public static func isSafeHost(_ host: String) -> Bool {
        guard !host.isEmpty, host.count <= 253 else { return false }
        for scalar in host.unicodeScalars {
            let v = scalar.value
            let ok = (v >= 0x61 && v <= 0x7A) || // a-z
                (v >= 0x41 && v <= 0x5A) ||      // A-Z
                (v >= 0x30 && v <= 0x39) ||      // 0-9
                v == 0x2E ||                     // .
                v == 0x2D ||                     // -
                v == 0x3A                        // :
            if !ok { return false }
        }
        return true
    }

    /// Wraps bare IPv6 literals in brackets for URL construction.
    public static func formatHostForUrl(_ host: String) -> String {
        if host.contains(":") && !host.hasPrefix("[") {
            return "[\(host)]"
        }
        return host
    }
}
