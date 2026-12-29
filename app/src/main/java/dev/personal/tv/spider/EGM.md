# spider

## Overview
Implements out-of-process CatVod plugin execution across the UI process and the isolated `:spider` process, including the Binder host service (`SpiderService`), resilient UI-side IPC client (`SpiderClient`), in-`:spider` plugin settings UI (`PluginSettingsActivity`) for plugin-owned Android dialogs, and hidden-API Toast interception (`QuietToasts`).

## Interface
- `[SpiderService.kt:SpiderService]` — Android `Service` running in the `:spider` process; returns an `ISpiderHost.Stub` binder from `[SpiderService.kt:SpiderService.onBind]` implementing `call`, `port`, `releasePort`, and `shutdown`.
- `[SpiderClient.kt:SpiderClient]` — UI-process IPC client singleton:
  - `[SpiderClient.kt:SpiderClient.onDeath]` — `@Volatile` callback receiving human-readable `:spider` process exit reasons.
  - `[SpiderClient.kt:SpiderClient.init]` — `init(ctx: Context)` records `applicationContext` without spawning `:spider`.
  - `[SpiderClient.kt:SpiderClient.bind]` — `bind(ctx: Context)` binds `SpiderService` with `Context.BIND_AUTO_CREATE` (invoked after first frame or on demand by `host()`).
  - `[SpiderClient.kt:SpiderClient.call]` — Blocking RPC method forwarding spider calls and decoding `'0'`/`'F'`/`'1'` responses.
  - `[SpiderClient.kt:SpiderClient.reclaimPort]` — Blocking call to `ISpiderHost.port()` when already bound/connected (no-op before first bind), returning the local proxy port (or `0` on failure).
  - `[SpiderClient.kt:SpiderClient.releasePort]` — Blocking call to `ISpiderHost.releasePort()` when connected on background transition.
  - `[SpiderClient.kt:SpiderClient.reset]` — Increments connection generation, unbinds `SpiderService`, and asynchronously invokes `ISpiderHost.shutdown()` so source switches and cache resets recycle `:spider` without triggering bound-service crash backoff.
- `[PluginSettingsActivity.kt:PluginSettingsActivity]` — Compose `ComponentActivity` hosted in the `:spider` process for plugin configuration screens and QR/dialog interactions; launched via `[PluginSettingsActivity.kt:PluginSettingsActivity.Companion.open]`.
- `[QuietToasts.kt:QuietToasts]` — Plugin-process Toast silencer singleton exposing `@Volatile var allow: Boolean` (`[QuietToasts.kt:QuietToasts.allow]`) and `[QuietToasts.kt:QuietToasts.install]`.

## Invariants
- `[SpiderClient.kt:SpiderClient.call]` All `SpiderClient` IPC calls (`call`, `reclaimPort`, `releasePort`) are synchronous blocking operations and must not execute on the main thread; `host()` waits up to two 10-second `CountDownLatch` windows (with at most one deduplicated `rebind(force = false)` throttled by a 2,000 ms cooldown) before throwing `"插件进程没起来"`; on `DeadObjectException`, idempotent methods (`isRetryableOnDead`, i.e., all except `"action"`) force-rebind and transparently retry once before surfacing failure.
- `[SpiderClient.kt:SpiderClient.conn]` Connection state (`host`, `connectingLatch`, `bound`, `generation`, `lastRebindAt`) is guarded by `connLock`; `linkToDeath` ignores stale connection generations (`generation != myGen`), and `scheduleRebind` coalesces concurrent rebinds via `AtomicBoolean` `rebindScheduled`.
- `[SpiderService.kt:SpiderService.binder]` Dispatches strictly `"home"`, `"homeVideo"`, `"category"`, `"search"`, `"detail"`, `"play"`, `"action"`, `"manual"`, and `"isVideo"` (unknown methods return `'1'`-prefixed error) on a dedicated `workerPool` with per-method hard timeouts (`search` 16s, `manual`/`isVideo` 6s, `play`/`action` 25s, others 22s) so slow plugins never exhaust Android's 15-thread Binder pool; tracks wedged workers via `stuckWorkers` and latches a single self-restart (`restarting.compareAndSet(false, true)`) if `>= MAX_STUCK_WORKERS` (12) ignore interruption. For `"play"`, rewrites `"proxy://"` to `"http://127.0.0.1:${SpiderApi.port}/proxy?"`.
- `[SpiderService.kt:SpiderService.BIG]` Payloads larger than `256 * 1024` characters are written to `<cacheDir>/spider-out/<nanoTime>-<spillSeq>.json` and returned as `'F' + path`; `[SpiderClient.kt:SpiderClient.call]` always deletes the spill file in a `finally` block after reading.
- `[PluginSettingsActivity.kt:PluginSettingsActivity.onCreate]` Requires non-null `"jar"`, `"key"`, and `"api"` Intent extras or immediately calls `finish()`; applies passed `"textScale"` via `Prefs.useTextScale` to bypass cross-process `SharedPreferences` staleness.
- `[PluginSettingsActivity.kt:PluginSettingsActivity.onResume]` / `[PluginSettingsActivity.kt:PluginSettingsActivity.onPause]` Maintain `QuietToasts.allow = true` only while the settings Activity is resumed.
- `[QuietToasts.kt:QuietToasts.install]` Only intercepts `INotificationManager` methods whose name starts with `"enqueue"` and contains `"Toast"` when `allow == false`, returning matching primitive defaults/null and unwrapping `InvocationTargetException` on passthrough calls; reflective installation errors fail open without throwing.

## Side Effects
- `[SpiderService.kt:SpiderService.onCreate]` Spawns a background thread to load `LocalServer.token` from `LanToken.get(applicationContext)` and start `LocalServer`, and logs the `:spider` PID.
- `[SpiderService.kt:SpiderService.binder]` Dynamically loads and executes third-party spiders via `JarLoader.spider(...)`, writes large responses (`> 256 KB`) under `<cacheDir>/spider-out/`, starts/releases `LocalServer` on `port()`/`releasePort()`, and logs lengths/warnings via `Log`.
- `[SpiderClient.kt:SpiderClient.bind]` / `[SpiderClient.kt:SpiderClient.rebind]` Binds and unbinds `SpiderService`, registers a Binder death recipient (`linkToDeath`), spawns `"spider-rebind"` threads, queries `ActivityManager.getHistoricalProcessExitReasons` on API 30+, invokes `onDeath`, and deletes `'F'` spill files in `call()`.
- `[QuietToasts.kt:QuietToasts.install]` Registers `HiddenApiBypass` exemptions (`Landroid/widget/Toast;`, `Landroid/app/INotificationManager`) on API 28+, reflectively swaps static `Toast.sService` with a dynamic `Proxy`, and broadcasts package-scoped `dev.personal.tv.source.PluginNotes.ACTION` intents carrying muted Toast text.
- `[PluginSettingsActivity.kt:PluginSettingsActivity.onCreate]` Initializes `Prefs` in `:spider`, sets orientation (`UiMode.browseOrientation` for phone or `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` for TV), invokes spider network/plugin methods on `Dispatchers.IO`, and mutates `QuietToasts.allow`.

## Verification
- Run: `./gradlew testDebugUnitTest`
