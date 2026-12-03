# Application Core (`dev.personal.tv`)

## Overview
Android application entry point (`App`) and single-activity host (`MainActivity`) responsible for process-scoped initialization (main UI process vs. `:spider` plugin process), Coil image loader configuration, crash logging, TV vs. phone UI routing, LAN server/client lifecycle hooks, and debug-only ADB lab broadcast routing.

## Interface
- `[App.kt:App]` — `Application` and `ImageLoaderFactory` subclass implementing `onCreate()` and `newImageLoader()`.
- `[MainActivity.kt:MainActivity]` — `ComponentActivity` implementing `onCreate()`, `onResume()`, `onStop()`, and `onDestroy()`.
- Subdirectories:
  - [Audio](./audio/EGM.md) — Real-time PCM loudness DSP (`LoudnessDsp`) and Media3 `AudioFx` processor/renderers.
  - [Data](./data/EGM.md) — Domain models, Douban client/cache, `Catalog`, `Store`, `Prefs`, `SearchIndex`, `SearchQuery`, `Pinyin`, `Resume`, and `Stills`.
  - [Link](./link/EGM.md) — Serverless LAN TV-phone protocol v1 (`LinkProtocol`, `LinkRouter`, `TvLinkServer`, `TvLinkClient`).
  - [Media](./media/EGM.md) — Media3 playback/download disk caches (`MediaCache`) and offline download service (`Downloads`, `DlService`).
  - [Source](./source/EGM.md) — TVBox config loading, sites, line aggregation, cold resume, parsing/sniffing, live TV, plugin portal/notes, and updater.
  - [Spider](./spider/EGM.md) — Out-of-process `:spider` Binder host (`SpiderService`), IPC client (`SpiderClient`), settings activity, and Toast silencer.
  - [UI](./ui/EGM.md) — Navigation shell (`AppNav`, `Navigator`) and TV/phone Compose UI packages.

## Invariants
- `[App.kt:App.onCreate]` strictly partitions initialization by `currentProcessName()`: only the `:spider` process installs `guardPluginCrashes()` and `QuietToasts.install(this)` and clears `cacheDir/spider-out`; only the main process (`proc == packageName`) installs `last-crash.txt` logging and initializes `DeviceTier`, `Prefs`, `MediaCache`, `Downloads`, `LanToken`, `Douban`, `Stills`, `Store`, `Catalog`, `Sources`, `CrossSources`, `Updater`, `PluginNotes`, `Live`, `SearchIndex`, and `TvLinkClient`.
- `[App.kt:App.onCreate]` sets a distinct `WebView.setDataDirectorySuffix()` on API 28+ for non-main processes so `:spider` and UI WebViews do not collide.
- `[App.kt:App.newImageLoader]` attaches Douban `Referer` and `User-Agent` headers on `doubanio.com` hosts to prevent HTTP 418 rejections, enables `allowRgb565(true)`, and adapts memory/disk caches and crossfade duration to `DeviceTier.lowEnd`.
- `[MainActivity.kt:MainActivity.onCreate]` registers the exported `dev.personal.tv.LAB` broadcast receiver exclusively when `FLAG_DEBUGGABLE` is set, stores `SpiderClient.init(applicationContext)` immediately, and defers `SpiderClient.bind` until after first-frame `decorView.post` (with an extra 800 ms delay on `DeviceTier.lowEnd`).
- `[MainActivity.kt:MainActivity.onCreate]` / `[MainActivity.kt:MainActivity.onResume]` starts `TvLinkServer` only in TV mode when `Prefs.tvLinkEnabled` is true, stops `TvLinkServer` in phone mode, and triggers `TvLinkClient.autoSyncIfDue()` in phone mode.

## Side Effects
- `[App.kt:App.onCreate]` writes `filesDir/last-crash.txt` on uncaught main-process exceptions (with HTTP/HTTPS URLs redacted to `<URL>`), deletes stale `cacheDir/spider-out/*` files in `:spider`, and overrides `Thread.setDefaultUncaughtExceptionHandler`.
- `[App.kt:App.newImageLoader]` allocates a Coil `RGB_565` memory cache (14% RAM on `DeviceTier.lowEnd`, 20% otherwise) and a disk cache at `cacheDir/posters` (100 MiB low-end / 200 MiB standard).
- `[MainActivity.kt:MainActivity]` initializes and post-frame-binds `SpiderClient`, mutates activity orientation and edge-to-edge system bars, starts/stops `TvLinkServer`, reclaims/releases port 9978 via `SpiderClient` in `onResume`/`onStop` (using a raw thread in `onStop`/`onDestroy`), triggers `Updater.onResume`, and registers/unregisters `labReceiver` in debug builds.

## Verification
- Run: `./gradlew testDebugUnitTest`
