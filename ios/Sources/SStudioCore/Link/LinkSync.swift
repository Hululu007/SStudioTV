import Foundation

/// Pure bidirectional sync merge engine matching Android `dev.personal.tv.link.LinkSync`.
public enum LinkSync {
    public struct MergeResult: Sendable, Equatable {
        public var progress: [String: Progress]
        public var wish: [String]
        public var wishOps: [String: SyncOp]
        public var hidden: [String]
        public var hiddenOps: [String: SyncOp]
        public var titlesToUpsert: [Title]
        public var progressUpdated: Int
        public var wishAddedOrChanged: Int

        public init(
            progress: [String: Progress],
            wish: [String],
            wishOps: [String: SyncOp],
            hidden: [String],
            hiddenOps: [String: SyncOp],
            titlesToUpsert: [Title],
            progressUpdated: Int,
            wishAddedOrChanged: Int
        ) {
            self.progress = progress
            self.wish = wish
            self.wishOps = wishOps
            self.hidden = hidden
            self.hiddenOps = hiddenOps
            self.titlesToUpsert = titlesToUpsert
            self.progressUpdated = progressUpdated
            self.wishAddedOrChanged = wishAddedOrChanged
        }
    }

    /// Strips device-local line selection and cold-resume references before sending over the wire.
    public static func sanitizeForWire(_ p: Progress) -> Progress {
        var copy = p
        copy.line = nil
        copy.pinned = false
        copy.resume = nil
        return copy
    }

    /// Exports a wire-safe `SyncPayload` from a local `StoreSnapshot`.
    public static func exportPayload(from snapshot: StoreSnapshot) -> SyncPayload {
        let referencedIds = Set(snapshot.progress.keys)
            .union(snapshot.wish)
            .union(snapshot.hidden)
        let titles = referencedIds.compactMap { snapshot.titles[$0] }.filter(\.isValid)
        return SyncPayload(
            progress: snapshot.progress.values.map(sanitizeForWire),
            wish: snapshot.wish,
            wishOps: snapshot.wishOps,
            hidden: snapshot.hidden,
            hiddenOps: snapshot.hiddenOps,
            titles: titles
        )
    }

    /// Deterministic bidirectional merge matching Android `LinkSync.merge`.
    public static func merge(local: StoreSnapshot, remote: SyncPayload) -> MergeResult {
        // 0. Merge Title metadata (never downgrade full == true to full == false)
        var mergedTitles = local.titles
        var toUpsert: [Title] = []
        for t in remote.titles {
            guard t.isValid else { continue }
            let old = mergedTitles[t.id]
            let next: Title
            if let old {
                if old.full && !t.full {
                    var kept = old
                    kept.score = t.score ?? old.score
                    kept.ratingCount = max(t.ratingCount, old.ratingCount)
                    kept.poster = old.poster ?? t.poster
                    next = kept.withEpsFrom(t)
                } else {
                    var updated = t
                    updated.poster = t.poster ?? old.poster
                    next = updated.withEpsFrom(old)
                }
            } else {
                next = t
            }
            if old == nil || next != old {
                mergedTitles[t.id] = next
                toUpsert.append(next)
            }
        }

        // 1. Merge watch progress (newer lastWatched wins; preserve local line/resume iff same episode)
        var mergedProgress = local.progress
        var progressUpdated = 0
        for rp in remote.progress {
            let tid = rp.titleId.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !tid.isEmpty else { continue }
            if let lp = mergedProgress[rp.titleId] {
                if rp.lastWatched > lp.lastWatched {
                    let titleName = mergedTitles[rp.titleId]?.name ?? ""
                    let sameEp = EpisodeMatcher.sameEpisode(prev: lp, startEp: rp.ep, startName: rp.epName, title: titleName)
                    var updated = rp
                    updated.line = sameEp ? lp.line : nil
                    updated.pinned = sameEp ? lp.pinned : false
                    updated.resume = sameEp ? lp.resume : nil
                    mergedProgress[rp.titleId] = updated
                    progressUpdated += 1
                }
            } else {
                mergedProgress[rp.titleId] = sanitizeForWire(rp)
                progressUpdated += 1
            }
        }

        // 2. Merge wish list
        let (mergedWish, rawWishOps) = mergeList(
            localList: local.wish,
            localOps: local.wishOps,
            remoteList: remote.wish,
            remoteOps: remote.wishOps
        )

        // 3. Merge hidden ("not interested") list
        let (mergedHidden, rawHiddenOps) = mergeList(
            localList: local.hidden,
            localOps: local.hiddenOps,
            remoteList: remote.hidden,
            remoteOps: remote.hiddenOps
        )

        // 4. Symmetric wish / hidden mutual exclusion
        var mergedWishOps = rawWishOps
        var mergedHiddenOps = rawHiddenOps

        let finalWish = mergedWish.filter { id in
            let h = mergedHiddenOps[id]
            let w = mergedWishOps[id]
            let hiddenWins: Bool
            if let h, h.present {
                hiddenWins = (w == nil) || (h.at >= w!.at)
            } else {
                hiddenWins = false
            }
            if hiddenWins, let h {
                mergedWishOps[id] = SyncOp(present: false, at: h.at)
            }
            return !hiddenWins
        }

        let finalHidden = mergedHidden.filter { id in
            let h = mergedHiddenOps[id]
            let w = mergedWishOps[id]
            let wishWins: Bool
            if let w, w.present {
                wishWins = (h == nil) || (w.at > h!.at)
            } else {
                wishWins = false
            }
            if wishWins, let w {
                mergedHiddenOps[id] = SyncOp(present: false, at: w.at)
            }
            return !wishWins
        }

        let localWishSet = Set(local.wish)
        let finalWishSet = Set(finalWish)
        let wishChanged = localWishSet.symmetricDifference(finalWishSet).count

        return MergeResult(
            progress: mergedProgress,
            wish: finalWish,
            wishOps: mergedWishOps,
            hidden: finalHidden,
            hiddenOps: mergedHiddenOps,
            titlesToUpsert: toUpsert,
            progressUpdated: progressUpdated,
            wishAddedOrChanged: wishChanged
        )
    }

