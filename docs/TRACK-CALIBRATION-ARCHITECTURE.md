# Track calibration architecture

Status: **design only for the screenshot-based path; not implemented**.
The current shipped implementation is the one-dimensional manual scale
described in [ARCHITECTURE.md](ARCHITECTURE.md#7-track-calibration).

## Current implementation (0.15.1-local)

- `track/TrackCalibrationEngine.kt`: cumulative haversine distance; lane
  length `lane1Length + 2π × laneWidth × (lane − 1)`; scale =
  `expectedDistance / GPS segment`; confidence and user confirmation.
- `track/TrackAutoMatcher.kt`: distance-from-center against theoretical lane
  radii; returns a suggestion that is always confirmed by the user.
- `data/local`: `track_configs` and `track_calibrations` are separate tables;
  `parameters_json` stores method/parameters; raw `workout_route_points` are
  never modified.
- `ui/RoutePreviewView.kt`: Android Canvas preview of the raw route; no
  calibrated overlay yet.
- No OpenCV dependency, no screenshot import, no 2D similarity transform.

## Agreed target flow (to be implemented in a later phase)

1. User imports a workout-map screenshot from Mi Fitness (SAF image picker).
2. MiSleep Bridge reads the original GNSS track from its own local source
   (already imported from the Xiaomi cloud); the user does not re-upload the
   workout.
3. The screenshot's track outline supplies the **shape** (closed oval /
   lane boundaries).
4. The screenshot's Xiaomi track line supplies **orientation** and an initial
   correspondence.
5. The original GNSS points are the track to be corrected.
6. Local OpenCV extracts contours/line pixels; Kotlin geometry estimates a
   2D similarity transform (rotation, translation, uniform scale, optional
   reflection) and a residual/RMS error.
7. Android Canvas shows before/after previews; the user confirms.
8. The transform parameters and preview are saved as a new calibration row;
   the original GNSS points remain untouched and can always be re-displayed.

No cloud AI, paid map API or network upload is part of this flow.

## Accuracy limits that must be shown in the UI

- The screenshot track line and the original GNSS may come from the **same
  source**. They are not independent position references; matching one to the
  other does not prove absolute accuracy.
- Without a scale bar, known lane length, known start/finish line or another
  independent geometric constraint, only relative shape/orientation can be
  estimated. Absolute scale and absolute position must not be claimed.
- Image perspective, map rotation, cropping, labels, anti-aliasing and
  compression can bias contour extraction. The UI must show residual error
  and a confidence indicator, and require confirmation.
- A fitted oval can be ambiguous (lane count, reflection, start direction).
  The implementation must present the candidate and its assumptions, not a
  single “truth”.

## Suggested architecture (not yet added)

- `track/SimilarityTransform.kt`: pure Kotlin 2D similarity math
  (rotation/translation/uniform scale, optional reflection), residual/RMS,
  deterministic unit tests. No Android or OpenCV imports.
- `track/ScreenshotContourExtractor.kt`: interface that returns ordered
  contour points in image coordinates. OpenCV is an implementation detail
  behind this interface; it must be optional/build-flavored so the app still
  builds without it.
- `track/TrackScreenshotCalibrator.kt`: converts image points to a local
  metric frame using explicit assumptions (or flags them as relative),
  estimates the transform, and returns parameters + diagnostics.
- UI: screenshot preview, detected outline overlay, before/after Canvas
  preview, explicit limitation text, confirm/cancel.
- Storage: reuse `track_calibrations.parameters_json` with a new
  `method = "screenshot_similarity"` and a separate `preview_*` path; do not
  add columns until a migration is designed and backed up. Raw
  `workout_route_points` and the original screenshot file are immutable.

## Implementation order

1. Pure similarity math + tests (no UI wiring).
2. Screenshot import and contour extraction experiment on synthetic images;
   verify the build still works without OpenCV.
3. Preview and user confirmation; save a calibration row separately.
4. Compare against known real tracks (e.g. a measured 400 m track) and record
   limitations. Only then claim any accuracy.

Until steps 1–4 are complete, README and UI must describe this as planned and
must not advertise real-time or sub-metre accuracy.
