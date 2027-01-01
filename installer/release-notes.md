# Skyride 3.1.0 — Zero-Prompt Instant Screenshot Android + Fast Live Windows

## What's Fixed in Android (`Skyride.apk` v3.1.0)
- **Removed the "Share full screen / Share one app" MediaProjection popup forever**: Replaced `MediaProjection` with Android 11+ native `AccessibilityService.takeScreenshot()` (`canTakeScreenshot="true"`). Enable 3 one-time permissions once (Microphone, Floating Overlay, Live Screenshots & Control) and Skyride launches **instantly with zero screen-share prompts**.
- **Ultra-Fast Continuous Live Screenshot Vision**: Captures full-screen hardware screenshots back-to-back at the maximum rate Android permits (adaptive zero-wait loop + instant event-driven capture whenever an app opens or screen updates), NEVER returning blank/null frames on static screens.
- **Fixed Random Scrolls, Random Taps & Multi-Step Tasks**:
  - Switched tool calls to synchronous blocking execution + `audioStreamEnd`, so Gemini Live waits cleanly after every action until the opened app finishes loading and a **guaranteed fresh screenshot + fresh UI tree** is delivered before Step 2 runs.
  - Excludes Skyride's own floating orb from the UI tree and tap bounds so it only reads and taps the real foreground app.
  - Added `tap_by_text`, smart app aliases (`wa`, `yt`, `browser`, `sms`, etc.), and dynamic post-`open_app` wait (up to 2.2s until the target app is visibly on screen) so actions inside newly opened apps work accurately.
  - Pauses non-hands-free mic while executing actions so background noise cannot hijack multi-step chains.

## Windows (`SkyrideSetup.exe` & `Skyride-Portable.zip` v3.1.0)
- Includes all fast pure-live v3 improvements: zero scripting, zero visual grid clutter, `1024px` clean live vision, fixed ordered multi-step chaining, unlimited tasks/sessions, scrollable Live model picker + auto-fallback, and all 8 built-in Gemini Live voices.

## Downloads
- **Android 11+ App**: `Skyride.apk`
- **Windows 10/11 Installer**: `SkyrideSetup.exe`
- **Windows 10/11 Portable**: `Skyride-Portable.zip`
