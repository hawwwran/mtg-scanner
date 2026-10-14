"""Download and cache the Scryfall reference set for the visual-matching experiment.

Reference set = every printing in set WHO plus every printing of the two test cards.
Search pages and images are cached under cache/, so a re-run makes no network calls.
Stdlib only, so it can run before the venv exists: `python3 refs.py`.
"""

import json
import time
import urllib.parse
import urllib.request
from pathlib import Path

CACHE = Path(__file__).resolve().parent / "cache"
IMG_DIR = CACHE / "img"
INDEX = CACHE / "refs.json"

UA = "mtg-scanner-dev/0.1"
API_DELAY_S = 0.1  # Scryfall asks for 50-100 ms between API requests
QUERIES = ["e:who", '!"Sungrass Prairie"', '!"Glacial Fortress"']

_last_api_call = 0.0


def _get(url: str, accept: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": accept})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()


def _api_get(url: str) -> dict:
    global _last_api_call
    wait = API_DELAY_S - (time.monotonic() - _last_api_call)
    if wait > 0:
        time.sleep(wait)
    try:
        return json.loads(_get(url, "application/json"))
    finally:
        _last_api_call = time.monotonic()


def _search_all(query: str) -> list[dict]:
    slug = "".join(c if c.isalnum() else "_" for c in query).strip("_")
    cache_file = CACHE / f"search_{slug}.json"
    if cache_file.exists():
        return json.loads(cache_file.read_text())
    params = urllib.parse.urlencode({"q": query, "unique": "prints", "order": "set"})
    url = f"https://api.scryfall.com/cards/search?{params}"
    cards: list[dict] = []
    while url:
        page = _api_get(url)
        cards.extend(page["data"])
        url = page.get("next_page") if page.get("has_more") else None
    cache_file.write_text(json.dumps(cards))
    return cards


def _image_url(card: dict) -> str | None:
    if "image_uris" in card:
        return card["image_uris"].get("normal")
    faces = card.get("card_faces") or []
    if faces and "image_uris" in faces[0]:
        return faces[0]["image_uris"].get("normal")
    return None


def load_refs() -> list[dict]:
    """Return [{id, set, collector_number, name, path}], downloading anything missing."""
    if INDEX.exists():
        refs = json.loads(INDEX.read_text())
        if all(Path(r["path"]).exists() for r in refs):
            return refs
    CACHE.mkdir(parents=True, exist_ok=True)
    IMG_DIR.mkdir(parents=True, exist_ok=True)
    by_id: dict[str, dict] = {}
    for q in QUERIES:
        for card in _search_all(q):
            by_id.setdefault(card["id"], card)
    refs = []
    for cid, card in by_id.items():
        url = _image_url(card)
        if not url:
            print(f"no image: {card['set']}/{card['collector_number']} {card['name']}")
            continue
        path = IMG_DIR / f"{cid}.jpg"
        if not path.exists():
            path.write_bytes(_get(url, "*/*"))  # cards.scryfall.io, sequential
        refs.append({
            "id": cid,
            "set": card["set"],
            "collector_number": card["collector_number"],
            "name": card["name"],
            "path": str(path),
        })
    INDEX.write_text(json.dumps(refs, indent=1))
    return refs


if __name__ == "__main__":
    refs = load_refs()
    sets: dict[str, int] = {}
    for r in refs:
        sets[r["set"]] = sets.get(r["set"], 0) + 1
    print(f"{len(refs)} references; per set: {sorted(sets.items(), key=lambda kv: -kv[1])}")
