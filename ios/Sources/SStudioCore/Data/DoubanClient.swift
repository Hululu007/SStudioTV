import Foundation

public enum DoubanError: Error, LocalizedError, Sendable, Equatable {
    case rateLimited
    case httpError(Int)
    case invalidFormat(String)

    public var errorDescription: String? {
        switch self {
        case .rateLimited: return "豆瓣请求太多，歇一会儿"
        case .httpError(let code): return "豆瓣 HTTP \(code)"
        case .invalidFormat(let msg): return msg
        }
    }
}

/// Mobile Douban Rexxar API client matching Android `dev.personal.tv.data.Douban`.
/// Sends mobile iOS User-Agent & Referer headers and enforces a 2-minute cooldown after HTTP 403/429.
public actor DoubanClient {
    public static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
    public static let referer = "https://m.douban.com/"
    private static let apiBase = "https://m.douban.com/rexxar/api/v2"
    private static let cooldownSeconds: TimeInterval = 120

    public typealias FetchHandler = @Sendable (URLRequest) async throws -> (Data, Int)

    private let fetchHandler: FetchHandler
    private let clock: @Sendable () -> Date
    private var blockedUntil: Date = .distantPast

    public init(
        session: URLSession = .shared,
        clock: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.fetchHandler = { req in
            let (data, response) = try await session.data(for: req)
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            return (data, code)
        }
        self.clock = clock
    }

    public init(
        fetchHandler: @escaping FetchHandler,
        clock: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.fetchHandler = fetchHandler
        self.clock = clock
    }

    public func isCoolingDown() -> Bool {
        clock() < blockedUntil
    }

    /// Recent hot titles (`type`: `"tv"` or `"movie"`).
    public func recentHot(type: String, limit: Int = 30) async throws -> [Title] {
        let data = try await get(
            url: "\(Self.apiBase)/subject/recent_hot/\(type)",
            query: ["start": "0", "limit": "\(limit)"]
        )
        return Self.parseItemList(data: data, defaultType: type)
    }

    /// Filtered discovery (`sort`: `"U"` hot / `"T"` comprehensive / `"S"` high score / `"R"` release date).
    public func recommend(
        type: String,
        tags: [String] = [],
        sort: String = "U",
        start: Int = 0,
        count: Int = 20,
        minScore: Float = 0
    ) async throws -> [Title] {
        var q: [String: String] = [
            "start": "\(start)",
            "count": "\(count)",
            "sort": sort,
            "tags": tags.joined(separator: ","),
        ]
        if minScore > 0 {
            q["score_range"] = "\(minScore),10"
        }
        let data = try await get(url: "\(Self.apiBase)/\(type)/recommend", query: q)
        return Self.parseItemList(data: data, defaultType: type, filterMediaTypes: true)
    }

    /// Full-site search supporting both Chinese and original titles.
    public func search(query: String) async throws -> [Title] {
        let data = try await get(
            url: "\(Self.apiBase)/search/movie",
            query: ["q": query, "count": "20"]
        )
        return Self.parseSearch(data: data)
    }

    /// Detailed title metadata (`dtype`: `"tv"` or `"movie"`).
    public func detail(id: String, dtype: String) async throws -> Title {
        let data = try await get(url: "\(Self.apiBase)/\(dtype)/\(id)")
        guard let title = Self.parseDetail(data: data, id: id, fallbackType: dtype) else {
            throw DoubanError.invalidFormat("豆瓣详情格式异常")
        }
        return title
    }

    // MARK: - HTTP + Cooldown

    private func get(url: String, query: [String: String] = [:]) async throws -> Data {
        if clock() < blockedUntil {
            throw DoubanError.rateLimited
        }
        guard var comps = URLComponents(string: url) else {
            throw DoubanError.invalidFormat("无效 URL")
        }
        if !query.isEmpty {
            comps.queryItems = query.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        }
        guard let finalUrl = comps.url else {
            throw DoubanError.invalidFormat("无效请求地址")
        }
        var req = URLRequest(url: finalUrl, timeoutInterval: 15)
        req.httpMethod = "GET"
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(Self.referer, forHTTPHeaderField: "Referer")

        let (data, code) = try await fetchHandler(req)
        if code == 403 || code == 429 {
            blockedUntil = clock().addingTimeInterval(Self.cooldownSeconds)
        }
        guard (200...299).contains(code) else {
            throw DoubanError.httpError(code)
        }
        return data
    }

    // MARK: - JSON Parsing (Static for direct unit testing)

    private static let knownGenres: Set<String> = [
        "剧情", "喜剧", "动作", "爱情", "科幻", "动画", "悬疑", "惊悚", "恐怖", "犯罪", "同性", "音乐", "歌舞", "传记", "历史", "战争",
        "西部", "奇幻", "冒险", "灾难", "武侠", "情色", "纪录片", "短片", "家庭", "儿童", "古装", "运动", "黑色电影", "真人秀", "脱口秀", "戏曲",
    ]

    public static func parseItemList(data: Data, defaultType: String, filterMediaTypes: Bool = false) -> [Title] {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let items = root["items"] as? [[String: Any]] else {
            return []
        }
        return items.compactMap { obj in
            if filterMediaTypes, let t = obj["type"] as? String, t != "tv" && t != "movie" {
                return nil
            }
            return parseItem(obj, defaultType: defaultType)
        }
    }

    public static func parseSearch(data: Data) -> [Title] {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let items = root["items"] as? [[String: Any]] else {
            return []
        }
        return items.compactMap { entry in
            guard let type = entry["target_type"] as? String, (type == "movie" || type == "tv"),
                  let target = entry["target"] as? [String: Any],
                  let id = stringVal(target["id"]),
                  let rawName = stringVal(target["title"]) else {
                return nil
            }
            let name = rawName.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let subtitle = stringVal(target["card_subtitle"]) ?? ""
            let parts = subtitle.components(separatedBy: " / ").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            let genres = (parts.count > 1 ? parts[1].split(separator: " ").map(String.init) : []).filter { knownGenres.contains($0) }
            let rest = genres.isEmpty ? Array(parts.dropFirst(1)) : Array(parts.dropFirst(2))
            let rating = target["rating"] as? [String: Any]
            let count = intVal(rating?["count"]) ?? 0
            let rawScore = floatVal(rating?["value"])
            let score = (rawScore != nil && rawScore! > 0 && count > 0) ? rawScore : nil
            let poster = (stringVal(target["cover_url"]).flatMap { firstMatch(in: $0, pattern: #"/public/(p\d+\.\w+)"#) })
                .map { "https://img3.doubanio.com/view/photo/m_ratio_poster/public/\($0)" }
            let region = (parts.first?.split(separator: " ").prefix(2).map(String.init) ?? []).joined(separator: " ")
            let director = (rest.first?.split(separator: " ").filter { !$0.isEmpty }.prefix(2).map(String.init) ?? []).joined(separator: " / ")
            let cast = rest.count > 1 ? Array(rest[1].split(separator: " ").filter { !$0.isEmpty }.prefix(4).map(String.init)) : []

            return Title(
                id: id,
                name: name,
                year: intVal(stringVal(target["year"]).map { String($0.prefix(4)) }) ?? 0,
                region: region,
                kind: kindOf(type: type, genres: genres, isShow: nil),
                genres: genres,
                score: score,
                poster: poster,
                dtype: type,
                ratingCount: count,
                director: director,
                cast: cast
            )
        }
    }

    public static func parseDetail(data: Data, id: String, fallbackType: String) -> Title? {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return nil
        }
        let type = stringVal(o["type"]) ?? fallbackType
        let genres = (o["genres"] as? [Any])?.compactMap(stringVal) ?? []
        let rating = o["rating"] as? [String: Any]
        let count = intVal(rating?["count"]) ?? 0
        let rawScore = floatVal(rating?["value"])
        let score = (rawScore != nil && rawScore! > 0 && count > 0) ? rawScore : nil
        let total = intVal(o["episodes_count"]) ?? 0
        let info = stringVal(o["episodes_info"]) ?? ""
        let aired = firstMatch(in: info, pattern: #"更新至\s*(\d+)"#).flatMap(Int.init)
        let intro = (stringVal(o["intro"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let titleName = stringVal(o["title"]) ?? ""
        let origTitle = stringVal(o["original_title"])
        let pic = o["pic"] as? [String: Any]
        let poster = stringVal(pic?["large"]) ?? stringVal(pic?["normal"])
        let countries = ((o["countries"] as? [Any])?.compactMap(stringVal).prefix(2) ?? []).joined(separator: " ")
        let directors = ((o["directors"] as? [[String: Any]])?.compactMap { stringVal($0["name"]) }.prefix(2) ?? []).joined(separator: " / ")
        let actors = Array(((o["actors"] as? [[String: Any]])?.compactMap { stringVal($0["name"]) } ?? []).prefix(4))
        let durations = (o["durations"] as? [Any])?.compactMap(stringVal) ?? []
        let minutes = durations.compactMap { firstMatch(in: $0, pattern: #"(\d+)"#).flatMap(Int.init) }.first ?? 0

        let firstLine = intro.split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let oneLiner = String(firstLine.prefix(60))
        let desc = intro.replacingOccurrences(of: #"\s*\n\s*"#, with: " ", options: .regularExpression)

        return Title(
            id: id,
            name: titleName,
            year: intVal(stringVal(o["year"]).map { String($0.prefix(4)) }) ?? 0,
            region: countries,
            kind: kindOf(type: type, genres: genres, isShow: boolVal(o["is_show"])),
            genres: genres,
            score: score,
            oneLiner: oneLiner,
            poster: poster,
            dtype: type,
            origName: (origTitle != nil && origTitle != titleName) ? origTitle! : "",
            ratingCount: count,
            desc: desc,
            director: directors,
            cast: actors,
            totalEps: type == "tv" ? max(total, aired ?? 0) : 1,
            airedEps: type == "tv" ? (aired ?? total) : 1,
            schedule: (aired != nil && total > aired!) ? "更新中" : nil,
            minutes: minutes,
            full: true
        )
    }

    private static func parseItem(_ o: [String: Any], defaultType: String) -> Title? {
        guard let id = stringVal(o["id"]), let name = stringVal(o["title"]) else { return nil }
        let subtitle = stringVal(o["card_subtitle"]) ?? ""
        let parts = subtitle.components(separatedBy: " / ").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        let year = intVal(stringVal(o["year"]).map { String($0.prefix(4)) })
            ?? intVal(parts.first.map { String($0.prefix(4)) }) ?? 0
        let genres = parts.count > 2 ? parts[2].split(separator: " ").filter { !$0.isEmpty }.map(String.init) : []
        let t = stringVal(o["type"]) ?? defaultType
        let rating = o["rating"] as? [String: Any]
        let count = intVal(rating?["count"]) ?? 0
        let rawScore = floatVal(rating?["value"])
        let score = (rawScore != nil && rawScore! > 0 && count > 0) ? rawScore : nil
        let pic = o["pic"] as? [String: Any]
        let poster = stringVal(pic?["large"]) ?? stringVal(pic?["normal"])
        let info = stringVal(o["episodes_info"]) ?? ""
        let aired = firstMatch(in: info, pattern: #"更新至\s*(\d+)"#).flatMap(Int.init)
        let all = firstMatch(in: info, pattern: #"(\d+)集全"#).flatMap(Int.init)
        let region = parts.count > 1 ? parts[1].split(separator: " ").prefix(2).map(String.init).joined(separator: " ") : ""
        let director = parts.count > 3 ? parts[3].split(separator: " ").prefix(2).map(String.init).joined(separator: " / ") : ""
        let cast = parts.count > 4 ? Array(parts[4].split(separator: " ").filter { !$0.isEmpty }.prefix(4).map(String.init)) : []

        return Title(
            id: id,
            name: name,
            year: year,
            region: region,
            kind: kindOf(type: t, genres: genres, isShow: nil),
            genres: genres,
            score: score,
            poster: poster,
            dtype: t,
            ratingCount: count,
            director: director,
            cast: cast,
            totalEps: all ?? aired ?? 1,
            airedEps: aired ?? all ?? 1,
            schedule: aired != nil ? "更新中" : nil
        )
    }

    private static func kindOf(type: String, genres: [String], isShow: Bool?) -> Kind {
        if genres.contains("动画") { return .anime }
        if genres.contains("纪录片") { return .doc }
        if type == "movie" { return .movie }
        if isShow == true || genres.contains("真人秀") || genres.contains("脱口秀") { return .variety }
        return .series
    }

    private static func stringVal(_ any: Any?) -> String? {
        if let s = any as? String { return s.isEmpty ? nil : s }
        if let n = any as? NSNumber { return n.stringValue }
        return nil
    }

    private static func intVal(_ any: Any?) -> Int? {
        if let i = any as? Int { return i }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String { return Int(s) }
        return nil
    }

    private static func floatVal(_ any: Any?) -> Float? {
        if let f = any as? Float { return f }
        if let d = any as? Double { return Float(d) }
        if let n = any as? NSNumber { return n.floatValue }
        if let s = any as? String { return Float(s) }
        return nil
    }

    private static func boolVal(_ any: Any?) -> Bool? {
        if let b = any as? Bool { return b }
        if let n = any as? NSNumber { return n.boolValue }
        return nil
    }

    private static func firstMatch(in text: String, pattern: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let m = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              m.numberOfRanges > 1,
              let r = Range(m.range(at: 1), in: text) else {
            return nil
        }
        return String(text[r])
    }
}
