"""Check detection + hashing on the test photos against a reference set.

    ../.venv/bin/python eval_photos.py [--db out/carddb.sqlite] [--negatives DIR [--name NAME ...]] [--extra DIR]

Without --db the reference set is the visual experiment's 1225 WHO-era images plus
cache/eval/vis-117.jpg. Mirrors VisualMatcher.kt: every candidate quad from the fast sources
(contours + lines), upright and turned 180°, is hashed and the best-scoring (art + full
Hamming) entry wins; GrabCut runs only when that is not confident; then the crop's sides are
nudged to fit the matched card's printings best. Each photo is matched twice: by picture
alone (IMAGE) and restricted to the card's name, as after a title read (TITLE_AND_IMAGE).

--negatives DIR runs every image in DIR that shows no card instead, to see how close a
non-card gets to its best match: the app's acceptance thresholds have to sit beyond that.
--name NAME (with --negatives, repeatable) also matches each no-card image restricted to that
card's printings, as after a title read: the title-restricted acceptance has to reject those too.
--extra DIR adds photos listed in DIR/expected.tsv (same columns as testdata/expected.tsv).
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

    def __post_init__(self):
        # Integer codes: comparing 112k names as strings on every search is most of a run.
        unique, self.codes = np.unique(self.names, return_inverse=True)
        self.code_of = {n: i for i, n in enumerate(unique)}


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


# Mirror VisualMatcher.kt.
MAX_DISTANCE = 160
MIN_NAME_MARGIN = 40
ALIGN_MIN_NAME_MARGIN = 30   # enough to aim the crop at a card (above every no-card lead); acceptance needs MIN_NAME_MARGIN
ALIGN_SKIP_DISTANCE = 90     # a confident crop this close gains little from aligning
TIE_SLACK = 12               # VisualIndex.TIE_SLACK
ALIGN_STEP = 0.01            # first nudge of a side, as a fraction of the card's size
ALIGN_MIN_STEP = 0.0025
ALIGN_MAX_EVALS = 80


@dataclass
class Match:
    distance: int
    key: str
    name: str
    margin: int | None    # to the best entry with another name; None for a name-restricted search
    restricted: bool
    quad: np.ndarray
    upside_down: bool
    ties: list[str]       # keys of the name's entries within TIE_SLACK of the best
    hashes: tuple             # (full, art) words of the crop
    start_margin: int | None = None  # margin before alignment (set by _align)

    @property
    def confident(self) -> bool:
        # A missing margin counts as 0, as in VisualMatcher.isConfident.
        return self.distance <= MAX_DISTANCE and (self.restricted or (self.margin or 0) >= MIN_NAME_MARGIN)


def _better(a: Match | None, b: Match | None) -> Match | None:
    """VisualMatcher.better: a confident hit beats an unconfident one, else the closer wins."""
    if a is None or b is None:
        return a or b
    if a.confident != b.confident:
        return a if a.confident else b
    return b if b.distance < a.distance else a


def _hashes(card: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    full, art = cardhash.card_hashes(card)
    return _words(full), _words(art)


def _distances(h: tuple[np.ndarray, np.ndarray], full: np.ndarray, art: np.ndarray) -> np.ndarray:
    return (np.bitwise_count(full ^ h[0]).sum(1) + np.bitwise_count(art ^ h[1]).sum(1)).astype(np.int64)


def _search(dist: np.ndarray, refs: Refs, name: str | None, quad, upside_down, hashes) -> Match | None:
    if name is not None and name not in refs.code_of:
        return None
    idx = np.flatnonzero(refs.codes == refs.code_of[name]) if name is not None else np.arange(len(refs.keys))
    i = int(idx[np.argmin(dist[idx])])
    margin = None
    if name is None:
        others = dist[refs.codes != refs.codes[i]]
        margin = int(others.min()) - int(dist[i]) if others.size else None
    same = np.flatnonzero(refs.codes == refs.codes[i])
    # Distinct keys, like VisualIndex.withTies' distinct ids: both faces of a card are one printing.
    ties = list(dict.fromkeys(refs.keys[j] for j in same if dist[j] <= dist[i] + TIE_SLACK))
    return Match(int(dist[i]), refs.keys[i], refs.names[i], margin, name is not None, quad, upside_down, ties, hashes)


def _best_of(img, quads, refs, name) -> Match | None:
    """VisualMatcher.bestOf: one warp per quad, hashed upright and turned 180°."""
    best = None
    for q in quads:
        card = detect_card.warp(img, q)
        for upside_down in (False, True):
            h = _hashes(cv2.rotate(card, cv2.ROTATE_180) if upside_down else card)
            best = _better(best, _search(_distances(h, refs.full, refs.art), refs, name, q, upside_down, h))
    return best


def _align(img, refs: Refs, start: Match, name: str | None) -> Match:
    """VisualMatcher.align: coordinate descent on the four sides' offsets, against the
    printings of the title read, or of the card the picture names by a clear margin (its
    distance may still be over the limit: a better crop is what brings it under)."""
    target = name if name is not None else (start.name if (start.margin or 0) >= ALIGN_MIN_NAME_MARGIN else None)
    if target is None or (start.confident and start.distance <= ALIGN_SKIP_DISTANCE):
        return start
    sel = np.flatnonzero(refs.codes == refs.code_of[target])
    full, art = refs.full[sel], refs.art[sel]

    def hashes_at(offsets):
        card = detect_card.warp(img, detect_card.expand(start.quad, *offsets))
        return _hashes(cv2.rotate(card, cv2.ROTATE_180) if start.upside_down else card)

    offsets, best_hashes = np.zeros(4), None
    best = int(_distances(start.hashes, full, art).min())
    step, evals = ALIGN_STEP, 0
    while step >= ALIGN_MIN_STEP and evals < ALIGN_MAX_EVALS:
        improved = False
        for side in range(4):
            for sign in (1, -1):
                if evals >= ALIGN_MAX_EVALS:
                    break
                trial = offsets.copy()
                trial[side] += sign * step
                h = hashes_at(trial)
                d = int(_distances(h, full, art).min())
                evals += 1
                if d < best:
                    best, offsets, best_hashes, improved = d, trial, h, True
                    break  # the other direction would only go back to where this side was
        if not improved:
            step /= 2
    if best_hashes is None:
        return start
    quad = detect_card.expand(start.quad, *offsets)
    final = _search(_distances(best_hashes, refs.full, refs.art), refs, name, quad, start.upside_down, best_hashes)
    if final is not None:
        final.start_margin = start.margin
    # Unrestricted, the nudged crop must still show the card the nudging aimed at, and be at
    # least as convincing as the start (a lower distance with a thinner name margin isn't).
    if final is None or (name is None and final.name != target) or _better(start, final) is not final:
        return start
    return final


def best_match(img: np.ndarray, refs: Refs, name: str | None = None) -> Match | None:
    hit = _best_of(img, detect_card.fast_candidates(img), refs, name)
    if hit is None or not hit.confident:
        hit = _better(hit, _best_of(img, detect_card.grabcut_candidates(img), refs, name))
    return None if hit is None else _align(img, refs, hit, name)


def _rows(extra: Path | None):
    for listing, photos in [(ROOT / "testdata" / "expected.tsv", PHOTOS)] + ([(extra / "expected.tsv", extra)] if extra else []):
        with open(listing) as f:
            rows = list(csv.DictReader(f, delimiter="\t"))
        for row in rows:
            yield photos / row["file"], row


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", type=Path)
    ap.add_argument("--negatives", type=Path)
    ap.add_argument("--name", action="append", default=[],
                    help="with --negatives: also match restricted to this card name, as after a title "
                         "read (repeatable; names can contain commas)")
    ap.add_argument("--extra", type=Path)
    args = ap.parse_args()
    refs = load_refs(args.db)
    print(f"{len(refs.keys)} references")
    known = set(refs.names)

    if args.negatives:
        files = sorted(p for p in args.negatives.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png"))
        for unknown in [n for n in args.name if n not in known]:
            print(f"--name {unknown!r}: not in the reference set, skipped")
        names = [n for n in args.name if n in known]
        for path in files:
            img = cv2.imread(str(path))
            if img is None:
                continue
            m = best_match(img, refs)
            print(f"NEGATIVE {path.name}: " + ("no quads" if m is None else
                  f"{'ACCEPTED' if m.confident else 'rejected'} dist={m.distance} margin={m.margin} "
                  f"start-margin={m.start_margin} ({m.key} {m.name})"))
            for name in names:
                r = best_match(img, refs, name)
                if r is not None:
                    print(f"    as {name}: {'ACCEPTED' if r.confident else 'rejected'} {r.key} dist={r.distance} "
                          f"ties={len(r.ties)}")
        return

    for path, row in _rows(args.extra):
        img = cv2.imread(str(path))
        if img is None:
            print(f"{path.name}: unreadable, skipped")
            continue
        want = f"{row['set']}/{row['collector_number']}"
        t0 = time.perf_counter()
        m = best_match(img, refs)
        ms = (time.perf_counter() - t0) * 1000
        r = best_match(img, refs, row["name"]) if row["name"] in known else None
        if m is None:
            image = "no candidate quads"
        else:
            verdict = ("EXACT" if m.key == want else "TIED" if want in m.ties
                       else "NAME" if m.name == row["name"] else "WRONG")
            image = (f"{verdict} ({'accepted' if m.confident else 'rejected'}) {m.key} dist={m.distance} "
                     f"margin={m.margin} start-margin={m.start_margin}")
        if r is None:
            titled = "-"
        else:
            verdict = "EXACT" if r.key == want else "TIED" if want in r.ties else "other"
            titled = (f"{verdict} ({'accepted' if r.confident else 'rejected'}) {r.key} dist={r.distance} "
                      f"ties={len(r.ties)}")
        print(f"{path.name}: image {image} | title {titled} [{ms:.0f} ms]")


if __name__ == "__main__":
    main()
