# Audit of milestone 1

## Bugs found
1. `promote()` deleted the stored image before the new one was committed (data loss on failure).
2. Fixed temp name `import.tmp`: two imports could overwrite each other's data.
3. Validation only read image bounds: truncated/corrupt files were accepted.
4. No serialization between import / remove / load; the ViewModel could start overlapping operations.
5. Cancellation during the copy left a temp file and the copy loop never checked for cancellation.
6. Old and new preview bitmaps could be alive at the same time; OOM during rotation was not handled; a failed preview decode was silent.
7. The preview type and any future processing input were not separated (risk of analysing the downscaled preview).
8. `kotlinx-coroutines` was used without being declared (only transitive).
9. Missing `gradlew`/`gradlew.bat`; GIF/BMP and other formats were not rejected explicitly.
10. UI: no zoom, fixed 320 dp preview, red error text below 4.5:1 contrast, touch targets < 48 dp, no live-region announcements.

## Fixes
See README. Storage uses a pointer file swapped atomically after the new blob is in place; old blobs are deleted only afterwards; `recover()` repairs crashes; one `Mutex` serializes repository operations; `ImageIntegrity` walks JPEG markers / PNG CRCs / WebP size / HEIF boxes; a down-sampled test decode follows; `PreviewImage` (UI) and `ProcessingImage` (analysis) are distinct types.
