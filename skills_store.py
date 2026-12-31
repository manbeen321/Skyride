"""Universal World Skills + User-Learned Live Skills for Skyride (pure live mode — zero scripting).

Skills are concise natural-language live playbooks stored locally in %LOCALAPPDATA%\\Skyride\\skills.json.
Skyride ships with built-in world skills covering every major category of desktop work (drawing,
design, browsers, Office, coding, media, communication, 3D/video, games, and Windows workflows)
and can learn new skills live whenever the user teaches it or discovers a better workflow.
"""

from __future__ import annotations

import json
import re
import time
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

from paths import DATA

SKILLS_FILE = DATA / "skills.json"

_SECRET_RE = re.compile(
    r"\b(?:password|passcode|secret|api[-_ ]?key|private key|otp|cvv|card number)\b"
    r"|(?:AIza[0-9A-Za-z\-_]{20,}|sk-[A-Za-z0-9]{16,}|ghp_[A-Za-z0-9]{16,})",
    re.I,
)


@dataclass
class Skill:
    name: str
    instructions: str
    apps: str = ""          # comma-separated app names / keywords (empty = universal)
    tags: str = ""          # comma-separated topic keywords
    builtin: bool = False
    updated: float = 0.0


BUILTIN_SKILLS: tuple[Skill, ...] = (
    Skill(
        name="Live Drawing & Canvas Art",
        apps="mspaint,paint,excalidraw,figma,photoshop,krita,gimp,canva,whiteboard,onenote,sketch",
        tags="draw,sketch,paint,art,circle,star,heart,house,face,diagram,arrow,line,brush,color,canvas",
        instructions=(
            "Operate the canvas live with draw_stroke and draw_shape (never write scripts). "
            "First pick the brush/pencil tool and color visually (use zoom_in if toolbar icons are tiny). "
            "Break drawings into clean layered strokes: outline/main shapes first, then details, shading, and labels. "
            "Inspect the screenshot after strokes; press ctrl+z to undo a messy stroke and redraw accurately."
        ),
        builtin=True,
    ),
    Skill(
        name="Web Browsing & Deep Research",
        apps="chrome,msedge,firefox,brave,opera,vivaldi,arc",
        tags="web,browser,search,research,tab,article,news,price,shop,download,youtube,google",
        instructions=(
            "Use open_url, web_search, tab, ctrl+l (address bar), ctrl+t (new tab), ctrl+f (find on page), "
            "and scroll to read full pages. When multiple identical buttons exist (like 'Add to cart' or 'Play'), "
            "read the nearby label text shown in SCREEN so you click the exact right row."
        ),
        builtin=True,
    ),
    Skill(
        name="Documents, Spreadsheets & Slides",
        apps="winword,excel,powerpnt,soffice,notepad,wordpad,notion,obsidian,docs,sheets,slides",
        tags="write,document,essay,report,excel,spreadsheet,table,formula,slide,presentation,format,pdf",
        instructions=(
            "Use fast keyboard shortcuts: ctrl+b/i/u for formatting, ctrl+s to save, ctrl+f to find, "
            "Tab/Enter/arrows to move cells in Excel/Sheets, ctrl+g to jump to any cell. "
            "Always click inside the document body or target cell before typing."
        ),
        builtin=True,
    ),
    Skill(
        name="Email, Chat & Social Messaging",
        apps="outlook,discord,slack,teams,ms-teams,whatsapp,telegram,gmail,mail",
        tags="email,mail,message,chat,reply,send,post,dm,channel,inbox",
        instructions=(
            "Use ctrl+k for quick-switching channels/chats in Discord/Slack/Teams. "
            "Verify the recipient/channel name on screen before typing. Draft messages cleanly and ONLY send/post "
            "if the user explicitly asked to send (always set risky=true on the final Send click or Enter)."
        ),
        builtin=True,
    ),
    Skill(
        name="Media, Music & Video Control",
        apps="spotify,vlc,wmplayer,youtube,netflix,music,video,mpv",
        tags="play,pause,music,song,video,volume,mute,next,previous,playlist,fullscreen,captions",
        instructions=(
            "Use the direct media tool for play_pause/next/previous/volume/mute even when the player is in the background. "
            "On YouTube use '/' to search, 'f' for fullscreen, 'k' play/pause, 'c' captions, 'j'/'l' skip 10s."
        ),
        builtin=True,
    ),
    Skill(
        name="Visual Design, 3D & Video Editing",
        apps="blender,premiere,capcut,resolve,afterfx,audacity,obs64,figma,canva",
        tags="3d,video,edit,timeline,cut,render,export,audio,layer,frame,zoom,pan",
        instructions=(
            "Many creative apps hide buttons from Windows UI Automation. Rely on the 0-999 visual grid, "
            "use zoom_in on dense icon toolbars before clicking, use drag for sliders/timelines/handles, "
            "and use spacebar to preview playback."
        ),
        builtin=True,
    ),
    Skill(
        name="Coding & Developer Workspaces",
        apps="code,cursor,pycharm,idea,devenv,windowsterminal,cmd,powershell,github",
        tags="code,editor,file,terminal,git,debug,run,repo,vscode,branch",
        instructions=(
            "Use ctrl+p to open files, ctrl+shift+p for Command Palette, ctrl+g for line numbers, "
            "and ctrl+` for terminal focus. Always work live through visible UI controls unless the user "
            "explicitly asks to type a command into their open terminal."
        ),
        builtin=True,
    ),
    Skill(
        name="Games & Custom Canvas Apps",
        apps="steam,roblox,minecraft,unity,unreal,aimlab,osu,game,canvas",
        tags="game,play,target,circle,tile,click,hold,move,steer,level,score,canvas",
        instructions=(
            "When UI Automation lists few controls, use find_shapes to locate colored targets/buttons "
            "and zoom_in to inspect small targets. Use click_at, drag, hold_mouse, and hold_key with exact "
            "0-999 screen coordinates. Verify every move on the live screen."
        ),
        builtin=True,
    ),
    Skill(
        name="Windows Desktop, Files & Teaching",
        apps="explorer,settings,control,taskmgr,desktop",
        tags="file,folder,desktop,downloads,documents,organize,rename,copy,clipboard,where,show,teach,settings",
        instructions=(
            "Use list_files, find_files, read_file, save_file, system_info, clipboard_read, and clipboard_write "
            "for instant home-folder tasks. Use double-click to open items in Explorer/Desktop. "
            "When the user asks 'show me where', use point_at to circle the target without clicking."
        ),
        builtin=True,
    ),
)


