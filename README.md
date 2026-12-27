# Clicxy-AI-autoclicker (Android)

**Clicxy-AI-autoclicker** is a single unified Android app (`com.clicxy`) combining **AI Auto Clicker** and **Universal Ad Skipper** on one shared engine, one screen capture session, one Accessibility Service, and one resizable & rearrangeable floating toolbar.

---

## Features

### Unified System (No Conflicts)
- **One `ScreenCaptureService` (`MediaProjection`)**: Shared safely in memory with both Auto Clicker and Smart Ad Skipper using a monotonic frame sequence counter — both can run **simultaneously** without revoking each other's capture.
- **One `AccessibilityService`**: Enable **Clicxy-AI-autoclicker** once in Android Accessibility Settings to power tapping, macros, and ad detection.
- **Smart Coordination**: When Ad Skipper detects an active ad, Auto Clicker / Macro tapping automatically pauses/yields until the ad is dismissed, then resumes automatically.
- **One Floating Toolbar**: The **Skip** button directly toggles the full Smart Ad Skipper engine (no second overlay menu).

### Resizable & Rearrangeable Floating Toolbar
- Compact default footprint (`2 col`, `82%` size) with saved screen position across restarts
- **Instant layout switcher**: Tap `1C` / `2C` / `3C` / `RW` on the toolbar header to cycle between 1-column, 2-column, 3-column, and horizontal row layouts
- **Live corner resize handle (`◢`)**: Drag diagonally to scale smoothly from `60%` to `145%` (labels auto-hide when tiny)
- **Long-press drag-to-reorder**: Hold any button (~350 ms) and drag it over another slot to rearrange and save your custom order
- **Settings controls**: Layout selector, size slider, icons-only toggle (`Show button labels`), and `↑`/`↓` button reorder list with reset

### Automation & Ad Skipping
- **AI Auto Clicker**: Draggable/resizable target area selection, on-device ML Kit OCR matching with ambiguity rejection & Test Mode, Macro Editor with movable tap markers, cycles, and delays
- **Unified Smart Ad Skipper (`Auto Skip`)**: Full multi-layer detection (Accessibility tree + ML Kit OCR + `XIconDetector` + `SkipIconDetector` + `AppInstallDetector` + `DismissVerifier` + `Safety` + `Coords` + optional custom ZNCC/Edge Reference Icon templates), Start/Pause/Resume/Stop controls, live stats, tuning sliders, scan region selector, Test Mode (ON by default), and copyable debug log

---

## Build Instructions

### Local Build
```bash
./gradlew testDebugUnitTest assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`.

### GitHub Actions
Push to `main` or manually run **Build Clicxy-AI-autoclicker Debug APK** under the **Actions** tab and download **Clicxy-AI-autoclicker-debug-apk**.

---

## Privacy & Authorized Use
- Screen capture frames are processed strictly in memory on-device only. Nothing is uploaded.
- `FLAG_SECURE` protected windows and payment/password screens are respected and not bypassed.
