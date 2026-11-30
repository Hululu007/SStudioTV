import Foundation
import Testing
@testable import SStudioCore

@Suite("DoubanClient")
struct DoubanClientTests {
    private final class MutableClock: @unchecked Sendable {
        var now: Date
        init(_ now: Date) { self.now = now }
    }

    private final class RequestRecorder: @unchecked Sendable {
        var count = 0
        var lastRequest: URLRequest?
        var statusCode = 200
        var payload = Data(#"{"items":[]}"#.utf8)
    }

    @Test("Mobile UA/Referer headers and 2-minute 403/429 cooldown")
    func headersAndTwoMinuteCooldownOn403And429() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_000))
        let rec = RequestRecorder()
        let client = DoubanClient(
            fetchHandler: { req in
                rec.count += 1
                rec.lastRequest = req
                return (rec.payload, rec.statusCode)
            },
            clock: { clock.now }
        )

        // 1. Trigger 429 -> enters 2-minute cooldown
        rec.statusCode = 429
        await #expect(throws: DoubanError.httpError(429)) {
            _ = try await client.recentHot(type: "tv")
        }
        #expect(rec.lastRequest?.value(forHTTPHeaderField: "Referer") == DoubanClient.referer)
        #expect(rec.lastRequest?.value(forHTTPHeaderField: "User-Agent") == DoubanClient.userAgent)
        let cooling = await client.isCoolingDown()
        #expect(cooling)

        // 2. Subsequent call within 2 minutes fails locally without hitting network
        let countBefore = rec.count
        await #expect(throws: DoubanError.rateLimited) {
            _ = try await client.recentHot(type: "movie")
        }
        #expect(rec.count == countBefore)

        // 3. Advance clock 121s -> recovers
        clock.now = clock.now.addingTimeInterval(121)
        rec.statusCode = 200
        rec.payload = Data("""
        {
          "items": [
            {
              "id": "35202793",
              "title": "漫长的季节",
              "type": "tv",
              "card_subtitle": "2023 / 中国大陆 / 剧情 悬疑 / 辛爽 / 范伟 秦昊",
              "rating": { "value": 9.4, "count": 900000 },
              "episodes_info": "12集全",
              "pic": { "large": "https://img3.doubanio.com/p1.jpg" }
            }
          ]
        }
        """.utf8)
        let list = try await client.recentHot(type: "tv", limit: 10)
        #expect(list.count == 1)
        #expect(list[0].id == "35202793")
        #expect(list[0].name == "漫长的季节")
        #expect(list[0].year == 2023)
        #expect(list[0].totalEps == 12)
        #expect(abs((list[0].score ?? 0) - 9.4) < 0.01)
    }

    @Test("Search and detail JSON parsing")
    func searchAndDetailParsing() throws {
        let searchJson = """
        {
          "items": [
            {
              "target_type": "movie",
              "target": {
                "id": "1292052",
                "title": "肖申克的救赎",
                "year": "1994",
                "card_subtitle": "美国 / 犯罪 剧情 / 弗兰克·德拉邦特 / 蒂姆·罗宾斯 摩根·弗里曼",
                "rating": { "value": 9.7, "count": 3000000 },
                "cover_url": "https://img9.doubanio.com/view/photo/s_ratio_poster/public/p480747492.jpg?sig=abc"
              }
            }
          ]
        }
        """
        let hits = DoubanClient.parseSearch(data: Data(searchJson.utf8))
        #expect(hits.count == 1)
        #expect(hits[0].kind == .movie)
        #expect(hits[0].poster == "https://img3.doubanio.com/view/photo/m_ratio_poster/public/p480747492.jpg")
        #expect(hits[0].genres == ["犯罪", "剧情"])

        let detailJson = """
        {
          "type": "tv",
          "title": "三体",
          "original_title": "Three-Body",
          "year": "2023",
          "countries": ["中国大陆"],
          "genres": ["剧情", "科幻"],
          "rating": { "value": 8.7, "count": 450000 },
          "episodes_count": 30,
          "episodes_info": "更新至 12 集",
          "intro": "2007年，地球基础科学出现了异常的扰动。\\n汪淼受邀加入科学边界。",
          "pic": { "large": "https://img3.doubanio.com/santi.jpg" },
          "directors": [{ "name": "杨磊" }],
          "actors": [{ "name": "张鲁一" }, { "name": "于和伟" }]
        }
        """
        let detail = try #require(DoubanClient.parseDetail(data: Data(detailJson.utf8), id: "26647087", fallbackType: "tv"))
        #expect(detail.full)
        #expect(detail.origName == "Three-Body")
        #expect(detail.totalEps == 30)
        #expect(detail.airedEps == 12)
        #expect(detail.schedule == "更新中")
        #expect(detail.director == "杨磊")
        #expect(detail.cast == ["张鲁一", "于和伟"])
    }
}
