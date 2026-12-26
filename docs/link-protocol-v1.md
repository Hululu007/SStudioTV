# SStudioTV LAN Link Protocol v1

Authoritative wire specification for local-network pairing, casting, remote control, bidirectional watch-history sync, and source management between **SStudioTV (TV host)** and **mobile companions (Android / iOS SwiftUI)**.

- **Protocol Version:** `1` (`LinkProtocol.PROTOCOL_VERSION`)
- **Transport:** HTTP/1.1 over LAN (cleartext RFC 1918 / local subnet, no cloud relay)
- **Encoding:** UTF-8 JSON (`Content-Type: application/json; charset=utf-8` on responses; server accepts bare `application/json` without `charset` per RFC 8259)
- **Port Range:** `9981..9991` (default `9981`, first available bound by the TV host)
- **CORS:** Deliberately omitted (`Access-Control-Allow-Origin` is **not** set) to prevent arbitrary LAN web pages from calling TV APIs. `OPTIONS *` returns `204 No Content`.

---

## 1. Service Discovery (mDNS / Bonjour)

The TV host registers a DNS-SD service using Android `NsdManager` (and compatible with Apple `NWBrowser` / Bonjour):

| Property | Value |
| --- | --- |
| Service Type | `_sstudiotv._tcp.` (`_sstudiotv._tcp` in Apple Bonjour / `NSBonjourServices`) |
| Instance Name | `SStudioTV-<deviceId[0..<4]>` |
| Port | Bound HTTP port in `9981..9991` |

### TXT Record Attributes

| Key | Description | Example |
| --- | --- | --- |
| `id` | Persistent random TV device identifier (`>= 6` chars, default 8 chars) | `a7K9m2Xp` |
| `name` | Display name (UTF-8, truncated to 48 chars in TXT) | `SStudioTV (SHIELD)` |
| `ver` | TV app version name | `0.9.16` |
| `proto` | Protocol version as decimal string | `1` |

### Address Selection & Host Formatting

- Clients **SHOULD** prefer non-loopback IPv4 addresses over IPv6 when resolving mDNS endpoints; link-local IPv6 (`fe80::/10`) without a verified HTTP probe **SHOULD** be ignored.
- All host strings from QR codes, manual input, or mDNS **MUST** pass `isSafeHost(host)`:
  - Non-empty, length `<= 253`
  - Every character in `[A-Za-z0-9.\-:]` (rejects `@`, `/`, `?`, `#`, whitespace, control chars to prevent URL injection)
- IPv6 literals containing `:` **MUST** be bracketed when constructing URLs: `http://[fe80::1]:9981`.

---

## 2. QR Code URI & Manual Address Input

### QR URI Format

```text
sstudiotv://pair?host=<url-encoded>&port=<int>&code=<url-encoded>&name=<url-encoded>&id=<url-encoded>
```

| Query Param | Required | Description |
| --- | --- | --- |
| `host` | Yes | TV LAN IP or hostname (`isSafeHost`) |
| `port` | No | Port `1..65535` (defaults to `9981`) |
| `code` | No | 6-digit pairing code |
| `name` | No | TV display name |
| `id` | No | TV `deviceId` |

### Manual Address Input Forms

`LinkQr.parseInput(raw)` accepts:
1. Full QR URI: `sstudiotv://pair?host=192.168.1.10&port=9981&code=123456&name=...&id=...`
2. HTTP(S) URL: `http://192.168.1.10:9981/` (path suffix ignored)
3. Host and port: `192.168.1.10:9981`
4. Bare host: `192.168.1.10` (defaults to port `9981`)

---

## 3. Authentication, Pairing & Anti-Spoofing

### 3.1 Auth Credentials on TV Host

The TV persists an auth record (`deviceId`, 32-char `token`, 6-digit `pairCode`, `deviceName`):
- **Rotate Pair Code:** Changes `pairCode` only; existing paired phones remain authorized.
- **Reset Pairing:** Generates a new 32-char `token` and a new 6-digit `pairCode`; all previously paired clients receive `401` and must re-pair.

### 3.2 Request Authentication

