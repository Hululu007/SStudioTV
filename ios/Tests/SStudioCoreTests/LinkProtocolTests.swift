import Foundation
import Testing
@testable import SStudioCore

@Suite("LinkProtocol & LinkAuth")
struct LinkProtocolTests {
    @Test("QR build and parse round-trip")
    func qrBuildAndParseRoundTrip() throws {
        let uri = LinkQr.buildUri(
            host: "192.168.1.25",
            port: 9981,
            code: "482910",
            name: "客厅电视 (Shield)",
            deviceId: "abc12345"
        )
        let parsed = try #require(LinkQr.parseInput(uri))
        #expect(parsed.host == "192.168.1.25")
        #expect(parsed.port == 9981)
        #expect(parsed.code == "482910")
        #expect(parsed.name == "客厅电视 (Shield)")
        #expect(parsed.deviceId == "abc12345")
    }

    @Test("QR parses Android URLEncoder '+' spaces")
    func qrParsesAndroidJavaUrlEncoderPlusSpaces() throws {
        let androidUri = "sstudiotv://pair?host=192.168.1.25&port=9981&code=482910&name=%E5%AE%A2%E5%8E%85%E7%94%B5%E8%A7%86+%28Shield%29&id=abc12345"
        let parsed = try #require(LinkQr.parseInput(androidUri))
        #expect(parsed.name == "客厅电视 (Shield)")
        #expect(parsed.deviceId == "abc12345")
    }

    @Test("Manual address parsing and URL injection rejection")
    func manualAddressParsingAndInjectionRejection() {
        #expect(LinkQr.parseInput("http://192.168.1.8:9985/") == PairTarget(host: "192.168.1.8", port: 9985))
        #expect(LinkQr.parseInput("10.0.0.2:9981") == PairTarget(host: "10.0.0.2", port: 9981))
        #expect(LinkQr.parseInput("192.168.31.100") == PairTarget(host: "192.168.31.100", port: LinkProtocol.defaultPort))

        #expect(LinkQr.parseInput("") == nil)
        #expect(LinkQr.parseInput("192.168.1.1:99999") == nil)
        #expect(LinkQr.parseInput("192.168.1.1:0") == nil)
        #expect(LinkQr.parseInput("not a valid host") == nil)

        // URL injection rejection
        #expect(LinkQr.parseInput("sstudiotv://pair?host=192.168.1.2@evil.com&port=9981&code=123456") == nil)
        #expect(LinkQr.parseInput("sstudiotv://pair?host=192.168.1.2/evil&port=9981&code=123456") == nil)
        #expect(LinkQr.parseInput("sstudiotv://pair?host=192.168.1.2%23evil&port=9981&code=123456") == nil)
        #expect(LinkQr.parseInput("192.168.1.2@evil.com:9981") == nil)

        #expect(LinkAuth.formatHostForUrl("fe80::1") == "[fe80::1]")
        #expect(LinkAuth.formatHostForUrl("[fe80::1]") == "[fe80::1]")
        #expect(LinkAuth.formatHostForUrl("192.168.1.8") == "192.168.1.8")
    }

    @Test("HMAC-SHA256 proof matches cross-platform reference vector")
    func hmacSha256ProofAndCrossPlatformVector() {
        // Exact vector shared with Android TvLinkTest / docs/link-protocol-v1.md
        let expected = "5ce9582254eb559ada202616929ba88328941d53f4d5af19ab405de3b440d5fc"
        let proof = LinkAuth.computeProof(
            token: "tok_secret_1234567890",
            deviceId: "tv-01",
            nonce: "abc1234567890"
        )
        #expect(proof == expected)
        #expect(LinkAuth.verifyProof(token: "tok_secret_1234567890", deviceId: "tv-01", nonce: "abc1234567890", proof: expected))
        #expect(LinkAuth.verifyProof(token: "tok_secret_1234567890", deviceId: "tv-01", nonce: "abc1234567890", proof: expected.uppercased()))
        #expect(!LinkAuth.verifyProof(token: "wrong_token", deviceId: "tv-01", nonce: "abc1234567890", proof: expected))
        #expect(!LinkAuth.verifyProof(token: "tok_secret_1234567890", deviceId: "tv-02", nonce: "abc1234567890", proof: expected))
        #expect(!LinkAuth.verifyProof(token: "tok_secret_1234567890", deviceId: "tv-01", nonce: "abc1234567890", proof: nil))
        #expect(!LinkAuth.verifyProof(token: "", deviceId: "tv-01", nonce: "abc1234567890", proof: expected))
    }

    @Test("Constant-time string equality")
    func constantTimeEquals() {
        #expect(LinkAuth.constantTimeEquals("abcdef123456", "abcdef123456"))
        #expect(!LinkAuth.constantTimeEquals("abcdef123456", "abcdef123457"))
        #expect(!LinkAuth.constantTimeEquals("short", "longer"))
        #expect(LinkAuth.constantTimeEquals("", ""))
    }

    @Test("Wire JSON matches Android Gson schema")
    func wireJsonCompatibilityWithAndroidGson() throws {
        let json = """
        {
          "route": "player",
          "volume": { "level": 9, "max": 15, "muted": false },
          "playback": {
            "titleId": "35202793",
            "titleName": "漫长的季节",
            "poster": "https://img3.doubanio.com/p1.jpg",
            "ep": 3,
            "epName": "第3集",
            "epText": "第 3 集",
            "episodeCount": 12,
            "posMs": 420000,
            "durMs": 3600000,
            "playing": true,
            "speed": 1.25,
            "phase": "PLAYING",
            "lineKey": "siteA|4K",
            "lineName": "站A · 4K",
            "nextName": "第4集",
            "lines": [
              { "key": "siteA|4K", "siteName": "站A", "flag": "4K", "direct": true, "epCount": 12, "failed": false }
            ],
            "episodes": [
              { "index": 1, "name": "第1集" },
              { "index": 3, "name": "第3集" }
            ]
          }
        }
        """
        let status = try JSONDecoder().decode(TvStatus.self, from: Data(json.utf8))
        #expect(status.route == "player")
        #expect(status.volume?.level == 9)
        #expect(status.playback?.titleName == "漫长的季节")
        #expect(status.playback?.posMs == 420_000)
        #expect(status.playback?.durMs == 3_600_000)
        #expect(status.playback?.lines.count == 1)
        #expect(status.playback?.episodes.count == 2)

        // Verify Title encodes Kind as uppercase Android enum name ("SERIES")
        let title = Title(id: "101", name: "三体", year: 2023, region: "中国大陆", kind: .series, genres: ["科幻"])
        let encoded = try JSONEncoder().encode(title)
        let dict = try #require(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        #expect(dict["kind"] as? String == "SERIES")
        #expect(dict["dtype"] as? String == "tv")
    }
}
