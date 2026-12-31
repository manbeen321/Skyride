"""Cross-window live session recall memory (adapted from ZeroDive's recall.py).

During long, limitless tasks across many windows and tabs, Skyride indexes text it observes
locally in RAM so Gemini Live can instantly recall any number, ID, address, or fact seen earlier
without losing track after hours of work.
"""

from __future__ import annotations

import re

_WORD = re.compile(r"\w+(?:[-./]\w+)*")
_NUMBER = re.compile(r"\d")


def _words(text: str) -> set[str]:
    return set(_WORD.findall(text.casefold()))


def _parts(word: str) -> list[str]:
    return [p for p in re.split(r"[-./]", word) if p] if _NUMBER.search(word) else []


class SessionRecall:
    """Fast local inverted index of text observed across windows during a session."""

    MAX_CHARS = 20_000_000

    def __init__(self) -> None:
        self.rows: list[tuple[str, str]] = []
        self.at: dict[str, set[int]] = {}
        self.known: set[tuple[str, str]] = set()
        self.size = 0

    def add(self, title: str, lines: list[str]) -> None:
        clean_title = (title or "screen").strip()[:80]
        for raw in lines:
            line = " ".join(str(raw or "").split()).strip()
            if len(line) < 3 or (clean_title, line) in self.known:
                continue
            self.known.add((clean_title, line))
            idx = len(self.rows)
            for word in _words(line):
                for w in {word, *_parts(word)}:
                    self.at.setdefault(w, set()).add(idx)
            self.rows.append((clean_title, line))
            self.size += len(line)
        if self.size > self.MAX_CHARS and len(self.rows) > 2:
            kept = self.rows[-(len(self.rows) // 2):]
            self.__init__()
            for t, l in kept:
                self.add(t, [l])

    def find(self, query: str, limit: int = 8) -> list[tuple[str, str]]:
        """Return newest observed lines matching the query's rarest words."""
        qwords = _words(query)
        if not qwords:
            return []
        hits: dict[int, int] = {}
        for w in qwords:
            for row_id in self.at.get(w, ()):
                hits[row_id] = hits.get(row_id, 0) + 1
        if not hits:
            return []
        ranked = sorted(hits.items(), key=lambda pair: (-pair[1], -pair[0]))
        return [self.rows[idx] for idx, _ in ranked[:limit]]
