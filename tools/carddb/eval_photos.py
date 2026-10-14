"""Check detection + hashing on the test photos against a reference set.

    ../.venv/bin/python eval_photos.py [--db out/carddb.sqlite] [--negatives DIR]

Without --db the reference set is the visual experiment's 1225 WHO-era images plus
cache/eval/vis-117.jpg. For each photo every candidate quad, upright and turned 180°, is
hashed; the best-scoring (art + full Hamming) entry wins.

--negatives DIR runs every image in DIR that shows no card instead, to see how close a
non-card gets to its best match: the app's acceptance thresholds have to sit beyond that.
"""

import argparse
import csv
import json
import sqlite3
import time
from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np

import cardhash
import detect_card

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
PHOTOS = ROOT / "testdata" / "photos"


@dataclass
class Refs:
    keys: list[str]       # "set/number"
    names: np.ndarray     # object array of card names
    full: np.ndarray      # N x 4 uint64
    art: np.ndarray       # N x 4 uint64


def _words(h: bytes) -> np.ndarray:
    return np.frombuffer(h, dtype=">u8").astype(np.uint64)


def load_refs(db: Path | None) -> Refs:
    rows: list[tuple[str, str, bytes, bytes]] = []
    if db:
        con = sqlite3.connect(db)
        rows = [(f"{s}/{n}", name, f, a) for s, n, name, f, a in con.execute(
            "SELECT set_code, collector_number, name, full_hash, art_hash FROM printings")]
    else:
        refs = json.loads((HERE.parent / "visual" / "cache" / "refs.json").read_text())
        items = [(f"{r['set']}/{r['collector_number']}", r["name"], Path(r["path"])) for r in refs]
        items.append(("vis/117", "Quirion Ranger", HERE / "cache" / "eval" / "vis-117.jpg"))
        for key, name, path in items:
            full, art = cardhash.card_hashes(cv2.imread(str(path)))
            rows.append((key, name, full, art))
    return Refs(
        keys=[r[0] for r in rows],
        names=np.array([r[1] for r in rows], dtype=object),
        full=np.stack([_words(r[2]) for r in rows]),
        art=np.stack([_words(r[3]) for r in rows]),
    )


# Mirror VisualMatcher.kt: GrabCut runs only when the contour candidates give no confident
# hit, and a confident hit beats an unconfident one.
MAX_DISTANCE = 160
MIN_NAME_MARGIN = 25


@dataclass
class Match:
    distance: int
    key: str
    name: str
    margin: int | None  # to the best entry with another name; None when there is none
    want_rank: int | None = None

    @property
    def confident(self) -> bool:
        # A missing margin counts as 0, as in VisualMatcher.isConfident.
        return self.distance <= MAX_DISTANCE and (self.margin or 0) >= MIN_NAME_MARGIN


def _better(a: "Match | None", b: "Match | None") -> "Match | None":
    """VisualMatcher.better: a confident hit beats an unconfident one, else the closer wins."""
    if a is None or b is None:
        return a or b
    if a.confident != b.confident:
        return a if a.confident else b
    return b if b.distance < a.distance else a


def _best_of(img: np.ndarray, quads: list, refs: Refs, want_i: int | None) -> Match | None:
    best = None
    for q in quads:
        card = detect_card.warp(img, q)
        for turn in (0, 180):
            c = cv2.rotate(card, cv2.ROTATE_180) if turn else card
            full, art = cardhash.card_hashes(c)
            dist = (np.bitwise_count(refs.full ^ _words(full)).sum(1)
                    + np.bitwise_count(refs.art ^ _words(art)).sum(1)).astype(np.int64)
            i = int(np.argmin(dist))
            others = dist[refs.names != refs.names[i]]
            margin = int(others.min()) - int(dist[i]) if others.size else None
            rank = int((dist < dist[want_i]).sum()) if want_i is not None else None
            best = _better(best, Match(int(dist[i]), refs.keys[i], refs.names[i], margin, rank))
    return best


def best_match(img: np.ndarray, refs: Refs, want: str | None = None) -> Match | None:
    want_i = refs.keys.index(want) if want is not None and want in refs.keys else None
    fast = _best_of(img, detect_card.contour_candidates(img), refs, want_i)
    if fast is not None and fast.confident:
        return fast
    return _better(fast, _best_of(img, detect_card.grabcut_candidates(img), refs, want_i))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", type=Path)
    ap.add_argument("--negatives", type=Path)
    args = ap.parse_args()
    refs = load_refs(args.db)
    print(f"{len(refs.keys)} references")

    if args.negatives:
        files = sorted(p for p in args.negatives.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png"))
        for path in files:
            img = cv2.imread(str(path))
            if img is None:
                continue
            m = best_match(img, refs)
            print(f"NEGATIVE {path.name}: " + ("no quads" if m is None else
                  f"{'ACCEPTED' if m.confident else 'rejected'} dist={m.distance} margin={m.margin} ({m.key} {m.name})"))
        return

    for row in csv.DictReader(open(ROOT / "testdata" / "expected.tsv"), delimiter="\t"):
        img = cv2.imread(str(PHOTOS / row["file"]))
        want = f"{row['set']}/{row['collector_number']}"
        t0 = time.perf_counter()
        m = best_match(img, refs, want)
        ms = (time.perf_counter() - t0) * 1000
        if m is None:
            print(f"{row['file']}: no candidate quads [{ms:.0f} ms]")
            continue
        verdict = "EXACT" if m.key == want else ("NAME" if m.name == row["name"] else "WRONG")
        status = "accepted" if m.confident else "rejected"
        print(f"{row['file']}: {verdict} ({status}) {m.key} {m.name} dist={m.distance} "
              f"name-margin={m.margin} correct-rank={m.want_rank} [{ms:.0f} ms]")


if __name__ == "__main__":
    main()
