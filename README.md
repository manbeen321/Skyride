# Skyride 2.0

**Skyride** is a fast, limitless, native Windows 10 & 11 desktop AI copilot powered by **Google Gemini Live**, fusing the best of [Airspace](https://github.com/OmesDev/Airspace) and [ZeroDive](https://github.com/ZeroTheGOAT/zero-dive) in pure live mode (zero scripting).

## Highlights
- **Acts Mid-Sentence (OpenAI Sky Speed)**: Pre-warmed Gemini Live connection, high-sensitivity `180 ms` VAD, fast settle loops, and low-latency native input so Skyride starts working as soon as you speak a clear step.
- **Zero Limits & Never Expires**: Unlimited steps per task (`max_steps: 0`) and never-expiring live sessions (`session_idle_minutes: 0`).
- **Universal World Skills & Teachable Live Skills (No Scripting)**: Built-in live playbooks for every major app category + persistent user-taught skills (`Settings → Live Skills` or voice `learn_skill` / `recall_skills`) + ZeroDive's cross-window `recall_memory`.
- **Live Freehand Drawing**: Draw art, diagrams, and shapes live with smooth Catmull-Rom mouse strokes (`draw_stroke`, `draw_shape`, `hold_mouse`, `hold_key`) in Paint, Excalidraw, Figma, Photoshop, and more.
- **Precision Vision & Click Accuracy**: ZeroDive's duplicate-button neighbor disambiguation, `click_by_name`, fast NumPy `find_shapes`, live cursor crosshair + automatic `0–999` coordinate ruler on canvas/custom apps, `zoom_in(x, y)` magnifier, and `1600px` high-DPI screenshots.
- **Built-in Gemini Live Spoken Voices**: Real-time 24 kHz PCM voice output across all 8 neural voices (`Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr`) with instant barge-in interruption.
- **Auto-Detected Scrollable Live Model Picker**: Paste your Gemini API key in Settings to auto-detect all Live models on your key, filter/scroll to choose any model, and enable automatic quota fallback.
