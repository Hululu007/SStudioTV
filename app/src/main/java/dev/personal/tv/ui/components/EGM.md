# UI Components

## Overview
Shared Jetpack Compose UI primitives for the Android TV interface (and selected media/lifecycle utilities reused by the phone UI). This package centralizes artwork fallbacks and low-memory blurred backdrops, typography and Douban rating widgets, D-pad focus/memory/scroll behaviors, and app foreground/background lifecycle observation.

## Interface
- `[Art.kt:drawArt]` — `DrawScope.drawArt(art: ArtStyle, silhouette: Boolean = true)`: renders a 3-stop vertical gradient, radial glow circles from `art.glows`, and an optional bottom silhouette polygon.
- `[Art.kt:art]` — `Modifier.art(art: ArtStyle, silhouette: Boolean = true)`: `drawBehind` modifier delegating to `drawArt`.
- `[Art.kt:PosterArt]` — Two `@Composable` overloads: a pure gradient + serif title fallback (`PosterArt(art, title, titleSize, ...)`) and a `Title`-backed poster (`PosterArt(t, titleSize, ...)`) loading `t.poster` via Coil `AsyncImage` with fallback display until load succeeds.
- `[Art.kt:Landscape]` — `@Composable Landscape(t: Title, ...)`: `350ms` crossfade between a horizontal still (`Stills.get(t)`) and a fallback combining a `16×24` downscaled blurred poster (`alpha = 0.7f`) behind a `ContentScale.Fit` full vertical poster.
- `[Art.kt:Backdrop]` — `@Composable Backdrop(t: Title, ..., soft: Boolean = false)`: cropped poster backdrop over `art(t.art, silhouette)`; `soft = true` downscales the request to `24×36` with `FilterQuality.High` for soft blur without `RenderEffect`.
- `[Common.kt:T]` — `@Composable T(...)`: `androidx.tv.material3.Text` wrapper with `TextOverflow.Ellipsis` and optional `Serif` font family.
- `[Common.kt:DisplayTitle]` — `@Composable DisplayTitle(text: String, size: TextUnit, ...)`: `ExtraBold` serif display title that shrinks (`scale *= 0.88f` down to `0.62f`) and wraps to 2 lines on overflow before becoming visible.
- `[Common.kt:Dot]`, `[Common.kt:DoubanTag]`, `[Common.kt:Stars]`, `[Common.kt:Score]` — Metadata separator (`"·"`), `"豆瓣"` green badge, clipped 5-star rating bar (`width * score / 10f`), and formatted Douban score label.
- `[Common.kt:KeyCap]`, `[Common.kt:Hint]` — Remote-control keycap box and key-plus-description hint row.
- `[Common.kt:PosterCard]`, `[Common.kt:PosterCell]` — Focusable poster card (`default ratio = 2f/3f`, dimming + `"暂无线路"` overlay when `t.lines == 0`, wish heart badge, top-end badge) and grid cell pairing `PosterCard` with a fixed two-line title area, `Score`, and subtitle.
- `[Common.kt:PillButton]`, `[Common.kt:Chip]`, `[Common.kt:Toggle]` — Focusable pill action button, selectable option chip with optional dropdown indicator, and `28×16 dp` toggle switch indicator.
- `[Common.kt:dashedBorder]`, `[Common.kt:SectionTitle]`, `[Common.kt:Clock]`, `[Common.kt:fmtTime]`, `[Common.kt:fmtWan]`, `[Common.kt:ProgressLine]` — Rounded dashed-stroke modifier, section header, auto-refreshing `HH:mm` clock, `H:MM:SS`/`MM:SS` and `"万"` formatters, and clamped linear progress bar.
- `[Focus.kt:FocusMemory]`, `[Focus.kt:remembered]` — Per-screen/tab focus restoration state (`lastKey`, `pending`, `restored`) and `Modifier.remembered` for restoring focus to `lastKey` or an `isDefault` fallback.
- `[Focus.kt:dpadClick]`, `[Focus.kt:Focusable]` — D-pad/touch click & menu key handler (`DirectionCenter`, `Enter`, `NumPadEnter`, repeat long-press, `Key.Menu`, tap/long-press) and unified focusable container with `180ms` `EaseOut` scale (`1.08f`) and dual-stroke focus ring (`1.5dp` dark gap + `2dp` white border).
- `[Focus.kt:EdgeSpec]`, `[Focus.kt:TopAlignSpec]`, `[Focus.kt:NoScrollSpec]`, `[Focus.kt:EdgeScroll]`, `[Focus.kt:TopAlignScroll]`, `[Focus.kt:NoScroll]` — `BringIntoViewSpec` implementations and `LocalBringIntoViewSpec` providers for padded edge scrolling, row-top paging, and disabled focus scrolling.
- `[Lifecycle.kt:OnAppHidden]` — `@Composable OnAppHidden(onHide: () -> Unit, onShow: () -> Unit = {})`: lifecycle observer firing when the app moves to background (`ON_STOP`) and returns (`ON_START`).

