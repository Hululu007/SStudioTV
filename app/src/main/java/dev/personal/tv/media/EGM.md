# media

## Overview
Manages main-process Media3 disk caching, playback-vs-background bandwidth priority coordination (`MediaCache`), and offline episode downloading backed by Media3 `DownloadManager` and foreground `DownloadService` (`Downloads`, `DlService`).

## Interface
- `[MediaCache.kt:MediaCache]` — Main-process disk cache and Media3 data-source factory singleton:
  - `[MediaCache.kt:MediaCache.UA]` — Default User-Agent string constant.
  - `[MediaCache.kt:MediaCache.priority]` — Shared `PriorityTaskManager` arbitraging playback buffering against background downloads.
  - `[MediaCache.kt:MediaCache.play]` — Lazy LRU `SimpleCache` in `<cacheDir>/media` for playback and precaching.
  - `[MediaCache.kt:MediaCache.downloads]` — Lazy non-evicting (`NoOpCacheEvictor`) `SimpleCache` in `downloadDir()` for offline downloads.
  - `[MediaCache.kt:MediaCache.database]` — Shared `StandaloneDatabaseProvider` backing caches and `DefaultDownloadIndex`.
  - `[MediaCache.kt:MediaCache.init]` — `init(ctx: Context)` stores `applicationContext`.
  - `[MediaCache.kt:MediaCache.playerHungry]` — `@Synchronized playerHungry(who: Any, on: Boolean)` adds/removes `C.PRIORITY_PLAYBACK` on `priority` per caller token.
  - `[MediaCache.kt:MediaCache.downloadDir]` — `internal fun downloadDir(): File` returns `<externalFilesDir or filesDir>/downloads`.
  - `[MediaCache.kt:MediaCache.hasDownloadData]` / `[MediaCache.kt:MediaCache.downloadBytes]` / `[MediaCache.kt:MediaCache.cacheStats]` / `[MediaCache.kt:MediaCache.clearCache]` / `[MediaCache.kt:MediaCache.metered]` — Storage inspection, one-click rebuildable cache cleanup (including `codeCacheDir/jar`, line/site caches, and `SpiderClient.reset()` while preserving configs/records/downloads), and active metered-network check.
  - `[MediaCache.kt:MediaCache.audioAttributes]` / `[MediaCache.kt:MediaCache.seekParameters]` / `[MediaCache.kt:MediaCache.loadControl]` — Shared `USAGE_MEDIA`/`AUDIO_CONTENT_TYPE_MOVIE` attributes (for `handleAudioFocus = true`), keyframe-snapped `SeekParameters(3s before, 1.5s after)`, and `DeviceTier`-tuned `DefaultLoadControl` with keyframe-aligned RAM back-buffer (`25s` / `96 MiB` normal, `15s` / `40 MiB` low-end; `1.2s` start / `2.0s` rebuffer).
  - `[MediaCache.kt:MediaCache.upstream]` / `[MediaCache.kt:MediaCache.factory]` — Builders for `OkHttpDataSource.Factory` (using isolated `Net.mediaClient`) and `CacheDataSource.Factory`.
- `[Downloads.kt:Downloads]` — Offline download queue and lifecycle coordinator singleton:
  - `[Downloads.kt:Downloads.CHANNEL]` — Notification channel ID `"downloads"`.
  - `[Downloads.kt:Downloads.Meta]` — Serializable episode metadata stored in `DownloadRequest.data` (with computed `lineKey = "$siteKey|$flag"`).
  - `[Downloads.kt:Downloads.Item]` — Unified UI model wrapping an active/completed `Download?` or pending resolution note (`state`, `done`, `percent`, `bytes`).
  - `[Downloads.kt:Downloads.downloads]` / `[Downloads.kt:Downloads.pending]` — Compose-observable download list and pending resolution list.
  - `[Downloads.kt:Downloads.manager]` — Lazy Media3 `DownloadManager` using `MediaCache.database` and per-episode `HeaderFactory`.
  - `[Downloads.kt:Downloads.waitingForWifi]` — True when initialized and `manager.notMetRequirements != 0`.
  - `[Downloads.kt:Downloads.init]` / `[Downloads.kt:Downloads.requirementsNow]` / `[Downloads.kt:Downloads.applyRequirements]` / `[Downloads.kt:Downloads.meta]` / `[Downloads.kt:Downloads.all]` / `[Downloads.kt:Downloads.completed]` / `[Downloads.kt:Downloads.idOf]` / `[Downloads.kt:Downloads.stateOf]` / `[Downloads.kt:Downloads.add]` / `[Downloads.kt:Downloads.retry]` / `[Downloads.kt:Downloads.remove]` / `[Downloads.kt:Downloads.removeTitle]` / `[Downloads.kt:Downloads.pause]` / `[Downloads.kt:Downloads.resume]` / `[Downloads.kt:Downloads.notification]`.
