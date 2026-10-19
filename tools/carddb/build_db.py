"""Build the card image-hash database the app uses when text can't identify a card.

    ../.venv/bin/python build_db.py [--limit N] [--workers 4]

1. Downloads Scryfall's `default_cards` bulk file (every printing, in English or its only
   printed language) and keeps paper printings that have an image.
2. Downloads each face's `normal` image (488x680) into cache/img/. File names carry the
   image's version stamp from its URL, so a re-scan (spoiler image replaced by the real one)
   is fetched again and everything else is reused. Resumable: rerun after an interruption.
3. Hashes every image (cardhash.py), caching hashes per file in cache/hashes.sqlite.
4. Writes out/carddb.sqlite, plus out/carddb.sqlite.gz + out/manifest.json for a future
   download server and out/app-assets/carddb/ for bundling into the app.

The same database holds a `cards` table for deck legality (docs/plans/legality.md): one row per
card name with Scryfall's legalities, type line and rules text, copied as they are, and whether a
paper printing was common or uncommon (Pauper Commander's 99 and commanders; the user counts
paper printings only, where Scryfall's own Pauper Commander legality counts MTGO's too).
The app reads the rules from them (CardRules.kt), the same way as from Scryfall's API answers.

Images come from cards.scryfall.io, which is not subject to the API's 10 requests/s limit;
still, downloads run on a few threads only, with a descriptive User-Agent.
"""

import argparse
import gzip
import hashlib
import http.client
import json
import shutil
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from collections import defaultdict
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlparse

import cv2

import cardhash

HERE = Path(__file__).resolve().parent
CACHE = HERE / "cache"
IMG = CACHE / "img"
OUT = HERE / "out"
USER_AGENT = "MtgScanner-carddb/0.1 (com.hawwwran.mtgscanner)"
BULK_INDEX = "https://api.scryfall.com/bulk-data/default-cards"
SKIP_IMAGE_STATUS = {"missing", "placeholder"}
# No deck format allows these, and they can share a real card's name (Jumpstart's theme cards
# "Inferno", "Blink").
NOT_DECK_CARDS = {"token", "double_faced_token", "emblem", "art_series", "front_card"}
LEGALITY = {"legal": "l", "not_legal": "n", "banned": "b", "restricted": "r"}


def http_get(url: str, accept: str = "*/*", attempts: int = 5) -> bytes:
    for attempt in range(attempts):
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": accept})
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                return resp.read()
        except urllib.error.HTTPError as e:
            if e.code == 404 or attempt == attempts - 1:
                raise
            # 429 or 5xx: back off harder each time.
            time.sleep(2 ** attempt * (5 if e.code == 429 else 1))
        except (urllib.error.URLError, http.client.HTTPException, OSError):
            # OSError covers timeouts, resets and TLS errors; HTTPException covers a body cut
            # short mid-read (IncompleteRead).
            if attempt == attempts - 1:
                raise
            time.sleep(2 ** attempt)
    raise AssertionError("unreachable")


def fetch_bulk() -> tuple[Path, str]:
    index = json.loads(http_get(BULK_INDEX, "application/json"))
    url, updated = index["jsonl_download_uri"], index["updated_at"]
    path = CACHE / Path(urlparse(url).path).name
    if not path.exists():
        print(f"downloading {url}", flush=True)
        tmp = path.with_suffix(".part")
        tmp.write_bytes(http_get(url))
        tmp.rename(path)
    return path, updated


def faces(card: dict) -> list[tuple[int, str]]:
    """(face index, normal image URL) for each face with its own image."""
    if card.get("image_uris", {}).get("normal"):
        return [(0, card["image_uris"]["normal"])]
    return [(i, f["image_uris"]["normal"]) for i, f in enumerate(card.get("card_faces", []))
            if f.get("image_uris", {}).get("normal")]


