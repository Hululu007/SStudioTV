# audio

## Overview
Provides real-time PCM loudness processing (dialogue EQ, slow automatic gain control, night-mode dynamic range compression, and brickwall limiting) alongside persisted user audio settings and Media3 `AudioProcessor` / `DefaultRenderersFactory` integration.

## Interface
- `[AudioFx.kt:AudioFx]` — Singleton holding persisted audio toggles and Media3 playback hooks:
  - `[AudioFx.kt:AudioFx.night]` — Compose-backed `Boolean` preference for night-mode compression (default `true`, key `"night"`).
  - `[AudioFx.kt:AudioFx.level]` — Compose-backed `Boolean` preference for loudness leveling AGC (default `true`, key `"level"`).
  - `[AudioFx.kt:AudioFx.dialog]` — Compose-backed `Boolean` preference for dialogue boost EQ (default `false`, key `"dialog"`).
  - `[AudioFx.kt:AudioFx.passthrough]` — Compose-backed `Boolean` preference for audio passthrough (default `false`, key `"passthrough"`), bypassing PCM `Processor` so AVR/soundbars handle compressed tracks directly.
  - `[AudioFx.kt:AudioFx.agcDb]` — `@Volatile var agcDb: Double` (`internal set`) exposing the current AGC gain in dB for playback UI.
  - `[AudioFx.kt:AudioFx.init]` — `init(ctx: Context)` loads saved preferences from `"audio"` `SharedPreferences`.
  - `[AudioFx.kt:AudioFx.renderers]` — Builds a `DefaultRenderersFactory` with decoder fallback enabled and a `DefaultAudioSink` wired with `[AudioFx.kt:AudioFx.Processor]` when `!audioPassthrough`.
- `[AudioFx.kt:AudioFx.Processor]` — Media3 `BaseAudioProcessor` bridging PCM buffers into `LoudnessDsp` (`onConfigure`, `onFlush`, `onReset`, `queueInput`).
- `[LoudnessDsp.kt:LoudnessDsp]` — Pure-Kotlin in-place interleaved float PCM processor (`sampleRate: Int`, `channels: Int`):
  - `[LoudnessDsp.kt:LoudnessDsp.level]` / `[LoudnessDsp.kt:LoudnessDsp.night]` / `[LoudnessDsp.kt:LoudnessDsp.dialog]` — `@Volatile` per-stage runtime enable flags.
  - `[LoudnessDsp.kt:LoudnessDsp.agcGainDb]` — Read-only current AGC gain in dB.
  - `[LoudnessDsp.kt:LoudnessDsp.reset]` — Resets transient envelope, limiter gain, and biquad states (`z1`, `z2`) while retaining AGC loudness tracking.
  - `[LoudnessDsp.kt:LoudnessDsp.process]` — `process(buf: FloatArray, frames: Int)` processes interleaved PCM samples in place.

## Invariants
- `[LoudnessDsp.kt:LoudnessDsp]` Constructor requires `sampleRate > 0 && channels > 0` (`IllegalArgumentException` otherwise).
- `[LoudnessDsp.kt:LoudnessDsp.process]` Executes stages in fixed order: dialogue peaking biquad EQ (2.5 kHz, Q=0.8, +5 dB; automatically bypassed when `sampleRate < 8000`) -> slow RMS AGC (target `-20 dBFS`, clamped `[-10, +12]` dB, slew `3 dB/s`, silence gate `-50 dBFS`) -> fast night compressor (threshold `-26 dBFS`, ratio `3:1`, makeup `+5 dB`, 8 ms attack / 250 ms release) -> brickwall limiter (`ceiling = 0.89`, ~ `-1 dBFS`, 80 ms release) and final `[-1f, 1f]` clamp.
- `[LoudnessDsp.kt:LoudnessDsp.process]` Non-finite (`NaN`/`Infinity`) samples and filter/envelope states are sanitized to `0f` or safe defaults (`slowEnv` -> `-20 dBFS` power, `env` -> `1e-6`, `limGain` -> `1.0`). When all active stages are disabled, `limGain` resets to `1.0` and `buf` is left untouched.
- `[LoudnessDsp.kt:LoudnessDsp.reset]` Preserves `slowEnv` and `agcDb` across seeks and episode switches; `[AudioFx.kt:AudioFx.Processor.onFlush]` reuses and resets the existing `LoudnessDsp` if format matches and reallocates only when `sampleRate` or `channels` change.
- `[AudioFx.kt:AudioFx.Processor.onConfigure]` Accepts only `C.ENCODING_PCM_16BIT` and `C.ENCODING_PCM_FLOAT` with positive `sampleRate` and `channelCount`, throwing `UnhandledAudioFormatException` otherwise (compressed passthrough audio bypasses this processor).
- `[AudioFx.kt:AudioFx.Processor.queueInput]` Copies `@Volatile` preference `raw` values on every input buffer so mid-playback toggles take effect immediately without rebuilding ExoPlayer.

## Side Effects
- `[AudioFx.kt:AudioFx.init]` Reads `"audio"` `SharedPreferences` (`Context.MODE_PRIVATE`) and caches the `SharedPreferences` instance.
- `[AudioFx.kt:AudioFx.night]` / `[AudioFx.kt:AudioFx.level]` / `[AudioFx.kt:AudioFx.dialog]` Setters mutate Compose state, `@Volatile` fields, and asynchronously persist values via `SharedPreferences.Editor.apply()`.
- `[AudioFx.kt:AudioFx.Processor.queueInput]` Updates `AudioFx.agcDb`, grows internal scratch `FloatArray`, consumes the input `ByteBuffer`, and populates the output buffer.
- `[LoudnessDsp.kt:LoudnessDsp.process]` Mutates the caller's `FloatArray` in place and updates internal DSP filter/envelope state (`z1`, `z2`, `slowEnv`, `agcDb`, `env`, `limGain`).

## Verification
- Run: `./gradlew testDebugUnitTest`
