# Skyride

**Skyride** is a native Windows 10 & 11 AI desktop assistant powered by **Google Gemini Live**, fusing the best of [Airspace](https://github.com/OmesDev/Airspace) and [ZeroDive](https://github.com/ZeroTheGOAT/zero-dive).

## Highlights
- **Built-in Gemini Live Spoken Voices**: Real-time 24 kHz PCM voice output using Gemini Live's 8 built-in neural voices (`Aoede`, `Puck`, `Charon`, `Kore`, `Fenrir`, `Leda`, `Orus`, `Zephyr`) with instant barge-in interruption and a Speak Replies On/Off toggle.
- **Auto-Detected Scrollable Live Model Picker**: Paste your Google Gemini API key in Settings to automatically query Google's API, filter and scroll through all Gemini Live models available on your key, and enable automatic quota fallback.
- **Native Windows 10 & 11 Desktop UI**: Translucent floating flower orb and native embedded WebView2 settings/reply windows — never opens Chrome/Edge browser tabs.
- **Visual `point_at` Guidance**: Ask *"Show me where to click"* to highlight a UI element with a glowing ring without moving or hijacking your mouse.
- **Fast Desktop & Home-Sandboxed File Tools**: UI Automation element clicking/typing, browser tab control, window snapping, plus `list_files`, `find_files`, `read_file`, `save_file`, `system_info`, and clipboard tools.
- **Safety Built In**: Hidden from screenshots (`WDA_EXCLUDEFROMCAPTURE`), risky action confirmations (including file overwrites), Esc-Esc stop, and screen-corner emergency stop.

## Running from source (Windows 10 & 11, Python 3.11)
```powershell
pip install -r requirements.txt -c installer/versions.txt
python main.py
```

## Building the Windows installer & portable zip
```powershell
python installer/build.py
```
Outputs `dist/SkyrideSetup.exe` and `dist/Skyride-Portable.zip` after running `Skyride.exe --self-test`.