All `/api/v1/*` endpoints **except** `GET /api/v1/info` and `POST /api/v1/pair` require the paired token in one of two headers (case-insensitive header names):
- `Authorization: Bearer <token>` *(preferred)*
- `X-SStudio-Token: <token>` *(fallback)*

Tokens and pairing codes **MUST** be compared using a constant-time equality function (`constantTimeEquals`).

### 3.3 Pairing Rate Limits

`POST /api/v1/pair` enforces a sliding 60-second failure window under a single lock:
- **Per-IP limit:** `5` failed attempts per 60 seconds
- **Global limit:** `20` failed attempts per 60 seconds across all IPs
- Exceeding either limit returns HTTP `429 Too Many Requests` without checking the code.
- Spaces in `code` (e.g. `"482 910"`) are stripped before comparison.

### 3.4 Nonce Challenge-Response Proof (`GET /api/v1/info?nonce=...`)

When a paired TV changes IP via DHCP, a rogue LAN host could spoof an mDNS announcement with the same `id` TXT record to trick the phone into sending its Bearer `token`.

To prevent token exfiltration, clients **MUST** verify host ownership before updating a paired TV's `host`/`port`:

1. Client generates a fresh random `nonce` (recommended: 32 lowercase hex chars = 16 random bytes; server accepts length `8..128`).
2. Client calls `GET /api/v1/info?nonce=<nonce>` (unauthenticated, never sends `token`).
3. TV computes:
   ```text
   proof = hex_lower(HMAC-SHA256(key = UTF8(token), message = UTF8(deviceId + ":" + nonce)))
   ```
   and returns it in `DeviceInfo.proof`.
4. Client recomputes `expected` with its stored `token`, `deviceId`, and `nonce`, and verifies `constantTimeEquals(expected, proof.lowercased())`.
5. Only if verification succeeds does the client update the paired TV's stored `host`/`port`.

#### Cross-Platform HMAC-SHA256 Reference Vector

- `token`: `"tok_secret_1234567890"`
- `deviceId`: `"tv-01"`
- `nonce`: `"abc1234567890"`
- Message bytes: `"tv-01:abc1234567890"` (UTF-8)
- Expected `proof`: `5ce9582254eb559ada202616929ba88328941d53f4d5af19ab405de3b440d5fc`

### 3.5 Request Body Size Caps

Enforced **before** reading the body or running auth/JSON parsing to protect low-RAM TV boxes:

| Route | Max `Content-Length` | Oversized Response |
| --- | --- | --- |
| `POST /api/v1/subtitle` | `4,194,304` bytes (`4 MiB`) | `413 Payload Too Large` + `Connection: close` |
| `POST /api/v1/sync` | `2,097,152` bytes (`2 MiB`) | `413 Payload Too Large` + `Connection: close` |
| All other `POST`/`PUT` routes | `65,536` bytes (`64 KiB`) | `413 Payload Too Large` + `Connection: close` |

Oversized responses return `{"ok":false,"error":"payload_too_large"}` and close the TCP connection so unread bytes do not corrupt keep-alive framing.

---

## 4. HTTP Status Codes & Error Schema

| Status | Meaning | Example `error` |
| --- | --- | --- |
| `200 OK` | Request succeeded | — |
| `204 No Content` | `OPTIONS` preflight | — |
| `400 Bad Request` | Malformed JSON, missing required field, invalid command, or playback/action failure | `"invalid_json"`, `"missing_title_id"`, `"missing_cmd"`, `"missing_url"`, `"电视当前没有在播放"` |
| `401 Unauthorized` | Missing or invalid Bearer / `X-SStudio-Token` | `"unauthorized"` |
| `403 Forbidden` | Incorrect pairing code on `/api/v1/pair` | `"配对码不对"` |
| `404 Not Found` | Unknown path or method | `"not_found"` |
| `413 Payload Too Large` | Request body exceeds size cap | `"payload_too_large"` |
| `429 Too Many Requests` | Pairing rate limit exceeded | `"配对码输错次数过多，请 1 分钟后再试"` |
| `500 Internal Server Error` | Unhandled server error / UI main-thread timeout | `"internal_error"` or truncated message |

### `ApiResult`

```json
{
  "ok": true,
  "message": "已发送到电视",
  "error": null
}
```

