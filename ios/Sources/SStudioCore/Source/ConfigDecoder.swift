import CommonCrypto
import Foundation

public enum SiteKind: String, Sendable, Equatable {
    case cmsXml = "CMS·XML"
    case cms = "CMS"
    case jar = "JAR"
    case js = "JS"
    case other = "?"

    /// B-tier iOS client natively executes Apple CMS JSON & XML sites directly.
    public var supportedOnIOS: Bool {
        self == .cms || self == .cmsXml
    }
}

public struct SiteCfg: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { key }
    public var key: String
    public var name: String
    public var type: Int
    public var api: String
    public var ext: String
    public var jar: String?
    public var searchable: Bool
    public var quickSearch: Bool
    public var timeout: Int
    public var header: [String: String]

    public init(
        key: String,
        name: String,
        type: Int,
        api: String,
        ext: String = "",
        jar: String? = nil,
        searchable: Bool = true,
        quickSearch: Bool = true,
        timeout: Int = 15,
        header: [String: String] = [:]
    ) {
        self.key = key
        self.name = name
        self.type = type
        self.api = api
        self.ext = ext
        self.jar = jar
        self.searchable = searchable
        self.quickSearch = quickSearch
        self.timeout = timeout
        self.header = header
    }

    public var kind: SiteKind {
        if type == 0 { return .cmsXml }
        if type == 1 { return .cms }
        if type == 3 && api.hasPrefix("csp_") { return .jar }
        if type == 3 && api.hasSuffix(".js") { return .js }
        return .other
    }

    public var notVideo: String? {
        let strippedName = name.replacingOccurrences(of: #"[^\p{L}\p{N}]"#, with: "", options: .regularExpression)
        let strippedApi = api.hasPrefix("csp_") ? String(api.dropFirst(4)) : api
        for rule in Self.notVideoRules {
            if rule.words.contains(where: { strippedName.contains($0) }) ||
                rule.apis.contains(where: { strippedApi.hasPrefix($0) }) {
                return rule.label
            }
        }
        return nil
    }

    private static let notVideoRules: [(label: String, words: [String], apis: [String])] = [
        ("直播", ["直播", "电台"], ["Live"]),
        ("音乐", ["音乐", "舞曲", "KTV", "歌曲", "儿歌", "戏曲"], ["Music", "Children"]),
        ("听书", ["听书", "有声", "小说", "漫画"], ["Book"]),
        ("体育", ["体育", "球赛"], ["Sport"]),
        ("课程", ["课堂", "教育", "教学", "学习"], []),
        ("网盘搜索", ["盘搜", "网盘搜", "云盘搜"], ["So"]),
        ("工具", ["配置", "设置", "推送", "我的网盘", "本地"], ["Push", "PanConfig", "FishConfig", "MyPan", "Config", "Local"]),
    ]
}

public struct ParseCfg: Sendable, Equatable {
    public var name: String
    public var type: Int
    public var url: String
    public var header: [String: String]
    public var flags: [String]

    public init(name: String, type: Int, url: String, header: [String: String] = [:], flags: [String] = []) {
        self.name = name
        self.type = type
        self.url = url
        self.header = header
        self.flags = flags
    }

    public func accepts(flag: String) -> Bool {
        url.hasPrefix("http") && (flags.isEmpty || flags.contains(flag))
    }
}

public struct LiveCfg: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { "\(name)|\(url)" }
    public var name: String
    public var url: String
    public var ua: String?
    public var header: [String: String]

    public init(name: String, url: String, ua: String? = nil, header: [String: String] = [:]) {
        self.name = name
        self.url = url
        self.ua = ua
        self.header = header
    }

    public var effectiveHeaders: [String: String] {
        var merged = header
        if let ua, !ua.isEmpty {
            merged["User-Agent"] = ua
        }
        return merged
    }
}

public struct TvConfig: Sendable, Equatable {
    public var url: String
    public var spider: String?
    public var spiderMd5: String?
    public var sites: [SiteCfg]
    public var parses: [ParseCfg]
    public var flags: [String]
    public var ads: [String]
    public var lives: [LiveCfg]

