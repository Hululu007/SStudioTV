import Foundation
import Testing
@testable import SStudioCore

@Suite("LinkSync Merge Engine")
struct LinkSyncTests {
    private func sampleTitle(id: String, name: String, full: Bool = false) -> Title {
        Title(
            id: id,
            name: name,
            year: 2024,
            region: "中国大陆",
            kind: .series,
            genres: ["剧情"],
            score: 8.5,
            totalEps: 24,
            airedEps: 24,
            full: full
        )
    }

    @Test("Progress merge: newer wins and protects local line metadata")
    func progressMergeNewerWinsAndProtectsLocalLineMetadata() throws {
        let t1 = sampleTitle(id: "101", name: "三体", full: true)
        let t2 = sampleTitle(id: "102", name: "繁花", full: false)
        let localRef = ResumeRef(cfg: "cfgA", siteKey: "siteA", siteName: "站A", flag: "4K", vodId: "vod1", vodName: "三体", epName: "第3集", epIdx: 3)

        let localSnap = StoreSnapshot(
            progress: [
                // Same episode: remote is newer -> update position, keep local line/pinned/resume
                "101": Progress(titleId: "101", ep: 3, positionSec: 120, durationSec: 2700, lastWatched: 1_000, line: "siteA|4K", pinned: true, epName: "第3集", resume: localRef),
                // Local is newer -> keep local
                "102": Progress(titleId: "102", ep: 5, positionSec: 600, durationSec: 2700, lastWatched: 5_000, line: "siteB|HD", epName: "第5集"),
                // Different episode: remote is newer -> clear local line/pinned/resume
                "104": Progress(titleId: "104", ep: 1, positionSec: 900, durationSec: 2700, lastWatched: 1_000, line: "siteC|HD", pinned: true, epName: "第1集", resume: localRef),
            ],
            wish: ["101"],
            wishOps: ["101": SyncOp(present: true, at: 1_000)],
            hidden: [],
            hiddenOps: [:],
            titles: ["101": t1, "102": t2]
        )

        let remote = SyncPayload(
            progress: [
                Progress(titleId: "101", ep: 3, positionSec: 980, durationSec: 2700, lastWatched: 4_000, line: "cms_phone|m3u8", epName: "第3集"),
                Progress(titleId: "102", ep: 4, positionSec: 200, durationSec: 2700, lastWatched: 2_000, epName: "第4集"),
                Progress(titleId: "103", ep: 2, positionSec: 450, durationSec: 2500, lastWatched: 6_000, line: "cms_phone|m3u8", pinned: true, epName: "第2集"),
                Progress(titleId: "104", ep: 2, positionSec: 100, durationSec: 2700, lastWatched: 5_000, line: "cms_phone|m3u8", epName: "第2集"),
            ],
            titles: [
                sampleTitle(id: "101", name: "三体", full: false),
                sampleTitle(id: "103", name: "漫长的季节"),
            ]
        )

        let merged = LinkSync.merge(local: localSnap, remote: remote)
        #expect(merged.progressUpdated == 3)

        let p101 = try #require(merged.progress["101"])
        #expect(p101.positionSec == 980)
        #expect(p101.lastWatched == 4_000)
        #expect(p101.line == "siteA|4K")
        #expect(p101.pinned == true)
        #expect(p101.resume == localRef)

        let p102 = try #require(merged.progress["102"])
        #expect(p102.ep == 5)
        #expect(p102.positionSec == 600)

        let p103 = try #require(merged.progress["103"])
        #expect(p103.ep == 2)
        #expect(p103.positionSec == 450)
        #expect(p103.line == nil)
        #expect(p103.pinned == false)
        #expect(p103.resume == nil)

        let p104 = try #require(merged.progress["104"])
        #expect(p104.ep == 2)
        #expect(p104.line == nil)
        #expect(p104.pinned == false)
        #expect(p104.resume == nil)

        // 101 was full=true locally and must not be downgraded to full=false
        #expect(merged.titlesToUpsert.contains { $0.id == "103" })
        #expect(!merged.titlesToUpsert.contains { $0.id == "101" && !$0.full })
    }

