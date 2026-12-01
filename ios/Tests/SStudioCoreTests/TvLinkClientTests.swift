import Foundation
import Testing
@testable import SStudioCore

private final class MockLinkURLProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var handler: ((URLRequest) throws -> (HTTPURLResponse, Data))?

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let handler = Self.handler else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        do {
            let (resp, data) = try handler(request)
            client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
        } catch {
            client?.urlProtocol(self, didFailWithError: error)
        }
    }

    override func stopLoading() {}
}

@Suite("TvLinkClient End-to-End", .serialized)
struct TvLinkClientTests {
    private func makeMockClient() -> TvLinkClient {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [MockLinkURLProtocol.self]
        let session = URLSession(configuration: cfg)
        return TvLinkClient(session: session)
    }

    private func httpResponse(url: URL, status: Int) -> HTTPURLResponse {
        HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json; charset=utf-8"])!
    }

    @Test("Full pair -> HMAC info proof -> status -> cast -> control -> sync -> sources flow")
    func fullCompanionProtocolFlow() async throws {
        let token = "tok_secret_1234567890"
        let deviceId = "tv-01"
        let encoder = JSONEncoder()

        MockLinkURLProtocol.handler = { req in
            let url = req.url!
            let path = url.path
            let auth = req.value(forHTTPHeaderField: "Authorization")

            if path == "/api/v1/info" {
                let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
                let nonce = comps?.queryItems?.first(where: { $0.name == "nonce" })?.value
                let proof = nonce.map { LinkAuth.computeProof(token: token, deviceId: deviceId, nonce: $0) }
                let info = DeviceInfo(protocolVersion: 1, deviceId: deviceId, name: "客厅电视", version: "0.9.16", mode: "tv", proof: proof)
                return (httpResponse(url: url, status: 200), try encoder.encode(info))
            }

            if path == "/api/v1/pair" {
                let reply = PairResponse(token: token, deviceId: deviceId, name: "客厅电视", version: "0.9.16", protocolVersion: 1)
                return (httpResponse(url: url, status: 200), try encoder.encode(reply))
            }

            guard auth == "Bearer \(token)" else {
                let err = ApiResult(ok: false, error: "unauthorized")
                return (httpResponse(url: url, status: 401), try encoder.encode(err))
            }

            switch path {
            case "/api/v1/status":
                let pb = PlaybackState(
                    titleId: "201",
                    titleName: "庆余年",
                    ep: 7,
                    epName: "第7集",
                    epText: "第 7 集",
                    episodeCount: 46,
                    posMs: 65_000,
                    durMs: 2_700_000,
                    playing: true,
                    speed: 1.25,
                    phase: "PLAY",
                    lineKey: "s1|m3u8",
                    lineName: "极速 · m3u8",
                    episodes: [EpSummary(index: 7, name: "第7集")]
                )
                let st = TvStatus(route: "player", volume: VolumeState(level: 10, max: 15, muted: false), playback: pb)
                return (httpResponse(url: url, status: 200), try encoder.encode(st))
            case "/api/v1/cast":
                return (httpResponse(url: url, status: 200), try encoder.encode(ApiResult(ok: true, message: "已发送到电视")))
            case "/api/v1/control":
                return (httpResponse(url: url, status: 200), try encoder.encode(ApiResult(ok: true, message: "快进 15s")))
            case "/api/v1/sync":
                let payload = SyncPayload(wish: ["w1"], wishOps: ["w1": SyncOp(present: true, at: 9000)])
                return (httpResponse(url: url, status: 200), try encoder.encode(payload))
            case "/api/v1/sources":
                let src = SourcesResponse(currentUrl: "https://example.com/a.json", list: [SourceEntry(name: "主源", url: "https://example.com/a.json")])
                return (httpResponse(url: url, status: 200), try encoder.encode(src))
            default:
                return (httpResponse(url: url, status: 404), Data())
            }
        }
        defer { MockLinkURLProtocol.handler = nil }

        let client = makeMockClient()
        let paired = try await client.pairWithInput("sstudiotv://pair?host=192.168.1.25&port=9981&code=482910", clientName: "iPhone 18 Pro")
        #expect(paired.deviceId == deviceId)
        #expect(paired.token == token)

        let info = try await client.fetchInfo(host: "192.168.1.25", port: 9981, nonce: "abc1234567890")
        #expect(LinkAuth.verifyProof(token: token, deviceId: deviceId, nonce: "abc1234567890", proof: info.proof))
        #expect(!LinkAuth.verifyProof(token: "wrong_token", deviceId: deviceId, nonce: "abc1234567890", proof: info.proof))

        let status = try await client.refreshStatus(tv: paired)
        #expect(status.route == "player")
        #expect(status.playback?.titleName == "庆余年")
        #expect(status.playback?.ep == 7)

        let title = Title(id: "201", name: "庆余年", year: 2024, region: "中国大陆", kind: .series, genres: ["古装"], score: 8.0)
        let castMsg = try await client.cast(tv: paired, title: title, ep: 7, epName: "第7集", posMs: 65_000)
        #expect(castMsg == "已发送到电视")

        let ctrlMsg = try await client.control(tv: paired, request: ControlRequest(cmd: "seek_by", deltaSec: 15))
        #expect(ctrlMsg == "快进 15s")

        let synced = try await client.sync(tv: paired, payload: SyncPayload())
        #expect(synced.wish == ["w1"])

        let sources = try await client.listSources(tv: paired)
        #expect(sources.list.count == 1)
    }

    @Test("401 unauthorized maps cleanly to LinkClientError.unauthorized")
    func unauthorizedReturnsExplicitError() async {
        MockLinkURLProtocol.handler = { req in
            let url = req.url!
            let data = Data(#"{"ok":false,"error":"unauthorized"}"#.utf8)
            return (httpResponse(url: url, status: 401), data)
        }
        defer { MockLinkURLProtocol.handler = nil }

        let client = makeMockClient()
        let badTv = PairedTv(deviceId: "tv-01", name: "TV", host: "192.168.1.25", port: 9981, token: "expired")
        do {
            _ = try await client.refreshStatus(tv: badTv)
            Issue.record("Expected unauthorized error")
        } catch let err as TvLinkError {
            #expect(err == .unauthorized)
        } catch {
            Issue.record("Unexpected error type: \(error)")
        }
    }
}
