# Eye & Eyebrow Appearance Transfer — status (stage 1)

Statuses: IMPLEMENTED / AUTOMATED TESTED / BUILD VERIFIED / DEVICE TESTED / NOT VERIFIED.

## Problems of the old algorithm
- Photo: one TPS warp of a Reference eye patch through a feathered mask (no anatomy, no separate iris, no lid/lash regions) — "pasted eye" look.
- Video: SHAPE only — the Target's own eye is deformed; nothing comes from the Reference appearance.
- Brows: never handled; the shape warp could only push the Target brow.

## New domain package `domain/appearance` (pure Kotlin)
- `AnatomyMesh.kt` — fixed-topology anatomical meshes, piecewise-affine backward map (MeshMap), shapes helpers. IMPLEMENTED.
- `EyeAnatomy.kt` — eye anatomy (lids, corners, opening, iris, lid/lash band, periocular ring clamped below the brow), `SideEyeEditor` (per-eye width/height/tilt/lids/iris + moved control points). IMPLEMENTED.
- `EyeAppearance.kt` — Reference plate (iris removed, sclera rebuilt), polar iris texture with reconstruction of lid-hidden arcs and pupil measurement, renderer (mesh transfer of lids/lashes/sclera, independent iris with pupil size, lid shadow, harmonic colour field on the mesh with temporal smoothing, anchored grain, per-element alpha, occlusion). IMPLEMENTED.
- `Eyebrow.kt` — brow geometry/mesh, segmentation (hair matte, robust skin model), removal mask (contour + measured hair reach + dilated strands, never in the eye), skin inpainting (multi-resolution membrane + exemplar skin texture), Reference hair matte + un-mixed hair colour, shape adapter (Reference shape on Target face frame, thickness/density/length/arch/lift/tilt/colour), renderer. IMPLEMENTED.
- `FaceAppearanceTransfer.kt` — PixelSurface, ReferenceAppearance (built once), FaceAppearanceRenderer (brow segmentation on original pixels → eyes → brow removal + new brow). IMPLEMENTED.
- `AppearanceSettings.kt` — element toggles, per-eye and brow adjustments, control points, pupil size, strength. IMPLEMENTED (no UI yet).

## Verification
- Domain compiles with kotlinc (JVM). Gradle/APK: NOT VERIFIED in this stage.
- One real-photo check (two AI-generated portraits, landmarks from the same Face Landmarker model in Python, Kotlin pipeline on the JVM): iris, lashes and lids of the Reference visible on the Target, old brows removed, Reference brows drawn. Defects seen: a stair-shaped block artefact at one brow tail, the rebuilt skin under a very bushy brow is too smooth, a few hairs between the brows remain, the lid area looks slightly flat.
- Not connected to Photo/Video yet. No unit tests yet. Not tested on a device.

## Next stage
Fix the artefacts above, connect to Photo Transfer and Video Transfer, editing UI (eyes/brows panels, mask toggles, control-point dragging), tests, Gradle build, APK.
