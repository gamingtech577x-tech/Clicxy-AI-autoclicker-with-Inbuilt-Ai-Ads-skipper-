# Cliski (Android)

**Cliski** combines **AI Auto Clicker v2** and **Universal Ad Skipper** into one unified Android app (`com.cliski`) with **every feature from both apps preserved** and a single shared Accessibility Service.

---

## Included Features

### 1. AI Auto Clicker (`com.aiautoclicker`)
- Floating draggable toolbar (`Enable Menu` / `Disable Menu`) with Vertical & Compact layouts and collapsible handle
- Draggable & resizable target area selection overlay
- On-device **Google ML Kit OCR** text matching with test mode and ambiguity detection
- **Macro Editor** with movable tap markers, cycles, delays, and actions
- Built-in **Auto Skip** module (Accessibility labels + OCR + visual ZNCC/edge template matching + Reference Crop)
- Live diagnostics panel and battery optimization keep-alive shortcut
- All unit tests preserved (`TemplateMatcherTest`, `TextMatcherTest`, `SkipTextClassifierTest`, `GeometryAndStabilityTest`)

### 2. Universal Ad Skipper (`com.adskipper.universal`)
- Accessible directly from the **Universal Ad Skipper** button on Cliski's main screen
- Multi-layer ad detection: Accessibility tree, on-device ML Kit OCR, graphical X-icon finder (`XIconDetector`), round skip-next button finder (`SkipIconDetector`), `AppInstallDetector`, `DismissVerifier`, `Safety`, and unified `Coords`
- Separate draggable compact floating menu (`FloatingMenu`)
- Full controls (`Start` / `Pause` / `Resume` / `Stop`), live statistics (`Ads detected`, `Dismiss taps`, `Ads dismissed`, `Scans`), Test Mode (ON by default), confidence threshold, timeout, max taps per ad, idle scan interval, menu opacity, and copyable debug log

### 3. Unified Integration
- **One app**: `com.cliski` (debug suffix `.debug`)
- **One Accessibility Service**: Enable **Cliski** once in Android Accessibility Settings to power both AI Auto Clicker and Universal Ad Skipper.
- Clean exit: Using **Exit** on Cliski's floating toolbar stops both engines and removes all overlays.

---

## Build Instructions

### Local Build
```bash
./gradlew testDebugUnitTest assembleDebug
```
The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### GitHub Actions (No PC Needed)
1. Open the **Actions** tab in this repository.
2. Select **Build Debug APK** → tap **Run workflow** (also runs automatically on push to `main`).
3. Download the **Cliski-debug-apk** artifact and install `app-debug.apk`.

---

## First-Time Android Setup

1. Open **Cliski**.
2. Grant **Overlay** permission (*Display over other apps*).
3. Tap **Open Accessibility Settings** → enable **Cliski** once.
4. Use **Enable Menu** / **Select Area** / **Macro Settings** / **Auto Skip** for AI Auto Clicker features, or tap **Universal Ad Skipper** to launch the full Universal Ad Skipper screen.

---

## Privacy & Authorized Use

- All screen capture frames are processed **in memory on-device only**. Nothing is uploaded.
- `FLAG_SECURE` protected windows and payment/password screens are respected and not bypassed.