- `[Downloads.kt:DlService]` — Media3 `DownloadService` (foreground notification ID `1001`, `getScheduler() = null`) delegating to `Downloads.manager` and `Downloads.notification`.
- `[PlaybackControls.kt:AspectMode]`, `[PlaybackControls.kt:DecodeMode]`, `[PlaybackControls.kt:PlaybackSpeeds]`, `[PlaybackControls.kt:SubtitleStyle]`, `[PlaybackControls.kt:SubtitleOffset]`, `[PlaybackControls.kt:MediaStats]`, `[PlaybackControls.kt:TrackHelper]`, `[PlaybackControls.kt:SkipLogic]`, `[PlaybackControls.kt:ExternalPlayer]` — Playback control models and helpers: continuous fullscreen subtitle positioning/sizing (default `2%` bottom padding to sit inside 2.35:1 letterbox black bars, plus optional ASS embedded style retention), unified `0.5x..3x` speed table, `±5s` skip adjustment, video/audio codec + HDR + software/hardware decoder HUD formatting, and external player intent handoff.
- `[SubtitleSearch.kt:SubtitleSearch]` / `[SubtitleSearch.kt:OnlineSubtitle]` — Public subtitle query/ranking client (Xunlei subtitle index), ZIP extractor, and automatic UTF-8 BOM / UTF-16 / GB18030 -> UTF-8 normalizer writing cached subtitle files under `cacheDir/ext-subs/`.
- `[AdFilter.kt:AdFilter]` / `[AdFilter.kt:AdFilterDataSourceFactory]` — Default-ON (`Prefs.adFilter = true`) M3U8 ad-segment cleaner (`cleanM3u8`, `DEFAULT_RULES`, `DEFAULT_AD_HOSTS`, `adHosts`) and transparent Media3 `DataSource.Factory` wrapper that filters only HLS playlists (`<= 2 MiB`, `#EXTM3U`) using TVBox config `rules`, built-in rules, and VOD `#EXT-X-DISCONTINUITY` foreign-origin heuristics while preserving `#EXT-X-KEY` continuity and a 30% max-removal fail-open guardrail.

## Invariants
- `[MediaCache.kt:MediaCache.init]` & `[Downloads.kt:Downloads.init]` Must be invoked before accessing lazy `play`, `downloads`, `database`, or `manager` properties; `MediaCache` is strictly main-process only to avoid cross-process `SimpleCache` lock conflicts.
- `[MediaCache.kt:MediaCache.playCap]` Playback cache capacity is `free / 3`, clamped between `min(300 MiB, free / 2)` and `3 GiB`, with an absolute minimum floor of `32 MiB`.
- `[MediaCache.kt:MediaCache.factory]` Always applies `CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR` so disk errors fall back to network; when `background = true`, registers `priority` at `C.PRIORITY_DOWNLOAD` so background transfers yield whenever `[MediaCache.kt:MediaCache.playerHungry]` holds `C.PRIORITY_PLAYBACK`.
- `[MediaCache.kt:MediaCache.upstream]` Extracts case-insensitive `"User-Agent"` from headers (falling back to `MediaCache.UA`) and excludes it from default request properties.
- `[MediaCache.kt:MediaCache.metered]` Defaults to `true` on `ConnectivityManager` lookup errors.
- `[Downloads.kt:Downloads.idOf]` Download IDs are deterministically formatted as `"$titleId|$lineKey|$epIdx"`.
- `[Downloads.kt:Downloads.manager]` Lazily initialized on demand (`completed()` returns empty without initializing when `!inited && !MediaCache.hasDownloadData()`), enforces `maxParallelDownloads = 2`, and derives network requirements from `Prefs.dlMetered`.
- `[Downloads.kt:Downloads.drain]` Serializes URL resolution under `resolveLock: Mutex` with a 60,000 ms timeout (`PlaySession.resolveInfo`), rejects `"html"` lines, maps `"hls"` -> `APPLICATION_M3U8` and `"dash"` -> `APPLICATION_MPD`, and attempts foreground `sendAddDownload` with a non-foreground fallback.
- `[Downloads.kt:Downloads.autoRetry]` Failed downloads (`STATE_FAILED`) automatically trigger at most one URL re-resolution per ID (guarded by `retried: HashSet<String>`, reset on manual `retry` or `remove`).

## Side Effects
- `[MediaCache.kt:MediaCache.play]` / `[MediaCache.kt:MediaCache.downloads]` / `[MediaCache.kt:MediaCache.database]` Create/open SQLite database and disk cache directories under `<cacheDir>/media` (LRU-evicting) and `<externalFilesDir or filesDir>/downloads` (persistent).
- `[MediaCache.kt:MediaCache.playerHungry]` Mutates `hungry` set and pauses/resumes `C.PRIORITY_DOWNLOAD` tasks via `PriorityTaskManager`.
- `[Downloads.kt:Downloads.manager]` Creates Android notification channel `"downloads"` (`IMPORTANCE_LOW`) on API 26+, opens `DefaultDownloadIndex` SQLite tables, allocates a 3-thread `Executors.newFixedThreadPool(3)` pool for `HeaderFactory`, and registers a `DownloadManager.Listener`.
- `[Downloads.kt:Downloads.refresh]` Runs a 1-second polling coroutine (`syncTicker`) while any download is `STATE_DOWNLOADING`, reads `downloadIndex` on `Dispatchers.IO`, updates Compose state `downloads`, and backfills missing `Title` entries into `Catalog.putSource(...)`.
- `[Downloads.kt:Downloads.drain]` Performs network/plugin URL resolution (`Sources.searchConfig`, `PlaySession.resolveInfo`, `PlaySession.formatOf`) and dispatches `DownloadService` intents (`sendAddDownload`, `sendRemoveDownload`, `sendSetStopReason`, `sendSetRequirements`) running `DlService` and writing media into `MediaCache.downloads`.

## Verification
- Run: `./gradlew testDebugUnitTest`
