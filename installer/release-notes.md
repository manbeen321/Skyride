# Skyride 3.0.0 — Fast Pure Live Mode (Windows 10/11 + Android APK)

Skyride 3.0.0 strips away all bloat and scripting so your copilot runs **purely live, fast, and unobstructed** — on both **Windows 10/11** and **Android 10+**.

## What's New in 3.0.0

### Windows (`SkyrideSetup.exe` & `Skyride-Portable.zip`)
- **Pure Live Mode — Zero Scripting, Zero Bloat**: Removed the Live Skills tab, cyan/red visual grid overlays, and scripted shape-drawing helpers.
- **Much Faster OpenAI Sky-Style Live Vision**: Streams clean, unobstructed raw `1024px` JPEG frames with `150ms` high-sensitivity VAD, pre-warmed Gemini Live WebSocket, and fast `0.06s` settle loop so Skyride starts acting **mid-sentence**.
- **Fixed Multi-Step Task Chaining**: Multi-step voice requests (*"go here, then there, then open WhatsApp"*) now track and finish **every single step in exact order** instead of jumping straight to the last step or stopping halfway.
- **Unlimited Tasks & Sessions**: Zero step limits (`max_steps: 0`) and sessions never expire (`session_idle_minutes: 0`).
- **Auto-Detected Scrollable Live Model Picker + Auto-Fallback** and **all 8 built-in Gemini Live spoken voices** (`Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr`) with instant barge-in.

### New Native Android App (`Skyride.apk`)
- **Native Kotlin Android App (Android 10+ / API 29+, No Root Required)**: Brings Skyride's live screen vision, voice control, and floating orb straight to your phone.
- **Direct Gemini Live Audio & Vision**: 16 kHz echo-canceled mic + 24 kHz built-in spoken voices with instant barge-in, auto-detected scrollable Live model picker, and auto-fallback.
- **Floating Orb Overlay + No-Root Live Control**: Uses Android `MediaProjection` for clean fast screen vision and `AccessibilityService` for tapping, swiping, scrolling, typing, opening apps, and multi-step chains over any app.

## Downloads
- **Windows 10/11 Installer**: `SkyrideSetup.exe`
- **Windows 10/11 Portable**: `Skyride-Portable.zip`
- **Android 10+ App**: `Skyride.apk`
