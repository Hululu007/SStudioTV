import Foundation

/// Title category matching Android `dev.personal.tv.data.Kind` JSON wire names.
public enum Kind: String, Codable, Sendable, CaseIterable, Hashable {
    case series = "SERIES"
    case movie = "MOVIE"
    case variety = "VARIETY"
    case anime = "ANIME"
    case doc = "DOC"

    public var label: String {
        switch self {
        case .series: return "剧集"
        case .movie: return "电影"
        case .variety: return "综艺"
        case .anime: return "动漫"
        case .doc: return "纪录片"
        }
    }
}

/// Unified catalog item matching Android `dev.personal.tv.data.Title` JSON wire format.
public struct Title: Codable, Sendable, Equatable, Hashable, Identifiable {
    public var id: String
    public var name: String
    public var year: Int
    public var region: String
    public var kind: Kind
    public var genres: [String]
    public var score: Float?
    public var oneLiner: String
    public var poster: String?
    public var dtype: String
    public var origName: String
    public var ratingCount: Int
    public var desc: String
    public var director: String
    public var cast: [String]
    public var totalEps: Int
    public var airedEps: Int
    public var schedule: String?
    public var minutes: Int
    public var full: Bool

    public init(
        id: String,
        name: String,
        year: Int = 0,
        region: String = "",
        kind: Kind = .series,
        genres: [String] = [],
        score: Float? = nil,
        oneLiner: String = "",
        poster: String? = nil,
        dtype: String? = nil,
        origName: String = "",
        ratingCount: Int = 0,
        desc: String? = nil,
        director: String = "",
        cast: [String] = [],
        totalEps: Int = 1,
        airedEps: Int? = nil,
        schedule: String? = nil,
        minutes: Int = 0,
        full: Bool = false
    ) {
        self.id = id
        self.name = name
        self.year = year
        self.region = region
        self.kind = kind
        self.genres = genres
        self.score = score
        self.oneLiner = oneLiner
        self.poster = poster
        self.dtype = dtype ?? (kind == .movie ? "movie" : "tv")
        self.origName = origName
        self.ratingCount = ratingCount
        self.desc = desc ?? oneLiner
        self.director = director
        self.cast = cast
        self.totalEps = totalEps
        self.airedEps = airedEps ?? totalEps
        self.schedule = schedule
        self.minutes = minutes
        self.full = full
    }

    public var isEpisodic: Bool { dtype == "tv" }
    public var isVariety: Bool { kind == .variety }
    public var fromSource: Bool { id.hasPrefix("src:") }

    public var scoreText: String? {
        guard let score else { return nil }
        return String(format: "%.1f", score)
    }

    public var isValid: Bool {
        !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public var summary: String {
        var parts: [String] = []
        if year > 0 { parts.append("\(year)") }
        parts.append(kind.label)
        if isEpisodic {
            if totalEps > 1 || airedEps > 1 {
                parts.append(airedEps < totalEps ? "更新至 \(airedEps) 集" : "全 \(totalEps) 集")
            }
        } else if minutes > 0 {
            parts.append("\(minutes) 分钟")
        }
        return parts.joined(separator: " · ")
    }

    public var airing: Bool {
        isEpisodic && (schedule != nil || airedEps < totalEps)
    }

    public var epsText: String {
        if !isEpisodic {
            return minutes > 0 ? "\(minutes) 分钟" : ""
        }
        if totalEps <= 1 && airedEps <= 1 { return "" }
        if airedEps < totalEps { return "更新至 \(airedEps) 集 / 共 \(totalEps) 集" }
        return "全 \(totalEps) 集"
    }

    /// Merge episode progress from another Title snapshot (mirrors `Title.withEpsFrom`).
    public func withEpsFrom(_ other: Title) -> Title {
        if !isEpisodic || (other.totalEps <= 1 && other.airedEps <= 1) { return self }
        let aired = max(airedEps, other.airedEps)
        let ended = other.schedule == nil && other.airedEps >= other.totalEps
        let total = ended ? max(other.totalEps, aired) : max(totalEps, other.totalEps, aired)
        var copy = self
        copy.airedEps = aired
        copy.totalEps = total
        copy.schedule = aired < total ? (schedule ?? other.schedule ?? "更新中") : nil
        return copy
    }
}

/// Minimal cold-resume reference matching Android `dev.personal.tv.data.ResumeRef`.
public struct ResumeRef: Codable, Sendable, Equatable, Hashable {
    public var cfg: String
    public var siteKey: String
    public var siteName: String
    public var flag: String
    public var vodId: String
    public var vodName: String
    public var epName: String
    public var epIdx: Int