    private static func mergeList(
        localList: [String],
        localOps: [String: SyncOp],
        remoteList: [String],
        remoteOps: [String: SyncOp]
    ) -> ([String], [String: SyncOp]) {
        var lOps = localOps
        for id in localList where lOps[id] == nil {
            lOps[id] = SyncOp(present: true, at: 1)
        }

        var rOps = remoteOps
        for id in remoteList where rOps[id] == nil {
            rOps[id] = SyncOp(present: true, at: 1)
        }

        var allIds: [String] = []
        var seen = Set<String>()
        func addAll<S: Sequence>(_ seq: S) where S.Element == String {
            for id in seq where seen.insert(id).inserted {
                allIds.append(id)
            }
        }
        addAll(localList)
        addAll(remoteList)
        addAll(lOps.keys)
        addAll(rOps.keys)

        var mergedOps: [String: SyncOp] = [:]
        for id in allIds {
            let lo = lOps[id]
            let ro = rOps[id]
            let chosen: SyncOp
            switch (lo, ro) {
            case (nil, let r?):
                chosen = r
            case (let l?, nil):
                chosen = l
            case (let l?, let r?):
                if r.at > l.at {
                    chosen = r
                } else if l.at > r.at {
                    chosen = l
                } else {
                    chosen = (l.present || r.present) ? SyncOp(present: true, at: l.at) : l
                }
            case (nil, nil):
                continue
            }
            mergedOps[id] = chosen
        }

        var orderIndex: [String: Int] = [:]
        for (i, id) in localList.enumerated() {
            orderIndex[id] = i
        }
        for (i, id) in remoteList.enumerated() where orderIndex[id] == nil {
            orderIndex[id] = localList.count + i
        }

        let presentList = mergedOps
            .filter { $0.value.present }
            .sorted { lhs, rhs in
                if lhs.value.at != rhs.value.at {
                    return lhs.value.at > rhs.value.at
                }
                let lo = orderIndex[lhs.key] ?? Int.max
                let ro = orderIndex[rhs.key] ?? Int.max
                if lo != ro {
                    return lo < ro
                }
                return lhs.key < rhs.key
            }
            .map(\.key)

        return (presentList, mergedOps)
    }
}

