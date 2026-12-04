# Video Eye Transfer — status

Spec: "VYRA — Задача нейронной обработки 1 (Full Video Eye Transfer Engine)".
Statuses: IMPLEMENTED / AUTOMATED TESTED / BUILD VERIFIED / DEVICE TESTED / NOT VERIFIED.
Nothing has been DEVICE TESTED yet (no phone and no real test videos were available).

## Domain (pure Kotlin)
| Part | Code | Status |
|---|---|---|
| One Euro temporal filter (timestamps, per landmark group, strength setting) | `domain/videotracking/OneEuroFilter.kt` | IMPLEMENTED, AUTOMATED TESTED, BUILD VERIFIED |
| Face tracking: target identity, hold 150 ms / lost, re-acquisition, pose filter | `domain/videotracking/VideoFaceTracker.kt` | IMPLEMENTED, AUTOMATED TESTED, BUILD VERIFIED |
| Blink states per eye, blink / long-closure counts | `domain/videotracking/BlinkTracker.kt` | IMPLEMENTED, AUTOMATED TESTED, BUILD VERIFIED |
| Gaze: deviation from the person's median iris position, fades while lids close | `domain/videotracking/GazeTracker.kt` | IMPLEMENTED, AUTOMATED TESTED, BUILD VERIFIED |
| Head rotation: per-eye visibility 0..100 deg, measured foreshortening, weight ramps | `domain/videotracking/HeadRotation.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic), BUILD VERIFIED |
| Occlusion mask / temporal filter / compositing (also checks warp source) | `domain/occlusion/Occlusion.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic masks), BUILD VERIFIED |
| Per-frame transfer reusing EyeShapeComposer + EyeReshapePlanner + EyeTransferEngine | `domain/videotransfer/VideoFrameProcessor.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic frames), BUILD VERIFIED |
| Streaming pipeline, cancel/abort, stats, progress, YUV/rotation, A/V interleave, timeline | `domain/videorender/*` | IMPLEMENTED, AUTOMATED TESTED (fakes), BUILD VERIFIED |

## Android
| Part | Code | Status |
|---|---|---|
| MediaExtractor + MediaCodec decoder (YUV_420_888 Image -> ARGB, crop, scaling, rotation upright) | `data/video/MediaCodecFrameSource.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |
| H.264 encoder (getInputImage, original PTS, size fitted to encoder caps) + MediaMuxer MP4 + audio passthrough interleaved by PTS; unsupported audio -> clear error; partial file deleted | `data/video/MediaCodecFrameOutput.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |
| Face Landmarker VIDEO mode (3 faces, monotonic ms timestamps, Tracking Quality = detection size) | `data/video/MediaPipeVideoLandmarks.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |
| Occlusion: selfie_multiclass_256x256 segmenter on the eye region + Hand Landmarker hull | `data/video/MediaPipeOcclusionDetector.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |
| Models downloaded once at runtime (~24 MB, INTERNET permission) | `data/video/VisionModels.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED |
| Engine: preview (640 px) and export use the same pipeline; memory check -> smaller size; OOM retry at 720 px; MediaStore Movies/VYRA export; suitability check on 16 sampled frames | `data/video/VideoTransferEngine.kt` | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |
| UI: Video tab, reference/target import, metadata, states, real progress, cancel, suitability, shared settings + video settings, reset, preview Original/Result/Side by side with play/pause/seek, export, diagnostics | `ui/videotransfer/*`, `ui/navigation/AppRoot.kt`, `NavIcons.kt`, strings en/ru | IMPLEMENTED, BUILD VERIFIED, NOT VERIFIED on device |

## Tests
- `app/src/test/java/com/vyra/eyetransfer/video/`: VideoTrackingTest (11), VideoPipelineTest (13), SyntheticHead.
- Gradle `testDebugUnitTest`: 218 tests run, 217 passed, 1 failed (`MaskEditorTest.pointsCannotBeDraggedOutOfThePhoto`, NPE, mask editor code not changed by this task).
- 7 older test files (ExifOrientationTest, TestImages, ImageIntegrityTest, GeometryAndPngTest, MaskStoreTest, MaskStoreIntegrityTest + helpers) use java.awt / javax.imageio, which the Android unit-test classpath does not provide, so they do not compile under Gradle; they were set aside for that run (pre-existing problem).
- In the sandbox JUnit had to be supplied from local jars (no Maven access); the repository build file is unchanged.

## Known limitations
- Only SHAPE mode on video (Reference texture would show an open eye on every frame).
- The pose estimator cannot report more than 90 deg; at 100 deg it reads ~80. MediaPipe usually loses faces somewhere around 60-80 deg of yaw: then original pixels are kept.
- Output frames are upright (rotation applied to pixels, rotation metadata 0).
- Processing stops when the screen's ViewModel is destroyed (no foreground service).
- Speed: CPU conversion + TPS warp per frame; expect several frames per second at most on a budget phone.
- GitHub Actions: `ci/android-build.yml` must still be moved to `.github/workflows/` by hand (token cannot write there).
