# Advanced eye transfer & Eye Analysis (milestone 7)

## Components
| Layer | Code |
|---|---|
| Face analysis | `MediaPipeFaceAnalyzer` (now also reads landmark depth z) → `FaceFeatureExtractor.headPose` (yaw/pitch/roll) |
| Face coordinate system | `domain/eyeanalysis/FaceFrame.kt`: origin between the inner canthi, x along the intercanthal line, y up the face, x/cos(yaw), y/cos(pitch) |
| Measurements | `domain/eyeanalysis/EyeAnalyzer.kt`: canthal tilt per eye and overall, eye axis vs photo, width/height (px, mm via 11.7 mm iris), aspect ratio, interocular/intercanthal distance, iris position, gaze (12 mm eyeball), brow gap, symmetry, landmark-consistency confidence |
| Geometry | `domain/eyeshape/EyeShape.kt` (shape separated from tilt as a vertical shear, inner canthus as anchor), `EyeShapeComposer.kt` (Reference shape adapted to the Target face, manual adjustments, symmetry, brow clearance), `IrisPlacement` (CENTER / PRESERVE TARGET / PRESERVE REFERENCE with anatomical limits) |
| Eye transformation | `domain/eyeshape/EyeReshapePlanner.kt`: SHAPE = thin-plate-spline warp of the Target's own eye, border and brow pinned; SHAPE + APPEARANCE = Reference texture warped into the new shape |
| Final blending | `domain/transfer/EyeTransferEngine.kt` (unchanged algorithm; masks now via `BlendMask`) |
| Android pipeline | `data/transfer/PhotoEyeTransferProcessor.kt`: detection cache, PREVIEW (2048 px) and FULL (6144 px) renders, result measured again with Face Landmarker |
| UI | `ui/transfer/PhotoTransferScreen.kt`, `TransferControls.kt`, `EyeAnalysisScreen.kt` (new "Analysis" tab with landmark overlays) |

Canthal tilt = angle of the inner→outer corner line against the face's horizontal axis; + = outer corner higher.
The manual tilt slider is an offset from the automatic (Reference) value; 0 = neutral.

## Tests (JVM)
`app/src/test/java/com/vyra/eyetransfer/eyeshape/`: `CanthalTiltTest`, `EyeShapeTest`, `ReshapePlannerTest`
(+ the 37 transfer tests). 52/52 passed with kotlinc 1.9.24 + JUnit 4.13.2 outside Gradle.
`assembleDebug` builds successfully.

## Limitations
- Not yet verified on a real device or real photos.
- Gaze correction moves the iris by warping; parts of the iris hidden by the lid in the photo cannot be revealed.
- Making an eye much taller than the original stretches the existing sclera/iris texture.
- mm values and gaze angles rely on population averages (iris 11.7 mm, eyeball 12 mm).
- Detection Confidence is a landmark-consistency score; MediaPipe reports no per-face score.
