# Source Package (`dev.personal.tv.source`)

## Overview
Core TVBox / YingShiCang source subsystem for `tvbox-ui`. This package loads and decodes source configurations, manages active/cross-source catalogs and read-only previews, adapts Apple CMS (JSON/XML) and isolated `:spider` JAR plugins, performs multi-source title/episode matching and cold-resume resolution, resolves and sniffs playable streams, serves local/LAN proxy and remote-add HTTP endpoints, manages live TV playlists and cloud-drive plugin portals, handles plugin toast filtering, provides an interactive debug lab, and performs self-updates from GitHub Releases.

## Interface

### Configuration, Networking & Source Management
- `[Net.kt:Net]`: Shared OkHttp wrapper exposing `UA`, `client`, `get(url, headers, timeoutSec)`, and `bytes(url)`.
- `[Config.kt:SiteKind]`: Supported/unsupported site enum (`CMS_XML`, `CMS`, `JAR`, `JS`, `OTHER`) with `label` and `supported`.
- `[Config.kt:SiteCfg]`, `[Config.kt:ParseCfg]`, `[Config.kt:TvConfig]`, `[Config.kt:LiveCfg]`: Parsed configuration data models (`SiteCfg.kind`, `SiteCfg.notVideo`, `ParseCfg.accepts`).
- `[Config.kt:ConfigLoader]`: Configuration loader and decoder (`assets`, `dir`, `assetCopy`, `keepAsset`, `load`, `decode`, `parse`, `depots`, `resolve`); file also provides internal Gson helpers `[Config.kt:obj]`, `[Config.kt:str]`, `[Config.kt:int]`, `[Config.kt:arr]`, `[Config.kt:map]`.
- `[Sources.kt:Sources]`: Persistent source-list manager (`Entry`, `list`, `name`, `url`, `empty`, `init`, `config`, `searchConfig`, `select`, `remove`, `add`, `use`).
- `[CrossSources.kt:CrossSources]`: Cross-source CMS site aggregator (`init`, `merge`, `count`, `isCross`).
- `[ConfigPreview.kt:ConfigPreview]`: Read-only CMS config/site browser (`CONFIG_TIMEOUT_MS`, `SITE_TIMEOUT_MS`, `canBrowse`, `config`, `recent`, `catalog`).
- `[Remote.kt:Remote]`: LAN NanoHTTPD web server for adding sources by QR/phone (`url`, `start`, `stop`, `lanIp`).

### VOD Models, Site Adapters & Local Spider Proxy
- `[Vod.kt:VodClass]`, `[Vod.kt:Episode]`, `[Vod.kt:PlayFlag]`, `[Vod.kt:Vod]`, `[Vod.kt:VodPage]`, `[Vod.kt:PlayInfo]`, `[Vod.kt:PluginError]`: Unified VOD catalog and playback models (`Vod.folder`, `PlayInfo.format`).
- `[Vod.kt:VodJson]`: Lenient JSON parsers `page(text)` and `play(text, fallbackUrl)`.
- `[Sites.kt:SiteApi]`: Blocking site contract (`home`, `category`, `search`, `detail`, `play`, `videoCheck`).
- `[Sites.kt:CmsSite]`, `[Sites.kt:CmsXmlSite]` (`parse`), `[Sites.kt:JarSite]` (`raw`, `wake`), `[Sites.kt:Sites]` (`get`, `clear`), and internal `[Sites.kt:directFirst]`: Site adapter implementations and per-site cache.
- `[JarLoader.kt:JarLoader]`: `:spider`-process `DexClassLoader` manager (`recent`, `spider`, `proxy`).
- `[LanToken.kt:LanToken]`: Cross-process LAN access token provider (`get`).
- `[LocalServer.kt:LocalServer]`: NanoHTTPD local/LAN `/proxy` server (`token`, `start`, `releasePrimary`, `claimPrimary`).

