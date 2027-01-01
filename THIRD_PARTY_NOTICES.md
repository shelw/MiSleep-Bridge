# Third-party notices

MiSleep Bridge is MIT-licensed (see [LICENSE](LICENSE)). This file records
the third-party projects and libraries that its source or binary build
depends on or adapts. It is a compliance document, not a statement that any
upstream project endorses this project.

## Adapted source code

The following MIT-licensed projects were used as references for the
unofficial Xiaomi cloud protocol and parser behavior. Portions of the
corresponding files are adapted from them; the original copyright and
permission notices are reproduced below as required by the MIT License.

| Upstream project | License | Files with adapted portions |
| --- | --- | --- |
| [OhiyoX/xiaomi-health-connect-bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge) | MIT | `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiPassportClient.kt` (QR login, RC4/nonce/signature request flow, health API request shape) |
| [ilyasaftr/better-mi-fitness-sync](https://github.com/ilyasaftr/better-mi-fitness-sync) | MIT | `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiCloudSleepParser.kt` (segment_details parsing, phone-stream SID filtering/deduplication), `XiaomiHeartRateParser.kt` (phone-stream preference), `XiaomiWorkoutParser.kt` (sport field aliases/FDS eligibility), `XiaomiFdsClient.kt` (FDS key layout/AES object decryption) |

The GCJ-02 coordinate conversion in `track/CoordinateTransform.kt` follows
the widely published public GCJ-02 formula (common implementation pattern;
no specific upstream file was copied). It is not enabled in any display or
export path.

### OhiyoX/xiaomi-health-connect-bridge

```text
MIT License

Copyright (c) 2026 OhiyoX

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### ilyasaftr/better-mi-fitness-sync

```text
MIT License

Copyright (c) 2026 Ilyasa Fathur Rahman

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Bundled libraries

The manual build embeds the jars under `app/libs/` and `libs/runtime/`.
Their license headers are retained inside the jars; the project-level
summary is below.

| Library | Version | License |
| --- | --- | --- |
| Gson | 2.11.0 | Apache License 2.0 |
| zip4j | 2.11.5 | Apache License 2.0 |
| AndroidX Health Connect client | 1.1.0 | Apache License 2.0 |
| Kotlin standard library / coroutines | 2.0.21 / 1.7.3 | Apache License 2.0 |
| AndroidX core, lifecycle, activity, annotation, collection, concurrent-futures, savedstate, tracing, versionedparcelable | bundled versions | Apache License 2.0 |
| Guava (Android) and its transitive annotations (error_prone_annotations, failureaccess, j2objc-annotations, jspecify, jsr305, checker-qual) | 31.1-android / bundled | Apache License 2.0 |
| JUnit Jupiter (test only) | 5.10.2 | Eclipse Public License 2.0 |

Apache-2.0 license text: <https://www.apache.org/licenses/LICENSE-2.0>

## Projects consulted but not copied

`shkyyy18/mi_fitness_data_bridge` (AGPL-3.0-only), `Jenwein/mifit` (MIT),
`lyizhuo/mi-health-mcp` (MIT) and other community projects were consulted
for feature comparison and public protocol/field behavior. No source files
from those repositories are included in this project.
