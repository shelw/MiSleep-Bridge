# MiSleep Bridge — Phase 6 Core

Phase 6 is a pure Kotlin/JVM core for importing generic sleep data into the
MiSleep Bridge pipeline. It is deliberately separated from the Android app and
from the already-tested Health Connect writer in `/root/workspace/misleep-phase3`.

The existing Phase 3 Android writer, APK and test results are **not modified**
by this project.

## What is implemented

- `SleepSession` / `SleepStage` source-independent model
- `SleepStageType`: `AWAKE`, `LIGHT`, `DEEP`, `REM` only
- Generic JSON parser with strict timestamp and timezone handling
- Session/stage validation: ordering, bounds, no stage overlap
- Stable content fingerprint and Health Connect `clientRecordId`
- Duplicate detection across repeated syncs, duplicate IDs and duplicate content
- Incremental sync engine with cursor-based `SleepDataSource`
- Persistent sync state (`FileSyncStateStore`) and JSON-lines error log
- `SleepWriter` boundary for the existing Health Connect writer
- `SleepDataAdapter` registry and reserved `XiaomiExportAdapter` interface

## Build and test

Requirements: JDK 17. The Gradle wrapper is included.

```bash
./gradlew test
```

Run all tests:

```bash
./gradlew clean test
```

Result at the time of writing: **22 tests, 0 failures, 0 errors**.

## Generic JSON format

This is MiSleep Bridge's own interchange format, **not** an assumed Xiaomi
format. A future Xiaomi adapter must translate the real official export into
this model or directly into `SleepSession` objects.

```json
{
  "format": "misleep-sleep-json",
  "version": 1,
  "source": "mock-test",
  "exportedAt": "2025-03-02T10:00:00+08:00",
  "sessions": [
    {
      "id": "mock-sleep-1",
      "start": "2025-03-01T01:00:00+08:00",
      "end": "2025-03-01T02:30:00+08:00",
      "timezone": "Asia/Shanghai",
      "updatedAt": "2025-03-02T10:00:00+08:00",
      "title": "TEST - MiSleep Bridge synthetic sleep session",
      "notes": "SYNTHETIC TEST DATA - NOT REAL SLEEP - safe to delete",
      "stages": [
        {
          "start": "2025-03-01T01:00:00+08:00",
          "end": "2025-03-01T01:10:00+08:00",
          "type": "AWAKE"
        }
      ]
    }
  ]
}
```

Rules:

- `source`, `start`, `end` and root `exportedAt` are required.
- Timestamps must be ISO-8601 with an explicit offset (or `Z`).
- `timezone` is optional. When present, it determines the session's
  `startZoneOffset`/`endZoneOffset` and therefore handles DST correctly.
- When `timezone` is absent, offsets come from the timestamp strings.
- `updatedAt` falls back to root `exportedAt` when omitted.
- `stages` may be empty. An empty stage list is a session-only import; stages
  are never fabricated.
- Unknown stage types are rejected; they are not silently mapped.
- `stages` must be within the session and must not overlap.

## Duplicate and incremental behavior

`Fingerprints.contentFingerprint()` hashes only health-relevant fields:
source, start/end, session offsets, title, notes and sorted stage timestamps/types.

`IncrementalSyncEngine`:

1. loads `SyncState` for the source;
2. reads a batch from `SleepDataSource.readSince(cursor)`;
3. skips sessions whose key or content fingerprint was already written;
4. updates a known source record ID with `clientRecordVersion + 1` and the same
   `clientRecordId` when content changed;
5. writes new/changed sessions through `SleepWriter`;
6. advances the cursor only when the batch had no write failures;
7. persists state and appends retryable errors to `ErrorLog`.

`FileSyncStateStore` stores only sync metadata, never health records.
`FileErrorLog` writes one JSON object per line and never sends data anywhere.

## Health Connect boundary

Phase 6 does **not** modify or rebuild the Phase 3 Android app. The tested
writer is bridged by `SleepWriter`; a future implementation maps:

| Generic model | Existing Health Connect writer input |
|---|---|
| `session.start` / `session.end` | `SleepSessionRecord.startTime` / `endTime` |
| `startZoneOffset` / `endZoneOffset` | `SleepSessionRecord` zone offsets |
| `SleepStage.start/end/type` | `SleepSessionRecord.Stage` with `AWAKE/LIGHT/DEEP/REM` |
| `clientRecordId` | `Metadata.clientRecordId` |
| `clientRecordVersion` | `Metadata.clientRecordVersion` |
| empty `stages` | `stages = emptyList()`; do not fabricate stages |

The writer still requires the already-verified `WRITE_SLEEP`/`READ_SLEEP`
authorization and should keep the Phase 3 read-back verification.

## Future Xiaomi adapter

`XiaomiExportAdapter` extends `SleepDataAdapter` and currently has **no
implementation**. Once a real official export is available:

1. inspect its actual file format;
2. implement `XiaomiExportAdapter` to parse only that verified format;
3. emit `SleepSession` or the generic JSON model;
4. register it in `AdapterRegistry`;
5. add tests from the real (or sanitised) sample;
6. only then wire `SleepWriter` to the existing Phase 3 writer.

No Xiaomi export layout is assumed in Phase 6.

## Source layout

```text
core/src/main/kotlin/com/misleep/bridge/core/
  model/       SleepSession, SleepStage, SleepStageType
  json/        SleepJsonParser, ParseResult, JsonSleepDataSource
  validation/  SleepValidator
  sync/        IncrementalSyncEngine, state, writer/source interfaces, error log
  adapter/     SleepDataAdapter, Registry, reserved XiaomiExportAdapter
  util/        Fingerprints
core/src/test/kotlin/  JUnit tests
core/src/test/resources/mock_sleep_export.json
```
