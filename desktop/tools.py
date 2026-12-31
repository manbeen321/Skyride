"""The tools the AI calls, and the code that runs them.

Direct tools (open_app, open_url, web_search, media, window) skip the screen
entirely. Inside apps, click/type name an element id from the list the AI was
given; we click the middle of that element's real box, so there's no guessing.
click_at, drag and move_mouse can also use points on the screen picture, for things with no id.
"""

from __future__ import annotations

import os
import platform
import shutil
import time
import urllib.parse
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any, Callable

from control import pointer
from control.executor import normalize_key
from desktop import apps, windows
from desktop.uia import Element

RISKY = {"type": "boolean",
         "description": "true if this sends a message, posts, buys, deletes or submits something "
                        "that's hard to undo"}

MAX_READ_BYTES = 131_072
MAX_FIND_RESULTS = 100
MAX_LIST_RESULTS = 250

TOOL_SPECS: list[dict[str, Any]] = [
    {"name": "open_app", "description": "Open an app by name (switches to it if it's already open). "
     "Much faster than clicking through Start.",
     "parameters": {"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}},
    {"name": "open_url", "description": "Open a web address in the default browser (new tab).",
     "parameters": {"type": "object", "properties": {"url": {"type": "string"}}, "required": ["url"]}},
    {"name": "web_search", "description": "Search the web in the default browser.",
     "parameters": {"type": "object", "properties": {"query": {"type": "string"}}, "required": ["query"]}},
    {"name": "switch_to", "description": "Bring an open window to the front, by title or app name.",
     "parameters": {"type": "object", "properties": {"window": {"type": "string"}}, "required": ["window"]}},
    {"name": "window", "description": "Minimize, maximize, restore, close, move or resize a window (default: "
     "the active one). For move/resize give a position, or x, y for its top-left corner, and/or a "
     "width and height; all on the 0-999 screen grid.",
     "parameters": {"type": "object", "properties": {
         "action": {"type": "string", "enum": ["minimize", "maximize", "restore", "close", "move", "resize"]},
         "window": {"type": "string", "description": "title or app name; omit for the active window"},
         "position": {"type": "string", "enum": list(windows.SPOTS)},
         "x": {"type": "integer"}, "y": {"type": "integer"},
         "width": {"type": "integer"}, "height": {"type": "integer"}},
         "required": ["action"]}},
    {"name": "tab", "description": "Browser tabs, by title: switch to one, or close the ones that match. "
     "Closes nothing if no title matches. Use this for any tab that isn't the one in front.",
     "parameters": {"type": "object", "properties": {
         "action": {"type": "string", "enum": ["switch", "close"]},
         "title": {"type": "string", "description": "words from the tab's title"},
         "all": {"type": "boolean", "description": "close every matching tab, not just one"}},
         "required": ["action", "title"]}},
    {"name": "click", "description": "Click an element from the latest element list by its id.",
     "parameters": {"type": "object", "properties": {
         "id": {"type": "integer"},
         "button": {"type": "string", "enum": ["left", "right", "double"]},
         "risky": RISKY}, "required": ["id"]}},
    {"name": "click_by_name", "description": "Click a visible button, link, or control by its visible name "
     "(plus optional nearby row text to disambiguate duplicates). Great when an id shifted or speech slightly misspelled it.",
     "parameters": {"type": "object", "properties": {
         "name": {"type": "string", "description": "visible button or control label"},
         "near": {"type": "string", "description": "optional nearby text/row name when multiple buttons share the same label"},
         "button": {"type": "string", "enum": ["left", "right", "double"]},
         "risky": RISKY}, "required": ["name"]}},
    {"name": "type", "description": "Type text. With id, click that element first (a text box). "
     "replace=true clears what's there. enter=true presses Enter after.",
     "parameters": {"type": "object", "properties": {
         "text": {"type": "string"}, "id": {"type": "integer"},
         "replace": {"type": "boolean"}, "enter": {"type": "boolean"}, "risky": RISKY},
         "required": ["text"]}},
    {"name": "press", "description": "Press a key or shortcut, e.g. enter, esc, ctrl+t, ctrl+w, alt+tab, "
     "win+d, ctrl+shift+t, ctrl+z. times repeats it.",
     "parameters": {"type": "object", "properties": {
         "keys": {"type": "string"}, "times": {"type": "integer"}, "risky": RISKY},
         "required": ["keys"]}},
    {"name": "hold_key", "description": "Press and hold a keyboard key for a duration (0.1 to 5.0 seconds) "
     "for continuous movement, scrubbing, or canvas/game control.",
     "parameters": {"type": "object", "properties": {
         "key": {"type": "string"}, "seconds": {"type": "number"}},
         "required": ["key", "seconds"]}},
    {"name": "scroll", "description": "Scroll the active window (or over an element).",
     "parameters": {"type": "object", "properties": {
         "direction": {"type": "string", "enum": ["up", "down", "left", "right"]},
         "amount": {"type": "integer", "description": "wheel notches, default 5"},
         "id": {"type": "integer"}}, "required": ["direction"]}},
    {"name": "media", "description": "Media and volume keys (work in any player, even in the background).",
     "parameters": {"type": "object", "properties": {
         "action": {"type": "string", "enum": ["play_pause", "next", "previous", "volume_up",
                                               "volume_down", "mute"]},
         "times": {"type": "integer"}}, "required": ["action"]}},
    {"name": "wait", "description": "Wait for something to load (seconds, max 10).",
     "parameters": {"type": "object", "properties": {"seconds": {"type": "number"}}, "required": ["seconds"]}},
    {"name": "click_at", "description": "Click a point on the screen picture, on a 0-999 grid. "
     "Use for canvas/icon items with no id (call zoom_in first if the target is small or crowded).",
     "parameters": {"type": "object", "properties": {
         "x": {"type": "integer"}, "y": {"type": "integer"},
         "button": {"type": "string", "enum": ["left", "right", "double"]}, "risky": RISKY},
         "required": ["x", "y"]}},
    {"name": "drag", "description": "Press the left button at one point, move, and let go at another: "
     "move or resize things, sliders, select text or an area, reorder, draw straight lines. Give each end as an "
     "element id, or as x, y on the screen picture (0-999 grid).",
     "parameters": {"type": "object", "properties": {
         "id": {"type": "integer", "description": "start on this element"},
         "x": {"type": "integer"}, "y": {"type": "integer"},
         "to_id": {"type": "integer", "description": "end on this element"},
         "to_x": {"type": "integer"}, "to_y": {"type": "integer"},
         "hold": {"type": "string", "enum": ["shift", "ctrl", "alt"],
                  "description": "key to hold while dragging"}, "risky": RISKY}}},
    {"name": "draw_stroke", "description": "Draw a smooth freehand live mouse stroke through a sequence of "
     "[x, y] waypoints on the 0-999 screen grid (works in Paint, Excalidraw, Figma, Photoshop, Whiteboard, etc.). "
     "Use smooth=true for curves and smooth=false for sharp polylines.",
     "parameters": {"type": "object", "properties": {
         "points": {"type": "array", "items": {"type": "array", "items": {"type": "number"}},
                    "description": "list of [x, y] points on the 0-999 grid (at least 2 points)"},
         "smooth": {"type": "boolean", "description": "true for smooth Catmull-Rom curves, false for straight segments"},
         "speed": {"type": "string", "enum": ["fast", "normal", "slow"]}},
         "required": ["points"]}},
    {"name": "draw_shape", "description": "Draw a clean shape live with the mouse on any drawing canvas "
     "centered at (x, y) with width and height on the 0-999 screen grid.",
     "parameters": {"type": "object", "properties": {
         "shape": {"type": "string", "enum": ["circle", "ellipse", "rectangle", "triangle", "diamond",
                                              "star", "heart", "arrow", "spiral", "polygon", "line"]},
         "x": {"type": "number"}, "y": {"type": "number"},
         "width": {"type": "number"}, "height": {"type": "number"},
         "rotation": {"type": "number", "description": "rotation in degrees, default 0"},
         "sides": {"type": "integer", "description": "points/sides for star or polygon"},
         "speed": {"type": "string", "enum": ["fast", "normal", "slow"]}},
         "required": ["shape", "x", "y", "width", "height"]}},
    {"name": "hold_mouse", "description": "Press-and-hold or release a mouse button at optional 0-999 coordinates.",
     "parameters": {"type": "object", "properties": {
         "action": {"type": "string", "enum": ["down", "up"]},
         "x": {"type": "integer"}, "y": {"type": "integer"},
         "button": {"type": "string", "enum": ["left", "right"]}},
         "required": ["action"]}},
    {"name": "move_mouse", "description": "Move the pointer without clicking, e.g. to hover so a menu "
     "or tooltip shows. Element id, or x, y on the screen picture (0-999 grid).",
     "parameters": {"type": "object", "properties": {
         "id": {"type": "integer"}, "x": {"type": "integer"}, "y": {"type": "integer"}}}},
    {"name": "zoom_in", "description": "Magnify a region around (x, y) on the 0-999 screen grid and send "
     "yourself a crystal-clear zoomed picture with exact full-screen 0-999 coordinate rulers. Use before clicking "
     "tiny icons, crowded toolbars, or small links so you never miss.",
     "parameters": {"type": "object", "properties": {
         "x": {"type": "integer"}, "y": {"type": "integer"},
         "span": {"type": "integer", "description": "width of zoomed box on 0-999 grid (default 240)"}},
         "required": ["x", "y"]}},
    {"name": "find_shapes", "description": "Detect painted colored circles, boxes, and shapes on screen "
     "(for canvases, games, and custom apps with no element IDs) and return their exact 0-999 coordinates.",
     "parameters": {"type": "object", "properties": {
         "color": {"type": "string", "description": "optional color filter (red, blue, green, yellow, orange, cyan, purple, pink, black, gray)"}}}},
    {"name": "point_at", "description": "Highlight a button or spot on screen with a glowing ring WITHOUT "
     "clicking or moving the user's mouse. Great when the user asks 'show me where to click'. "
     "Give an element id, or x, y on the 0-999 screen grid.",
     "parameters": {"type": "object", "properties": {
         "id": {"type": "integer"}, "x": {"type": "integer"}, "y": {"type": "integer"},
         "label": {"type": "string", "description": "short name of what you are pointing to"}}}},
    {"name": "learn_skill", "description": "Permanently remember a live natural-language skill or app workflow "
     "for future sessions (NEVER store code, scripts, passwords, or secrets).",
     "parameters": {"type": "object", "properties": {
         "name": {"type": "string", "description": "short skill title"},
         "instructions": {"type": "string", "description": "concise live steps/tips for doing this visually"},
         "apps": {"type": "string", "description": "optional comma-separated app names (e.g. 'mspaint, figma')"},
         "tags": {"type": "string", "description": "optional comma-separated topic keywords"}},
         "required": ["name", "instructions"]}},
    {"name": "recall_skills", "description": "Search Skyride's built-in world skills and user-learned skills.",
     "parameters": {"type": "object", "properties": {
         "query": {"type": "string", "description": "app name or topic (omit to list all skills)"}}}},
    {"name": "forget_skill", "description": "Delete a previously learned user skill by name.",
     "parameters": {"type": "object", "properties": {
         "name": {"type": "string"}}, "required": ["name"]}},
    {"name": "recall_memory", "description": "Search text and facts observed earlier across any open windows "
     "or tabs during this session (even hours ago).",
     "parameters": {"type": "object", "properties": {
         "query": {"type": "string", "description": "keywords, names, or numbers to recall"}},
         "required": ["query"]}},
    {"name": "list_files", "description": "List files and folders inside the user's home directory "
     "(e.g. 'Desktop', 'Downloads', 'Documents', or a subfolder path).",
     "parameters": {"type": "object", "properties": {
         "folder": {"type": "string", "description": "folder name or path under Home (default: Home)"}}}},
    {"name": "find_files", "description": "Search for files by name inside a folder under the user's home directory.",
     "parameters": {"type": "object", "properties": {
         "query": {"type": "string", "description": "part of the filename to search for"},
         "folder": {"type": "string", "description": "subfolder under Home to search (default: Home)"}},
         "required": ["query"]}},
    {"name": "read_file", "description": "Read a text file inside the user's home directory.",
     "parameters": {"type": "object", "properties": {
         "path": {"type": "string", "description": "file path under Home (e.g. Desktop/notes.txt)"}},
         "required": ["path"]}},
    {"name": "save_file", "description": "Create or overwrite a text file inside the user's home directory.",
     "parameters": {"type": "object", "properties": {
         "path": {"type": "string", "description": "file path under Home (e.g. Desktop/notes.txt)"},
         "content": {"type": "string"},
         "risky": RISKY},
         "required": ["path", "content"]}},
    {"name": "system_info", "description": "Read local date/time, OS version, CPU count, and free disk space.",
     "parameters": {"type": "object", "properties": {}}},
    {"name": "clipboard_read", "description": "Read the current text from the Windows clipboard.",
     "parameters": {"type": "object", "properties": {}}},
    {"name": "clipboard_write", "description": "Copy text to the Windows clipboard.",
     "parameters": {"type": "object", "properties": {
         "text": {"type": "string"}}, "required": ["text"]}},
]

MEDIA_KEYS = {"play_pause": "playpause", "next": "nexttrack", "previous": "prevtrack",
              "volume_up": "volumeup", "volume_down": "volumedown", "mute": "volumemute"}
BROWSERS = {"chrome", "msedge", "firefox", "brave", "opera", "vivaldi", "arc"}
CHANGES_SCREEN = {"tab", "open_app", "open_url", "web_search", "switch_to", "window", "click",
                  "click_by_name", "type", "press", "hold_key", "scroll", "click_at", "drag",
                  "draw_stroke", "draw_shape", "hold_mouse", "move_mouse"}
NEEDS_NO_OK = {"wait", "point_at", "zoom_in", "find_shapes", "learn_skill", "recall_skills",
               "forget_skill", "recall_memory", "list_files", "find_files", "read_file",
               "system_info", "clipboard_read"}


@dataclass
class Outcome:
    ok: bool
    text: str


@dataclass
class Toolbox:
    """Runs tool calls. elements: the latest list the AI saw (id -> Element)."""

    pg: Any                                         # pyautogui
    type_text: Callable[[str], None]                # pastes non-ASCII text
    on_pointer: Callable[[int, int], None] = lambda x, y: None
    on_pin: Callable[[int, int], None] = lambda x, y: None
    on_zoom_frame: Callable[[bytes], None] = lambda jpg: None
    recall: Any = None                              # SessionRecall instance
    elements: dict[int, Element] = field(default_factory=dict)
    shot: Any = None                                # the newest screen picture (Observation)
    drag: Callable[..., None] = pointer.drag
    stroke: Callable[..., int] = pointer.stroke
    hold_mouse: Callable[..., None] = pointer.hold_mouse

    # -- descriptions for the bar ------------------------------------------------
    def describe(self, name: str, a: dict) -> str:
        el = self.elements.get(_int(a.get("id")))
        target = f'"{el.name}"' if el and el.name else (f"item {a.get('id')}" if a.get("id") else "")
        return {
            "open_app": f"Opening {a.get('name', '')}",
            "open_url": f"Opening {a.get('url', '')}",
            "web_search": f"Searching for {a.get('query', '')}",
            "switch_to": f"Switching to {a.get('window', '')}",
            "window": f"{str(a.get('action', '')).capitalize()} {a.get('window') or 'window'}",
            "click": f"Clicking {target}".strip(),
            "click_by_name": f"Clicking \"{a.get('name', '')}\"",
            "tab": f"{'Closing' if a.get('action') == 'close' else 'Switching to'} tab {a.get('title', '')}",
            "type": f"Typing \u201c{_short(a.get('text', ''))}\u201d",
            "press": f"Pressing {a.get('keys', '')}",
            "hold_key": f"Holding {a.get('key', '')}",
            "scroll": f"Scrolling {a.get('direction', '')}",
            "media": str(a.get("action", "")).replace("_", " ").capitalize(),
            "wait": "Waiting",
            "click_at": "Clicking",
            "drag": f"Dragging {target}".strip(),
            "draw_stroke": "Drawing stroke",
            "draw_shape": f"Drawing {a.get('shape', 'shape')}",
            "hold_mouse": f"Mouse {a.get('action', 'hold')}",
            "move_mouse": "Moving the mouse",
            "zoom_in": "Zooming in to inspect",
            "find_shapes": f"Scanning {a.get('color') or 'painted'} shapes",
            "point_at": f"Pointing to {a.get('label') or target or 'spot'}".strip(),
            "learn_skill": f"Learning skill: {a.get('name', '')}",
            "recall_skills": "Checking skills",
            "forget_skill": f"Forgetting skill: {a.get('name', '')}",
            "recall_memory": f"Recalling \u201c{_short(a.get('query', ''))}\u201d",
            "list_files": f"Listing {a.get('folder') or 'Home'}",
            "find_files": f"Finding \u201c{_short(a.get('query', ''))}\u201d",
            "read_file": f"Reading {a.get('path', '')}",
            "save_file": f"Saving {a.get('path', '')}",
            "system_info": "Checking system info",
            "clipboard_read": "Reading clipboard",
            "clipboard_write": "Copying to clipboard",
        }.get(name, name.replace("_", " ").capitalize())

    # -- running -----------------------------------------------------------------
    def run(self, name: str, a: dict) -> Outcome:
        fn = getattr(self, f"_t_{name}", None)
        if fn is None:
            return Outcome(False, f"Unknown tool {name}.")
        try:
            return fn(a)
        except self.pg.FailSafeException:
            raise
        except Exception as exc:
            return Outcome(False, f"{type(exc).__name__}: {exc}")

    def _element(self, a: dict) -> Element:
        i = _int(a.get("id"))
        el = self.elements.get(i)
        if el is None:
            raise LookupError(f"No element {a.get('id')} in the latest list.")
        return el

    def _click_xy(self, x: int, y: int, button: str | None) -> None:
        self.on_pointer(x, y)
        if button == "right":
            self.pg.rightClick(x, y)
        elif button == "double":
            self.pg.doubleClick(x, y)
        else:
            self.pg.click(x, y)

    def _t_open_app(self, a: dict) -> Outcome:
        return Outcome(True, apps.open_app(str(a["name"])))

    def _t_open_url(self, a: dict) -> Outcome:
        url = str(a["url"]).strip()
        if "://" not in url and not url.startswith(("mailto:", "ms-settings:")):
            url = "https://" + url
        os.startfile(url)
        _wait_browser()
        return Outcome(True, f"Opened {url}.")

    def _t_web_search(self, a: dict) -> Outcome:
        os.startfile("https://www.google.com/search?q=" + urllib.parse.quote_plus(str(a["query"])))
        _wait_browser()
        return Outcome(True, f"Searched for {a['query']}.")

    def _t_switch_to(self, a: dict) -> Outcome:
        w = windows.find(str(a["window"]))
        if not w:                            # perhaps it means a browser tab
            tab = self._t_tab({"action": "switch", "title": a["window"]})
            if tab.ok:
                return tab
            return Outcome(False, f'No open window matches "{a["window"]}". Try open_app.')
        ok = windows.focus(w.hwnd)
        return Outcome(ok, f"Switched to {w.title}." if ok else f"Couldn't bring {w.title} to the front.")

    def _browser(self) -> "windows.Window | None":
        front = windows.foreground()
        for w in ([front] if front else []) + windows.list_windows():
            if w.app.lower() in BROWSERS and not w.minimized and "picture in picture" not in w.title.lower():
                return w
        return None

    @staticmethod
    def _tabs(w: "windows.Window", title: str) -> list[Element]:
        """Tabs whose title has these words ("port watch" also finds "PortWatch")."""
        from desktop import uia

        plain = lambda s: "".join(c for c in s.lower() if c.isalnum())
        tabs = uia.read_tabs(w.hwnd, max(0, windows.rect(w.hwnd)[1]))
        whole = [t for t in tabs if plain(title) and plain(title) in plain(t.name)]
        words = [plain(x) for x in title.split() if plain(x)]
        return whole or [t for t in tabs if words and all(x in plain(t.name) for x in words)]

    def _t_tab(self, a: dict) -> Outcome:
        w, title = self._browser(), str(a["title"])
        found = self._tabs(w, title) if w else []
        if not found:
            return Outcome(False, f'No browser tab matches "{title}".')
        if not windows.focus(w.hwnd):
            return Outcome(False, "Couldn't bring the browser to the front.")
        if a.get("action") != "close":
            self._click_xy(*found[0].center, None)
            return Outcome(True, f"Switched to the tab {found[0].name}.")
        closed = []
        for _ in range(len(found) if a.get("all") else 1):
            found = self._tabs(w, title)     # they shift along as others close
            if not found:
                break
            self.on_pointer(*found[0].center)
            self.pg.middleClick(*found[0].center)      # closes a tab without switching to it
            closed.append(found[0].name)
            time.sleep(0.3)
        left = len(self._tabs(w, title)) if windows.exists(w.hwnd) else 0
        return Outcome(True, f"Closed {len(closed)}: {'; '.join(closed)}. Still open that match: {left}.")

    def _t_window(self, a: dict) -> Outcome:
        w = windows.find(str(a["window"])) if a.get("window") else windows.foreground()
        if not w:
            return Outcome(False, "No such window.")
        if a["action"] in ("move", "resize"):
            return self._move_window(w, a)
        windows.show(w.hwnd, str(a["action"]))
        return Outcome(True, f"{a['action']}: {w.title}.")

    @staticmethod
    def _move_window(w: "windows.Window", a: dict) -> Outcome:
        sw, sh = windows.screen_size()
        px = lambda v, full: round(float(v) * full / 1000)
        spot = a.get("position")
        point = a.get("x") is not None and a.get("y") is not None
        l, t, r, b = windows.rect(w.hwnd)
        size = None
        if a.get("width") or a.get("height"):
            size = (px(a["width"], sw) if a.get("width") else r - l,
                    px(a["height"], sh) if a.get("height") else b - t)
        if not (spot or point or size):
            return Outcome(False, "Give a position, or x and y, or a width and height.")
        ok = windows.move(w.hwnd, spot, (px(a["x"], sw), px(a["y"], sh)) if point else None, size)
        now = windows.where(w)
        return Outcome(ok, f"{w.title} is now{now}." if ok
                       else f"{w.title} didn't go where asked; it's{now}. Try drag.")

    def _t_click(self, a: dict) -> Outcome:
        el = self._element(a)
        self._click_xy(*el.center, a.get("button"))
        return Outcome(True, f"Clicked [{el.id}] {el.kind} \"{el.name}\".")

    def _t_type(self, a: dict) -> Outcome:
        if a.get("id") is not None:
            el = self._element(a)
            self._click_xy(*el.center, None)
            time.sleep(0.08)
        if a.get("replace"):
            self.pg.hotkey("ctrl", "a")
        text = str(a.get("text", ""))
        if text:
            self.type_text(text)
        if a.get("enter"):
            time.sleep(0.05)
            self.pg.press("enter")
        return Outcome(True, "Typed." + (" Pressed Enter." if a.get("enter") else ""))

    def _t_press(self, a: dict) -> Outcome:
        keys = [normalize_key(k) for k in str(a["keys"]).replace(" ", "").split("+") if k]
        for _ in range(max(1, min(_int(a.get("times")) or 1, 30))):
            self.pg.hotkey(*keys)
            time.sleep(0.03)
        return Outcome(True, f"Pressed {a['keys']}.")

    def _t_scroll(self, a: dict) -> Outcome:
        if a.get("id") is not None:
            self.pg.moveTo(*self._element(a).center)
        else:   # the wheel scrolls what's under the pointer: make that the active window
            w = windows.foreground()
            if w and not w.minimized:
                l, t, r, b = windows.rect(w.hwnd)
                x, y = self.pg.position()
                if not (l <= x < r and t + 40 <= y < b):
                    self.pg.moveTo((l + r) // 2, (t + b) // 2)
        notches = max(1, min(_int(a.get("amount")) or 5, 50))
        d = a.get("direction", "down")
        if d in ("left", "right"):
            self.pg.hscroll(notches * 100 * (1 if d == "right" else -1))
        else:
            self.pg.scroll(notches * 100 * (1 if d == "up" else -1))
        return Outcome(True, f"Scrolled {d}.")

    def _t_media(self, a: dict) -> Outcome:
        key = MEDIA_KEYS[str(a["action"])]
        for _ in range(max(1, min(_int(a.get("times")) or 1, 50))):
            self.pg.press(key)
        return Outcome(True, f"{a['action']}.")

    def _t_wait(self, a: dict) -> Outcome:
        time.sleep(min(max(float(a.get("seconds") or 1), 0), 10))
        return Outcome(True, "Waited.")

    def _t_click_at(self, a: dict) -> Outcome:
        if self.shot is None:
            return Outcome(False, "There's no screen picture yet. Try again.")
        self._click_xy(*self._grid(a["x"], a["y"]), a.get("button"))
        return Outcome(True, "Clicked.")

    def _grid(self, x, y) -> tuple[int, int]:
        """A point on the latest picture (0-999 grid) -> screen pixels."""
        return self.shot.to_screen(round(float(x) / 1000 * self.shot.width),
                                   round(float(y) / 1000 * self.shot.height))

    def _point(self, a: dict, prefix: str = "") -> tuple[int, int]:
        x, y = a.get(prefix + "x"), a.get(prefix + "y")
        if a.get(prefix + "id") is not None and (x is None or y is None):
            return self._element({"id": a[prefix + "id"]}).center
        # With both, the point wins: the id is often the item's row in a list, not the thing itself.
        if x is None or y is None:
            raise ValueError(f"Give {prefix}id, or {prefix}x and {prefix}y.")
        if self.shot is None:
            raise ValueError("There's no screen picture yet. Try again.")
        return self._grid(x, y)

    def _t_move_mouse(self, a: dict) -> Outcome:
        x, y = self._point(a)
        self.on_pointer(x, y)
        self.pg.moveTo(x, y)
        return Outcome(True, "Moved the pointer.")

    def _t_drag(self, a: dict) -> Outcome:
        (x1, y1), (x2, y2) = self._point(a), self._point(a, "to_")
        self.on_pointer(x1, y1)
        hold = a.get("hold")
        grabbed = windows.at(x1, y1)
        before = windows.rect(grabbed) if grabbed else None
        if hold:
            self.pg.keyDown(hold)
        try:
            self.drag(x1, y1, x2, y2)
        finally:
            if hold:
                self.pg.keyUp(hold)
        if grabbed and windows.rect(grabbed) != before:
            return Outcome(True, "Dragged: the whole window moved or was resized.")
        return Outcome(True, "Dragged. Check the picture to see whether it moved.")

    def _t_point_at(self, a: dict) -> Outcome:
        x, y = self._point(a)
        self.on_pin(x, y)
        label = str(a.get("label") or "").strip()
        if not label and a.get("id") is not None:
            el = self.elements.get(_int(a.get("id")))
            if el and el.name:
                label = el.name
        what = f'"{label}"' if label else f"({x}, {y})"
        return Outcome(True, f"Highlighted {what} on screen without clicking.")

    def _t_click_by_name(self, a: dict) -> Outcome:
        from desktop.uia import find_best_element

        name = str(a.get("name") or "").strip()
        near = str(a.get("near") or "").strip()
        el = find_best_element(list(self.elements.values()), name, near=near)
        if el is None:
            return Outcome(False, f'No visible control matched "{name}". Try click_at or zoom_in.')
        self._click_xy(*el.center, a.get("button"))
        extra = f' (near "{el.near}")' if el.near else ""
        return Outcome(True, f'Clicked [{el.id}] {el.kind} "{el.name}"{extra}.')

    def _t_hold_key(self, a: dict) -> Outcome:
        key = normalize_key(str(a.get("key") or ""))
        if not key:
            return Outcome(False, "Give a key name to hold.")
        secs = min(max(float(a.get("seconds") or 0.4), 0.05), 5.0)
        self.pg.keyDown(key)
        try:
            time.sleep(secs)
        finally:
            self.pg.keyUp(key)
        return Outcome(True, f"Held {key} for {secs:.2f}s.")

    def _t_draw_stroke(self, a: dict) -> Outcome:
        if self.shot is None:
            return Outcome(False, "There's no screen picture yet. Try again.")
        raw_pts = a.get("points") or []
        pts: list[tuple[int, int]] = []
        for item in raw_pts:
            if isinstance(item, (list, tuple)) and len(item) >= 2:
                pts.append(self._grid(item[0], item[1]))
        if len(pts) < 2:
            return Outcome(False, "Give at least two [x, y] points on the 0-999 grid.")
        self.on_pointer(*pts[0])
        smooth = True if a.get("smooth") is None else bool(a.get("smooth"))
        speed = str(a.get("speed") or "fast")
        n = self.stroke(pts, smooth=smooth, speed=speed)
        return Outcome(True, f"Drew live stroke through {len(pts)} waypoints ({n} samples).")

    def _t_draw_shape(self, a: dict) -> Outcome:
        if self.shot is None:
            return Outcome(False, "There's no screen picture yet. Try again.")
        shape = str(a.get("shape") or "circle")
        cx, cy = float(a["x"]), float(a["y"])
        w, h = float(a["width"]), float(a["height"])
        rot = float(a.get("rotation") or 0.0)
        sides = int(a.get("sides") or 5)
        grid_pts = pointer.shape_points(shape, cx, cy, w, h, rotation_deg=rot, sides=sides)
        px_pts = [self._grid(px, py) for px, py in grid_pts]
        self.on_pointer(*px_pts[0])
        smooth = shape.lower() in ("circle", "ellipse", "oval", "heart", "spiral")
        speed = str(a.get("speed") or "fast")
        n = self.stroke(px_pts, smooth=smooth, speed=speed)
        return Outcome(True, f"Drew live {shape} at ({round(cx)}, {round(cy)}) [{n} samples].")

    def _t_hold_mouse(self, a: dict) -> Outcome:
        action = str(a.get("action") or "down").lower()
        button = str(a.get("button") or "left").lower()
        x = y = None
        if a.get("x") is not None and a.get("y") is not None:
            if self.shot is None:
                return Outcome(False, "There's no screen picture yet. Try again.")
            x, y = self._grid(a["x"], a["y"])
            self.on_pointer(x, y)
        self.hold_mouse(action, x, y, button=button)
        return Outcome(True, f"Mouse {button} {action}.")

    def _t_zoom_in(self, a: dict) -> Outcome:
        if self.shot is None:
            return Outcome(False, "There's no screen picture yet. Try again.")
        from control.vision import zoom_jpeg

        gx, gy = int(a["x"]), int(a["y"])
        span = int(a.get("span") or 240)
        jpg, (gl, gt, gr, gb) = zoom_jpeg(self.shot, gx, gy, span=span)
        self.on_zoom_frame(jpg)
        return Outcome(
            True,
            f"Sent magnified view of x={gl}..{gr}, y={gt}..{gb} (full-screen 0-999 coordinates are labeled on the zoomed image).",
        )

    def _t_find_shapes(self, a: dict) -> Outcome:
        if self.shot is None:
            return Outcome(False, "There's no screen picture yet. Try again.")
        import numpy as np
        from desktop.shapes import detect_shapes

        arr = np.asarray(self.shot.image.convert("RGB"))
        color = str(a.get("color") or "").strip().lower()
        found = detect_shapes(arr, color=color)
        if not found:
            return Outcome(True, f"No painted {color or 'colored'} shapes detected.")
        return Outcome(True, "Painted shapes (0-999 grid):\n" + "\n".join(f"- {s.label}" for s in found))

    def _t_learn_skill(self, a: dict) -> Outcome:
        import skills_store

        skill = skills_store.learn_skill(
            name=str(a.get("name") or ""),
            instructions=str(a.get("instructions") or ""),
            apps=str(a.get("apps") or ""),
            tags=str(a.get("tags") or ""),
        )
        return Outcome(True, f'Learned live skill "{skill.name}" permanently.')

    def _t_recall_skills(self, a: dict) -> Outcome:
        import skills_store

        q = str(a.get("query") or "").strip()
        if q:
            items = skills_store.relevant_skills(request=q, limit=12)
        else:
            items = skills_store.list_skills(include_builtin=True)
        if not items:
            return Outcome(True, "No matching skills found.")
        lines = [f"- [{'learned' if not s.builtin else 'world'}] {s.name}: {s.instructions}" for s in items]
        return Outcome(True, "Skyride live skills:\n" + "\n".join(lines))

    def _t_forget_skill(self, a: dict) -> Outcome:
        import skills_store

        name = str(a.get("name") or "").strip()
        ok = skills_store.forget_skill(name)
        return Outcome(ok, f'Forgot learned skill "{name}".' if ok else f'No user-learned skill named "{name}".')

    def _t_recall_memory(self, a: dict) -> Outcome:
        if self.recall is None:
            return Outcome(True, "No session memory recorded yet.")
        hits = self.recall.find(str(a.get("query") or ""))
        if not hits:
            return Outcome(True, "No earlier screen text matched that query.")
        lines = [f'- [{title}] {line}' for title, line in hits]
        return Outcome(True, "Recalled from earlier in this session:\n" + "\n".join(lines))

    def _t_list_files(self, a: dict) -> Outcome:
        target = resolve_home_path(str(a.get("folder") or ""))
        if not target.exists():
            return Outcome(False, f"Folder not found: {target}")
        if not target.is_dir():
            return Outcome(False, f"Not a folder: {target}")
        entries = sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))
        lines: list[str] = []
        for p in entries[:MAX_LIST_RESULTS]:
            if p.is_dir():
                lines.append(f"[dir]  {p.name}/")
            else:
                try:
                    sz = p.stat().st_size
                except OSError:
                    sz = 0
                lines.append(f"[file] {p.name} ({_fmt_size(sz)})")
        if not lines:
            return Outcome(True, f"{target} is empty.")
        extra = f"\n... and {len(entries) - MAX_LIST_RESULTS} more" if len(entries) > MAX_LIST_RESULTS else ""
        return Outcome(True, f"Files in {target}:\n" + "\n".join(lines) + extra)

    def _t_find_files(self, a: dict) -> Outcome:
        query = str(a.get("query") or "").strip().lower()
        if not query:
            return Outcome(False, "Give a filename query to search for.")
        root = resolve_home_path(str(a.get("folder") or ""))
        if not root.exists() or not root.is_dir():
            return Outcome(False, f"Folder not found: {root}")
        home = Path.home().resolve()
        hits: list[str] = []
        skip_dirs = {"appdata", ".git", "node_modules", "__pycache__", ".venv", "venv"}
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d.lower() not in skip_dirs]
            for fn in filenames:
                if query in fn.lower():
                    full = Path(dirpath) / fn
                    try:
                        rel = str(full.relative_to(home))
                    except ValueError:
                        rel = str(full)
                    hits.append(rel)
                    if len(hits) >= MAX_FIND_RESULTS:
                        break
            if len(hits) >= MAX_FIND_RESULTS:
                break
        if not hits:
            return Outcome(True, f'No files matching "{a["query"]}" in {root}.')
        return Outcome(True, f"Found {len(hits)} file(s):\n" + "\n".join(hits))

    def _t_read_file(self, a: dict) -> Outcome:
        target = resolve_home_path(str(a.get("path") or ""))
        if not target.exists():
            return Outcome(False, f"File not found: {target}")
        if not target.is_file():
            return Outcome(False, f"Not a file: {target}")
        raw = target.read_bytes()
        truncated = len(raw) > MAX_READ_BYTES
        text = raw[:MAX_READ_BYTES].decode("utf-8", errors="replace")
        note = "\n...(truncated to 16 KB)" if truncated else ""
        return Outcome(True, f"{target.name}:\n{text}{note}")

    def _t_save_file(self, a: dict) -> Outcome:
        target = resolve_home_path(str(a.get("path") or ""))
        if target.is_dir():
            return Outcome(False, f"That path is a folder: {target}")
        target.parent.mkdir(parents=True, exist_ok=True)
        content = str(a.get("content", ""))
        target.write_text(content, encoding="utf-8")
        return Outcome(True, f"Saved {len(content)} characters to {target}.")

    def _t_system_info(self, _a: dict) -> Outcome:
        now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        os_name = f"{platform.system()} {platform.release()} ({platform.version()})"
        cpus = os.cpu_count() or 1
        anchor = "C:\\" if os.name == "nt" else "/"
        try:
            usage = shutil.disk_usage(anchor)
            free_gb = usage.free / (1024 ** 3)
            total_gb = usage.total / (1024 ** 3)
            disk = f"{free_gb:.1f} GB free of {total_gb:.1f} GB ({anchor})"
        except OSError:
            disk = "unavailable"
        return Outcome(True, f"Time: {now}\nOS: {os_name}\nCPUs: {cpus}\nDisk: {disk}")

    def _t_clipboard_read(self, _a: dict) -> Outcome:
        import pyperclip

        text = pyperclip.paste() or ""
        if not text:
            return Outcome(True, "Clipboard is empty.")
        if len(text) > MAX_READ_BYTES:
            text = text[:MAX_READ_BYTES] + "\n...(truncated)"
        return Outcome(True, text)

    def _t_clipboard_write(self, a: dict) -> Outcome:
        import pyperclip

        text = str(a.get("text", ""))
        pyperclip.copy(text)
        return Outcome(True, f"Copied {len(text)} characters to clipboard.")