    @Test("Wish and hidden tombstones converge across two devices")
    func wishAndHiddenTombstoneConvergenceAcrossTwoDevices() {
        let devA = StoreSnapshot(
            progress: [:],
            wish: ["a", "b"],
            wishOps: ["a": SyncOp(present: true, at: 1_000), "b": SyncOp(present: true, at: 2_000)],
            hidden: [],
            hiddenOps: [:],
            titles: [:]
        )
        let devB = StoreSnapshot(
            progress: [:],
            wish: ["c"],
            wishOps: [
                "a": SyncOp(present: false, at: 3_000),
                "c": SyncOp(present: true, at: 4_000),
            ],
            hidden: ["d"],
            hiddenOps: ["d": SyncOp(present: true, at: 5_000)],
            titles: [:]
        )

        let payloadFromB = SyncPayload(
            wish: devB.wish,
            wishOps: devB.wishOps,
            hidden: devB.hidden,
            hiddenOps: devB.hiddenOps
        )
        let mergedOnA = LinkSync.merge(local: devA, remote: payloadFromB)
        #expect(mergedOnA.wish == ["c", "b"])
        #expect(mergedOnA.hidden == ["d"])

        let payloadBackToB = SyncPayload(
            wish: mergedOnA.wish,
            wishOps: mergedOnA.wishOps,
            hidden: mergedOnA.hidden,
            hiddenOps: mergedOnA.hiddenOps
        )
        let mergedOnB = LinkSync.merge(local: devB, remote: payloadBackToB)
        #expect(mergedOnA.wish == mergedOnB.wish)
        #expect(mergedOnA.hidden == mergedOnB.hidden)
    }

    @Test("Legacy baseline at=1 and symmetric wish/hidden mutual exclusion")
    func legacyBaselineAndSymmetricWishHiddenMutualExclusion() throws {
        let rawJson = """
        {
          "titles": [{"id": "999", "name": "残缺片"}],
          "progress": [null],
          "wish": [null, "w1", "legacy_wish"],
          "hidden": ["w1", "tie_item"],
          "wishOps": {
            "w1": {"present": true, "at": 5000},
            "tie_item": {"present": true, "at": 3000}
          },
          "hiddenOps": {
            "w1": {"present": true, "at": 2000},
            "tie_item": {"present": true, "at": 3000}
          }
        }
        """
        let payload = try JSONDecoder().decode(SyncPayload.self, from: Data(rawJson.utf8))
        let local = StoreSnapshot(
            progress: [:],
            wish: ["tie_item"],
            wishOps: ["tie_item": SyncOp(present: true, at: 3_000)],
            hidden: ["w1"],
            hiddenOps: ["w1": SyncOp(present: true, at: 2_000)],
            titles: [:]
        )

        let merged = LinkSync.merge(local: local, remote: payload)
        #expect(merged.titlesToUpsert.isEmpty)
        // w1: wish(5000) > hidden(2000) -> w1 stays in wish, removed from hidden & hiddenOps rewritten
        #expect(merged.wish.contains("w1"))
        #expect(!merged.hidden.contains("w1"))
        #expect(merged.hiddenOps["w1"] == SyncOp(present: false, at: 5_000))

        // tie_item: hidden(3000) >= wish(3000) -> hidden wins symmetrically
        #expect(merged.hidden.contains("tie_item"))
        #expect(!merged.wish.contains("tie_item"))
        #expect(merged.wishOps["tie_item"] == SyncOp(present: false, at: 3_000))

        // legacy_wish without explicit op gets baseline at=1
        #expect(merged.wish.contains("legacy_wish"))
        #expect(merged.wishOps["legacy_wish"] == SyncOp(present: true, at: 1))
    }

    @Test("sanitizeForWire strips device-local fields")
    func sanitizeForWireStripsLocalFields() {
        let ref = ResumeRef(cfg: "c1", siteKey: "s1", siteName: "站1", flag: "4K", vodId: "v1", vodName: "片", epName: "第1集", epIdx: 1)
        let p = Progress(titleId: "1", ep: 1, positionSec: 50, durationSec: 100, lastWatched: 999, line: "s1|4K", pinned: true, resume: ref)
        let wire = LinkSync.sanitizeForWire(p)
        #expect(wire.line == nil)
        #expect(wire.pinned == false)
        #expect(wire.resume == nil)
        #expect(wire.positionSec == 50)
    }
}
