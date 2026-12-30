# Shabnam Premiere Studio

A free-first, offline-first native Android video editor built with Kotlin, Jetpack Compose and AndroidX Media3. It is an independent project and is not affiliated with Adobe.

## Implemented

- Import multiple local video, audio and image files using Android's document picker.
- Video preview with play/pause, playback speed, mute/volume, fit/zoom/stretch and seekable playhead.
- Multi-video timeline list with clip selection, ordering, deletion and undo for the last deleted clip.
- Trim the selected clip and export the timeline's video clips in order.
- Add background audio, preview it, control preview volume and loop it in export.
- Add an image sticker with size and nine-position placement controls.
- Add title text with color, size, bold/normal/italic style, opacity, background and nine-position placement.
- Save and reopen editable project files (.json) with media references and editing settings.
- Apply adjustable contrast, saturation and lightness enhancement to exported video clips.
- Run a bundled, offline Real-ESRGAN General x4v3 LiteRT model on a selected still image and save the 4x result to Pictures/Shabnam Premiere Studio.
- Export MP4 files locally to Movies/Shabnam Premiere Studio.
- GitHub Actions builds a debug APK and uploads it as an artifact.

## Important current limitations

This is an actively developed editor, not yet a complete Premiere-class replacement.
- Trim controls currently apply to the selected video item; the remaining video items are exported as full clips.
- Timeline lanes are a lightweight editing list; precise multi-track clip dragging and per-clip audio synchronization are not implemented yet.
- Real-ESRGAN 4x inference is currently wired for selected still images as a model-validation stage. Frame-by-frame video enhancement, audio-preserving re-encode, temporal consistency, face restoration and dedicated video denoising are not implemented yet; do not treat the current video color/contrast controls as AI restoration.
- Transitions, split-at-playhead, full undo/redo history, advanced color grading, keyframes, masks, chroma key, captions and proxy media remain planned.
- Project files store references to media selected on the device. Keep the original media files available and do not revoke their Android document permissions.
- Debug APK artifacts are for testing; a signed release build and device-level QA are still required before public distribution.

## AI model

The Android Actions build downloads a pinned 3.55 MB Real-ESRGAN TensorFlow Lite model, verifies its SHA-256 checksum, and bundles it into the APK. The current integration uses the stable TensorFlow Lite CPU interpreter and runs on-device. The first integration validates still-image inference before connecting the same frame engine to the video decoder/encoder pipeline; video-frame enhancement is not yet implemented. See `THIRD_PARTY_NOTICES.md` for licensing and provenance.

## Build

Open the repository in Android Studio or run the GitHub Actions workflow Android Debug APK. Download its Shabnam-Premiere-Studio-debug artifact to obtain the debug APK.
