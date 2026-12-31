"""Auto-detects Google Gemini Live models available on the user's API key and handles quota fallbacks."""

from __future__ import annotations

import re
from typing import Any

import requests

GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta"


def list_live_models(api_key: str, base_url: str = GEMINI_API_BASE, timeout: float = 15.0) -> list[dict[str, Any]]:
    """Query Google AI's /v1beta/models (paginated) and return every Gemini Live model on this key."""
    key = (api_key or "").strip()
    if not key:
        raise ValueError("Paste your Google Gemini API key first.")

    found: list[dict[str, Any]] = []
    seen: set[str] = set()
    page_token = ""
    base = base_url.rstrip("/")

    for _ in range(5):
        params: dict[str, str] = {"pageSize": "200"}
        if page_token:
            params["pageToken"] = page_token
        try:
            r = requests.get(f"{base}/models", headers={"x-goog-api-key": key}, params=params, timeout=timeout)
        except requests.RequestException as exc:
            raise RuntimeError(f"Could not reach Google AI: {exc}") from exc
        if r.status_code in (400, 401, 403):
            raise ValueError("Google AI rejected that API key. Check your key at aistudio.google.com.")
        if r.status_code != 200:
            raise RuntimeError(f"Google AI returned HTTP {r.status_code} while listing models.")
        payload = r.json()
        for m in payload.get("models") or []:
            mid = str(m.get("name") or "").removeprefix("models/").strip()
            if not mid or mid in seen:
                continue
            methods = list(m.get("supportedGenerationMethods") or [])
            low = mid.lower()
            is_live = ("bidiGenerateContent" in methods) or ("live" in low) or ("native-audio" in low)
            if not is_live:
                continue
            seen.add(mid)
            disp = str(m.get("displayName") or mid).strip() or mid
            found.append({
                "id": mid,
                "display_name": disp,
                "description": str(m.get("description") or "").strip(),
                "input_limit": int(m.get("inputTokenLimit") or 0),
                "is_live": True,
                "methods": methods,
            })
        page_token = payload.get("nextPageToken") or ""
        if not page_token:
            break

    def sort_key(item: dict[str, Any]):
        low = item["id"].lower()
        # Prefer newest Gemini Live models first
        is_gem = low.startswith("gemini")
        is_preview = "preview" in low or "exp" in low
        return (not is_gem, is_preview, [-ord(c) for c in low])

    found.sort(key=sort_key)
    return found


_QUOTA_RE = re.compile(r"quota|exceeded|billing|1011|resource_exhausted|rate.?limit", re.I)
_MISSING_RE = re.compile(r"not found|not supported|1008|unsupported|invalid model", re.I)


def is_fallback_worthy(err_text: str) -> bool:
    """True when the error is a quota/billing or unsupported-model error worth trying another Live model for."""
    return bool(_QUOTA_RE.search(err_text) or _MISSING_RE.search(err_text))


def friendly_error(err_text: str, model: str) -> str:
    """Turn raw WebSocket/API errors into a clear, actionable message for the user."""
    if _QUOTA_RE.search(err_text):
        return (f"Google quota reached for {model}. Pick another Live model in Settings > API key & Model, "
                "wait a minute, or check billing on aistudio.google.com.")
    if _MISSING_RE.search(err_text):
        return f"Model '{model}' isn't available on your Gemini key. Open Settings > API key & Model to pick an auto-detected Live model."
    if "api_key" in err_text.lower() or "401" in err_text or "403" in err_text:
        return "Google rejected your Gemini API key. Open Settings > API key & Model to update it."
    return err_text
