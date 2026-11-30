# `app/src/main`

## Overview
Main Android application source set combining Binder AIDL interface definitions and Kotlin/Java production code.

## Subdirectories & Boundaries
- `aidl`: [AIDL IPC Definitions](./aidl/EGM.md) — Cross-process `ISpiderHost` Binder contract for the `:spider` plugin process.
- `java`: [Kotlin & Java Source Root](./java/EGM.md) — First-party application packages (`dev.*`) and CatVod plugin host ABI (`com.*`).
