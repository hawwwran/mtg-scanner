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
- `build_db.py`: the database builder. Besides the image hashes (`printings`) it writes a
  `cards` table for deck legality (`docs/plans/legality.md`): one row per card name with
  Scryfall's legalities (one letter per format, in `meta`'s `legality_formats` order), type
  line and rules text, copied as they are, and `common` / `uncommon`: a paper printing at that
  rarity (Pauper Commander; MTGO's don't count, the user's pick); the app reads the rules from
  them (`CardRules.kt`).
  Tokens, emblems, art cards and Jumpstart theme cards are left out; a name two cards share
  (Un-set variants, planes) keeps the one legal in the most formats.
- `eval_photos.py`: detection + matching on `testdata/photos/` against a database or the
  visual experiment's reference set, by picture alone and restricted to the card's name;
  `--negatives DIR` runs images without cards, to check the acceptance thresholds against
  accidental matches; `--extra DIR` adds photos listed in `DIR/expected.tsv` (e.g.
  `temp/photos-extra`). Mirrors `VisualMatcher.kt`.
- `bottom_strips.py`: cuts the bottom-left strip the app OCRs for the collector line out of
  photos (`CardDetector.bottomLeftStrip`) and writes a contact sheet, to see what the zoomed
  OCR gets (`docs/plans/bottom-line-zoom.md`).

## How matching works

- Hashes: dHash of the whole card (frame variant) and pHash of the art box (which card). See
  `tools/visual/README.md` for why these two.
- Detection returns several outlines and the best database match picks among them, so it
  never has to decide on its own whether it found the sleeve, the card or the card's inner
  frame. Closed contours handle plain backgrounds; line quads (straight segments assembled
  into card-shaped rectangles) survive outlines broken by glare or an object touching the
  card; when neither gives a confident match, GrabCut segmentation handles clutter such as
  wood grain. Each candidate is hashed upright and upside down. Design and numbers:
  `docs/plans/card-detection.md`.
- The winning crop is then aligned: its four sides are nudged (coordinate descent, 1 % steps
  halved down to 0.25 %) to minimise the distance to the printings of the matched card, the
  title read or the card the picture names by a 30+ bit lead. A crop a few percent off costs
  dozens of bits. The aligned crop is kept only if at least as convincing as the start.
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

## Calibration (2026-10-15, full database of 112,780 faces)

`eval_photos.py --db out/carddb.sqlite --extra ../../temp/photos-extra`: of the 19 photos
showing a whole card, 18 matched the right card by picture alone at 58-116 bits, 65-123 bits
ahead of the next name, the right printing among the ties; the 19th (a sleeve-skewed crop,
28 bits ahead) only with its title read. Images without a card (`--negatives
../../temp/negatives`, 33 screenshots and photos) and the partial-card photos came closest at
141-200 bits, at most 24 bits ahead of the next name (28, a near-blank placeholder card, in
an earlier run), and at 190+ bits when restricted to a title (`--name`). The app accepts a match
at <= 160 bits and >= 40 bits ahead (`VisualMatcher.kt`, mirrored in `eval_photos.py`); a
30-bit lead is enough to aim the alignment at a card (above every no-card lead, which the
aligning would inflate).