### Matching, Episode Parsing, Multi-Source Search & Cold Resume
- `[Match.kt:Match]`: Title/season/year/region matcher (`Key`, `norm`, `key`, `query`, `same`, `check`, internal `regions`).
- `[Eps.kt:EpId]` (`plain`, `extra`, `mmdd`) and `[Eps.kt:Eps]`: Episode parser, matcher, sorter, formatter, and consensus scorer (`EXTRA`, `ALT`, `GROUPS`, `group`, `stripTitle`, `validMd`, `parse`, `key`, `named`, `isNumber`, `number`, `numeric`, `dated`, `indexOfNumber`, `indexOf`, `same`, `nextIndex`, `nextAfter`, `mainCount`, `trimCommon`, `clean`, `label`, `fullLabel`, `text`, `ascending`, `coarse`, `Score`, `LineInfo`, `score`, `scoreInfo`).
- `[Lines.kt:PlayLine]` (`key`, `direct`, `DIRECT`), `[Lines.kt:LineSet]`, internal `[Lines.kt:bgIoScope]`, and `[Lines.kt:Lines]`: Multi-source line search and ranking coordinator (`get`, `count`, `clear`, `online`, `resolving`, `yieldTo`, `adopt`, `find`, `ordered`, `ref`, `panLocked`, `chosen`, `choose`, `versions`, internal `stranger`, `quality`, `needMore`, `worth`).
- `[SourceSearch.kt:SourceSearch]`: Cross-site catalog search and direct site-browse title builder (`PREFIX`, `Origin`, `search`, `origin`, `siteLabel`, `siteTitle`, `enrich`, internal `hit`).
- `[ColdResume.kt:ColdResume]`: Pure Android-free cold-resume validation and episode-index resolver (`configId`, `safeId`, `refFor`, `usable`, `buildLine`, `sameEpisode`, `startMs`, `indexIn`).

### Playback Resolution, Sniffing & Live TV
- `[Parser.kt:Parser]`: Stream resolver racing JSON parsers and WebView sniffers (`Result`, `resolve`).
- `[Sniffer.kt:Sniffer]`: Headless Android `WebView` media URL sniffer (`isMedia`, `sniff`).
- `[Live.kt:Channel]`, `[Live.kt:ChannelGroup]`, and `[Live.kt:Live]`: Live playlist loader and TXT/M3U parser (`sources`, `sourceIdx`, `groups`, `loading`, `error`, `init`, `lastChannel`, `load`, `selectSource`, `headers`, `parse`).

### Plugin Portal, Cloud Drive Login, Diagnostics & Updates
- `[PluginPortal.kt:PluginPortal]`: Local/LAN plugin config-center client (`State`, `Base`, `Settings`, `base`, `settings`, `api`, `pageUrl`, `wantsLogin`).
- `[PanLogin.kt:PanLogin]`: Cloud-drive & Bilibili login catalog and status interpreter (`Pan`, `all`, `last`, `loggedIn`).
- `[PluginNotes.kt:PluginNotes]`: Muted plugin toast receiver and login-alert filter (`ACTION`, `Note`, `lastLogin`, `init`, `loginHint`, `clearLogin`, internal `isLogin`).
- `[Lab.kt:Lab]` and extensions `[Lab.kt:scan]`, `[Lab.kt:dump]`: Source debugging workbench (`presets`, `keywords`, `config`, `configName`, `site`, `results`, `vod`, `flagIdx`, `busy`, `log`, `playRequest`, `loadConfig`, `query`, `open`, `resolve`, `probe`, `parseTest`, `auto`).
- `[Updater.kt:Updater]`: GitHub Release checker, mirrored APK downloader, signature verifier, and installer launcher (`St`, `state`, `latest`, `progress`, `note`, `qr`, `current`, `init`, `status`, `act`, `check`, `onResume`, internal `newer`).