---

## 5. Endpoint Reference & JSON Schemas

### 5.1 `GET /api/v1/info`

Unauthenticated device identification and optional HMAC challenge-response.

- **Query:** `nonce` *(optional, string length `8..128`)*
- **Response (`200` — `DeviceInfo`):**

```json
{
  "protocolVersion": 1,
  "deviceId": "a7K9m2Xp",
  "name": "SStudioTV (SHIELD)",
  "version": "0.9.16",
  "mode": "tv",
  "proof": "5ce9582254eb559ada202616929ba88328941d53f4d5af19ab405de3b440d5fc"
}
```

`proof` is omitted or `null` when `nonce` is absent or outside `8..128` characters.

---

### 5.2 `POST /api/v1/pair`

Exchange the 6-digit pairing code for the persistent Bearer token.

- **Request (`PairRequest`):**

```json
{
  "code": "482910",
  "clientName": "iPhone 16 Pro"
}
```

- **Response (`200` — `PairResponse`):**

```json
{
  "token": "32-char-random-token",
  "deviceId": "a7K9m2Xp",
  "name": "SStudioTV (SHIELD)",
  "version": "0.9.16",
  "protocolVersion": 1
}
```

- **Errors:** `400` (`invalid_json`), `403` (`配对码不对`), `413`, `429`.

---

### 5.3 `GET /api/v1/status` *(Auth Required)*

Returns the TV's current navigation route, media volume, and active playback session (if on `"player"`).

- **Response (`200` — `TvStatus`):**

```json
{
  "route": "player",
  "volume": {
    "level": 8,
    "max": 15,
    "muted": false
  },
  "playback": {
    "titleId": "35202793",
    "titleName": "漫长的季节",
    "poster": "https://img3.doubanio.com/view/photo/m_ratio_poster/public/p2890123456.jpg",
    "ep": 3,
    "epName": "第3集",
    "epText": "第 3 集",
    "episodeCount": 12,
    "posMs": 420000,
    "durMs": 3600000,
    "playing": true,
    "speed": 1.0,
    "phase": "PLAYING",
    "status": null,
    "fail": null,
    "lineKey": "siteA|4K",
    "lineName": "站点A · 4K",
    "nextName": "第4集",
    "lines": [
      {
        "key": "siteA|4K",
        "siteName": "站点A",
        "flag": "4K",
        "direct": true,
        "epCount": 12,
        "failed": false
      }
    ],
    "episodes": [
      { "index": 1, "name": "第1集" },
      { "index": 2, "name": "第2集" }
    ]
  }
}
```

- `route`: `"main"`, `"detail"`, `"player"`, `"search"`, `"live"`, or `"other"`.
- `lines`: up to 40 ordered `LineSummary` entries.
- `episodes`: up to 200 `EpSummary` entries (1-based `index`).
- `playback`: `null` when not actively in a player session.

---

### 5.4 `POST /api/v1/cast` *(Auth Required)*

Cast a title to the TV for direct playback or detail preview.

- **Request (`CastRequest`):**

```json
{
  "title": {
    "id": "35202793",
    "name": "漫长的季节",
    "year": 2023,
    "region": "中国大陆",
    "kind": "SERIES",
    "genres": ["剧情", "悬疑"],
    "score": 9.4,
    "oneLiner": "桦林往事",
    "poster": "https://img3.doubanio.com/...",
    "dtype": "tv",
    "origName": "",
    "ratingCount": 900000,
    "desc": "完整简介",
    "director": "辛爽",
    "cast": ["范伟", "秦昊"],
    "totalEps": 12,
    "airedEps": 12,
    "schedule": null,
    "minutes": 0,
    "full": true
  },
  "titleId": "35202793",
  "ep": 3,
  "epName": "第3集",
  "posMs": 65000,
  "action": "play"
}
```

- At least one of `titleId` (non-blank) or valid `title` must be present. Sending the full `title` object ensures the TV can open/play titles not yet cached in its local catalog.
- `kind` enum values: `"SERIES"`, `"MOVIE"`, `"VARIETY"`, `"ANIME"`, `"DOC"`.
- `ep`: 1-based episode number (clamped to `>= 1`).
- `posMs`: `-1` to use TV's stored resume logic, or `>= 0` milliseconds to start at a specific timestamp.
- `action`: `"play"` (default) or `"detail"`.
- **Response (`200` or `400` — `ApiResult`).**

