# SStudioTV iOS Companion (B-Tier)

Native Swift 6 / SwiftUI iPhone companion app and core library (`SStudioCore`) implementing the **SStudioTV LAN Link Protocol v1** (`docs/link-protocol-v1.md`), Douban catalog browsing, TVBox config decoding, Apple CMS JSON/XML VOD streaming, and TXT/M3U Live TV playback.

## Architecture

- **`Package.swift` + `Sources/SStudioCore/`** — Zero-dependency Swift 6 strict-concurrency library targeting iOS 16+ and macOS 13+ (`Foundation`, `CryptoKit`, `CommonCrypto`, `Network`):
  - `Link/LinkProtocol.swift` — Codable wire models byte-for-byte compatible with Android Gson JSON, `LinkQr` (`sstudiotv://pair?...`), `LinkAuth` (`HMAC-SHA256`, constant-time compare, `isSafeHost`, IPv6 formatting).
  - `Link/LinkSync.swift` — Deterministic bidirectional merge engine (`sanitizeForWire`, newer `lastWatched` progress merge, tombstone `SyncOp(present, at)` with `at=1` baseline, symmetric `wish`/`hidden` mutual exclusion).
  - `Link/TvLinkClient.swift` — `async/await` `URLSession` client + `NWBrowser` Bonjour `_sstudiotv._tcp.` discovery actor with HMAC-SHA256 challenge-response proof verification before updating paired TV host/port.
  - `Data/Models.swift` & `Data/DoubanClient.swift` — `Title`, `Progress`, `Kind`, `StoreSnapshot` + mobile Rexxar `DoubanClient` with 2-minute 403/429 cooldown.
  - `Source/ConfigDecoder.swift` — TVBox config decoder supporting plain/lenient JSON, `2423`-prefixed AES-CBC-PKCS7 hex, `xxxxxxxx**`-prefixed base64, pure base64, and multi-depot `urls`.
  - `Source/CmsClient.swift` — Apple CMS JSON (`type 1`) and XML (`type 0`) search/detail/direct-stream client + `LiveParser` (TXT `#genre#` and M3U `#EXTM3U`).
- **`Tests/SStudioCoreTests/`** — Unit test suite runnable directly on macOS via SwiftPM without requiring Xcode.app.
- **`SStudioTVApp/`** — 5-tab SwiftUI iOS App (`首页` / `找片` / `直播` / `想看` / `电视遥控与设置`) with Bonjour discovery, AVFoundation QR pairing, optimistic seek bar, one-tap casting, bidirectional sync, and `AVKit` playback with custom HTTP headers.
- **`project.yml`** — [XcodeGen](https://github.com/yonaskolb/XcodeGen) manifest preconfigured with `NSLocalNetworkUsageDescription`, `NSBonjourServices: ["_sstudiotv._tcp"]`, `NSCameraUsageDescription`, and ATS settings for LAN & stream URLs.

## Running Core Unit Tests (Command Line Tools Only)

```bash
cd ios
swift build
swift test
```

## Opening & Running on iPhone in Xcode

Once `Xcode.app` is installed:

```bash
cd ios
brew install xcodegen   # if not installed yet
xcodegen generate
open SStudioTV.xcodeproj
```

Then select your Apple Developer Team under **Signing & Capabilities** and run `SStudioTVApp` on an iPhone connected to the same Wi-Fi network as your Android TV running SStudioTV.
