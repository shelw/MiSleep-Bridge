# MiSleep Bridge Phase 6 — Test Results

Date: 2026-12-20  
Environment: JDK 17, Gradle 8.9 wrapper, Kotlin/JVM 2.0.21

Command:

```bash
cd /root/workspace/misleep-bridge
./gradlew --no-daemon clean test
```

Result:

```text
BUILD SUCCESSFUL
```

JUnit test totals:

| Test class | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| `SleepJsonParserTest` | 7 | 0 | 0 | 0 |
| `SleepValidatorTest` | 4 | 0 | 0 | 0 |
| `IncrementalSyncEngineTest` | 6 | 0 | 0 | 0 |
| `AdapterAndStoresTest` | 5 | 0 | 0 | 0 |
| **Total** | **22** | **0** | **0** | **0** |

The test fixture `core/src/test/resources/mock_sleep_export.json` is
explicitly marked `TEST` / `SYNTHETIC TEST DATA - NOT REAL SLEEP`.
