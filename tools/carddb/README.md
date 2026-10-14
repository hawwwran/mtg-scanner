# Card image database

The app's fallback for cards it can't identify by text: a title-only read of an old card
(which printing?) or a card with no readable title or collector line. Each paper printing's
Scryfall image is reduced to two 256-bit hashes, and the app compares a photo's hashes
against all of them.

## Build

```
cd tools
python3 -m venv .venv && .venv/bin/pip install opencv-python-headless==5.0.0.93 numpy
cd carddb
systemd-run --user --scope -p MemoryMax=8G ../.venv/bin/python build_db.py
```

The first run downloads every paper printing's `normal` image (~113k faces, ~8 GB in
`cache/img/`, about 1.5 h at 4 threads). Later runs only fetch new or re-scanned images
(the file name carries the image's version stamp) and hash only those, so a weekly update
takes a minute. Output in `out/`: `carddb.sqlite`, `carddb.sqlite.gz` and `manifest.json`
(version, count, sha256 of the gzip).

## Files

- `cardhash.py`: the two hashes. Mirrored in `app/.../vision/CardHasher.kt`; both use only
  OpenCV calls, so the bits are identical (checked by `HashParityTest` against
  `testdata/hash_golden.tsv`, written by `golden.py`).
- `detect_card.py`: card outline candidates in a photo. Mirrored in `CardDetector.kt`.
- `build_db.py`: the database builder.
- `eval_photos.py`: detection + matching on `testdata/photos/` against a database or the
  visual experiment's reference set; `--negatives DIR` runs images without cards, to check
  the acceptance thresholds against accidental matches.

## How matching works

- Hashes: dHash of the whole card (frame variant) and pHash of the art box (which card). See
  `tools/visual/README.md` for why these two.
- Detection returns several outlines and the best database match picks among them, so it
  never has to decide on its own whether it found the sleeve, the card or the card's inner
  frame. Closed contours (fast) handle plain backgrounds; when the fast candidates give no
  confident match, GrabCut segmentation handles clutter such as wood grain. Each candidate
  is hashed upright and upside down.
- GrabCut runs 12 iterations with a fixed RNG seed. Its k-means initialisation is random, and
  with the usual 4 iterations the same photo scored anywhere from 134 to 197 bits against the
  right card depending on the seed. The corners are then fitted as lines through each side
  of the mask outline rather than taken from four outline points.
- Python and Kotlin must round the same way (`floor(x + 0.5)`; Python's `round` goes to even
  at .5) and feed GrabCut the same channel order (BGR), or the two detectors drift apart.
- The inner-frame preset `(0.08, 0.04, 0.08, 0.06)` is the measured offset from an M15
  card's inner frame to its edge, found by grid search on the WHO test photos.
- Image matching can't tell apart printings that Scryfall shows with the same scan (surge
  foils and their regular printings); those still need the collector line. Same-art reprints
  (an FNM promo, The List) are near-identical too, so printings within 12 bits of the best
  count as tied and the app picks among them by artist credit, copyright year, regular set
  over promo and age.

## Calibration (2026-10-14, full database of 112,780 faces)

`eval_photos.py --db out/carddb.sqlite`: all 12 test photos showing a whole card matched the
right card name at 71-141 bits, 36-108 bits ahead of the next name. Images without a card
(`--negatives`, 33 screenshots and photos; 8 produced an outline) and the two partial-card
photos came closest at 167-216 bits, at most 9 bits ahead of the next name. The app accepts
a match at <= 160 bits and >= 25 bits ahead (`VisualMatcher.kt`, mirrored in
`eval_photos.py`).
