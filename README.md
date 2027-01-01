# Skyride

Fast, real-time **Gemini Live** copilot for **Windows 10/11** and **Android 10+**.

Skyride hears you speak, sees your live screen cleanly with zero clutter, and acts immediately — even mid-sentence — across multi-step tasks with **no scripting**, **no step limits**, and **built-in Gemini Live spoken voices**.

## Features
- **Pure Live Execution (Zero Scripting)**: Real-time screen vision + native OS controls (`Windows UIA + SendInput` on PC, `MediaProjection + AccessibilityService` on Android).
- **Mid-Sentence Speed & Ordered Multi-Step Chains**: Pre-warmed Gemini Live WebSocket, `150ms` high-sensitivity VAD, clean raw JPEG frames, and ordered `todo` follow-through so multi-step chains complete every step in order.
- **Unlimited Tasks & Sessions**: Never cuts off long tasks and never expires while idle.
- **Auto-Detected Scrollable Live Model Picker**: Paste your Gemini API key to auto-detect every Gemini Live model on your account, scroll & pick any model, with automatic quota fallback.
- **All 8 Built-in Gemini Live Voices**: `Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr` with instant barge-in.

## Downloads
Grab the latest release from [GitHub Releases](https://github.com/manbeen321/Skyride/releases/latest):
- **`SkyrideSetup.exe`** — Windows 10 & 11 installer
- **`Skyride-Portable.zip`** — Windows 10 & 11 portable ZIP (unzip and run `Skyride.exe`)
- **`Skyride.apk`** — Native Android 11+ app (no root, no screen-share popup)

## Quick Start (Android)
1. Download and install **`Skyride.apk`** on your Android phone (allow installing unknown apps when prompted).
2. Open **Skyride**, paste your **Gemini API key**, and pick any detected **Live model** & voice.
3. Grant the 3 one-time permissions: **Microphone**, **Floating Overlay**, and **Skyride Live Phone Control (Accessibility)**.
4. Tap **Start Skyride Floating Orb** — it starts immediately with **no screen-share popup**, streaming continuous live screenshots and controlling apps live.