/// Episode equivalence matching mirroring Android `ColdResume.sameEpisode` and core `Eps` normalization.
public enum EpisodeMatcher {
    public static func sameEpisode(prev: Progress?, startEp: Int, startName: String?, title: String) -> Bool {
        guard let prev else { return false }
        if let startName {
            if let prevName = prev.epName {
                return sameName(startName, prevName, title: title)
            }
            let n = plainNumber(startName, title: title)
            return !isNamed(prev, title: title) && n != nil && n == prev.ep
        }
        return !isNamed(prev, title: title) && episodeNo(prev, title: title) == startEp
    }

    public static func isNamed(_ p: Progress, title: String) -> Bool {
        if let named = p.named { return named }
        guard let epName = p.epName else { return false }
        return plainNumber(epName, title: title) == nil
    }

    public static func episodeNo(_ p: Progress, title: String) -> Int? {
        if !isNamed(p, title: title) { return p.ep }
        guard let epName = p.epName else { return nil }
        return plainNumber(epName, title: title)
    }

    public static func plainNumber(_ name: String, title: String = "") -> Int? {
        let s = normalize(name, title: title)
        // Exclude variety dated or "第N期" / part-tagged names from plain episode numbers
        if s.contains("期") || s.contains("上") || s.contains("中") || s.contains("下") { return nil }
        if extractDate(s) != nil { return nil }
        let pattern = #"^(?:第\s*)?0*(\d{1,4})(?:\s*[集话話回])?$|^(?:ep?|episode)\s*0*(\d{1,4})$"#
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return nil }
        let range = NSRange(s.startIndex..., in: s)
        guard let match = regex.firstMatch(in: s, range: range) else { return nil }
        for g in 1...2 {
            let r = match.range(at: g)
            if r.location != NSNotFound, let sr = Range(r, in: s) {
                return Int(s[sr])
            }
        }
        return nil
    }

    public static func sameName(_ a: String, _ b: String, title: String = "") -> Bool {
        let na = normalize(a, title: title)
        let nb = normalize(b, title: title)
        if na == nb { return true }
        if let pa = plainNumber(a, title: title), let pb = plainNumber(b, title: title) {
            return pa == pb
        }
        if let da = extractDate(na), let db = extractDate(nb) {
            let sameDay = (da.count == 8 && db.count == 8) ? (da == db) : (da.suffix(4) == db.suffix(4))
            if sameDay && extractPart(na) == extractPart(nb) {
                return true
            }
        }
        return stripNoise(na) == stripNoise(nb)
    }

    private static func normalize(_ name: String, title: String) -> String {
        var s = name.lowercased()
        if !title.isEmpty {
            s = s.replacingOccurrences(of: title.lowercased(), with: " ")
        }
        s = s.replacingOccurrences(of: #"(?<![a-z0-9])(?:\d{3,4}[pi]|4k|hdr|hd|bd|uhd|fhd)(?![a-z])"#, with: " ", options: .regularExpression)
        s = s.replacingOccurrences(of: #"[\s._\-]+"#, with: " ", options: .regularExpression)
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func extractDate(_ s: String) -> String? {
        let pattern = #"(?<!\d)(20\d{2})[-./年\s]?(\d{1,2})[-./月\s]?(\d{1,2})(?!\d)"#
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let m = regex.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)),
              let yR = Range(m.range(at: 1), in: s),
              let mR = Range(m.range(at: 2), in: s),
              let dR = Range(m.range(at: 3), in: s),
              let mo = Int(s[mR]), let day = Int(s[dR]),
              (1...12).contains(mo), (1...31).contains(day) else {
            return nil
        }
        return String(format: "%@%02d%02d", String(s[yR]), mo, day)
    }

    private static func extractPart(_ s: String) -> Int {
        if s.contains("上") { return 1 }
        if s.contains("中") { return 2 }
        if s.contains("下") { return 9 }
        return 0
    }

    private static func stripNoise(_ s: String) -> String {
        s.replacingOccurrences(of: #"[\s_\-·•.,，。:：;；|/\\()（）\[\]【】《》<>「」第集期话話回]"#, with: "", options: .regularExpression)
    }
}