---

### 5.5 `POST /api/v1/control` *(Auth Required)*

Send a remote-control command to the TV.

- **Request (`ControlRequest`):**

```json
{
  "cmd": "seek_by",
  "posMs": null,
  "deltaSec": 15,
  "ep": null,
  "epName": null,
  "lineKey": null,
  "speed": null,
  "query": null,
  "volume": null
}
```

#### Supported `cmd` Values

| `cmd` | Required / Optional Fields | Requires Active Player | Behavior |
| --- | --- | --- | --- |
| `toggle_play` | — | Yes | Toggle play / pause |
| `play` | — | Yes | Resume playback |
| `pause` | — | Yes | Pause playback |
| `seek_to` | `posMs` (required) | Yes | Seek to absolute position (ms) |
| `seek_by` | `deltaSec` (default `15`) | Yes | Relative seek (positive forward, negative rewind) |
| `next_ep` | — | Yes | Play next episode (errors if `nextName == null`) |
| `prev_ep` | — | Yes | Play previous episode (errors on first episode) |
| `select_ep` | `ep` (required, `>= 1`), `epName` (optional) | Yes | Switch to specific episode |
| `discover_lines` | — | Yes | Trigger line discovery across configured sites |
| `switch_line` | `lineKey` (required) | Yes | Switch playback to matching `LineSummary.key` |
| `retry` | — | Yes | Retry current stream |
| `set_speed` | `speed` (default `1.0`, clamped `0.5..3.0`) | Yes | Set playback rate |
| `vol_up` | — | No | Raise media stream volume |
| `vol_down` | — | No | Lower media stream volume |
| `vol_mute` | — | No | Toggle media stream mute |
| `vol_set` | `volume` (required, clamped `0..max`) | No | Set absolute media volume |
| `back` | — | No | Navigate back |
| `home` | — | No | Return to TV home screen |
| `search` | `query` (optional) | No | If empty, opens search UI; otherwise searches catalog/Douban and opens first match detail |

- **Response (`200` or `400` — `ApiResult`).**

---

### 5.6 `POST /api/v1/sync` *(Auth Required, Body Cap 2 MiB)*

Bidirectional state synchronization of watch progress, wish list, hidden ("not interested") list, and associated `Title` metadata.

- **Request (`SyncPayload`):** Client's sanitized local snapshot (empty body `{}` or `""` is accepted as an empty `SyncPayload`).
- **Response (`200` — `SyncPayload`):** TV's post-merge snapshot for the client to merge back locally.

```json
{
  "progress": [
    {
      "titleId": "35202793",
      "ep": 3,
      "positionSec": 980,
      "durationSec": 2700,
      "lastWatched": 1732950000000,
      "line": null,
      "pinned": false,
      "epName": "第3集",
      "named": false,
      "nextName": "第4集",
      "resume": null,
      "hiddenFromContinue": false
    }
  ],
  "wish": ["35202793"],
  "wishOps": {
    "35202793": { "present": true, "at": 1732950000000 }
  },
  "hidden": [],
  "hiddenOps": {},
  "titles": []
}
```

See **Section 6** for deterministic merge rules.

---

### 5.7 TV Source Management *(Auth Required)*

#### `GET /api/v1/sources`
Returns the TV's currently selected source URL and full list of configured TVBox sources.

- **Response (`200` — `SourcesResponse`):**

```json
{
  "currentUrl": "https://example.com/config.json",
  "list": [
    { "name": "默认源", "url": "https://example.com/config.json" }
  ],
  "added": null
}
```

#### `POST /api/v1/sources/add`
Downloads, decodes, validates (including expanding multi-depot `{"urls":[...]}` configs), and appends new source(s) to the TV. Uses a 40s server-side timeout (clients should use a `>= 45s` read timeout).

- **Request (`AddSourceRequest`):**
```json
{
  "url": "https://example.com/config.json",
  "name": "备用源",
  "select": true
}
```
- **Response (`200` — `SourcesResponse`):** Includes `added: [SourceEntry]`.

