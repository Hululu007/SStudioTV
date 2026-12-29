# spider (AIDL)

## Overview
Defines the AIDL Binder IPC contract exposed by the isolated `:spider` plugin host process to the UI process for invoking third-party CatVod spider plugins and coordinating local proxy port ownership.

## Interface
- `[ISpiderHost.aidl:ISpiderHost]` — AIDL Binder interface for cross-process spider execution and proxy port control.
- `[ISpiderHost.aidl:ISpiderHost.call]` — `String call(String jar, String md5, String key, String api, String ext, String method, in List<String> args)`: invokes a spider method in the plugin process and returns a prefixed response string.
- `[ISpiderHost.aidl:ISpiderHost.port]` — `int port()`: ensures the local proxy is running and returns its listening port.
- `[ISpiderHost.aidl:ISpiderHost.releasePort]` — `void releasePort()`: instructs the plugin process to release port `9978` when the UI moves to the background.
- `[ISpiderHost.aidl:ISpiderHost.shutdown]` — `void shutdown()`: releases port `9978` and terminates `:spider` cleanly when switching sources or clearing plugin cache.

## Invariants
- `[ISpiderHost.aidl:ISpiderHost.call]` Return string must be prefixed with `'0'` + payload on success, `'1'` + error message on failure, or `'F'` + file path when the payload is spilled to disk.
- `[ISpiderHost.aidl:ISpiderHost.call]` The `args` list is a one-way `in List<String>` Binder parameter.
- `[ISpiderHost.aidl:ISpiderHost.releasePort]` Must relinquish port `9978` on backgrounding so a system-frozen plugin process does not hold the port unresponsive and block external plugin port probes for up to 30 seconds.

## Side Effects
- None (pure AIDL interface contract; runtime side effects live in concrete Binder service/client implementations).

## Verification
- Run: `./gradlew testDebugUnitTest`
