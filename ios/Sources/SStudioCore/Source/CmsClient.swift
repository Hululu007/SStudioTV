import Foundation

// MARK: - VOD Models (matching Android `Vod.kt`)

public struct VodClass: Sendable, Equatable, Hashable, Identifiable {
    public var id: String
    public var name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct Episode: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { "\(name)|\(url)" }
    public var name: String
    public var url: String

    public init(name: String, url: String) {
        self.name = name
        self.url = url
    }
}

public struct PlayFlag: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { name }
    public var name: String
    public var episodes: [Episode]

    public init(name: String, episodes: [Episode]) {
        self.name = name
        self.episodes = episodes
    }

    public var isDirect: Bool {
        guard let first = episodes.first?.url else { return false }
        return CmsClient.isDirectStreamUrl(first)
    }
}

public struct Vod: Sendable, Equatable, Hashable, Identifiable {
    public var id: String
    public var name: String
    public var pic: String
    public var remarks: String
    public var year: String
    public var area: String
    public var typeName: String
    public var director: String
    public var actor: String
    public var content: String
    public var flags: [PlayFlag]
    public var tag: String
    public var ratio: Float?
    public var action: String

    public init(
        id: String,
        name: String,
        pic: String = "",
        remarks: String = "",
        year: String = "",
        area: String = "",
        typeName: String = "",
        director: String = "",
        actor: String = "",
        content: String = "",
        flags: [PlayFlag] = [],
        tag: String = "",
        ratio: Float? = nil,
        action: String = ""
    ) {
        self.id = id
        self.name = name
        self.pic = pic
        self.remarks = remarks
        self.year = year
        self.area = area
        self.typeName = typeName
        self.director = director
        self.actor = actor
        self.content = content
        self.flags = flags
        self.tag = tag
        self.ratio = ratio
        self.action = action
    }

    public var isFolder: Bool { tag == "folder" }

    /// Prefers direct playable stream flags (`.m3u8`, `.mp4`, `.flv`, `.mkv`) when a VOD mixes direct and web-share flags.
    public func directFirst() -> Vod {
        let hasDirect = flags.contains { $0.isDirect }
        let allDirect = flags.allSatisfy { $0.isDirect }
        guard hasDirect && !allDirect else { return self }
        var copy = self
        copy.flags = flags.filter { $0.isDirect }
        return copy
    }
}

public struct VodPage: Sendable, Equatable {
    public var classes: [VodClass]
    public var list: [Vod]
    public var ratio: Float?

    public init(classes: [VodClass] = [], list: [Vod] = [], ratio: Float? = nil) {
        self.classes = classes
        self.list = list
        self.ratio = ratio
    }
}

public struct PlayInfo: Sendable, Equatable {
    public var url: String
    public var headers: [String: String]
    public var parse: Bool
    public var jx: Bool
    public var alternatives: [String]

    public init(
        url: String,
        headers: [String: String] = [:],
        parse: Bool = false,
        jx: Bool = false,
        alternatives: [String] = []
    ) {
        self.url = url
        self.headers = headers
        self.parse = parse
        self.jx = jx
        self.alternatives = alternatives
    }
}

public enum CmsError: Error, LocalizedError, Sendable, Equatable {
    case unsupportedSite(String)
    case invalidUrl(String)
    case httpError(Int)
    case pluginError(String)

    public var errorDescription: String? {
        switch self {
        case .unsupportedSite(let msg): return msg
        case .invalidUrl(let msg): return msg
        case .httpError(let code): return "片源站 HTTP \(code)"
        case .pluginError(let msg): return msg
        }
    }
}

// MARK: - Apple CMS JSON Parser (matching `VodJson`)