def _read_custom(path: Path = SKILLS_FILE) -> list[Skill]:
    if not path.exists():
        return []
    try:
        raw = json.loads(path.read_text(encoding="utf-8") or "[]")
    except Exception:
        return []
    out: list[Skill] = []
    for item in raw if isinstance(raw, list) else []:
        if not isinstance(item, dict):
            continue
        name = str(item.get("name") or "").strip()
        instructions = str(item.get("instructions") or "").strip()
        if not name or not instructions:
            continue
        out.append(Skill(
            name=name,
            instructions=instructions,
            apps=str(item.get("apps") or "").strip(),
            tags=str(item.get("tags") or "").strip(),
            builtin=False,
            updated=float(item.get("updated") or 0.0),
        ))
    return out


def _write_custom(skills: list[Skill], path: Path = SKILLS_FILE) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = [asdict(s) for s in skills if not s.builtin]
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def list_skills(path: Path = SKILLS_FILE, include_builtin: bool = True) -> list[Skill]:
    """Return user-learned skills first, followed by built-in universal world skills."""
    custom = _read_custom(path)
    return custom + (list(BUILTIN_SKILLS) if include_builtin else [])


def learn_skill(name: str, instructions: str, apps: str = "", tags: str = "",
                path: Path = SKILLS_FILE) -> Skill:
    """Save or update a live natural-language skill (never stores secrets or executable scripts)."""
    clean_name = " ".join(str(name or "").split()).strip()
    clean_inst = " ".join(str(instructions or "").split()).strip()
    if not clean_name:
        raise ValueError("Give the skill a clear short name.")
    if not clean_inst:
        raise ValueError("Give the skill clear live instructions.")
    if _SECRET_RE.search(clean_name) or _SECRET_RE.search(clean_inst):
        raise ValueError("Refused: never store passwords, API keys, or payment secrets inside skills.")
    clean_apps = ", ".join(p.strip().lower() for p in str(apps or "").split(",") if p.strip())
    clean_tags = ", ".join(p.strip().lower() for p in str(tags or "").split(",") if p.strip())
    existing = _read_custom(path)
    skill = Skill(name=clean_name, instructions=clean_inst, apps=clean_apps, tags=clean_tags,
                  builtin=False, updated=time.time())
    updated = [s for s in existing if s.name.lower() != clean_name.lower()]
    updated.insert(0, skill)
    _write_custom(updated, path)
    return skill


