"""Builds dist/SkyrideSetup.exe (installer) and dist/Skyride-Portable.zip (portable).

    python installer\\build.py

Needs Inno Setup 6 (winget install JRSoftware.InnoSetup or choco install innosetup).
Everything intermediate goes in build/. Private user files are never packed.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
os.chdir(ROOT)

from paths import VERSION  # noqa: E402

BUILD, DIST = ROOT / "build", ROOT / "dist"
PYTHON = BUILD / "venv" / "Scripts" / "python.exe"
APP = BUILD / "app" / "Skyride"
PRIVATE = (".env", "settings.json", "runs", "app.log")


def run(*args, **kw) -> None:
    subprocess.run([str(a) for a in args], check=True, **kw)


def make_icon(path: Path) -> None:
    from PIL import Image

    from ui.flower import INK, draw_flower, draw_mark

    def picture(size: int) -> Image.Image:
        big = 4 * size                                  # drawn large and shrunk, for smooth edges
        flower = Image.fromarray((draw_flower(big, big / 60) * 255 + 0.5).astype("uint8"), "RGBA")
        n = round(big * (0.5 if size <= 32 else 0.42))  # a bigger aircraft where it's tiny
        mark = Image.fromarray((draw_mark(n) * 235).astype("uint8"), "L")
        at = (big - n) // 2
        flower.paste(Image.new("RGBA", (n, n), (*INK, 255)), (at, at), mark)
        return flower.resize((size, size), Image.LANCZOS)

    sizes = (256, 128, 64, 48, 40, 32, 24, 20, 16)
    pictures = [picture(s) for s in sizes]
    pictures[0].save(path, sizes=[(s, s) for s in sizes], append_images=pictures[1:])


def prepare() -> None:
    """A clean Python with only what Skyride needs, at the versions in versions.txt."""
    BUILD.mkdir(exist_ok=True)
    if not PYTHON.exists():
        run(sys.executable, "-m", "venv", BUILD / "venv")
    needs = [line for line in (ROOT / "requirements.txt").read_text(encoding="utf-8").splitlines()
             if not line.startswith("pytest")]
    (BUILD / "needs.txt").write_text("\n".join(needs + ["pyinstaller>=6.10"]), encoding="utf-8")
    run(PYTHON, "-m", "pip", "install", "-q", "--no-cache-dir", "--disable-pip-version-check",
        "-r", BUILD / "needs.txt", "-c", ROOT / "installer" / "versions.txt")
    # Pre-generate comtypes UIAutomation wrappers so PyInstaller bundles them cleanly.
    run(PYTHON, "-c",
        "import comtypes.client; comtypes.client.GetModule('UIAutomationCore.dll'); "
        "comtypes.client.GetModule('oleacc.dll')")


def pack() -> None:
    shutil.rmtree(BUILD / "app", ignore_errors=True)
    sep = os.pathsep
    run(PYTHON, "-m", "PyInstaller", "--noconfirm", "--clean", "--log-level", "WARN",
        "--onedir", "--windowed", "--name", "Skyride", "--icon", BUILD / "skyride.ico",
        "--distpath", BUILD / "app", "--workpath", BUILD / "work", "--specpath", BUILD,
        "--paths", str(ROOT),
        "--add-data", f"{ROOT / 'ui' / 'web'}{sep}ui/web",
        "--add-data", f"{ROOT / 'config.yaml'}{sep}.",
        "--hidden-import", "pynput.keyboard._win32",
        "--hidden-import", "pynput.mouse._win32",
        "--hidden-import", "live_models",
        "--hidden-import", "skills_store",
        "--hidden-import", "recall_memory",
        "--hidden-import", "control.vision",
        "--hidden-import", "desktop.shapes",
        "--hidden-import", "voice.live_speaker",
        "--hidden-import", "pyperclip",
        "--hidden-import", "comtypes.gen.UIAutomationClient",
        "--hidden-import", "comtypes.gen.Accessibility",
        ROOT / "main.py")
    leaked = [p for p in APP.rglob("*") if p.name in PRIVATE]
    if leaked:
        raise SystemExit(f"Stopped: private files were packed: {leaked}")


def check() -> None:
    result = BUILD / "self-test.txt"
    result.unlink(missing_ok=True)
    code = subprocess.run([str(APP / "Skyride.exe"), "--self-test", str(result)], timeout=120).returncode
    print(result.read_text(encoding="utf-8") if result.exists() else "The app wrote no result.")
    if code:
        raise SystemExit("Stopped: the built app failed its self-test.")


def portable_zip() -> Path:
    """Create a fast-start extract-and-run portable zip alongside the installer."""
    DIST.mkdir(exist_ok=True)
    out = DIST / "Skyride-Portable.zip"
    if out.exists():
        out.unlink()
    with zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for file in sorted(APP.rglob("*")):
            if file.is_file():
                zf.write(file, Path("Skyride") / file.relative_to(APP))
    return out


def installer() -> None:
    places = [shutil.which("iscc")] + [Path(os.environ.get(v, "")) / p / "Inno Setup 6" / "ISCC.exe" for v, p in
                                       (("LOCALAPPDATA", "Programs"), ("ProgramFiles(x86)", ""), ("ProgramFiles", ""))]
    iscc = next((p for p in places if p and Path(p).exists()), None)
    if not iscc:
        raise SystemExit("Inno Setup 6 is missing: winget install JRSoftware.InnoSetup")
    DIST.mkdir(exist_ok=True)
    run(iscc, "/Qp", f"/DVersion={VERSION}", ROOT / "installer" / "skyride.iss")


if __name__ == "__main__":
    prepare()
    make_icon(BUILD / "skyride.ico")
    pack()
    check()
    pzip = portable_zip()
    installer()
    out = DIST / "SkyrideSetup.exe"
    print(f"Built {out} ({out.stat().st_size / 1e6:.1f} MB) and {pzip} ({pzip.stat().st_size / 1e6:.1f} MB), version {VERSION}")