    public init(
        url: String,
        spider: String? = nil,
        spiderMd5: String? = nil,
        sites: [SiteCfg] = [],
        parses: [ParseCfg] = [],
        flags: [String] = [],
        ads: [String] = [],
        lives: [LiveCfg] = []
    ) {
        self.url = url
        self.spider = spider
        self.spiderMd5 = spiderMd5
        self.sites = sites
        self.parses = parses
        self.flags = flags
        self.ads = ads
        self.lives = lives
    }
}

public enum ConfigDecoderError: Error, LocalizedError, Sendable, Equatable {
    case invalidEncryptedConfig
    case invalidJson(String)
    case emptyConfig

    public var errorDescription: String? {
        switch self {
        case .invalidEncryptedConfig: return "加密配置格式无效或解密失败"
        case .invalidJson(let msg): return msg
        case .emptyConfig: return "这个地址里没有站点也没有直播"
        }
    }
}

/// TVBox / 影视仓 config decoder & parser matching Android `ConfigLoader`.
public enum ConfigDecoder {
    /// Decodes plain JSON, `2423`-prefixed AES-CBC-PKCS7 hex, `xxxxxxxx**`-prefixed base64, or pure base64 JSON.
    public static func decode(_ raw: String) throws -> String {
        try decode(raw, depth: 0)
    }

    private static func decode(_ raw: String, depth: Int) throws -> String {
        guard depth < 8 else { throw ConfigDecoderError.invalidEncryptedConfig }
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("\u{FEFF}") {
            s.removeFirst()
            s = s.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if s.hasPrefix("{") || s.hasPrefix("[") {
            return s
        }
        if s.hasPrefix("2423") {
            let decrypted = try aesCbcDecrypt(s)
            return try decode(decrypted, depth: depth + 1)
        }
        if let regex = try? NSRegularExpression(pattern: #"[A-Za-z0-9]{8}\*\*"#),
           let match = regex.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)),
           let range = Range(match.range, in: s) {
            let b64 = String(s[range.upperBound...])
            if let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
               let text = String(data: data, encoding: .utf8) {
                return try decode(text, depth: depth + 1)
            }
        }
        if let data = Data(base64Encoded: s, options: .ignoreUnknownCharacters),
           let text = String(data: data, encoding: .utf8),
           text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("{") {
            return text
        }
        return s
    }

    /// Decrypts `2423`-prefixed AES-128-CBC PKCS7 hex payload matching `ConfigLoader.aesCbc`.
    public static func aesCbcDecrypt(_ hex: String) throws -> String {
        guard let allBytes = hexToBytes(hex),
              let txt = String(bytes: allBytes, encoding: .isoLatin1)?.lowercased() else {
            throw ConfigDecoderError.invalidEncryptedConfig
        }
        guard let kStartRange = txt.range(of: "$#"),
              let kEndRange = txt.range(of: "#$", range: kStartRange.upperBound..<txt.endIndex),
              txt.count >= 13,
              let dStartRange = hex.range(of: "2324"),
              hex.distance(from: dStartRange.upperBound, to: hex.endIndex) >= 26 else {
            throw ConfigDecoderError.invalidEncryptedConfig
        }

        let rawKey = String(txt[kStartRange.upperBound..<kEndRange.lowerBound])
        let rawIv = String(txt.suffix(13))
        let keyBytes = Array(pad16(rawKey).utf8)
        let ivBytes = Array(pad16(rawIv).utf8)

        let dataEnd = hex.index(hex.endIndex, offsetBy: -26)
        let dataHex = String(hex[dStartRange.upperBound..<dataEnd])
        guard let cipherBytes = hexToBytes(dataHex), !cipherBytes.isEmpty else {
            throw ConfigDecoderError.invalidEncryptedConfig
        }

        var outBytes = [UInt8](repeating: 0, count: cipherBytes.count + kCCBlockSizeAES128)
        var outLen: size_t = 0
        let status = CCCrypt(
            CCOperation(kCCDecrypt),
            CCAlgorithm(kCCAlgorithmAES),
            CCOptions(kCCOptionPKCS7Padding),
            keyBytes,
            keyBytes.count,
            ivBytes,
            cipherBytes,
            cipherBytes.count,
            &outBytes,
            outBytes.count,
            &outLen
        )
        guard status == kCCSuccess else {
            throw ConfigDecoderError.invalidEncryptedConfig
        }
        guard let plain = String(bytes: outBytes[0..<outLen], encoding: .utf8) else {
            throw ConfigDecoderError.invalidEncryptedConfig
        }
        return plain
    }