public enum VodJson {
    public static func parsePage(_ text: String) -> VodPage {
        guard let o = ConfigDecoder.parseLenientJsonObject(text) else {
            return VodPage()
        }
        let classes = ((o["class"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []).map {
            VodClass(id: str($0["type_id"]), name: str($0["type_name"]))
        }
        let list = ((o["list"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []).map(parseVod)
        return VodPage(classes: classes, list: list, ratio: parseStyle(o))
    }

    public static func parsePlay(_ text: String, fallbackUrl: String) throws -> PlayInfo {
        guard let o = ConfigDecoder.parseLenientJsonObject(text) else {
            return PlayInfo(url: fallbackUrl, headers: [:], parse: true, jx: false)
        }
        var variants: [String] = []
        let urlStr: String
        if let arr = o["url"] as? [Any] {
            let picked: [Any] = arr.count == 1 ? arr : arr.enumerated().compactMap { $0.offset % 2 == 1 ? $0.element : nil }
            var seen = Set<String>()
            for item in picked {
                if let s = item as? String {
                    let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty && seen.insert(trimmed).inserted {
                        variants.append(trimmed)
                    }
                }
            }
            urlStr = variants.first ?? ""
        } else {
            urlStr = str(o["url"]).trimmingCharacters(in: .whitespacesAndNewlines)
        }

        let parseFlag = intVal(o["parse"], default: 0) == 1
        if urlStr.isEmpty && !(parseFlag && fallbackUrl.hasPrefix("http")) {
            let msg = [str(o["msg"]), str(o["message"]), str(o["error"])]
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .first { !$0.isEmpty }
            throw CmsError.pluginError(msg ?? "插件没给播放地址")
        }

        let h1 = mapVal(o["header"])
        let headers = h1.isEmpty ? mapVal(o["headers"]) : h1
        return PlayInfo(
            url: urlStr.isEmpty ? fallbackUrl : urlStr,
            headers: headers,
            parse: parseFlag,
            jx: intVal(o["jx"], default: 0) == 1,
            alternatives: Array(variants.dropFirst())
        )
    }

    private static func parseVod(_ o: [String: Any]) -> Vod {
        let froms = str(o["vod_play_from"]).components(separatedBy: "$$$")
        let urls = str(o["vod_play_url"]).components(separatedBy: "$$$")
        var flags: [PlayFlag] = []
        for (from, list) in zip(froms, urls) {
            let trimmedFrom = from.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedFrom.isEmpty else { continue }
            let eps = parseEpisodeList(list)
            if !eps.isEmpty {
                flags.append(PlayFlag(name: trimmedFrom, episodes: eps))
            }
        }
        let rawContent = str(o["vod_content"])
            .replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return Vod(
            id: str(o["vod_id"]),
            name: str(o["vod_name"]),
            pic: str(o["vod_pic"]),
            remarks: str(o["vod_remarks"]),
            year: str(o["vod_year"]),
            area: str(o["vod_area"]),
            typeName: str(o["type_name"]),
            director: str(o["vod_director"]),
            actor: str(o["vod_actor"]),
            content: rawContent,
            flags: flags,
            tag: str(o["vod_tag"]),
            ratio: parseStyle(o),
            action: str(o["action"])
        )
    }

    static func parseEpisodeList(_ list: String) -> [Episode] {
        var result: [Episode] = []
        let parts = list.components(separatedBy: "#")
        for (idx, raw) in parts.enumerated() {
            let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !s.isEmpty else { continue }
            if let dollar = s.firstIndex(of: "$") {
                let name = String(s[..<dollar])
                let url = String(s[s.index(after: dollar)...])
                result.append(Episode(name: name, url: url))
            } else {
                result.append(Episode(name: "第 \(idx + 1) 集", url: s))
            }
        }
        return result
    }

    private static func parseStyle(_ o: [String: Any]) -> Float? {
        guard let style = o["style"] as? [String: Any],
              let type = style["type"] as? String else { return nil }
        switch type {
        case "rect":
            if let r = floatVal(style["ratio"]), r >= 0.3 && r <= 3.0 {
                return r
            }
            return 0.75
        case "oval":
            return 1.0
        case "list":
            return 1.6
        default:
            return nil
        }
    }

    private static func str(_ any: Any?) -> String {
        if let s = any as? String { return s }
        if let n = any as? NSNumber { return n.stringValue }
        return ""
    }

    private static func intVal(_ any: Any?, default def: Int) -> Int {
        if let i = any as? Int { return i }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String, let i = Int(s) { return i }
        return def
    }

    private static func floatVal(_ any: Any?) -> Float? {
        if let f = any as? Float { return f }
        if let d = any as? Double { return Float(d) }
        if let n = any as? NSNumber { return n.floatValue }
        return nil
    }

    private static func mapVal(_ any: Any?) -> [String: String] {
        guard let d = any as? [String: Any] else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in d {
            if let s = v as? String { out[k] = s }
            else if let n = v as? NSNumber { out[k] = n.stringValue }
        }
        return out
    }
}

// MARK: - Apple CMS XML Parser (matching `CmsXmlSite.parse`)

public enum CmsXmlParser {
    public static func parse(_ xml: String) -> VodPage {
        guard let data = xml.data(using: .utf8) else { return VodPage() }
        let delegate = ParserDelegate()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.parse()
        return VodPage(classes: delegate.classes, list: delegate.list)
    }

    private final class ParserDelegate: NSObject, XMLParserDelegate {
        var classes: [VodClass] = []
        var list: [Vod] = []

        private var inVideo = false
        private var fields: [String: String] = [:]
        private var flags: [PlayFlag] = []
        private var currentTag = ""
        private var currentText = ""
        private var ddFlag = ""
        private var tyId = ""

        func parser(
            _ parser: XMLParser,
            didStartElement elementName: String,
            namespaceURI: String?,
            qualifiedName qName: String?,
            attributes attributeDict: [String: String] = [:]
        ) {
            currentTag = elementName
            currentText = ""
            switch elementName {
            case "video":
                inVideo = true
                fields = [:]
                flags = []
            case "dd":
                ddFlag = attributeDict["flag"] ?? ""
            case "ty":
                tyId = attributeDict["id"] ?? ""
            default:
                break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            currentText += string
        }

        func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
            if let s = String(data: CDATABlock, encoding: .utf8) {
                currentText += s
            }
        }

        func parser(
            _ parser: XMLParser,
            didEndElement elementName: String,
            namespaceURI: String?,
            qualifiedName qName: String?
        ) {
            let text = currentText.trimmingCharacters(in: .whitespacesAndNewlines)
            if elementName == "ty" && !text.isEmpty {
                classes.append(VodClass(id: tyId, name: text))
            } else if elementName == "dd" && inVideo && !text.isEmpty {
                let eps = VodJson.parseEpisodeList(text)
                if !eps.isEmpty {
                    let flagName = ddFlag.trimmingCharacters(in: .whitespacesAndNewlines)
                    flags.append(PlayFlag(name: flagName.isEmpty ? "播放" : flagName, episodes: eps))
                }
            } else if elementName == "video" && inVideo {
                let content = (fields["des"] ?? "")
                    .replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression)
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                list.append(Vod(
                    id: fields["id"] ?? "",
                    name: fields["name"] ?? "",
                    pic: fields["pic"] ?? "",
                    remarks: fields["note"] ?? "",
                    year: fields["year"] ?? "",
                    area: fields["area"] ?? "",
                    typeName: fields["type"] ?? "",
                    director: fields["director"] ?? "",
                    actor: fields["actor"] ?? "",
                    content: content,
                    flags: flags
                ))
                inVideo = false
                fields = [:]
                flags = []
            } else if inVideo && !text.isEmpty && elementName == currentTag {
                fields[elementName] = (fields[elementName] ?? "") + text
            }
            currentText = ""
            currentTag = ""
        }
    }
}

// MARK: - Lightweight B-tier CMS VOD Client

public struct SiteSearchHit: Sendable, Equatable, Identifiable {
    public var id: String { "\(site.key)|\(vod.id)" }
    public var site: SiteCfg
    public var vod: Vod

    public init(site: SiteCfg, vod: Vod) {
        self.site = site
        self.vod = vod
    }
}

public final class CmsClient: Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public static func isDirectStreamUrl(_ url: String) -> Bool {
        url.range(of: #"\.(m3u8|mp4|flv|mkv)(\?|$)"#, options: [.regularExpression, .caseInsensitive]) != nil
    }

    public func home(site: SiteCfg) async throws -> VodPage {
        switch site.kind {
        case .cms:
            let p = VodJson.parsePage(try await call(site: site, query: ["ac": "list"]))
            let detailList = (try? VodJson.parsePage(await call(site: site, query: ["ac": "detail", "pg": "1"])).list) ?? []
            return VodPage(classes: p.classes, list: detailList.isEmpty ? p.list : detailList, ratio: p.ratio)
        case .cmsXml:
            let p = CmsXmlParser.parse(try await call(site: site, query: ["ac": "list"]))
            let detailList = (try? CmsXmlParser.parse(await call(site: site, query: ["ac": "videolist", "pg": "1"])).list) ?? []
            return VodPage(classes: p.classes, list: detailList.isEmpty ? p.list : detailList, ratio: p.ratio)
        default:
            throw CmsError.unsupportedSite("iOS 本地暂只支持 Apple CMS (type 0/1) 站点，JAR/JS 站点请一键投到电视播放")
        }
    }

    public func category(site: SiteCfg, tid: String, page: Int = 1) async throws -> VodPage {
        switch site.kind {
        case .cms:
            return VodJson.parsePage(try await call(site: site, query: ["ac": "detail", "t": tid, "pg": "\(page)"]))
        case .cmsXml:
            return CmsXmlParser.parse(try await call(site: site, query: ["ac": "videolist", "t": tid, "pg": "\(page)"]))
        default:
            throw CmsError.unsupportedSite("不支持的站点类型：\(site.kind.rawValue)")
        }
    }

    public func search(site: SiteCfg, query: String) async throws -> [Vod] {
        switch site.kind {
        case .cms:
            return VodJson.parsePage(try await call(site: site, query: ["ac": "detail", "wd": query]))
                .list.map { $0.directFirst() }
        case .cmsXml:
            return CmsXmlParser.parse(try await call(site: site, query: ["ac": "videolist", "wd": query]))
                .list.map { $0.directFirst() }
        default:
            throw CmsError.unsupportedSite("不支持的站点类型：\(site.kind.rawValue)")
        }
    }

    public func detail(site: SiteCfg, id: String) async throws -> Vod? {
        switch site.kind {
        case .cms:
            return VodJson.parsePage(try await call(site: site, query: ["ac": "detail", "ids": id]))
                .list.first?.directFirst()
        case .cmsXml:
            return CmsXmlParser.parse(try await call(site: site, query: ["ac": "videolist", "ids": id]))
                .list.first?.directFirst()
        default:
            throw CmsError.unsupportedSite("不支持的站点类型：\(site.kind.rawValue)")
        }
    }

    public func play(site: SiteCfg, flag: String, id: String) -> PlayInfo {
        let direct = Self.isDirectStreamUrl(id)
        return PlayInfo(url: id, headers: site.header, parse: !direct, jx: false)
    }

    /// Searches across all searchable B-tier CMS sites (`type 0` / `type 1`) in a `TvConfig` concurrently.
    public func searchAcross(config: TvConfig, query: String, maxSites: Int = 8) async -> [SiteSearchHit] {
        let candidates = config.sites
            .filter { $0.kind.supportedOnIOS && $0.searchable && $0.notVideo == nil }
            .prefix(maxSites)
        guard !candidates.isEmpty else { return [] }

        return await withTaskGroup(of: [SiteSearchHit].self) { group in
            for site in candidates {
                group.addTask {
                    guard let vods = try? await self.search(site: site, query: query) else { return [] }
                    return vods.filter { !$0.flags.isEmpty }.map { SiteSearchHit(site: site, vod: $0) }
                }
            }
            var all: [SiteSearchHit] = []
            for await batch in group {
                all.append(contentsOf: batch)
            }
            return all
        }
    }

    private func call(site: SiteCfg, query: [String: String]) async throws -> String {
        guard var comps = URLComponents(string: site.api) else {
            throw CmsError.invalidUrl("站点地址无效：\(site.api)")
        }
        var items = comps.queryItems ?? []
        for (k, v) in query.sorted(by: { $0.key < $1.key }) {
            items.removeAll { $0.name == k }
            items.append(URLQueryItem(name: k, value: v))
        }
        comps.queryItems = items
        guard let url = comps.url else {
            throw CmsError.invalidUrl("站点请求地址无效")
        }
        let timeout = TimeInterval(min(max(site.timeout, 5), 30))
        var req = URLRequest(url: url, timeoutInterval: timeout)
        req.setValue("okhttp/4.12.0", forHTTPHeaderField: "User-Agent")
        for (k, v) in site.header {
            req.setValue(v, forHTTPHeaderField: k)
        }
        let (data, response) = try await session.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw CmsError.httpError(http.statusCode)
        }
        return String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
    }
}

// MARK: - Live TV Playlist Parser (matching Android `Live.kt`)

public struct Channel: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { name }
    public var name: String
    public var urls: [String]
    public var logo: String?

    public init(name: String, urls: [String], logo: String? = nil) {
        self.name = name
        self.urls = urls
        self.logo = logo
    }
}

public struct ChannelGroup: Sendable, Equatable, Hashable, Identifiable {
    public var id: String { name }
    public var name: String
    public var channels: [Channel]

