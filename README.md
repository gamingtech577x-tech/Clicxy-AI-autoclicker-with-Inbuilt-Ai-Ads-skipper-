# ⚡ Clicxy — Advanced AI Android Automation Platform

Clicxy is an upgraded, context-aware Android automation app combining on-device OCR, visual template matching, dynamic element tracking, natural language workflows, multi-gesture macros, conditional IF/THEN rules, error recovery, history logging, Ad Skipper, and optional free-tier Gemini Vision AI.

Every major module shares a **single** `AutoClickerAccessibilityService`, **single** `ScreenCaptureService` (`MediaProjection`), and **single** ML Kit `OcrEngine` — no duplicate services or duplicate OCR engines.

---

## ✨ Implemented Features (with Individual ON / OFF Toggles)

Each feature has its own master **ON / OFF switch** inside its dedicated screen AND inside the expandable **ON/OFF** panel of the **Smart Automation Hub** on the home screen.

### Core (Preserved)
- **3-Way Run Mode**: Auto Clicker Only / Ad Skipper Only / Both (Auto-Switch on Ad)
- **AI Auto Clicker** (with guarded Fast-Tap cache, cooldowns, system chooser/Play Store protection, and auto-clearing highlight box)
- **Smart Ad Skipper** (multi-step video/interstitial/Play Store overlay ads, Ad Monitor live overlay)
- **4-Corner Screen Region Selection** (`SelectionOverlayService`)
- **Compact Resizable Floating Control Menu** (rearrangeable layouts, animated hide/unhide bubble)
- **Optional Free-Tier Gemini Vision AI** (user supplies Google AI Studio key in Settings; `₹0` free tier)
- **Dark Black + Sky Blue Shining Glass UI & Custom Theme Logo**

### Upgraded Automation Engine
1. **Dynamic Element Tracking** (`DynamicTrackingActivity`, `DynamicElementTracker`)
   - Tracks moving buttons, text, icons, regions, and image templates using normalized coordinates + spatial continuity.
   - Supports **OCR Text**, **AI Vision**, **Manual 4-Corner Region**, and **Image Template** (`TemplateMatcher` ZNCC + Sobel).
   - Displays bounding rectangles + confidence badges on the floating overlay.
   - **Ambiguity safety:** If 2+ similar elements match closely, Clicxy refuses to guess and opens a selection dialog for the user.
2. **Natural Language Automation** (`SmartAutomationActivity`, `NaturalLanguageParser`)
   - Converts plain-English commands (offline rule parser, no API key required) into structured, editable, validated `AutomationWorkflow` steps.
   - Supports repeat counts, timeouts, loading waits, image detection, swipe actions, and stop-when-disappears conditions.
   - Optional **AI Enhance** button integrates with Gemini Vision while validating output safely — never executes arbitrary AI code.
   - Flags sensitive/financial/security keywords and ambiguous commands before execution.
3. **Advanced AI Macro Studio** (`MacroEditorActivity`, `MacroFormatCodec`, `MacroRunner`)
   - Supports **Fixed Tap**, **Long Press**, **Swipe**, **OCR Match**, **Wait Text**, **Wait Image**, **Delay**, and **Repeat**.
   - Step **Edit**, **Duplicate**, **Reorder (↑/↓)**, **Delete**, per-step **ON/OFF**, live execution status badges, and **AI Create**.
   - Versioned **JSON Import / Export** via Android Storage Access Framework (`clicxy-macro-v1`).
4. **Smart OCR + Conditional Automation** (`OcrRulesActivity`, `ConditionalRulesEngine`)
   - Reuses the single ML Kit `OcrEngine` with **Exact**, **Partial**, and **Approximate** matching, optional case sensitivity, multi-phrase queries, and target regions.
   - **IF**: Text Appears / Disappears / Changes, Image Detected, Tracked Target Ready, Screen Unchanged.
   - **THEN**: Perform Tap (with safety checks), Run Saved Macro, Pause, Stop, or Notify User.
5. **AI Error Recovery Engine** (`ErrorRecoveryActivity`, `ErrorRecoveryEngine`)
   - Handles 10 explicit failure conditions (`TARGET_NOT_FOUND`, `TARGET_MOVED`, `TARGET_DISAPPEARED`, `MULTIPLE_TARGETS`, `SCREEN_CHANGED`, `ACCESSIBILITY_DISCONNECTED`, `ACTION_FAILED`, `LOW_CONFIDENCE`, `APP_UNRESPONSIVE`, `TIMEOUT`).
   - Configurable max retries, retry interval, max wait duration, auto-pause, error notifications, and recovery logs.
6. **Automation History** (`AutomationHistoryActivity`)
   - Logs timestamp, engine source, action, detection result, confidence, status, recovery attempt, and final result (capped at 500 entries for low memory).
   - Filter by status (**All / OK / Recovery / Failed**), **Export JSON**, and **Clear History**.