    /// Parses a multi-depot config `{"urls": [{"name": "...", "url": "..."}]}`.
    public static func depots(_ text: String) -> [(name: String, url: String)] {
        guard let obj = parseLenientJsonObject(text),
              let urls = obj["urls"] as? [[String: Any]] else {
            return []
        }
        return urls.compactMap { entry in
            guard let u = stringVal(entry["url"]), !u.isEmpty else { return nil }
            return (name: stringVal(entry["name"]) ?? u, url: u)
        }
    }

    /// Parses decoded TVBox JSON text into `TvConfig`.
    public static func parse(url: String, text: String) throws -> TvConfig {
        guard let o = parseLenientJsonObject(text) else {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("<") {
                throw ConfigDecoderError.invalidJson("这是个网页，不是影视仓 / TVBox 配置地址")
            }
            throw ConfigDecoderError.invalidJson("不是影视仓 / TVBox 配置（解析不了）")
        }

        let (rawSpider, spiderMd5) = splitMd5(stringVal(o["spider"]))
        var usedKeys = Set<String>()
        let rawSites = (o["sites"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []
        let sites: [SiteCfg] = rawSites.enumerated().map { idx, s in
            let rawBase = (stringVal(s["key"]) ?? stringVal(s["name"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let baseKey = rawBase.isEmpty ? "site_\(idx)" : rawBase
            var uniqKey = baseKey
            var seq = 2
            while !usedKeys.insert(uniqKey).inserted {
                uniqKey = "\(baseKey)#\(seq)"
                seq += 1
            }

            let extStr: String
            if let ext = s["ext"], !(ext is NSNull) {
                if let str = ext as? String {
                    extStr = (str.hasPrefix("./") || str.hasPrefix("../")) ? resolve(base: url, path: str) : str
                } else if let n = ext as? NSNumber {
                    extStr = n.stringValue
                } else if JSONSerialization.isValidJSONObject(ext),
                          let data = try? JSONSerialization.data(withJSONObject: ext),
                          let jsonStr = String(data: data, encoding: .utf8) {
                    extStr = jsonStr
                } else {
                    extStr = ""
                }
            } else {
                extStr = ""
            }

            let siteJar = splitMd5(stringVal(s["jar"])).0.map { resolve(base: url, path: $0) }
            return SiteCfg(
                key: uniqKey,
                name: stringVal(s["name"]) ?? "",
                type: intVal(s["type"], default: 0),
                api: stringVal(s["api"]) ?? "",
                ext: extStr,
                jar: siteJar,
                searchable: intVal(s["searchable"], default: 1) != 0,
                quickSearch: intVal(s["quickSearch"], default: 1) != 0,
                timeout: intVal(s["timeout"], default: 15),
                header: mapVal(s["header"])
            )
        }

        let rawParses = (o["parses"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []
        let parses: [ParseCfg] = rawParses.map { p in
            let extObj = p["ext"] as? [String: Any]
            let extHeader = extObj.map { mapVal($0["header"]) } ?? [:]
            let header = extHeader.isEmpty ? mapVal(p["header"]) : extHeader
            let flags = (extObj?["flag"] as? [Any])?.compactMap(stringVal) ?? []
            return ParseCfg(
                name: stringVal(p["name"]) ?? "",
                type: intVal(p["type"], default: 0),
                url: stringVal(p["url"]) ?? "",
                header: header,
                flags: flags
            )
        }

        let flags = (o["flags"] as? [Any])?.compactMap(stringVal) ?? []
        let ads = (o["ads"] as? [Any])?.compactMap(stringVal) ?? []
        let lives = parseLives(base: url, root: o)

        return TvConfig(
            url: url,
            spider: rawSpider.map { resolve(base: url, path: $0) },
            spiderMd5: spiderMd5,
            sites: sites,
            parses: parses,
            flags: flags,
            ads: ads,
            lives: lives
        )
    }

    /// Downloads, decodes, and parses a remote TVBox configuration URL.
    public static func load(url: String, session: URLSession = .shared) async throws -> TvConfig {
        guard let parsedUrl = URL(string: url) else {
            throw ConfigDecoderError.invalidJson("配置地址无效")
        }
        var req = URLRequest(url: parsedUrl, timeoutInterval: 30)
        req.setValue("okhttp/4.12.0", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw ConfigDecoderError.invalidJson("下载配置失败：HTTP \(http.statusCode)")
        }
        guard let raw = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            throw ConfigDecoderError.invalidJson("无法解码配置内容")
        }
        let decoded = try decode(raw)
        return try parse(url: url, text: decoded)
    }

    /// Resolves a relative config path against its base URL, stripping `img+` prefixes.
    public static func resolve(base: String, path: String) -> String {
        let p = path.hasPrefix("img+") ? String(path.dropFirst(4)) : path
        if p.hasPrefix("http://") || p.hasPrefix("https://") {
            return p
        }
        let baseNoQuery = base.split(separator: "?", maxSplits: 1).first.map(String.init) ?? base
        guard let baseUrl = URL(string: baseNoQuery),
              let resolved = URL(string: p, relativeTo: baseUrl)?.absoluteURL else {
            return p
        }
        return resolved.absoluteString
    }

    /// Strips `//` line comments, `/* ... */` block comments, and trailing commas outside string literals.
    public static func stripLenientJson(_ input: String) -> String {
        let chars = Array(input)
        let n = chars.count
        var out: [Character] = []
        out.reserveCapacity(n)
        var i = 0
        var inString = false
        var escaped = false

        while i < n {
            let c = chars[i]
            if inString {
                out.append(c)
                if escaped {
                    escaped = false
                } else if c == "\\" {
                    escaped = true
                } else if c == "\"" {
                    inString = false
                }
                i += 1
                continue
            }

            if c == "\"" {
                inString = true
                out.append(c)
                i += 1
            } else if c == "/" && i + 1 < n && chars[i + 1] == "/" {
                i += 2
                while i < n && chars[i] != "\n" && chars[i] != "\r" {
                    i += 1
                }
            } else if c == "/" && i + 1 < n && chars[i + 1] == "*" {
                i += 2
                while i + 1 < n && !(chars[i] == "*" && chars[i + 1] == "/") {
                    i += 1
                }
                i = min(i + 2, n)
            } else {
                out.append(c)
                i += 1
            }
        }

        // Remove trailing commas before `}` or `]` outside strings
        var clean: [Character] = []
        clean.reserveCapacity(out.count)
        let m = out.count
        var j = 0
        inString = false
        escaped = false
        while j < m {
            let c = out[j]
            if inString {
                clean.append(c)
                if escaped {
                    escaped = false
                } else if c == "\\" {
                    escaped = true
                } else if c == "\"" {
                    inString = false
                }
                j += 1
                continue
            }
            if c == "\"" {
                inString = true
                clean.append(c)
                j += 1
            } else if c == "," {
                var k = j + 1
                while k < m && (out[k] == " " || out[k] == "\t" || out[k] == "\n" || out[k] == "\r") {
                    k += 1
                }
                if k < m && (out[k] == "}" || out[k] == "]") {
                    j += 1
                    continue
                }
                clean.append(c)
                j += 1
            } else {
                clean.append(c)
                j += 1
            }
        }
        return String(clean)
    }

    // MARK: - Private Helpers

    private static func parseLives(base: String, root: [String: Any]) -> [LiveCfg] {
        let rawLives = (root["lives"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []
        var result: [LiveCfg] = []
        for l in rawLives {
            if let url = stringVal(l["url"]), !url.isEmpty {
                let resolved = resolve(base: base, path: url)
                if resolved.hasPrefix("http") {
                    result.append(LiveCfg(
                        name: stringVal(l["name"]) ?? "直播",
                        url: resolved,
                        ua: stringVal(l["ua"]),
                        header: mapVal(l["header"])
                    ))
                }
            } else if let channels = (l["channels"] as? [Any])?.compactMap({ $0 as? [String: Any] }) {
                for ch in channels {
                    guard let urls = ch["urls"] as? [Any],
                          let u = urls.first.flatMap(stringVal), !u.isEmpty else { continue }
                    let real: String
                    if u.hasPrefix("proxy://") {
                        let replaced = "proxy://x?" + String(u.dropFirst("proxy://".count))
                        guard let regex = try? NSRegularExpression(pattern: #"[?&]ext=([^&]+)"#),
                              let m = regex.firstMatch(in: replaced, range: NSRange(replaced.startIndex..., in: replaced)),
                              let r = Range(m.range(at: 1), in: replaced) else { continue }
                        let ext = String(replaced[r])
                        if let decoded = decodeUrlSafeBase64(ext), decoded.hasPrefix("http") {
                            real = decoded
                        } else if ext.hasPrefix("http") {
                            real = ext
                        } else {
                            continue
                        }
                    } else {
                        real = u
                    }
                    let resolved = resolve(base: base, path: real)
                    if resolved.hasPrefix("http") {
                        result.append(LiveCfg(name: stringVal(ch["name"]) ?? "直播", url: resolved))
                    }
                }
            }
        }
        return result
    }

    private static func decodeUrlSafeBase64(_ input: String) -> String? {
        var b64 = input
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = b64.count % 4
        if rem > 0 {
            b64 += String(repeating: "=", count: 4 - rem)
        }
        guard let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func splitMd5(_ s: String?) -> (String?, String?) {
        guard let s, !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return (nil, nil) }
        let parts = s.components(separatedBy: ";md5;")
        let first = parts[0].trimmingCharacters(in: .whitespacesAndNewlines)
        let second = parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespacesAndNewlines) : nil
        return (first.isEmpty ? nil : first, second?.isEmpty == false ? second : nil)
    }

    private static func pad16(_ s: String) -> String {
        String((s + String(repeating: "0", count: 16)).prefix(16))
    }

    private static func hexToBytes(_ hex: String) -> [UInt8]? {
        let chars = Array(hex.utf8)
        guard chars.count >= 2, chars.count % 2 == 0 else { return nil }
        var out = [UInt8]()
        out.reserveCapacity(chars.count / 2)
        func nibble(_ c: UInt8) -> UInt8? {
            switch c {
            case 48...57: return c - 48
            case 65...70: return c - 55
            case 97...102: return c - 87
            default: return nil
            }
        }
        var i = 0
        while i < chars.count {
            guard let hi = nibble(chars[i]), let lo = nibble(chars[i + 1]) else { return nil }
            out.append((hi << 4) | lo)
            i += 2
        }
        return out
    }

    static func parseLenientJsonObject(_ text: String) -> [String: Any]? {
        let cleaned = stripLenientJson(text)
        guard let data = cleaned.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        return obj
    }

    private static func stringVal(_ any: Any?) -> String? {
        if let s = any as? String { return s }
        if let n = any as? NSNumber { return n.stringValue }
        return nil
    }

    private static func intVal(_ any: Any?, default def: Int) -> Int {
        if let i = any as? Int { return i }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String, let i = Int(s) { return i }
        return def
    }

    private static func mapVal(_ any: Any?) -> [String: String] {
        let dict: [String: Any]?
        if let d = any as? [String: Any] {
            dict = d
        } else if let s = any as? String {
            dict = parseLenientJsonObject(s)
        } else {
            dict = nil
        }
        guard let dict else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in dict {
            if let str = v as? String {
                out[k] = str
            } else if let n = v as? NSNumber {
                out[k] = n.stringValue
            }
        }
        return out
    }
}
