"""Cuts the bottom-left strip the app OCRs for the collector line out of photos (card found as
eval_photos does it, strip as detect_card.bottom_left_strip, mirroring CardDetector), and
writes the strips plus a contact sheet to look at. See docs/plans/bottom-line-zoom.md.

    tools/.venv/bin/python tools/carddb/bottom_strips.py --db tools/carddb/out/carddb.sqlite \\
        --out temp/strips testdata/photos/LIVE_*.jpg
"""
import argparse
from pathlib import Path

import cv2
import numpy as np

import detect_card
import eval_photos

def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("photos", type=Path, nargs="+")
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    refs = eval_photos.load_refs(args.db)
    tiles = []
    for path in args.photos:
        img = cv2.imread(str(path))
        m = None if img is None else eval_photos.best_match(img, refs)
        if m is None or not m.confident:
            print(f"{path.name}: no confident card")
            continue
        strip = detect_card.bottom_left_strip(img, detect_card.bottom_left_region(m.quad, m.upside_down), m.upside_down)
        cv2.imwrite(str(args.out / f"{path.stem}.png"), strip)
        tile = cv2.resize(strip, (detect_card.STRIP_W // 2, detect_card.STRIP_H // 2))
        cv2.putText(tile, f"{path.stem} {m.name[:24]} {m.distance}", (6, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 0, 255), 1)
        tiles.append(tile)
        print(f"{path.name}: {m.name} {m.distance} bits{' upside down' if m.upside_down else ''}")
    if tiles:
        blank = np.zeros_like(tiles[0])
        rows = [np.hstack(tiles[i:i + 2] + [blank] * (2 - len(tiles[i:i + 2]))) for i in range(0, len(tiles), 2)]
        cv2.imwrite(str(args.out / "contact.png"), np.vstack(rows))


if __name__ == "__main__":
    main()