## Invariants
- **Blocking network/site calls**: `[Net.kt:Net.get]`, `[Net.kt:Net.bytes]`, `[Sites.kt:SiteApi]`, and `[PluginPortal.kt:PluginPortal.api]` are synchronous blocking calls that must be invoked off the main thread; non-2xx HTTP responses throw an `IllegalStateException`.
- **Config decoding & key uniqueness**: `[Config.kt:ConfigLoader.decode]` strips UTF-8 BOM and decodes plain JSON, `"2423"`-prefixed AES/CBC/PKCS5Padding hex payloads, `[A-Za-z0-9]{8}**`-prefixed base64, and pure base64 JSON; `[Config.kt:ConfigLoader.parse]` guarantees unique `SiteCfg.key` values by appending `#2`, `#3`, ... on collision and filters `lives` to `http*` URLs only.
- **Source selection & cache consistency**: `[Sources.kt:Sources.config]` serializes loading via `Mutex` and only populates `cfg` if `url == u` after load; `[Sources.kt:Sources.select]` clears `[Lines.kt:Lines]` and `[Sites.kt:Sites]` caches on source switch; `[Sources.kt:Sources.add]` rejects configs with empty `sites` and empty `lives`.
- **Read-only preview isolation**: `[ConfigPreview.kt:ConfigPreview.canBrowse]` allows only `SiteKind.CMS` and `SiteKind.CMS_XML` (throwing `IllegalArgumentException` for JAR/JS) and never mutates `Sources`, `Sites`, or starts `:spider`.
- **Cross-source CMS-only isolation**: `[CrossSources.kt:CrossSources.merge]` merges only searchable, supported CMS/CMS_XML video sites (`notVideo == null`) when `Prefs.searchAll` is true, deduplicates by normalized API URL, prefixes keys with `"x:"`, and never loads third-party JARs from non-active sources.
- **Spider JAR verification & process locking**: `[JarLoader.kt:JarLoader.spider]` is restricted to the `:spider` process, locks per jar URL and per site key, verifies MD5 when provided, locates the `PK\x03\x04` ZIP header, and marks downloaded jars read-only (`setReadOnly()`) before `DexClassLoader` instantiation.
- **Local proxy LAN access control**: `[LocalServer.kt:LocalServer.serve]` rejects every non-loopback request with HTTP 403 unless the URI starts with `"/$token/"`, resolves to `"/proxy"`, and carries `do=pan`; `releasePrimary()` releases only port `9978` while preserving previously bound fallback ports (`9979..9998`). `[Remote.kt:Remote]` rejects all paths other than `"/$token"` with HTTP 404.
- **VOD playback error propagation**: `[Vod.kt:VodJson.play]` throws `[Vod.kt:PluginError]` when `url` is empty unless `parse == true` and `fallbackUrl.startsWith("http")`; `[Sites.kt:CmsSite]`/`[Sites.kt:CmsXmlSite]` drop non-direct flags whenever at least one direct media flag exists (`directFirst`).
- **Concurrency & playback priority**: `[Lines.kt:Lines.find]` bounds parallel searches to `Semaphore(8)` for JAR sites (40s limit) and `Semaphore(16)` for CMS sites (15s limit), pauses new site launches while `[Lines.kt:Lines.resolving]` (`playing > 0` via `yieldTo`) is active, and filters unverified episodic lines that share zero episodes with metadata-verified `sure` lines (`stranger`). `[SourceSearch.kt:SourceSearch.search]` caps results at 60 titles and queries cross-source sites only when both Douban and primary-source results are empty.
- **Pure episode/title matching & cold-resume safety**: `[Match.kt:Match.same]` allows year delta <= 1 for movies and <= 2 for series; `[ColdResume.kt:ColdResume.configId]` stores only an 8-byte SHA-256 hex digest (never raw URLs); `[ColdResume.kt:ColdResume.safeId]` rejects direct media URLs, whitespace/control chars, >160 chars, sensitive query params, or URLs with query/fragment/credentials; `[ColdResume.kt:ColdResume.startMs]` resumes non-zero position only for matching unfinished episodes; `[ColdResume.kt:ColdResume.indexIn]` restricts the single-file shortcut to non-episodic, non-variety titles.
- **Parser & WebView thread safety**: `[Parser.kt:Parser.resolve]` skips all WebView sniffing when `allowWebSniff == false` and caps `webParse` concurrency at `Semaphore(3)`. `[Sniffer.kt:Sniffer.sniff]` creates/destroys `WebView` only on the main `Looper`, reads `@Volatile page` instead of `view.url` inside background `shouldInterceptRequest`, disables file/content access, guarantees single coroutine resumption via `AtomicBoolean`, and returns an empty response on first media hit to stop WebView streaming.
- **Toast & update integrity**: `[PluginNotes.kt:PluginNotes]` registers `RECEIVER_NOT_EXPORTED`, suppresses non-login toasts unless `Lines.resolving` is true, keeps login notes for 3 days, and deduplicates identical UI toasts for 10 minutes. `[Updater.kt:Updater.verify]` blocks installation unless package name matches, archive `versionCode > currentCode`, and archive SHA-256 signing certificates intersect the installed APK's certificates.

