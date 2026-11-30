import CommonCrypto
import Foundation
import Testing
@testable import SStudioCore

@Suite("TVBox ConfigDecoder")
struct ConfigDecoderTests {
    private func encryptTvBoxAesHex(plain: String, keyWord: String, ivTail13: String) -> String {
        precondition(ivTail13.count == 13)
        let key = String((keyWord.lowercased() + String(repeating: "0", count: 16)).prefix(16))
        let iv = String((ivTail13.lowercased() + String(repeating: "0", count: 16)).prefix(16))

        let plainBytes = Array(plain.utf8)
        let keyBytes = Array(key.utf8)
        let ivBytes = Array(iv.utf8)
        var outBytes = [UInt8](repeating: 0, count: plainBytes.count + kCCBlockSizeAES128)
        var outLen: size_t = 0

        let status = CCCrypt(
            CCOperation(kCCEncrypt),
            CCAlgorithm(kCCAlgorithmAES),
            CCOptions(kCCOptionPKCS7Padding),
            keyBytes,
            keyBytes.count,
            ivBytes,
            plainBytes,
            plainBytes.count,
            &outBytes,
            outBytes.count,
            &outLen
        )
        #expect(status == kCCSuccess)

        func toHex(_ bytes: [UInt8]) -> String {
            bytes.map { String(format: "%02x", $0) }.joined()
        }

        let header = "$#\(keyWord)#$"
        let headerHex = toHex(Array(header.utf8))
        let cipherHex = toHex(Array(outBytes[0..<outLen]))
        let tailHex = toHex(Array(ivTail13.utf8))
        return headerHex + cipherHex + tailHex
    }

    @Test("Decode plain JSON with BOM, comments, trailing commas, sites & lives")
    func decodePlainJsonAndLenientComments() throws {
        let raw = """
        \u{FEFF}{
          // 单行注释
          "spider": "./jar/spider.jar;md5;deadbeef",
          /* 块注释 */
          "sites": [
            { "key": "cms1", "name": "采集站", "type": 1, "api": "https://api.example.com/provide/vod/", "header": {"Referer": "https://a.com/"}, },
            { "key": "cms1", "name": "同名站", "type": 0, "api": "https://xml.example.com/api.php" },
            { "key": "jar1", "name": "豆瓣", "type": 3, "api": "csp_Douban", "ext": "./ext/db.json" },
            { "key": "live1", "name": "电台直播", "type": 3, "api": "csp_Live" },
          ],
          "lives": [
            { "name": "央视卫视", "url": "./live.txt", "ua": "CustomUA/1.0" },
            { "group": "redirect", "channels": [{ "name": "旧格式源", "urls": ["proxy://do=live&type=txt&ext=aHR0cHM6Ly9leGFtcGxlLmNvbS9vbGQudHh0"] }] }
          ],
          "flags": ["youku", "qq",],
        }
        """
        let decoded = try ConfigDecoder.decode(raw)
        let cfg = try ConfigDecoder.parse(url: "https://cdn.example.com/tv/config.json", text: decoded)

        #expect(cfg.spider == "https://cdn.example.com/tv/jar/spider.jar")
        #expect(cfg.spiderMd5 == "deadbeef")
        #expect(cfg.sites.count == 4)
        #expect(cfg.sites[0].key == "cms1")
        #expect(cfg.sites[0].kind == .cms)
        #expect(cfg.sites[0].kind.supportedOnIOS)
        #expect(cfg.sites[0].header["Referer"] == "https://a.com/")
        #expect(cfg.sites[1].key == "cms1#2")
        #expect(cfg.sites[1].kind == .cmsXml)
        #expect(cfg.sites[2].kind == .jar)
        #expect(cfg.sites[2].ext == "https://cdn.example.com/tv/ext/db.json")
        #expect(cfg.sites[3].notVideo == "直播")

        #expect(cfg.lives.count == 2)
        #expect(cfg.lives[0].url == "https://cdn.example.com/tv/live.txt")
        #expect(cfg.lives[0].effectiveHeaders["User-Agent"] == "CustomUA/1.0")
        #expect(cfg.lives[1].name == "旧格式源")
        #expect(cfg.lives[1].url == "https://example.com/old.txt")
        #expect(cfg.flags == ["youku", "qq"])
    }

    @Test("Decode pure Base64 and 8-alnum+**-prefixed Base64")
    func decodePureBase64AndStarStarBase64() throws {
        let json = #"{"sites":[{"key":"a","name":"测试站","type":1,"api":"https://a.example/vod"}]}"#
        let b64 = Data(json.utf8).base64EncodedString()

        let decodedPure = try ConfigDecoder.decode(b64)
        #expect(decodedPure == json)

        let wrapped = "PNG_FAKE_HEADER_BYTES_AbCd1234**" + b64
        let decodedWrapped = try ConfigDecoder.decode(wrapped)
        #expect(decodedWrapped == json)
    }

    @Test("Decode 2423-prefixed AES-CBC-PKCS7 hex config")
    func decodeAesCbc2423Hex() throws {
        let json = #"{"sites":[{"key":"enc","name":"加密源","type":1,"api":"https://enc.example/vod"}]}"#
        let hex = encryptTvBoxAesHex(plain: json, keyWord: "sstudio", ivTail13: "1732950000123")
        #expect(hex.hasPrefix("2423"))

        let decoded = try ConfigDecoder.decode(hex)
        #expect(decoded == json)

        let cfg = try ConfigDecoder.parse(url: "https://example.com/enc.txt", text: decoded)
        #expect(cfg.sites.first?.name == "加密源")
    }

    @Test("Multi-depot urls expansion")
    func multiDepotUrlsExpansion() {
        let depotJson = """
        {
          // 多仓列表
          "urls": [
            { "name": "主仓", "url": "https://example.com/main.json" },
            { "name": "副仓", "url": "./backup.json" },
          ]
        }
        """
        let depots = ConfigDecoder.depots(depotJson)
        #expect(depots.count == 2)
        #expect(depots[0].name == "主仓")
        #expect(depots[0].url == "https://example.com/main.json")
        #expect(depots[1].name == "副仓")
        #expect(ConfigDecoder.resolve(base: "https://example.com/dc.json", path: depots[1].url) == "https://example.com/backup.json")
    }
}