## Invariants
- `[Art.kt:Landscape]`, `[Art.kt:Backdrop]` — Downscaled Coil `ImageRequest`s must keep distinct `memoryCacheKey` prefixes (`"tiny:${t.poster}"` for `16×24` and `"soft:${t.poster}"` for `24×36`) so blurred thumbnails never overwrite or collide with full-resolution poster entries in Coil's memory cache.
- `[Common.kt:DisplayTitle]` — Drawing is suppressed (`if (ready) drawContent()`) until `onTextLayout` finishes shrinking (`scale > 0.62f`) and optional 2-line wrapping, preventing a first-frame flash of oversized text.
- `[Common.kt:Score]` — Renders `"暂无评分"` only when `t.scoreText == null && !t.fromSource`; source-originated titles without Douban ratings render nothing.
- `[Common.kt:PosterCell]` — Focus modifiers (`FocusRequester`, `remembered`) must be supplied via `focusModifier` rather than `modifier` because `PosterCard` owns focus while the outer `Column` is non-focusable.
- `[Focus.kt:FocusMemory]`, `[Focus.kt:remembered]` — Setting `pending = true` resets `restored = false`; focus events for `"tab:"`-prefixed keys are ignored while `mem.pending` is `true` so initial window focus on the tab bar does not clobber `lastKey`; fallback `isDefault` items wait `160ms` and yield once `mem.restored` becomes `true`, while focus loss after `250ms` terminates retries as user-driven navigation.
- `[Focus.kt:dpadClick]` — `onClick` triggers on confirm `KeyUp` only if a matching `KeyDown` (`repeatCount == 0`) was received on the same element and long-press did not fire (`!longFired`); `Key.Menu` similarly requires `KeyDown` before `KeyUp`. Uses `.focusable()` + `dpadClick` instead of `Modifier.clickable` so focus is not lost after pointer input on TV emulators/devices.
- `[Lifecycle.kt:OnAppHidden]` — `onShow` runs on `Lifecycle.Event.ON_START` strictly after a preceding `Lifecycle.Event.ON_STOP` (`hidden == true`), never on initial composition start.

## Side Effects
- `[Art.kt:PosterArt]`, `[Art.kt:Landscape]`, `[Art.kt:Backdrop]` — Execute asynchronous Coil image loads (`AsyncImage`); `[Art.kt:Landscape]` also invokes `Stills.get(t)` for horizontal still lookup.
- `[Common.kt:PosterCard]` — Reads reactive `Store.wish` state to toggle the favorite heart icon.
- `[Common.kt:Clock]` — Runs an infinite `LaunchedEffect(Unit)` coroutine polling `Date()` every `15_000ms`.
- `[Focus.kt:remembered]` — Launches a coroutine calling `FocusRequester.requestFocus()` up to 10 times (`60ms` interval) and mutates `FocusMemory.lastKey`, `pending`, and `restored`.
- `[Lifecycle.kt:OnAppHidden]` — Registers and unregisters a `LifecycleEventObserver` on `LocalLifecycleOwner.current.lifecycle` via `DisposableEffect`.

## Verification
- Run: `./gradlew testDebugUnitTest`
