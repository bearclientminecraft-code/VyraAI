# VYRA — Advanced Eye Transfer Studio

Android app (Kotlin, Jetpack Compose). **Milestone 2: home screen, source/target material import, navigation, language.**
Eye transfer itself is NOT implemented; there are no placeholder processing buttons.

## Milestone 2
- **Home** tab: SOURCE group (Reference Photo) and TARGET group (Target Photo, Target Video), each with its own header, card and storage directory (`source/`, `target_photo/`, `target_video/`), so source and target can never overwrite each other.
- Target Video: Photo Picker (video only), byte-identical app-private copy, validation (has a video track, readable), metadata (format, resolution after rotation, duration, size) and one preview frame. No playback, no processing.
- **Bottom navigation**: Home on the left, Settings on the right.
- **Settings**: interface language Русский / English. Stored in SharedPreferences (`vyra_settings`), applied in `MainActivity.attachBaseContext` (`LocaleManager`), so it survives restarts. First launch follows the device language (ru, otherwise en). Selections stay in place when the language changes.
- All UI text and error messages are string resources (`values/`, `values-ru/`); view models hold `UiText` (resource id), never translated strings.
- The old "Prepare Source" placeholder button was removed.

## Milestone 5: eye, eyebrow and nose-bridge masks (no transfer yet)
- **Where**: Home -> Reference Photo -> **Detect Eyes** -> **Prepare eye masks** (Reference Photo only, only after a successful detection).
- **Masks** (all derived from the detector's landmarks, none from a rectangle): per eye (left/right separately) `opening` (visible eye), `iris` (iris circle clipped by the lids), `pupil` (clipped by the iris), `eyelids` (band around the opening), `surround` (whole periocular area); per side an eyebrow mask; one nose-bridge mask. Masks are anti-aliased 8-bit coverage computed from the signed distance to the outline, so lids and surround are true offsets of the eyelid curve.
- **Pupil**: the model gives no pupil. The radius is measured from pixels (luminance along 24 rays from the iris centre, Otsu threshold, median radius, so a corneal highlight does not shrink it). If the photo does not support a measurement (low contrast, tiny iris) the pupil is an ASSUMED 0.40 of the iris radius and the UI says so (`pupilSource` = MEASURED / ASSUMED_RATIO / MANUAL, also stored).
- **Eyebrows**: outline of the 10 brow landmarks. The two rows are separated geometrically (line between the two most distant points), so the result does not depend on which index list is called "upper".
- **Nose bridge**: derived from the inner eye corners and the inner brow ends (6-point outline). Its proportions (`MaskBuilder.NoseBridgeParams`: drop 0.45, bottom half-width 0.34, side inset 0.08 of the inner-corner distance) are UNCALIBRATED starting values meant to be corrected by hand. "Down" is the direction brow -> eyes, so rotated or mirrored photos work.
- **Manual correction**: select a region; tools Move / Scale (drag right-left = width, down-up = height) / Reshape (drag a control point, optional soft drag that moves neighbours, add/delete point; eye corners and brow ends are fixed corners). Eyes also have Outline / Iris / Pupil targets and sliders for lid band, surround reach and edge softness. Edits that leave the photo, cross the outline or collapse it are rejected. Undo/redo (one step per gesture), reset region, rebuild from detection. Two fingers zoom/pan. "Show masks" renders the coloured masks over the photo to judge the segmentation.
- **Saving** (`filesDir/eye_masks/`): `masks.json` + `png/<region>__<layer>.png` (8-bit grayscale, cropped to content, position in the JSON). The JSON stores the current and the automatic ("detected") outlines, the source fingerprint (SHA-256, size, EXIF orientation, oriented size) and a `transfer` block per region (bounds, centroid; eyes: outer/inner corner, axis angle, width, iris and pupil circles). Coordinates are pixels of the ORIENTED full-resolution photo (EXIF applied, origin top-left). The save is transactional (staging folder + directory swap, recovery after a crash). Masks of another photo are never applied; they stay on disk until the next save.
- **Original photo** is only read (decoding, hashing); a test checks that its bytes and timestamp stay unchanged.
- **Errors**: collapsed or self-crossing eye/brow outlines and an unusable nose-bridge geometry are reported with localized messages instead of producing a mask; detection failures (no face, eyes out of frame, ...) come from the previous stage.
- **Tests (JVM)** in `app/src/test/.../masks/`: geometry, PNG, view transform, builder (through the real `FaceFeatureExtractor`), rasterizer (nesting of layers, non-rectangular shape, area), pupil estimator, editor + history, manifest/store (round trip, EXIF 6, crash recovery, damaged/newer files, original untouched).
- **Not verified**: nothing here was compiled or run by its author (no Kotlin compiler, Gradle, Android SDK, model or photos in the authoring environment). The tests use synthetic landmarks as test input only; the algorithms were cross-checked with a separate Python re-implementation, which is not the Kotlin code. Run `gradle testDebugUnitTest` first, then check the editor on a device with several real photos (including EXIF-rotated and mirrored ones).
- **Audit update (see `docs/AUDIT_MASKS.md`)**: drags are absolute from the gesture start with a touch slop; zero-change edits create no undo step; `load` validates sizes, layer rectangles, PNG headers and paths; `save` refuses if the photo is not the one the masks were opened for; `SURROUND` always contains `EYELIDS`; CI builds the APK first. New tests: `GestureAndHistoryTest`, `MaskScenariosTest`, `MaskStoreIntegrityTest`. These were written without a Kotlin toolchain and have NOT been run yet.
- **Limits**: lid band and surround are uniform offsets of the opening (no thicker upper lid); masks are computed on the CPU, pixels x outline edges, so a very large close-up eye (several thousand px wide) can run out of memory (reported as an error); masks of a removed Reference Photo stay on disk until the next save; the editor gestures (one-finger edit, two-finger zoom) are untested on a device.

## Milestone 4: face and eye landmark detection (no transfer yet)
- **Engine**: MediaPipe Face Landmarker (`com.google.mediapipe:tasks-vision:0.10.14`, minSdk 24 — compatible with minSdk 26). 478 landmarks per face, including the iris.
- **Model file**: `face_landmarker.task` (~3.7 MB) is not committed. `downloadFaceLandmarkerModel` (app/build.gradle.kts) downloads it to `app/build/generated/models/` before assets are merged; offline, copy it there by hand. If it is missing the app shows a clear error instead of failing silently.
- **Use**: Home → photo card → **Detect Eyes**. Works for Reference and Target photos. Shows lids/outline, eye corners, iris ring + iris centre (= pupil centre), eyebrows, per-eye iris diameter and lid opening, a legend and a show/hide toggle. The overlay lives inside the zoom layer, so it follows pinch-zoom and pan, with constant line width.
- **Pupil**: the model gives the iris only; the pupil centre is taken as the iris centre and the pupil size is *not* measured (stated in the UI).
- **EXIF / orientation**: pixels come from `ProcessingImageLoader` (EXIF applied, max 1536 px long side). Landmarks are stored as normalized coordinates of the oriented photo (resolution independent). A bitmap whose shape does not match the oriented photo is rejected (`ORIENTATION_MISMATCH`).
- **Errors**: model missing, no face, eyes cut off by the frame, out of memory, unreadable image, detection failure; warnings: several faces (largest is used), small face, closed eye.
- **Code**: `domain/analysis` (types, landmark indices, `FaceFeatureExtractor`), `core/geometry` (`Coordinates`, `OverlayGeometry`), `data/analysis/MediaPipeFaceAnalyzer`, `ui/components/FaceOverlay`.
- **Tests (JVM)**: `CoordinatesTest` (normalized↔pixel, rescale between bitmap sizes, fit/letterbox, view↔image, EXIF-aware aspect check for orientations 1–8), `FaceLandmarkIndicesTest` (indices equal MediaPipe's official connection tables), `FaceFeatureExtractorTest` (landmark → features, left/right, largest face, errors, warnings, overlay placement). They use synthetic landmark lists as *test input only*.
- **Not verified here**: the detector itself has not been run on real photos or a device (no SDK/model/network in the authoring environment). Check on a device with several photos, including EXIF-rotated ones and a mirrored selfie.
- APK size grows (MediaPipe native libraries for all ABIs); add `ndk { abiFilters += "arm64-v8a" }` if only modern phones are targeted.

## Milestone 3: Configurations (presets)
- **Where**: Home → "CONFIGURATION" card → "Configurations" screen (Back button / system back return to Home).
- **Create** (automatic name "Configuration 1", 2, ... — the smallest free number; localized prefix), **save current parameters into the active configuration**, **select/load** (radio list), **rename** (trimmed, max 40 chars, unique ignoring case), **delete** (with confirmation).
- **Storage**: app-private `files/configurations/`, one JSON file per configuration (`cfg-<id>.json`) + `active.id`. Atomic writes (temp file + rename). Survives restarts; the active configuration is restored on launch. Damaged or too-new files are skipped and never deleted.
- **Format** (`ConfigurationCodec`, schemaVersion 1): `id, name, createdAt, updatedAt, modules{ eyeTransfer|philtrum|jaw|cheeks: { version, values{ key: number|boolean|string } } }`. Each module is versioned on its own; unknown modules from newer app versions are preserved. To evolve: bump `CURRENT_VERSION` and register a step in `MIGRATIONS`.
- **No media** is ever stored in a configuration (a test checks the files for path/uri/photo/video fields).
- **No fake settings**: no module defines any parameter yet, so a configuration currently stores empty modules. `ConfigurationsUiState.current` is where future editors write their parameters; "unsaved changes" is computed from it.
- Tests: `app/src/test/.../presets/PresetsTest.kt` (20 tests: JSON, naming, codec, versioning, repository, file store, restart, corruption).

## What works
- Photo Picker import (JPEG, PNG, WebP; HEIC where the device can decode it). Cancelling the picker is a no-op.
- Byte-identical app-private copy (`filesDir/source/`); the gallery original is never modified.
- Transactional replace/remove (see `docs/AUDIT.md`), integrity validation (truncated/corrupt/unsupported files rejected with clear messages).
- EXIF-corrected preview (max 2048 px, 1536 px on low-RAM devices) with pinch zoom, pan, double-tap reset, TalkBack zoom actions.
- Metadata: name, format, oriented dimensions, megapixels, EXIF orientation, size, preview size, status.
- `ProcessingImageLoader` is the only intended way for future analysis code to get pixels (original resolution or an explicit size); the UI preview type is separate.

## Upload to GitHub
1. Create an empty repository on github.com.
2. Upload everything in this folder (keep the hidden `.github` folder), or:
   `git init && git add . && git commit -m "VYRA" && git branch -M main`
   `git remote add origin <repo-url> && git push -u origin main`
   `git update-index --chmod=+x gradlew` (only needed if you want `./gradlew` on Linux/macOS)

## Build the APK with GitHub Actions
1. Open **Actions → Android Build**. It runs on every push/PR, or press **Run workflow**.
2. When it finishes, open the run → **Artifacts** → **VYRA-Android-APK** (zip containing `app-debug.apk`).
3. Unit test reports are in the artifact **VYRA-unit-test-reports**.
4. Optional: running the workflow manually also starts the emulator job (`instrumented-tests`).

## Install on the phone
Unzip, copy `app-debug.apk` to the phone, open it, allow "install unknown apps" for the app you opened it from. Debug-signed. Needs Android 8.0+ (API 26); tested target: Android 11.

## Gradle wrapper
`gradle-wrapper.jar` is a binary that could not be generated in the offline environment where this project was written, so it is **not included**. `gradlew`/`gradlew.bat` are launchers:
`./gradlew` downloads Gradle 8.9 on first use when the jar is missing. To get the official wrapper: run the workflow once and commit the files from the artifact **VYRA-gradle-wrapper**, or run `gradle wrapper --gradle-version 8.9` locally.

## Version compatibility (from the official tables; not proven by a build here)
AGP 8.5.2 needs Gradle >= 8.7 (using 8.9) and JDK 17; Kotlin 1.9.24 pairs with Compose compiler 1.5.14; compileSdk 34; Compose BOM 2024.06.00; activity-compose 1.9.0, lifecycle 2.8.3.

## Tests
- Unit tests (`gradle testDebugUnitTest`, JVM only): integrity validation on real encoded JPEG/PNG (truncation, corruption), storage transactions with injected failures, concurrency, cancellation, recovery, EXIF 1-8 pixel check, messages.
- Instrumented tests (`app/src/androidTest`, need device/emulator): EXIF 1-8 on real JPEGs through `PreviewDecoder`, import/replace/remove, corrupted/unsupported files, concurrent imports, cancellation, crash recovery, 8000x6000 image, ViewModel behaviour.

## Known limitations
- Damage inside the pixel data of a structurally complete JPEG/WebP/HEIC cannot be detected without a full decode.
- HEIC orientation handling is not verified on a device.
- Nothing in this repository has been compiled with the Android toolchain by its author yet; see `docs/AUDIT.md`. The pure-Kotlin parts of milestone 2 (`AppLanguage`, `Formatting`) were compiled and run on a JVM.
- A picked video is copied into app storage (can be large); no size limit yet.
- Video preview frame and HEIC/video codec support depend on the device.