7. **Accessibility Protection & In-App-Only Alerts** (`TaskCleanupService`, `AutomationNotifier`)
   - Swiping Clicxy away from Recent Apps stops every engine, overlay, screen capture stream, and calls Android's `disableSelf()` so Accessibility turns OFF automatically until you re-enable it next launch.
   - All app alerts, recovery warnings, and rule notifications stay strictly inside the app (**🔔** bell icon + dismissible top banner) instead of spamming Android's notification panel.
   - Optional ON/OFF switch for **Accessibility Protection** inside **Recovery**.
8. **Multiple Saved AI Smart Goals** (`MainActivity`, `AppRepository`)
   - Save unlimited (up to 30) named AI Smart Goal presets (e.g., `"Gift Box"`, `"Add Bonus"`), switch between them in 1 tap, edit, or delete individually without overwriting your previous command.
9. **Add Image Ref Inside OCR & Rules + 10-Language Switcher + Beginner Manual**
   - **`+ Add Image Ref`** directly inside **OCR & Rules** (and fixed in **Dynamic Tracking**): pick a screenshot/image or capture the current screen, crop it, toggle ON/OFF, or delete right on screen.
   - **Top-right Language Switcher (`🌐 EN`)**: switches per-app UI across 10 languages (`en`, `hi`, `es`, `pt`, `ar`, `id`, `bn`, `fr`, `ru`, `tr`) using `AppCompatDelegate.setApplicationLocales`.
   - **Beginner-Friendly User Manual** (`OnboardingHelper`): rewritten 11-step guide explaining every feature in plain language (with **Skip** always visible and **`?`** to reopen anytime).

---

## 🛠️ Build Instructions

### Requirements
- JDK 17
- Android SDK (`compileSdk 35`, `minSdk 26`, `targetSdk 35`)
- Gradle wrapper (included)

### Local Build & Tests
```bash
./gradlew testDebugUnitTest assembleDebug
```
- Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`
- Package ID (debug): `com.clicxy.debug`

### CI Download
Push builds run automatically via GitHub Actions (**Actions** tab → latest successful **Build Clicxy-AI-autoclicker Debug APK** → download **`Clicxy-AI-autoclicker-debug-apk`**).

---

## 🔐 Permissions & Privacy

- **Accessibility Service**: Used strictly for user-authorized automation gestures (tap, long press, swipe, Back/return) and UI inspection. Automatically turned OFF when you swipe Clicxy from Recent Apps.
- **Display Over Other Apps**: Draws the floating menu, selection box, target markers, and bounding-box highlights.
- **Screen Capture (`MediaProjection`)**: Analyzed in memory only for OCR, tracking, conditional rules, and ad detection — never secretly recorded.
- **Notifications**: All app alerts, errors, and rule messages are **in-app only** (Clicxy does not prompt for `POST_NOTIFICATIONS`). Android OS strictly requires one silent `IMPORTANCE_MIN` service indicator while `MediaProjection` capture is active.
- **Internet**: Used only if you explicitly enable optional Gemini AI with your own API key.
- Clicxy blocks payment/UPI/OTP/password/system-chooser taps and avoids automating sensitive actions without explicit user confirmation.

---

## ⚠️ Known Android Platform Limitations

1. **Silent gesture recording across other apps is blocked by Android security:** Non-system apps cannot intercept raw touch coordinates inside third-party apps. Use the floating **`+ Point`** tool to capture authorized coordinates or **Macro Studio → Add Action** to configure Long Press, Swipe, Wait Text, and Wait Image steps.
2. **Offline OCR script coverage:** Bundled `com.google.mlkit:text-recognition:16.0.1` recognizes **Latin script offline** (English, Spanish, French, German, romanized text). Non-Latin scripts (e.g., Devanagari, Arabic, CJK) require additional ML Kit script dependencies — or use **`+ Add Image Ref`** inside **OCR & Rules** to match visual buttons in any language.
3. **Mandatory `MediaProjection` foreground indicator:** Android requires a foreground service notification while live screen capture is active (`ScreenCaptureService`). Clicxy sets this channel to `IMPORTANCE_MIN` / silent with no sound, vibration, or badge, and removes it immediately on Stop or swipe-from-Recents.
4. **Protected / `FLAG_SECURE` windows:** Banking, DRM video, and password screens return blank frames to `MediaProjection`, so OCR/visual tracking cannot inspect them (by Android OS design).
5. **OEM background killers & `onTaskRemoved`:** Some aggressive OEM skins kill or delay task-removal callbacks; hooking `TaskCleanupService`, `FloatingToolbarService`, `ScreenCaptureService`, and `AutoClickerAccessibilityService` covers standard Android launchers. Use **Battery Keep-Alive** on the home screen if your phone stops Accessibility while switching apps.
6. **AI API quota:** Gemini AI calls require your own free Google AI Studio key and follow free-tier rate limits. Offline automation, tracking, macros, and conditional rules work without any API key.