    public init(
        cfg: String,
        siteKey: String,
        siteName: String,
        flag: String,
        vodId: String,
        vodName: String,
        epName: String,
        epIdx: Int
    ) {
        self.cfg = cfg
        self.siteKey = siteKey
        self.siteName = siteName
        self.flag = flag
        self.vodId = vodId
        self.vodName = vodName
        self.epName = epName
        self.epIdx = epIdx
    }
}

/// Watch progress record matching Android `dev.personal.tv.data.Progress`.
public struct Progress: Codable, Sendable, Equatable, Hashable {
    public var titleId: String
    public var ep: Int
    public var positionSec: Int
    public var durationSec: Int
    public var lastWatched: Int64
    public var line: String?
    public var pinned: Bool
    public var epName: String?
    public var named: Bool?
    public var nextName: String?
    public var resume: ResumeRef?
    public var hiddenFromContinue: Bool

    public init(
        titleId: String,
        ep: Int,
        positionSec: Int,
        durationSec: Int,
        lastWatched: Int64,
        line: String? = nil,
        pinned: Bool = false,
        epName: String? = nil,
        named: Bool? = nil,
        nextName: String? = nil,
        resume: ResumeRef? = nil,
        hiddenFromContinue: Bool = false
    ) {
        self.titleId = titleId
        self.ep = ep
        self.positionSec = positionSec
        self.durationSec = durationSec
        self.lastWatched = lastWatched
        self.line = line
        self.pinned = pinned
        self.epName = epName
        self.named = named
        self.nextName = nextName
        self.resume = resume
        self.hiddenFromContinue = hiddenFromContinue
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        titleId = try c.decode(String.self, forKey: .titleId)
        ep = try c.decodeIfPresent(Int.self, forKey: .ep) ?? 1
        positionSec = try c.decodeIfPresent(Int.self, forKey: .positionSec) ?? 0
        durationSec = try c.decodeIfPresent(Int.self, forKey: .durationSec) ?? 0
        lastWatched = try c.decodeIfPresent(Int64.self, forKey: .lastWatched) ?? 0
        line = try c.decodeIfPresent(String.self, forKey: .line)
        pinned = try c.decodeIfPresent(Bool.self, forKey: .pinned) ?? false
        epName = try c.decodeIfPresent(String.self, forKey: .epName)
        named = try c.decodeIfPresent(Bool.self, forKey: .named)
        nextName = try c.decodeIfPresent(String.self, forKey: .nextName)
        resume = try c.decodeIfPresent(ResumeRef.self, forKey: .resume)
        hiddenFromContinue = try c.decodeIfPresent(Bool.self, forKey: .hiddenFromContinue) ?? false
    }

    public var fraction: Float {
        guard durationSec > 0 else { return 0 }
        return min(max(Float(positionSec) / Float(durationSec), 0), 1)
    }

    public var finishedEp: Bool {
        durationSec > 0 && positionSec >= durationSec - 60
    }

    public var remainingMin: Int {
        max((durationSec - positionSec) / 60, 1)
    }
}

/// Persistent local store snapshot used for serialization and `LinkSync.merge`.
public struct StoreSnapshot: Codable, Sendable, Equatable {
    public var progress: [String: Progress]
    public var wish: [String]
    public var wishOps: [String: SyncOp]
    public var hidden: [String]
    public var hiddenOps: [String: SyncOp]
    public var titles: [String: Title]

    public init(
        progress: [String: Progress] = [:],
        wish: [String] = [],
        wishOps: [String: SyncOp] = [:],
        hidden: [String] = [],
        hiddenOps: [String: SyncOp] = [:],
        titles: [String: Title] = [:]
    ) {
        self.progress = progress
        self.wish = wish
        self.wishOps = wishOps
        self.hidden = hidden
        self.hiddenOps = hiddenOps
        self.titles = titles
    }
}