    public init(name: String, channels: [Channel]) {
        self.name = name
        self.channels = channels
    }
}

/// Parses both TVBox TXT (`分组,#genre#` + `频道,url1#url2`) and M3U (`#EXTM3U` / `#EXTINF`) playlists.
public enum LiveParser {
    public static func parse(_ text: String) -> [ChannelGroup] {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("#EXTM3U") || text.contains("#EXTINF") {
            return parseM3u(text)
        }
        return parseTxt(text)
    }

    public static func load(source: LiveCfg, session: URLSession = .shared) async throws -> [ChannelGroup] {
        guard let url = URL(string: source.url) else {
            throw CmsError.invalidUrl("直播源地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.setValue("okhttp/4.12.0", forHTTPHeaderField: "User-Agent")
        for (k, v) in source.effectiveHeaders {
            req.setValue(v, forHTTPHeaderField: k)
        }
        let (data, response) = try await session.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw CmsError.httpError(http.statusCode)
        }
        let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        return parse(text)
    }

    private static func parseTxt(_ text: String) -> [ChannelGroup] {
        var groupOrder: [String] = []
        var channelOrder: [String: [String]] = [:]
        var channelUrls: [String: [String: [String]]] = [:]
        var currentGroup = "未分组"

        for rawLine in text.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty, !line.hasPrefix("//") else { continue }
            guard let comma = line.firstIndex(of: ",") else { continue }
            let name = String(line[..<comma]).trimmingCharacters(in: .whitespacesAndNewlines)
            let rest = String(line[line.index(after: comma)...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if rest.hasPrefix("#genre#") {
                currentGroup = name
                continue
            }
            let urls = rest.components(separatedBy: "#")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { $0.contains("://") }
            guard !name.isEmpty, !urls.isEmpty else { continue }

            if channelOrder[currentGroup] == nil {
                groupOrder.append(currentGroup)
                channelOrder[currentGroup] = []
                channelUrls[currentGroup] = [:]
            }
            if channelUrls[currentGroup]?[name] == nil {
                channelOrder[currentGroup]?.append(name)
                channelUrls[currentGroup]?[name] = []
            }
            channelUrls[currentGroup]?[name]?.append(contentsOf: urls)
        }

        return groupOrder.compactMap { group in
            let names = channelOrder[group] ?? []
            let channels = names.compactMap { name -> Channel? in
                let deduped = dedup(channelUrls[group]?[name] ?? [])
                return deduped.isEmpty ? nil : Channel(name: name, urls: deduped, logo: nil)
            }
            return channels.isEmpty ? nil : ChannelGroup(name: group, channels: channels)
        }
    }

    private static func parseM3u(_ text: String) -> [ChannelGroup] {
        var groupOrder: [String] = []
        var channelOrder: [String: [String]] = [:]
        var channelData: [String: [String: (urls: [String], logo: String?)]] = [:]

        var pendingName: String?
        var pendingGroup = "未分组"
        var pendingLogo: String?

        for rawLine in text.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("#EXTINF") {
                if let lastComma = line.lastIndex(of: ",") {
                    pendingName = String(line[line.index(after: lastComma)...]).trimmingCharacters(in: .whitespacesAndNewlines)
                } else {
                    pendingName = ""
                }
                let g = matchAttr(in: line, key: "group-title")
                pendingGroup = (g?.isEmpty == false) ? g! : "未分组"
                let l = matchAttr(in: line, key: "tvg-logo")
                pendingLogo = (l?.isEmpty == false) ? l : nil
            } else if line.isEmpty || line.hasPrefix("#") {
                continue
            } else if let name = pendingName, !name.isEmpty {
                if channelOrder[pendingGroup] == nil {
                    groupOrder.append(pendingGroup)
                    channelOrder[pendingGroup] = []
                    channelData[pendingGroup] = [:]
                }
                if channelData[pendingGroup]?[name] == nil {
                    channelOrder[pendingGroup]?.append(name)
                    channelData[pendingGroup]?[name] = (urls: [], logo: pendingLogo)
                }
                channelData[pendingGroup]?[name]?.urls.append(line)
                pendingName = nil
            }
        }

        return groupOrder.compactMap { group in
            let names = channelOrder[group] ?? []
            let channels = names.compactMap { name -> Channel? in
                guard let entry = channelData[group]?[name] else { return nil }
                let deduped = dedup(entry.urls)
                return deduped.isEmpty ? nil : Channel(name: name, urls: deduped, logo: entry.logo)
            }
            return channels.isEmpty ? nil : ChannelGroup(name: group, channels: channels)
        }
    }

    private static func matchAttr(in line: String, key: String) -> String? {
        let pattern = #"\#(key)="([^"]*)""#
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let m = regex.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)),
              let r = Range(m.range(at: 1), in: line) else {
            return nil
        }
        return String(line[r]).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func dedup(_ items: [String]) -> [String] {
        var seen = Set<String>()
        return items.filter { seen.insert($0).inserted }
    }
}