## Side Effects
- **Network I/O**: `[Net.kt:Net]`, `[Config.kt:ConfigLoader.load]`, `[ConfigPreview.kt:ConfigPreview]`, `[CrossSources.kt:CrossSources]`, `[Sites.kt:CmsSite]`, `[Sites.kt:CmsXmlSite]`, `[JarLoader.kt:JarLoader]`, `[Parser.kt:Parser]`, `[Sniffer.kt:Sniffer]`, `[Live.kt:Live]`, `[PluginPortal.kt:PluginPortal]`, `[Lab.kt:Lab]`, and `[Updater.kt:Updater]` perform HTTP/HTTPS requests (including GitHub Releases and mirror hosts `ghfast.top` / `gh-proxy.com`).
- **Local & LAN servers**: `[LocalServer.kt:LocalServer]` binds TCP sockets on `*:9978..9998` and mutates `SpiderApi.port`; `[Remote.kt:Remote]` binds a LAN TCP socket on `9966..9976`.
- **Disk & SharedPreferences**: Writes `filesDir/configs/*` (`[Config.kt:ConfigLoader.keepAsset]`), `filesDir/cross-sites.json` (`[CrossSources.kt:CrossSources]`), `filesDir/lan-token` (`[LanToken.kt:LanToken]`), `cacheDir/jar/*` and `codeCacheDir/jar/*` (`[JarLoader.kt:JarLoader]`), and `cacheDir/update/*` (`[Updater.kt:Updater]`); reads/writes `SharedPreferences` files `"sources"`, `"live"`, `"plugin_notes"`, and `"update"`.
- **Dynamic code execution & IPC**: `[JarLoader.kt:JarLoader]` loads and executes downloaded third-party DEX/JAR code (`Init.init`, `Spider.init`, `Proxy.proxy`); `[Sites.kt:Sites.get]`, `[Sites.kt:JarSite]`, `[Live.kt:Live]`, and `[PluginPortal.kt:PluginPortal]` bind and call `:spider` via `SpiderClient`.
- **Android UI, WebView, broadcasts & intents**: `[Sniffer.kt:Sniffer]` creates headless `WebView` instances and reads `CookieManager`; `[PluginNotes.kt:PluginNotes]` registers a `BroadcastReceiver` and triggers `Navigator.current?.toast`; `[Updater.kt:Updater]` triggers `Navigator.current?.toast` and starts `ACTION_MANAGE_UNKNOWN_APP_SOURCES` or `ACTION_VIEW` (`FileProvider`) install intents.
- **In-memory mutable state & caches**: Mutates Compose UI state in `[Sources.kt:Sources]`, `[Lines.kt:Lines]`, `[Live.kt:Live]`, `[PanLogin.kt:PanLogin]`, `[PluginNotes.kt:PluginNotes]`, `[Lab.kt:Lab]`, and `[Updater.kt:Updater]`; mutates `[Eps.kt:Eps]` LRU/regex caches, `[Sites.kt:Sites]` cache, `Catalog.putSource` / `Catalog.bumpAired`, and `SpiderClient.onDeath` (in `[Lab.kt:Lab]` / `[Lab.kt:scan]`).

## Verification
- Run: `./gradlew testDebugUnitTest`