def forget_skill(name: str, path: Path = SKILLS_FILE) -> bool:
    """Delete a user-learned skill by name (built-in skills stay available)."""
    target = str(name or "").strip().lower()
    if not target:
        return False
    existing = _read_custom(path)
    kept = [s for s in existing if s.name.lower() != target]
    if len(kept) == len(existing):
        return False
    _write_custom(kept, path)
    return True


def _tokens(text: str) -> set[str]:
    return set(re.findall(r"[a-z0-9]+", str(text or "").lower()))


def relevant_skills(app_name: str = "", window_title: str = "", request: str = "",
                    limit: int = 4, path: Path = SKILLS_FILE) -> list[Skill]:
    """Rank built-in + user-learned skills matching the current app, window title, and request."""
    app_low = str(app_name or "").strip().lower()
    hay = _tokens(f"{app_name} {window_title} {request}")
    scored: list[tuple[float, Skill]] = []
    for s in list_skills(path=path, include_builtin=True):
        score = 0.0
        app_terms = {a.strip().lower() for a in s.apps.split(",") if a.strip()}
        tag_terms = _tokens(f"{s.name} {s.tags}")
        if app_low and any(app_low in a or a in app_low for a in app_terms):
            score += 6.0
        if hay & app_terms:
            score += 4.0 * len(hay & app_terms)
        if hay & tag_terms:
            score += 2.0 * len(hay & tag_terms)
        if not s.builtin:
            # Always favor user-taught skills; include general user skills even without app match.
            score += 3.5 if score > 0 else (1.5 if not app_terms else 0.0)
        if score > 0:
            scored.append((score, s))
    scored.sort(key=lambda pair: (-pair[0], pair[1].builtin, pair[1].name.lower()))
    return [s for _, s in scored[:limit]]


def format_skills_hint(app_name: str = "", window_title: str = "", request: str = "",
                       limit: int = 4, path: Path = SKILLS_FILE) -> str:
    """Compact live skill context to attach to Gemini Live for the active app & task."""
    matched = relevant_skills(app_name=app_name, window_title=window_title, request=request,
                              limit=limit, path=path)
    if not matched:
        return ""
    lines = ["ACTIVE LIVE SKILLS (follow live using mouse/keyboard/vision — never write scripts):"]
    for s in matched:
        kind = "learned" if not s.builtin else "world"
        lines.append(f"- [{kind}] {s.name}: {s.instructions}")
    return "\n".join(lines)


def serialize_skills(path: Path = SKILLS_FILE) -> list[dict[str, Any]]:
    return [asdict(s) for s in list_skills(path=path, include_builtin=True)]
