# Video Eye Transfer — status

Spec: "VYRA — Задача нейронной обработки 1 (Full Video Eye Transfer Engine)".
Statuses: IMPLEMENTED / AUTOMATED TESTED / BUILD VERIFIED / DEVICE TESTED / NOT VERIFIED.

## Stage 1 — done (domain layer, pure Kotlin)
| Part | Code | Status |
|---|---|---|
| Temporal filter (One Euro, per landmark group, timestamps) | `domain/videotracking/OneEuroFilter.kt` | IMPLEMENTED, AUTOMATED TESTED |
| Face tracking: target identity, hold (150 ms) / lost, re-acquisition, pose filter | `domain/videotracking/VideoFaceTracker.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic landmarks) |
| Blink: OPEN / PARTIALLY_CLOSED / CLOSING / CLOSED / OPENING, blink + long-closure counts, per eye | `domain/videotracking/BlinkTracker.kt` | IMPLEMENTED, AUTOMATED TESTED |
| Gaze: eye movement = deviation from the person's median iris position; fades while lids close | `domain/videotracking/GazeTracker.kt` | IMPLEMENTED, AUTOMATED TESTED |
| Head rotation: per-eye visibility (far eye: yaw + nose-over-inner-corner test; near eye up to ~100), measured foreshortening, weight ramps | `domain/videotracking/HeadRotation.kt` | IMPLEMENTED, AUTOMATED TESTED (0..100 deg, both sides, synthetic) |
| Occlusion mask, temporal filter (instant attack, 80 ms release), compositing (also checks warp source) | `domain/occlusion/Occlusion.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic masks) |
| Per-frame transfer reusing EyeShapeComposer + EyeReshapePlanner + EyeTransferEngine | `domain/videotransfer/VideoFrameProcessor.kt` | IMPLEMENTED, AUTOMATED TESTED (synthetic frames) |
| Streaming pipeline (decode -> landmarks -> track -> occlusion -> transfer -> encode), cancel/abort, stats, progress | `domain/videorender/VideoRenderPipeline.kt` | IMPLEMENTED, AUTOMATED TESTED (fakes) |
| YUV420 <-> ARGB (any strides), rotation, A/V interleave rule, timeline (fps, VFR, even output size) | `domain/videorender/FramePixels.kt`, `VideoRenderPipeline.kt` | IMPLEMENTED, AUTOMATED TESTED |
| FaceFrame/EyeShapeComposer: `minCos` parameter (video corrects yaw beyond 45 deg; photo unchanged) | `domain/eyeanalysis/FaceFrame.kt`, `domain/eyeshape/EyeShapeComposer.kt` | IMPLEMENTED |
| headPose: exact profile (90 deg) no longer returns null | `domain/analysis/FaceFeatureExtractor.kt` | IMPLEMENTED, AUTOMATED TESTED |

Tests: `app/src/test/java/com/vyra/eyetransfer/video/` — `VideoTrackingTest` (11), `VideoPipelineTest` (13),
`SyntheticHead` (synthetic 3D head with known yaw). 24/24 pass with kotlinc 1.9.24 + JUnit 4.13.2 outside Gradle.
They check the math on synthetic landmarks, NOT quality on real video.

Measured on the synthetic head (visibility used as transfer weight):
yaw 0/15/30: both eyes 1.0; 45: far 0.18, near 1.0; 60/75: far 0, near 1.0; 90: estimate 90, both 0 (exact profile, eye width ~0);
100: estimator folds back to 80 (cannot report >90), far 0, near 0.28.

## Stage 2 — NOT DONE (next)
1. Android data layer: `MediaCodec` decoder (YUV_420_888 Image -> ARGB, rotation, quality scaling), H.264 encoder
   (`getInputImage`, original PTS), `MediaMuxer` with audio passthrough (AvInterleave), unsupported audio -> clear error,
   temp file deleted on cancel/failure, MediaStore export to Movies.
2. MediaPipe Face Landmarker in VIDEO mode (`detectForVideo`, numFaces 3) as `LandmarkSource`.
3. Occlusion detector: MediaPipe ImageSegmenter `selfie_multiclass_256x256` (body-skin/clothes vs face-skin) + HandLandmarker hull,
   models downloaded at runtime into filesDir (keeps the APK ~25 MB; needs INTERNET permission); without models -> occlusion OFF with a warning.
4. Suitability analysis before rendering (sampled frames: face rate, yaw range, hands, resolution, memory).
5. UI: Video tab (Reference photo + Target video, metadata, states Ready/Analyzing/Tracking/Processing/Rendering/Completed/Failed/Cancelled,
   real progress), preview render (same pipeline, low resolution) with Original/Result/Side-by-side, play/pause/seek,
   shared shape settings with Photo transfer + Processing/Tracking quality, Occlusion, Temporal smoothing, Reset, export with Cancel.
6. Gradle build, Gradle unit tests, APK upload; GitHub Actions file still in `ci/android-build.yml` (token cannot write `.github/`).
7. Device scenarios 1–13 of the spec: NOT VERIFIED.
