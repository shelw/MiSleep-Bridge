# MiSleep Bridge Phase 6 — Core Import Report

Date: 2026-12-20  
Build: Gradle 8.9 wrapper, Kotlin/JVM 2.0.21, JDK 17

## 1. Deliverable

New, buildable pure-Kotlin project:

```text
/root/workspace/misleep-bridge
```

Build and test:

```bash
cd /root/workspace/misleep-bridge
./gradlew clean test
```

The existing Phase 3 Android writer project
(`/root/workspace/misleep-phase3`) and its APK were not modified.

## 2. Components

### Generic intermediate model

- `SleepSession`: source, source record ID, start/end instants, start/end
  `ZoneOffset`, optional title/notes, `updatedAt`, metadata, stages.
- `SleepStage`: start, end, `SleepStageType`.
- `SleepStageType`: `AWAKE`, `LIGHT`, `DEEP`, `REM` only.

### JSON parser

`SleepJsonParser` parses `misleep-sleep-json` version 1. It validates:

- root format, version, source and exportedAt;
- ISO-8601 timestamps with explicit offsets;
- optional IANA/offset timezone and DST-correct session offsets;
- stage type enumeration;
- session bounds and stage overlap via `SleepValidator`.

Invalid sessions are skipped and reported as structured `ParseError`s; valid
sessions in the same file are retained.

### Timezone handling

- Timestamps with `+08:00` / `Z` are converted to `Instant`.
- Optional `timezone` (for example `Asia/Shanghai`) determines start/end
  `ZoneOffset`s using `ZoneId.rules.getOffset(instant)`.
- A DST test uses `America/Los_Angeles` and asserts `-08:00` at start and
  `-07:00` at end.

### Validation

`SleepValidator` detects:

- reverse session bounds;
- reverse stage bounds;
- stages outside the session;
- overlapping stages.

Contiguous stages are allowed; empty stages are allowed and never filled with
fabricated data.

### Duplicate detection

`Fingerprints.contentFingerprint()` hashes canonical health content (source,
timestamps, offsets, title, notes, sorted stages). `recordKey` uses the source
record ID when available, otherwise content fingerprint.

The engine skips duplicates by key and by content fingerprint, including
duplicate content under different source IDs. Content changes with the same
source ID keep a stable `clientRecordId` and increment `clientRecordVersion`.

### Incremental sync and state

`IncrementalSyncEngine`:

- reads pages from `SleepDataSource.readSince(cursor)`;
- writes through `SleepWriter`;
- tracks written records and cursor in `SyncStateStore`;
- stops the batch loop when the cursor does not advance;
- keeps the old cursor on write failure so a later sync retries;
- logs errors through `ErrorLog`.

`FileSyncStateStore` persists only sync metadata as JSON. `FileErrorLog` writes
JSON-lines error entries locally. Neither transmits health data.

### Future Xiaomi adapter

`SleepDataAdapter` + `AdapterRegistry` provide the extension point.
`XiaomiExportAdapter` is a reserved interface with **no implementation**.
Phase 6 does not assume any Xiaomi export file format.

## 3. Test results

`./gradlew clean test` → **BUILD SUCCESSFUL**

JUnit results:

| Test class | Tests |
|---|---:|
| `SleepJsonParserTest` | 7 |
| `SleepValidatorTest` | 4 |
| `IncrementalSyncEngineTest` | 6 |
| `AdapterAndStoresTest` | 5 |
| **Total** | **22** |

All 22 passed; 0 failures, 0 errors, 0 skipped.

Mock data is explicitly marked:

- file: `core/src/test/resources/mock_sleep_export.json`
- titles start with `TEST -`
- notes contain `SYNTHETIC TEST DATA - NOT REAL SLEEP`
- all sessions use 2025-03-01/02 test timestamps

No real Xiaomi data and no real Health Connect records were used in this
Phase 6 test suite.

## 4. Health Connect mapping design

This project does not modify the tested writer. The future bridge maps:

| Generic model | Health Connect writer |
|---|---|
| `session.start` / `session.end` | `SleepSessionRecord.startTime` / `endTime` |
| `session.startZoneOffset` / `endZoneOffset` | corresponding zone offset fields |
| `SleepStage` | `SleepSessionRecord.Stage` |
| `AWAKE` | `STAGE_TYPE_AWAKE` |
| `LIGHT` | `STAGE_TYPE_LIGHT` |
| `DEEP` | `STAGE_TYPE_DEEP` |
| `REM` | `STAGE_TYPE_REM` |
| `clientRecordId` / `clientRecordVersion` | Health Connect `Metadata` values |
| empty stages | empty stage list |

The generic engine carries the stable `clientRecordId` and incrementing
version into `SleepWriteRequest`; the future `HealthConnectSleepWriter`
implementation should use those values. It must also keep `READ_SLEEP` for
read-back verification.

## 5. Limitations and next step

- Phase 6 is a JVM core. It is not yet wired into the Android UI/Health
  Connect writer.
- The generic JSON format is not a Xiaomi export format. No Xiaomi adapter
  exists yet.
- A real Xiaomi official export is still required. When it arrives:
  1. inspect its actual structure;
  2. implement `XiaomiExportAdapter`;
  3. map it to `SleepSession`;
  4. add sanitised real-format tests;
  5. wire `SleepWriter` to the already-tested Phase 3 writer.

**Phase 6 stops here. Waiting for the real Xiaomi data copy.**
