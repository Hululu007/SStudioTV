# UI Navigation & Shell (`dev.personal.tv.ui`)

## Overview
Top-level navigation state machine (`Navigator`), sealed `Route` graph, shared poster context menu, and the TV Compose navigation host (`AppNav`) uniting the TV screens, phone/tablet touch screens, shared UI components, and theme packages.

## Interface
- `[AppNav.kt:Tab]` — Top-level TV tabs (`HOME`, `FIND`, `WISH`, `LIVE`).
- `[AppNav.kt:Route]` — Sealed navigation routes (`Main`, `Search`, `Detail`, `Player`, `Lab`, `Settings`, `Sources`, `Pans`, `Downloads`, `TvRemote`, `LivePlay`, `LabPlay`) with stable `key`.
- `[AppNav.kt:MenuItem]` — Label + callback item for `ContextMenu` / `MenuSheet`.
- `[AppNav.kt:Navigator]` — Custom back stack (`stack`), `Companion.current`, `tab`, `menu`, `toast`, `toastSeq`, `onRouteRemoved`, `mem()`, `selectTab()`, `openDetail()`, `play()`, `castPlay()`, `goHome()`, `openSearch()`, `openLab()`, `openSettings()`, `openSources()`, `openPans()`, `openTvRemote()`, `openPansFromPlayer()`, `openDownloads()`, `playLive()`, `playUrl()`, `back()`, `showMenu()`, `closeMenu()`, `toast()`, `clearToast()`, `posterMenu()`.
- `[AppNav.kt:LocalNav]` — `staticCompositionLocalOf<Navigator>`.
- `[AppNav.kt:AppNav]` — Root TV navigation host with `BackHandler`, `EdgeScroll(40.dp)`, `SaveableStateHolder`, `ToastHost`, and `ContextMenu`.
- Subdirectories:
  - [Components](./components/EGM.md) — Shared Compose artwork, typography, D-pad focus memory/scrolling, and `OnAppHidden` lifecycle observer.
  - [Phone UI](./phone/EGM.md) — Touch-first Material3 phone/tablet navigation host (`PhoneApp`), screens, and `UiMode` switcher.
  - [TV Screens](./screens/EGM.md) — TV-first Compose screens, modal overlays, `PlaySession`, and `SeekGesture`.
  - [Theme](./theme/EGM.md) — Shared dark `Palette`, TV overscan `Dimens`, `AppTheme`, and 960x540 `TvScale`.

## Invariants
- `[AppNav.kt:Navigator.back]` and `[AppNav.kt:Navigator.castPlay]` invoke `onRouteRemoved(key)` and prune `memories` keys prefixed by the removed route so `SaveableStateHolder` and `FocusMemory` do not leak across remote `back`, `goHome()`, or cast replacements.
- `[AppNav.kt:Navigator.castPlay]` replaces an existing top `Route.Player` in place rather than stacking multiple player routes.
- `[AppNav.kt:Navigator.openPansFromPlayer]` replaces the top `Route.Player` keeping the same `n` (key) with updated episode/line/position before pushing `Route.Pans`, so returning resumes from the exact target.
- `[AppNav.kt:AppNav]` bypasses `Crossfade(tween(220))` for full-screen playback routes (`Route.Player`, `Route.LivePlay`, `Route.LabPlay`) under `key(current.key)` so old and new `ExoPlayer` instances never overlap on hardware decoders.
- `[AppNav.kt:Navigator.back]` never pops below `stack.size == 1` (`Route.Main`) and marks the returning screen's `FocusMemory.pending = true`.

## Side Effects
- `[AppNav.kt:AppNav]` assigns global `Navigator.current`, mutates `SaveableStateHolder`, runs a 2,600 ms coroutine auto-dismiss timer in `ToastHost`, and opens `Dialog` overlays wrapped in `TvScale`.
- `[AppNav.kt:Navigator.posterMenu]` reads `Store.wish`, `Store.progress`, and `TvLinkClient.activeTv`, mutates `Store.toggleWish()` / `Store.hide()`, and dispatches async LAN cast requests via `TvLinkClient.castAsync()`.

## Verification
- Run: `./gradlew testDebugUnitTest`
