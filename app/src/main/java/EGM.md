# `app/src/main/java`

## Overview
Primary Kotlin and Java source root containing the first-party SStudioTV Android application (`dev`) and the CatVod binary-compatibility plugin ABI (`com`).

## Subdirectories & Boundaries
- `com`: [Third-Party Plugin Compatibility ABI](./com/EGM.md) — CatVod `Spider`/`SpiderApi`/`SpiderDebug` ABI inherited by dynamically loaded plugin JARs.
- `dev`: [First-Party Application Packages](./dev/EGM.md) — SStudioTV application runtime, data, source, spider, media, audio, LAN link, and TV/phone UI packages.