def read_bulk(bulk: Path) -> tuple[list[dict], dict[str, dict]]:
    """The image entries of every paper printing, and the deck rules of every paper card by name."""
    entries = []
    cards = {}
    rarities = defaultdict(set)
    with gzip.open(bulk, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip().rstrip(",")
            if not line.startswith("{"):
                continue
            card = json.loads(line)
            if "paper" not in card.get("games", []):
                continue
            rarities[card["name"]].add(card.get("rarity"))
            if card.get("layout") not in NOT_DECK_CARDS:
                add_rules(cards, card)
            if card.get("image_status") in SKIP_IMAGE_STATUS:
                continue
            for face, url in faces(card):
                stamp = urlparse(url).query or "0"
                entries.append({
                    "id": card["id"], "face": face, "name": card["name"], "set": card["set"],
                    "cn": card["collector_number"], "lang": card["lang"], "url": url,
                    "file": f"{card['id']}-{face}-{stamp}.jpg",
                })
    for name, rules in cards.items():
        rules["common"] = "common" in rarities[name]
        rules["uncommon"] = "uncommon" in rarities[name]
    return entries, cards


def add_rules(cards: dict[str, dict], card: dict) -> None:
    """
    The card's rules under its name. Of printings that differ, the one legal in the most formats
    is kept: a name can belong to two cards (an Un-set card or a plane next to a real one), and
    Old School's legality goes by printing (no other format's does, checked on the 2026-10-14
    bulk file).
    """
    legalities = card.get("legalities", {})
    score = sum(v in ("legal", "restricted") for v in legalities.values())
    kept = cards.get(card["name"])
    if kept is not None and kept["score"] >= score:
        return
    card_faces = card.get("card_faces", [])
    cards[card["name"]] = {
        "score": score,
        "legalities": legalities,
        # Reversible cards have them only per face.
        "type_line": card.get("type_line") or " // ".join(f.get("type_line", "") for f in card_faces),
        "oracle_text": card.get("oracle_text") or "\n//\n".join(f.get("oracle_text", "") for f in card_faces),
    }


def download(entry: dict) -> str | None:
    path = IMG / entry["file"]
    if path.exists():
        return None
    try:
        data = http_get(entry["url"])
    except (urllib.error.URLError, http.client.HTTPException, OSError) as e:
        return f"{entry['id']} face {entry['face']}: {e}"
    tmp = path.with_suffix(".part")
    tmp.write_bytes(data)
    tmp.rename(path)
    return None


def hash_file(name: str) -> tuple[str, bytes | None, bytes | None]:
    img = cv2.imread(str(IMG / name), cv2.IMREAD_COLOR)
    if img is None:
        return name, None, None
    full, art = cardhash.card_hashes(img)
    return name, full, art


def hash_all(files: list[str], workers: int) -> dict[str, tuple[bytes, bytes]]:
    db = sqlite3.connect(CACHE / "hashes.sqlite")
    db.execute("CREATE TABLE IF NOT EXISTS h (file TEXT PRIMARY KEY, version INT, full BLOB, art BLOB)")
    known = {f: (full, art) for f, full, art in
             db.execute("SELECT file, full, art FROM h WHERE version = ?", (cardhash.HASH_VERSION,))}
    todo = [f for f in files if f not in known]
    print(f"hashing {len(todo)} new images ({len(known)} cached)", flush=True)
    with ProcessPoolExecutor(workers) as pool:
        for n, (name, full, art) in enumerate(pool.map(hash_file, todo, chunksize=64), 1):
            if full is None:
                print(f"unreadable image {name}", file=sys.stderr)
                continue
            known[name] = (full, art)
            db.execute("INSERT OR REPLACE INTO h VALUES (?, ?, ?, ?)", (name, cardhash.HASH_VERSION, full, art))
            if n % 5000 == 0:
                db.commit()
                print(f"  hashed {n}/{len(todo)}", flush=True)
    db.commit()
    db.close()
    return known


def write_db(entries: list[dict], hashes: dict, cards: dict[str, dict], bulk_updated: str) -> Path:
    OUT.mkdir(exist_ok=True)
    path = OUT / "carddb.sqlite"
    tmp = path.with_suffix(".tmp")
    tmp.unlink(missing_ok=True)
    db = sqlite3.connect(tmp)
    db.executescript("""
        CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
        CREATE TABLE printings (
            id TEXT NOT NULL, face INTEGER NOT NULL, name TEXT NOT NULL,
            set_code TEXT NOT NULL, collector_number TEXT NOT NULL, lang TEXT NOT NULL,
            full_hash BLOB NOT NULL, art_hash BLOB NOT NULL,
            PRIMARY KEY (id, face)
        ) WITHOUT ROWID;
        CREATE TABLE cards (
            name TEXT PRIMARY KEY, legalities TEXT NOT NULL, type_line TEXT NOT NULL, oracle_text TEXT NOT NULL,
            common INTEGER NOT NULL, uncommon INTEGER NOT NULL
        ) WITHOUT ROWID;
    """)
    rows = [(e["id"], e["face"], e["name"], e["set"], e["cn"], e["lang"], *hashes[e["file"]])
            for e in entries if e["file"] in hashes]
    db.executemany("INSERT INTO printings VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows)
    # One letter per format, in the order meta's legality_formats lists them.
    formats = sorted({f for c in cards.values() for f in c["legalities"]})
    db.executemany("INSERT INTO cards VALUES (?, ?, ?, ?, ?, ?)", [
        (name, "".join(LEGALITY.get(c["legalities"].get(f), "n") for f in formats), c["type_line"], c["oracle_text"],
         int(c["common"]), int(c["uncommon"]))
        for name, c in cards.items()
    ])
    built = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    meta = {"hash_version": str(cardhash.HASH_VERSION), "built_at": built,
            "bulk_updated_at": bulk_updated, "count": str(len(rows)),
            "legality_formats": ",".join(formats), "cards": str(len(cards))}
    db.executemany("INSERT INTO meta VALUES (?, ?)", meta.items())
    db.commit()
    db.execute("VACUUM")
    db.close()
    tmp.replace(path)

    gz = OUT / "carddb.sqlite.gz"
    gz.write_bytes(gzip.compress(path.read_bytes(), 9))
    manifest = {**meta, "count": len(rows), "hash_version": cardhash.HASH_VERSION,
                "file": gz.name, "size": gz.stat().st_size,
                "sha256": hashlib.sha256(gz.read_bytes()).hexdigest()}
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")

    # The app bundles this directory as assets (app/build.gradle.kts) and installs the database
    # on first launch, or when a newer build is bundled than the one installed.
    assets = OUT / "app-assets" / "carddb"
    assets.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(path, assets / "carddb.sqlite")
    bundled = {k: manifest[k] for k in ("hash_version", "built_at", "count")}
    (assets / "manifest.json").write_text(json.dumps(bundled, indent=2) + "\n")
    return path


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, help="only the first N printings (smoke test)")
    ap.add_argument("--workers", type=int, default=4, help="download threads")
    ap.add_argument("--hash-workers", type=int, default=8)
    args = ap.parse_args()

    IMG.mkdir(parents=True, exist_ok=True)
    bulk, updated = fetch_bulk()
    entries, cards = read_bulk(bulk)
    if args.limit:
        entries = entries[: args.limit]
    print(f"{len(entries)} card faces, {len(cards)} cards from {bulk.name}", flush=True)

    missing = [e for e in entries if not (IMG / e["file"]).exists()]
    print(f"downloading {len(missing)} images on {args.workers} threads", flush=True)
    failures = []
    started = time.monotonic()
    with ThreadPoolExecutor(args.workers) as pool:
        futures = [pool.submit(download, e) for e in missing]
        for n, fut in enumerate(as_completed(futures), 1):
            if err := fut.result():
                failures.append(err)
            if n % 1000 == 0:
                rate = n / (time.monotonic() - started)
                print(f"  {n}/{len(missing)} ({rate:.0f}/s, {len(failures)} failed)", flush=True)
    for err in failures:
        print(f"download failed: {err}", file=sys.stderr)

    present = [e["file"] for e in entries if (IMG / e["file"]).exists()]
    hashes = hash_all(present, args.hash_workers)
    path = write_db(entries, hashes, cards, updated)
    print(f"wrote {path} ({path.stat().st_size / 1e6:.1f} MB), "
          f"{len(failures)} download failures", flush=True)


if __name__ == "__main__":
    main()
