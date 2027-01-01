# Skyride Android — Complete Open-Source Bundle & Architecture Guide

This archive contains **100% of the source code, Gradle build scripts, resources, unit tests, CI workflow, and built signed APKs** for **Skyride Android** (package `com.skyride.app`, latest version `3.1.0`).

It is structured so any developer or AI assistant can immediately understand every file, modify it, run unit tests, and build a new signed APK.

---

## 1. Archive Contents

### Built APKs (`apk/`)
- `apk/Skyride-v3.1.0.apk` — **Latest build (`3.1.0`)**: Uses zero-prompt `AccessibilityService.takeScreenshot()` (Android 11+ / API 30+), blocking tool calls, dynamic post-action app settle, foreground-app-only UI tree (excludes Skyride's own orb), `tap_by_text`, and one-time permissions (no MediaProjection screen-share popup).
- `apk/Skyride-v3.0.0.apk` — Previous build (`3.0.0`, MediaProjection-based) included for comparison.

### Gradle & Build Configuration (`android/`)
- `android/settings.gradle.kts` — Gradle project name & repositories (`google()`, `mavenCentral()`).
- `android/build.gradle.kts` — Top-level plugins: AGP `8.5.2`, Kotlin `2.0.21`.
- `android/gradle.properties` — AndroidX + Kotlin code style + JVM memory settings.
- `android/app/build.gradle.kts` — App module (`namespace = "com.skyride.app"`, `compileSdk = 34`, `minSdk = 30`, `targetSdk = 34`, `versionCode = 310`, `versionName = "3.1.0"`), dependencies (AndroidX Core/AppCompat, Material 3, Kotlin Coroutines, OkHttp 4.12, JUnit 4, `org.json`), and `skyrideRelease` signing config (reads `SKYRIDE_KEYSTORE`, `SKYRIDE_KEYSTORE_PASS`, `SKYRIDE_KEY_ALIAS`, `SKYRIDE_KEY_PASS` env vars, falls back to debug signing locally).

### Android Manifest & Resources (`android/app/src/main/`)
- `AndroidManifest.xml` — Permissions (`INTERNET`, `RECORD_AUDIO`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `QUERY_ALL_PACKAGES`), `<queries>` for launcher apps & `https` URLs, `MainActivity`, `SkyrideOverlayService` (`foregroundServiceType="microphone"`), and `SkyrideAccessibilityService`.
- `res/xml/accessibility_service_config.xml` — Configures `SkyrideAccessibilityService` with `canPerformGestures="true"`, `canRetrieveWindowContent="true"`, **`canTakeScreenshot="true"`**, `flagRetrieveInteractiveWindows`, `notificationTimeout="30"`.
- `res/values/strings.xml`, `res/values/themes.xml` — App name, accessibility description, dark Material 3 theme.
- `res/drawable/bg_orb.xml`, `bg_pill.xml`, `bg_card.xml`, `ic_skyride_launcher.xml` — Vector launcher icon and floating overlay/card shapes.

### Kotlin Source Code (`android/app/src/main/java/com/skyride/app/`)
Every single line of app logic is in these 7 files (zero external hidden modules, zero native C++/NDK code):

1. **`Prefs.kt`**
   - `SharedPreferences("skyride_prefs")` wrapper storing `apiKey`, `liveModel` (default `gemini-live-2.5-flash-preview`), `autoFallback`, `speakReplies`, `voiceName` (all 8 built-in Gemini Live voices: `Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr`), and `handsFree`.
2. **`LiveModels.kt`**
   - Queries `https://generativelanguage.googleapis.com/v1beta/models?pageSize=200` (paginated, `x-goog-api-key` header), filters Gemini Live (`bidiGenerateContent` / `live` / `native-audio`) models, sorts newest versions first, and provides `isFallbackWorthy()` + `friendlyError()`.
3. **`LiveAudio.kt`**
   - `LiveMic`: `AudioRecord` at 16 kHz mono 16-bit PCM (`VOICE_COMMUNICATION` + `AcousticEchoCanceler` + `NoiseSuppressor`), emits 40ms (`1280`-byte) PCM chunks.
   - `LiveSpeaker`: `AudioTrack` streaming playback at 24 kHz mono 16-bit PCM with `LinkedBlockingQueue` and instant `clear()` barge-in (`pause(); flush(); play()`).
4. **`GeminiLiveClient.kt`**
   - Direct OkHttp WebSocket client to `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<KEY>`.
   - Handles both text and binary WebSocket frames (`bytes.utf8()`).
   - Sends `setup` JSON (`AUDIO` modality, `prebuiltVoiceConfig`, `ANDROID_SYSTEM_PROMPT`, `realtimeInputConfig` with `350ms` VAD, `inputAudioTranscription`, `outputAudioTranscription`, `contextWindowCompression.slidingWindow`, `sessionResumption`, and blocking `functionDeclarations`: `tap`, `tap_by_text`, `tap_at`, `long_press`, `swipe`, `scroll`, `type_text`, `open_app`, `open_url`, `press_key`, `wait`, `todo`).
   - Provides `sendAudio()`, `sendAudioStreamEnd()`, `sendImage()` (`realtimeInput.video` JPEG), `sendContext()`, `sendUserText()`, and `sendToolResponses()`.
5. **`SkyrideAccessibilityService.kt`**
   - Singleton `instance` providing:
     - `takeScreenshotJpeg(maxWidth = 720, quality = 65)`: Zero-prompt full-screen capture via `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, ...)` -> `Bitmap.wrapHardwareBuffer()` -> `ARGB_8888` copy -> scaled JPEG -> `hardwareBuffer.close()`.
     - `takeFreshScreenshotWithRetry()`: Handles Android's `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` gracefully with short backoff.
     - `findActiveAppRoot()` & `captureScreenSummary()`: Iterates interactive windows to pick the foreground `TYPE_APPLICATION` window (never `com.skyride.app`), excludes `overlayBounds`, resolves real app display names, deduplicates elements, and adds `(near "...")` neighbor labels for duplicate buttons.
     - `executeTool()`: Implements `tap`, `tap_by_text`, `tap_at`, `long_press`, `swipe`, `scroll`, `type_text` (`ACTION_SET_TEXT` + `ACTION_IME_ENTER` fallback), `open_app` (with fuzzy matcher & aliases in `PhoneGeometry`), `open_url`, `press_key`, and `wait`.
     - `onScreenChanged` callback fired on `TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED`.
6. **`SkyrideOverlayService.kt`**
   - Foreground service (`FOREGROUND_SERVICE_TYPE_MICROPHONE`) rendering the draggable floating blue orb, live status pill, `Type` dialog, and `✕` Stop button via `WindowManager` (`TYPE_APPLICATION_OVERLAY`).
   - Runs `screenshotThread`: adaptive continuous screenshot loop woken immediately by `onScreenChanged` (40ms poll when active, 120ms backoff on Android's hardware interval limit).
   - Orchestrates `GeminiLiveClient`, `LiveMic`, `LiveSpeaker`, `todo` multi-step follow-through (`MAX_NUDGES = 12`), dynamic post-action app settle (`waitForScreenSettle()`), guaranteed post-action fresh screenshot + fresh `SCREEN` tree, and automatic model fallback on quota errors.
7. **`MainActivity.kt`**
   - Programmatic dark Material 3 UI: Gemini API key input, auto-detected scrollable/searchable Live model picker, auto-fallback switch, built-in Gemini Live voice selector, hands-free toggle, 3 one-time permissions (`Microphone`, `Floating Orb Overlay`, `Live Screenshots & Control`), and instant **Start Skyride Floating Orb** launcher (no MediaProjection dialog).

### Unit Tests & CI
- `android/app/src/test/java/com/skyride/app/SkyrideAndroidTest.kt` — JVM JUnit 4 unit tests for `LiveModels`, `GeminiLiveClient.buildSetupJson`, and `PhoneGeometry`.
- `.github/workflows/build-android.yml` — Standalone GitHub Actions workflow to run unit tests, build & sign `Skyride.apk`, and verify it with `apksigner` and `aapt2`.

---

## 2. How to Build Locally (or in CI)

Requirements: **JDK 17**, **Gradle 8.9**, and **Android SDK (API 34 + Build Tools)**.

```bash
# Run JVM unit tests
gradle -p android testDebugUnitTest --no-daemon

# Build release APK (uses debug signing if SKYRIDE_KEYSTORE is not set)
gradle -p android assembleRelease --no-daemon

# Output APK path:
# android/app/build/outputs/apk/release/app-release.apk
```

---

## 3. Notes for Another AI Extending This Project
- **Screenshot rate limit**: Android's `AccessibilityService.takeScreenshot()` enforces a per-OS minimum interval (~300ms–1000ms depending on Android version/OEM) and returns `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` if called faster. `SkyrideOverlayService.startScreenshotStreamLoop()` adapts automatically and `takeFreshScreenshotWithRetry()` guarantees a fresh post-action screenshot.
- **No hidden dependencies**: Everything in this ZIP is the complete Android codebase (nothing is imported from the Windows Python app).
- **Windows vs Android**: The Windows desktop app is a separate Python project in `manbeen321/Skyride`; this ZIP is intentionally 100% Android-only as requested.
