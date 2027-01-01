# Architecture

This document describes the 0.15.1-local code as it exists, not a planned
end-state. See [LOCAL-AUDIT-0.15.1.md](LOCAL-AUDIT-0.15.1.md) for the audit
findings and [TRACK-CALIBRATION-ARCHITECTURE.md](TRACK-CALIBRATION-ARCHITECTURE.md)
for the unimplemented screenshot calibration design.

## Modules

| Layer | Package / path | Responsibility |
| --- | --- | --- |
| App shell | `app/src/main/java/com/misleep/bridge/*Activity.kt` | Five-tab main screen plus import, login, data-center and 7-day detail Activities |
| UI helpers | `ui/` | `Palette`, `UiTokens`, `BottomNavDock` (native-style, no glass), `Motion`, charts, route preview, Live Island and notification helpers |
| Xiaomi auth / cloud | `auth/`, `xiaomilogin/` | QR login, Keystore-encrypted cookie session, signed health API requests, sleep/heart-rate/workout parsers, FDS download/decrypt |
| Cloud runners | `integration/` | Heart-rate, workout and sleep sync orchestration, sync history and error logs |
| Import | `importer/` | Encrypted ZIP extraction, CSV/key parsing, heart-rate and sport import into the local DB |
| Local master data | `data/local/` | SQLite schema and repository (`misleep_local.db`), backup/export/merge-restore |
| Health Connect | `health/` | Sleep writer + overlap guard, local heart-rate/workout writer, 21-type TEST bridge and inspectors |
| Track calibration | `track/` | Haversine distance, lane-length math, one-dimensional manual scale, local auto-match, unused GCJ-02 utility |
| BLE | `ble/` | Standard Heart Rate Service (`0x180D` / `0x2A37`) scan/connect and local DB writes |
| Pure core | `core/` | Kotlin/JVM sleep model, validator, fingerprints, incremental sync engine, sync state/error log; 22 JVM tests |

## Data flows

### 1. Historical export ZIP

`ImportActivity` → `XiaomiExportImporter`:

1. Copy the selected URI to a private cache file.
2. Validate ZIP entry names (no absolute paths, `..` or backslashes).
3. Extract to `files/mi_exports/staging`; a wrong password or corrupt ZIP
   fails here without touching `mi_exports/current`.
4. Parse with `XiaomiFitnessCsvParser`.
5. Rotate `current` → `previous`, `staging` → `current`, save the summary.
6. `ImportActivity` then imports sport rows and heart-rate rows into
   `misleep_local.db` (source `xiaomi_export`).

The ZIP password is held in a temporary `char[]` and cleared; it is not
persisted or logged. The full extracted export remains in app-private
storage; `previous` is kept as a rollback copy.

### 2. Xiaomi cloud heart rate

`HeartRateLiveMonitor` (foreground, 60s) or `HeartRateSyncJobService`
(JobScheduler, ≥15 min) → `XiaomiHeartRateSyncRunner`:

1. Load the encrypted `XiaomiCookieSession`; validate/rotate the session via
   `XiaomiPassportClient.validateSession`.
2. Fetch `heart_rate` and `single_heart_rate` by 1-day windows with
   `next_key` pagination and retry/backoff.
3. Parse with `XiaomiHeartRateParser`: timestamp validation, bpm range,
   phone-stream `hlth.gen_*` preference, fingerprint, raw JSON retained.
4. Upsert into `heart_rate_samples` (source `xiaomi_cloud`), update the sync
   cursor/backoff and write a sync-history entry.

Heart-rate samples are **not** automatically written to Health Connect.
`HealthConnectLocalWriter.writeHeartRates` is a separate user-confirmed
action that groups local samples by local date and inserts `HeartRateRecord`s
with `misleep-xiaomi-heart-rate-<date>` IDs.

### 3. Sleep

`XiaomiSleepSyncRunner` → `XiaomiCloudSleepDataSource` →
`XiaomiCloudSleepParser` → core `IncrementalSyncEngine` →
`HealthConnectSleepOverlapGuard` → `HealthConnectSleepWriter`.

- Initial window is 30 days; incremental cursor overlaps 2 days.
- `segment_details[]` rows are expanded into sessions; `items[]` states map
  2=DEEP, 3=LIGHT, 4=REM, 5=AWAKE. State 6/unknown is skipped, not guessed.
