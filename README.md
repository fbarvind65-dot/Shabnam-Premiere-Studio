# Shabnam Premiere Studio

A free-first, offline-first Android video editor. This is an independent project and is not affiliated with Adobe.

## Current milestone
- Native Android foundation using Kotlin and Jetpack Compose.
- Local media picker; selected media stays on the device.
- Editing workspace scaffold with preview area and separate video, audio and title timeline lanes.
- No paid API, cloud account, or subscription required.

## Roadmap
1. Project model, media import, timeline clips, trim/split and undo/redo.
2. Preview playback and timeline synchronization with AndroidX Media3.
3. Multi-track audio/video composition and transitions.
4. Color adjustments, keyframes, masks and chroma key.
5. Export pipeline, presets and device-capability checks.

A Premiere-class editor is a substantial engineering project. Features will be added and tested in stages; this initial commit is a foundation, not a claim that all advanced features are already implemented.

## Build
The GitHub Actions workflow builds a debug APK and uploads it as an artifact when the workflow runs.
