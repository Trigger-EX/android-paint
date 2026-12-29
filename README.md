# android-paint

A Paint app for Android with the tools of Microsoft Paint, built around editing photos you take with the camera.

## What it does

- **Photos**: take a photo and draw on it straight away, open one from the gallery, or choose "Edit in Paint" in another app. The original photo is never overwritten.
- **Tools**: pencil, nine brushes, eraser, fill with tolerance, colour picker, text, magnifier, and 23 shapes with outline and fill styles.
- **Selections**: rectangle, free-form, all, inverted. Move, resize, rotate, flip, stamp copies, crop, cut, copy, paste, transparent selection.
- **Image**: crop, resize and skew, rotate, flip, canvas size, invert colours, black and white, plus photo adjustments (brightness, contrast, saturation, warmth, greyscale, sepia).
- **Layers**: add, duplicate, merge, reorder, hide, opacity.
- **View**: pinch to zoom, two-finger pan, rulers, gridlines, status bar, full screen.
- **Files**: PNG, JPEG, BMP, GIF, WebP and a layered project format. Share, print, set as wallpaper. Unfinished work is restored if Android closes the app.

It needs no camera or storage permission: the phone's own camera app and file picker do that work.

## Build

Needs JDK 17 or newer and the Android SDK (platform 36). Runs on Android 8.0 and up.

    ./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
    ./gradlew testDebugUnitTest

The release build is signed with the local debug key so it can be side-loaded. Set up a real signing key before publishing.

## Code map

| Path (under `app/src/main/java/com/triggerex/paint`) | Contents |
|---|---|
| `engine/` | Layers, tile-based undo, brushes, shapes, floating objects, pixel operations |
| `io/` | Loading and saving, BMP and GIF encoders, project files, autosave |
| `Editor.kt` | View model: tools, selection, commands, touch handling in picture coordinates |
| `ui/` | Canvas view (compositing, gestures) and the Compose interface |

Icons are from Google's Material Icons (Apache License 2.0).