- Stages outside the session are dropped; overlapping stages are dropped
  rather than fabricating a merged stage.
- Phone-inferred streams (`hlth.gen_*`) lose to richer wearable sessions.
- The overlap guard is read-only: if another app already covers more than
  half of the shorter interval, the insert is skipped. No foreign record is
  deleted or modified.
- Session start/end is the reported bedtime/wake interval. Stage bars are
  proportions of the stages, not a replacement for total sleep duration;
  missing segments are not invented.

### 4. Workouts and FDS GPS

`XiaomiWorkoutSyncRunner` → `XiaomiWorkoutParser` → `workouts` /
`workout_route_points`; `XiaomiFdsClient` requests a short-lived presigned
URL from `/healthapp/service/gen_download_url`, downloads only HTTPS hosts in
the Xiaomi allowlist, decrypts AES-128-CBC with the returned object key, and
`XiaomiSportGpsParser` decodes v1/v2/v3 (and best-effort) points. Coordinates
are stored as decoded; no GCJ-02 conversion is applied.

`HealthConnectLocalWriter.writeWorkouts` inserts `ExerciseSessionRecord`,
`DistanceRecord` and `TotalCaloriesBurnedRecord`, optionally with
`ExerciseRoute` if `WRITE_EXERCISE_ROUTE` is granted. If the route write is
rejected, it retries without the route and keeps the summary.

### 5. Backup / restore

`LocalHealthRepository.exportJson` writes `misleep-local-backup-v1` with raw
JSON, heart-rate rows, workouts, route points, track configs, calibrations
and sync cursors. `restoreFromJson` is a single transaction and merge-only:
missing rows are inserted; existing rows are updated only when the backup has
a newer `fetched_at`; nothing is deleted or truncated.

### 6. BLE heart rate

`BleHeartRateManager` scans for `0x180D`, connects to a user-selected device,
subscribes to `0x2A37`, parses 8/16-bit bpm, rejects values outside 20–260,
and upserts source `ble_heart_rate` into the local DB on a worker thread.
It does not write Health Connect.

### 7. Track calibration

`TrackCalibrationEngine` computes cumulative haversine distance, lane length
from the configured lane-1 length and lane width, and a single scale factor
`expected / GPS segment`. `TrackAutoMatcher` compares point distance from a
configured center with theoretical lane radii and returns a suggestion that
must be confirmed. Calibration rows are separate from `workout_route_points`;
raw tracks are never rewritten.

## Security boundaries

- HTTPS host allowlists: `account.xiaomi.com`, `sts-hlth.io.mi.com`,
  `hlth.io.mi.com`; FDS presigned URLs additionally allow
  `*.fds.api.xiaomi.com` and `*.fds.api.mi.com`. FDS downloads send no
  Cookie/account headers.
- Xiaomi session: AES-256-GCM in Android Keystore, no plaintext fallback, no
  token logging; clearing removes ciphertext and key. `passToken` is
  account-wide, not just health-read scoped.
- Android backup is disabled (`allowBackup=false`); storage access uses SAF;
  no overlay or background-location permission.
- ZIP password is not persisted; imported files and backups stay app-private
  unless the user exports them.
- Health Connect writes use `misleep-*` client IDs and never delete other
  apps' records.

## Known technical debt

1. Public debug signing key is tracked in Git; it is not a production key.
2. Heart-rate bridge is cloud polling (60s foreground, ≥15min background), not
   0–3s; no per-stage latency telemetry.
3. Screenshot/OpenCV/2D-similarity track calibration is not implemented.
4. 42 Health Connect read/write permissions are broader than the real write
   paths; the 21-type TEST bridge needs them, so trimming requires a separate
   feature decision.
5. Legacy Activities share the theme and card helper but are not fully
   redesigned.
6. No Android instrumentation tests run in this environment; real-account
   cloud, BLE and Health Connect behavior remains device-verification work.
7. SQLite schema is version 1 with an empty `onUpgrade`; future schema
   changes need additive migrations and a backup step.
8. Cloud protocol/parser files contain adapted MIT code; attribution is now
   recorded in `THIRD_PARTY_NOTICES.md`, but a line-level provenance review
   before a public release is still recommended.