#### `POST /api/v1/sources/select`
Switches the active TV source.
- **Request (`SelectSourceRequest`):** `{"url": "https://example.com/config.json"}`
- **Response (`200` — `SourcesResponse`)** or `400` if URL is not in TV's list.

#### `POST /api/v1/sources/remove`
Removes a source from the TV.
- **Request (`RemoveSourceRequest`):** `{"url": "https://example.com/config.json"}`
- **Response (`200` — `SourcesResponse`)** or `400` if URL is not in TV's list.

---

## 6. `LinkSync` Deterministic Bidirectional Merge Rules

Both TV and mobile clients run the exact same pure function `LinkSync.merge(local, remote)` so that a single request/response round-trip converges both devices to identical state.

### 6.1 Wire Sanitization (`sanitizeForWire`)

Before sending `Progress` over the wire (and when inserting a brand-new remote `Progress` locally), strip device-local playback hints so incompatible site keys or jar spiders are never leaked across devices:

```text
line   = null
pinned = false
resume = null
```

### 6.2 Title Metadata Merging

For each valid remote `Title` (`id` and `name` non-blank, required fields non-null):
1. If not present locally: insert `remote`.
2. If local has `full == true` and remote has `full == false`: **never downgrade** `full`; keep local while merging:
   - `score = remote.score ?? local.score`
   - `ratingCount = max(remote.ratingCount, local.ratingCount)`
   - `poster = local.poster ?? remote.poster`
   - episode progress via `local.withEpsFrom(remote)`
3. Otherwise: take `remote` with `poster = remote.poster ?? local.poster` and `remote.withEpsFrom(local)`.

### 6.3 Progress Merging

For each remote `Progress` with non-blank `titleId`:
1. If not present locally: insert `sanitizeForWire(remote)`.
2. If `remote.lastWatched > local.lastWatched`:
   - Determine `sameEp` using episode-identity comparison (`sameEpisode(local, remote.ep, remote.epName, titleName)`).
   - Take `remote`, preserving local `line`, `pinned`, and `resume` **only if `sameEp == true`**; otherwise clear them (`null`, `false`, `null`).
3. Otherwise (`remote.lastWatched <= local.lastWatched`): keep local unchanged.

### 6.4 `wish` and `hidden` Tombstone CRDT (`mergeList`)

Each set (`wish`, `hidden`) maintains a companion map of `id -> SyncOp(present: Bool, at: Int64)` (epoch milliseconds):
1. **Legacy Baseline:** Any `id` appearing in `localList` (or `remoteList`) without an entry in `localOps` (or `remoteOps`) is synthesized as `SyncOp(present: true, at: 1)`.
2. **Per-ID Resolution:** Over the union of all IDs in lists and op maps:
   - Higher `at` wins.
   - Equal `at` tie-break: `present = true` wins over `false` (`lo.present || ro.present`) to avoid accidental deletion on same-millisecond conflicts.
3. **Ordering:** Filter to `present == true`, sort descending by `op.at`, then ascending by deterministic `orderIndex` (local list order first, then unseen remote list order).

### 6.5 Symmetric `wish` / `hidden` Mutual Exclusion

A title cannot simultaneously be in both `wish` ("想看") and `hidden` ("不感兴趣"):
1. Filtering `finalWish`: for each `id` in `mergedWish`, if `hiddenOps[id]` has `present == true` and (`wishOps[id] == nil || hiddenOps[id].at >= wishOps[id].at`), then `hidden` wins: exclude `id` from `finalWish` and record `wishOps[id] = SyncOp(present: false, at: hiddenOps[id].at)`.
2. Filtering `finalHidden`: for each `id` in `mergedHidden`, if `wishOps[id]` has `present == true` and (`hiddenOps[id] == nil || wishOps[id].at > hiddenOps[id].at`), then `wish` wins: exclude `id` from `finalHidden` and record `hiddenOps[id] = SyncOp(present: false, at: wishOps[id].at)`.

Notice that the tie condition (`h.at >= w.at` vs `w.at > h.at`) is strictly complementary, guaranteeing mutual exclusion and identical convergence on both endpoints.
