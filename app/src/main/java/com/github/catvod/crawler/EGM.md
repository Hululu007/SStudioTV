# crawler

## Overview
Provides the binary-compatible CatVod plugin host ABI (`com.github.catvod.crawler`) inherited and called by external third-party spider JARs at runtime, covering the base `Spider` contract, local proxy address lookup, and debug logging helpers.

## Interface
- `[Spider.java:Spider]` — Abstract base class extended by third-party CatVod plugin crawlers, with public field `[Spider.java:Spider.siteKey]`.
- `[Spider.java:Spider.init]` — Lifecycle initializers `init(Context context)` and `init(Context context, String extend)` (delegating to `init(Context)`).
- `[Spider.java:Spider.homeContent]` / `[Spider.java:Spider.homeVideoContent]` — Home category and home video hooks returning `""` by default.
- `[Spider.java:Spider.categoryContent]` — `categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend)` returning `""` by default.
- `[Spider.java:Spider.detailContent]` — `detailContent(List<String> ids)` returning `""` by default.
- `[Spider.java:Spider.searchContent]` — `searchContent(String key, boolean quick)` and `searchContent(String key, boolean quick, String pg)` (delegating to the 2-arg overload).
- `[Spider.java:Spider.playerContent]` — `playerContent(String flag, String id, List<String> vipFlags)` returning `""` by default.
- `[Spider.java:Spider.liveContent]` — `liveContent(String url)` returning `""` by default.
- `[Spider.java:Spider.manualVideoCheck]` / `[Spider.java:Spider.isVideoFormat]` — Video sniffing and format check hooks returning `false` by default.
- `[Spider.java:Spider.proxyLocal]` — Local proxy hook `proxyLocal(Map<String, String> params)` returning `null` by default.
- `[Spider.java:Spider.action]` — Interactive plugin action hook `action(String action)` returning `null` by default.
- `[Spider.java:Spider.destroy]` — Teardown hook (default no-op).
- `[Spider.java:Spider.safeDns]` — Static helper returning OkHttp `Dns.SYSTEM`.
- `[SpiderApi.java:SpiderApi]` — Static helper exposing `public static volatile int port` (`[SpiderApi.java:SpiderApi.port]`, default `9978`), `log(String msg)` (`[SpiderApi.java:SpiderApi.log]`), and `getAddress(boolean local)` (`[SpiderApi.java:SpiderApi.getAddress]`).
- `[SpiderDebug.java:SpiderDebug]` — Static debug logging utility exposing `log(Throwable th)` and `log(String msg)` (`[SpiderDebug.java:SpiderDebug.log]`).

## Invariants
- `[Spider.java:Spider]` Package name (`com.github.catvod.crawler`), class name, `siteKey` field, and exact method signatures must match the CatVod community convention verbatim to prevent `NoSuchMethodError` when dynamically loading third-party JARs.
- `[SpiderApi.java:SpiderApi.port]` Declared `volatile` with default `9978` so concurrent plugin threads see updated local proxy port assignments.
- `[SpiderApi.java:SpiderApi.getAddress]` Always returns `"http://127.0.0.1:" + port` regardless of the `local` flag value.
- `[SpiderApi.java:SpiderApi.log]` & `[SpiderDebug.java:SpiderDebug.log]` Check for `null` inputs before calling Android `Log`.

## Side Effects
- `[SpiderApi.java:SpiderApi.log]` Writes debug logs via `android.util.Log.d` under tag `"SpiderApi"`.
- `[SpiderDebug.java:SpiderDebug.log]` Writes warning (`Log.w`) and debug (`Log.d`) logs under tag `"Spider"`.
- `[SpiderApi.java:SpiderApi.port]` Mutable static global port state read by plugins and written externally by the local proxy server.

## Verification
- Run: `./gradlew testDebugUnitTest`
