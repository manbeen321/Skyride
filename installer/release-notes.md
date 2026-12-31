**Skyride 2.0** is a fast, limitless, live-mode Windows 10 & 11 desktop AI copilot modeled after OpenAI Sky — fusing the best of **Airspace**, **ZeroDive**, built-in **Gemini Live spoken voices**, **universal learned live skills** (zero scripting), **live freehand drawing**, and **precision vision accuracy**.

### Downloads (Windows 10 & 11 x64)
- **`SkyrideSetup.exe`** (Recommended) — Per-user Windows 10 & 11 installer (no Admin prompt needed).
- **`Skyride-Portable.zip`** — Extract anywhere and run `Skyride\Skyride.exe` directly.

### What's New in 2.0.0
- **OpenAI Sky-Style Live Speed (Acts Mid-Sentence):** Pre-warmed Gemini Live WebSocket on startup (zero cold-start lag), high-sensitivity `180 ms` VAD, faster settle polling, and snappy `SendInput` mouse/keyboard execution so Skyride starts acting while you're still speaking.
- **Zero Task & Session Limits:** Removed per-task `max_steps` caps (`0` = unlimited) and idle session expiration (`0` = never expires) — long complex tasks run as long as needed until finished or stopped by you.
- **Universal World Skills & Teachable Live Skills (Zero Scripting):** Ships with 9 built-in live world skills (Drawing & Canvas Art, Web & Research, Office/Docs, Email/Chat, Media, 3D/Video Editing, Dev Workspaces, Games/Canvases, Windows/Files) plus persistent user-taught skills via voice (`learn_skill`, `recall_skills`, `forget_skill`) or **Settings → Live Skills**, plus ZeroDive's cross-window `recall_memory`.
- **Live Freehand Drawing:** Draw anything directly on Paint, Excalidraw, Figma, Photoshop, or Whiteboard using real smooth mouse strokes (`draw_stroke`, `draw_shape`, `hold_mouse`, `hold_key`) — pure live mode, zero scripts.
- **Major Click & Vision Accuracy Upgrade (ZeroDive + Precision Vision):**
  - Duplicate-button neighbor disambiguation (`(near "...")` labels from ZeroDive) + fuzzy `click_by_name`.
  - Live red cursor crosshair on every screenshot + automatic cyan `0–999` coordinate ruler on canvas/custom apps (`Settings → Precision visual grid`).
  - `zoom_in(x, y)` 3.8× precision magnifier with labeled `0–999` coordinates for tiny icons & dense toolbars.
  - ZeroDive's fast NumPy painted-shape detector (`find_shapes`) + multi-monitor/DPI origin fix + sharper `1600px` frames.
- **Built-in Gemini Live Spoken Voices & Auto-Detected Scrollable Live Model Picker:** All 8 Gemini Live voices (`Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr`) with instant barge-in + auto-detected Live models with automatic quota fallback.