def resolve_home_path(raw: str) -> Path:
    """Resolve a user path safely inside Path.home(); blocks escaping outside Home."""
    home = Path.home().resolve()
    cleaned = raw.strip().strip('"').strip("'")
    if not cleaned or cleaned in ("~", ".", "home", "Home"):
        return home
    expanded = Path(cleaned).expanduser()
    candidate = expanded if expanded.is_absolute() else (home / expanded)
    resolved = candidate.resolve()
    try:
        resolved.relative_to(home)
    except ValueError as exc:
        raise PermissionError(f"Access denied: {resolved} is outside your home folder ({home}).") from exc
    return resolved


def _fmt_size(n: int) -> str:
    if n < 1024:
        return f"{n} B"
    if n < 1024 ** 2:
        return f"{n / 1024:.1f} KB"
    return f"{n / (1024 ** 2):.1f} MB"


def _int(v) -> int:
    try:
        return int(v)
    except (TypeError, ValueError):
        return 0


def _short(text: str, n: int = 40) -> str:
    text = " ".join(str(text).split())
    return text if len(text) <= n else text[: n - 1] + "\u2026"


def _wait_browser(timeout: float = 3.0) -> None:
    """After opening a link, wait until a browser is in front."""
    end = time.monotonic() + timeout
    browsers = ("chrome", "msedge", "firefox", "brave", "opera", "vivaldi", "arc")
    while time.monotonic() < end:
        w = windows.foreground()
        if w and w.app.lower() in browsers:
            time.sleep(0.4)
            return
        time.sleep(0.1)
