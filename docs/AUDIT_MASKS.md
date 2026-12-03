# Audit of masks, Mask Editor, save/load (milestone 5)

Method: code review of every file in `core/masks`, `data/masks`, `domain/masks`, `ui/masks` and the
detection chain, plus checks of the numeric assumptions with independent Python ports
(EXIF table vs Pillow `exif_transpose`, rasterizer centroid, float round trip, spline insertion).
**Nothing was compiled or run as Kotlin** (no Kotlin compiler, Gradle, Android SDK or network where this
work was done). The new tests are therefore UNRUN until `gradle testDebugUnitTest` has been executed.

## Verified by reading / independent port (not by running the app)
- EXIF 1..8: the (rotation, mirror) table gives the same pixels as Pillow for all eight values.
- Masks live in pixels of the ORIENTED full-resolution photo; detection gives normalized coordinates of
  the oriented bitmap; `FaceFeatures.imageWidth/Height` are the full oriented size, so
  normalized x w is correct at any analysis resolution.
- Float -> JSON -> Float is lossless (200 000 random values, Python port of the encode/parse path).
- Replacing a photo clears `features`; detection/import are serialized by `isLoading`.

## Defects found and fixed
| # | Defect | Fix |
|---|--------|-----|
| 1 | `MaskStore.load` accepted a manifest whose mask sets had a different size than the photo, with layer rectangles outside the photo, PNGs of another size, missing/duplicated layers, or `file` paths like `../x`. Coordinates could land on wrong pixels. | `isConsistent()`: sizes, layer set, rectangles, `png/` prefix, no `..`, PNG IHDR size == rectangle. |
| 2 | Manifest accepted eye parameters outside the editor's ranges, negative layer positions / overflowing rectangles, absurd iris radius. | Validated in `MaskManifest.decode`. |
| 3 | `save()` fingerprinted whatever photo the screen passed at click time; masks could be stored under another photo's identity. | View model remembers the fingerprint it opened for; save re-hashes and refuses on mismatch (`err_masks_wrong_photo`). |
| 4 | Drag edits were applied as per-frame deltas. At the photo edge the mask was clamped while the finger kept going; coming back, mask and finger no longer matched; rejected frames made the result depend on event count. | All drags apply TOTAL travel to the set that existed when the gesture began (`dragTranslateTo`, `dragScaleTo`, absolute `dragPoint`). Scale uses a symmetric exponential mapping. |
| 5 | A tap, jitter, or the first moments of a pinch could modify masks and create history steps. | Edits start only after the touch slop; travel is measured from where the slop was passed. |
| 6 | Zero-change edits (move 0, scale 1, point dragged onto itself, fully clamped move) still set `edited=true` and created undo steps. | No-op shortcuts in `MaskEditor`; `MaskHistory.commit` adds nothing if the gesture ended where it began. |
| 7 | Undo/redo, tool/region switch, save or a discrete edit while a gesture/slider was open could lose or mis-record that gesture. | Those actions close the open gesture first (`endGesture`); `beginGesture` closes a pending one. |
| 8 | `SURROUND` could be smaller than `EYELIDS` (lid band 0.40 vs surround 0.10), contradicting "contains all other layers". | Rasterizer uses `max(surround, lid)`. |
| 9 | CI built the APK only after unit tests passed; a failing test hid the build result. | Build + verify APK first, tests run regardless (`!cancelled()`), concurrency/timeout/permissions added. |

## Known limitations (not fixed)
- Eye "width" for lid band / surround is the bounds width of the opening, not the corner distance; for a
  face rotated inside the photo (not an EXIF case) bands get thinner/thicker. Changing it alters saved masks.
- Inserting a control point lies on the old curve, but Catmull-Rom tangents of the two neighbouring segments
  change (about 3 px in a sample outline).
- The editor overlay maps outline pixels onto the display bitmap using the full photo's aspect; the preview
  bitmap's rounded size differs by < 0.05 % (sub-pixel at screen sizes).
- A second finger arriving after an edit has begun keeps that edit (one history step); it is not cancelled.
- Gestures, the Compose canvas and the view model are untested on a device; `AndroidViewModel` logic is not
  covered by JVM tests (the pure parts it uses are).
- Nose-bridge proportions are uncalibrated; pupil is a measured/assumed estimate, not a detection.
- No real-photo detection test exists; all JVM tests use synthetic landmarks as input only.
