# UI Theme

## Overview
Visual design tokens and TV viewport scaling for the application. Provides the shared dark color palette, overscan safe-area dimensions, typography/animation constants, TV `MaterialTheme` wrapper, and fixed `960×540 dp` virtual density scaling so TV layouts remain consistent across mismatched hardware display densities.

## Interface
- `[Theme.kt:Palette]` — Singleton color token object (`Bg`, `T1`, `T2`, `T3`, `Star`, `Douban`, `Bad`, `Bili`, `Weibo`, `Ghost`, `Ghost8`, `Ghost6`, `Ghost4`, `Panel`).
- `[Theme.kt:Dimens]` — TV overscan safe-area insets (`SafeH = 48.dp`, `SafeV = 27.dp`).
- `[Theme.kt:Serif]` — `FontFamily.Serif` alias for display titles and fallback poster text.
- `[Theme.kt:EaseOut]` — `CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)` curve used for focus and UI motion.
- `[Theme.kt:AppTheme]` — `@Composable AppTheme(content: @Composable () -> Unit)`: wraps content in `TvScale`, `androidx.tv.material3.MaterialTheme` dark color scheme (`Palette.Bg` / `Palette.T1`), `LocalContentColor = Palette.T1`, and a full-size `Palette.Bg` background `Box`.
- `[Theme.kt:TvScale]` — `@Composable TvScale(content: @Composable () -> Unit)`: recomputes `LocalDensity` to map the screen onto a `960×540 dp` logical coordinate space while scaling `fontScale` by `Prefs.textScale`.

## Invariants
- `[Theme.kt:Dimens]` — TV UI coordinates follow a `960×540 dp` logical canvas (1920×1080 design pixels divided by 2, with `SafeH = 48.dp` and `SafeV = 27.dp`).
- `[Theme.kt:TvScale]` — Computes virtual density as `minOf(w / 960f, h / 540f)` where `w`/`h` are pixel dimensions derived from `LocalConfiguration` and `displayMetrics.density`, falling back to real `density` if either dimension is `<= 0f`; `fontScale` is always `LocalDensity.current.fontScale * Prefs.textScale`.
- `[Theme.kt:TvScale]` — Separate Android windows such as `Dialog` reset `LocalDensity` and must wrap their contents in `TvScale` to maintain consistent sizing.

## Side Effects
- `[Theme.kt:TvScale]` — Reads `LocalConfiguration.current`, `LocalContext.current.resources.displayMetrics.density`, and reactive `dev.personal.tv.data.Prefs.textScale`, and overrides `LocalDensity` via `CompositionLocalProvider`.
- `[Theme.kt:AppTheme]` — Overrides `LocalContentColor` via `CompositionLocalProvider` inside `androidx.tv.material3.MaterialTheme`.

## Verification
- Run: `./gradlew testDebugUnitTest`
