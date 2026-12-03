# Photo Eye Transfer (milestone 6)

The first real processing feature: the eyes of the **Reference Photo** are transferred onto the
**Target Photo**. The Target stays the base of the result; only the eye regions change.

## Where it is
Bottom bar tab **Transfer** (`ui/transfer/PhotoTransferScreen.kt`). The two import cards reuse the
existing activity-scoped `SourceViewModel` slots (`reference_photo`, `target_photo`), so a photo chosen
on Home is the same photo here. Each slot keeps its own storage directory (`source/`, `target_photo/`);
one photo is never used in place of the other. Identical files are refused (SHA-256).

## Pipeline
| Step | Code | Notes |
|------|------|-------|
| Detection on both photos | `MediaPipeFaceAnalyzer` (existing) | EXIF-oriented pixels, 478 landmarks incl. iris |
| Validation | `domain/transfer/TransferValidator.kt` | closed eyes, too small, head turned, eye-vs-face scale/tilt disagreement → clear error, no result |
| Reference decode | `ReferenceScale` + `ProcessingImageLoader` | decoded only at the resolution the Target eyes need (power-of-two sample), only the eye regions are copied out, bitmap released |
| Target decode | `ProcessingImageLoader` (EXIF applied), long side ≤ 6144 | made mutable, before-preview kept |
| Global alignment | `Similarity2D` from the eye corners | tilt, eye size, position; face-level similarity from both iris centres is used as a consistency check |
| Local alignment | `ThinPlateSpline` through 16 lid points + iris centre + 2 iris edge points, 12 anchors on an ellipse follow the similarity | adapts width, height, lid shape and gaze of the Reference to the Target; backward warp (no holes) |
| Fold check | `WarpField.minRelativeJacobian` | exact spline → smoothed spline → affine; otherwise `WARP_FAILED` |
| Mask | `EyeBlendMask` | spline outline of the lid opening (reuses `core/masks/Geometry`), grown by an eyelid band (more above than below, never reaching the brow), smoothstep feather |
| Colour / light | `EyeTransferEngine` | YCbCr mean/std matched on the lid skin ring; iris keeps its Reference colour (partial correction inside the opening); low-frequency luminance ratio via normalized convolution |
| Texture | `EyeTransferEngine` | high-pass energy compared; sharper Reference is softened, cleaner Reference gets matching grain |
| Blend | `EyeTransferEngine` | `out = T·(1−a·s) + W·a·s`; pixels with mask 0 keep their exact value |
| Save | `TransferResultStore` (`files/transfer_results/`), `GalleryExporter` (MediaStore `Pictures/VYRA`) | originals are only read; results live in their own directory |

## Tests (JVM)
`app/src/test/java/com/vyra/eyetransfer/transfer/`: `SimilarityTransformTest`, `ThinPlateSplineTest`,
`EyeAlignmentTest`, `TransferValidatorTest`, `EyeTransferEngineTest` (37 tests). They were compiled with
kotlinc 1.9.24 and run with JUnit 4.13.2 outside Gradle: 37/37 passed. The Android/Compose code was not
compiled in that environment; the CI workflow builds the APK.

## Known limitations
- No real-photo end-to-end test; engine tests use synthetic images and landmarks.
- Strong head turns, glasses reflections, hair over the eyes and very different expressions are not handled
  (rejected or may look imperfect). No occlusion handling yet (by design for this milestone).
- Mask band ratios, colour-correction weights and thresholds are starting values, not calibrated on data.
- Eye masks from the Mask Editor are not yet used by the transfer (it builds its own Target-side mask).
- Processing runs on the CPU in Kotlin; a 12 MP photo takes a few seconds on a low-end phone.
