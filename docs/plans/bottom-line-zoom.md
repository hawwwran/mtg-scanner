# Bottom line zoom

IMPLEMENTED, NOT DEVICE-TESTED (2026-10-15), on branch `bottom-line-zoom` until a device run shows
it helps. Written and built while the user was away.

## Why

At the distance cards are scanned live (the card about half the frame's width), ML Kit
rarely reads the bottom line: the set code, number and the foil star are each ~1 % of the
frame's height. Title, small print and the picture cover the card itself, but only the bottom
line pins the printing on its own, and only it shows the ★ that marks a foil. Example: the
rainbow-foil Dawn of Hope (WOT #2, 2026-10-15) was recognised by title + picture; the OCR text
held "EN MAÉL OLLIVIER-HENRY" from the bottom strip but not "0002 / WOT ★ EN", so it was
stored non-foil.

## Idea

Once the picture has found the card's outline, cut the bottom-left strip of the card out of
the frame at a much higher scale than the frame shows it, straighten it, and run OCR on that
strip alone. The collector line parser then sees two big lines instead of two tiny ones.

- Region: the bottom-left of the card, its left 60 % and lowest 14 % plus 2 % below its edge
  (an outline can sit just inside a sleeve). Retro frames print the number after the copyright
  on the right: a second, right-hand strip would be needed for those.
- Geometry: `CardDetector.bottomLeftRegion` (via `expand`, which maps fractions of the card's
  own frame to the photo; mirrored for an upside-down match), then `bottomLeftStrip` warps it
  enlarged and upright to 1200 x 446 (the strip's own shape); `detect_card.py` mirrors both.
  Only the strip's bounding box is converted from the bitmap. Picture matches made during one
  resolve are kept by restriction (`CardRecognizer.Pictures`), so the zoom's match is the one
  the printing choice uses, a failed one included.
- OCR: `TextRecognizer` on the strip, then `CollectorLineParser`.
- Evidence, not the answer (after review): the card stays the one text and picture found. The
  zoom runs after the text's lookups, only when the printing wasn't read off the card already,
  and its number picks the printing with the checks the number by the copyright gets
  (`PrintingChooser.byNumber`: unique in the strip's set, no contradicting artist read), only in
  the set the frames read if they read one. That gives `Method.ZOOMED_LINE`, rank 1, so a bottom
  line the frames read themselves still corrects it. The ★ counts either way (as a `StarLine`,
  checked against the printing like any other). The strip's text is kept in the scan's OCR text.

## Where it runs

At first only in `CardRecognizer.resolve`, once per accepted card, when the frame's reading
has no collector number and a photo is there: the picture match it needs runs on these paths
anyway (`imageMatch` / `scannedCard`), so the outline can be passed along instead of matching
again. Later, if it proves itself: every few frames while a title is read without a bottom
line, so the star and the number pool before the vote completes.

## Offline check (2026-10-15)

The same strip cut in Python (`tools/carddb/bottom_strips.py`: `eval_photos.best_match` with the
full card DB, `detect_card.expand`, cubic warp to the strip size) on the 19 live frames of the day:
16 matched confidently, and every 2015-on card's strip shows its collector line large and
straight, the foil stars included ("C 0037 / WOE★EN", "U 0188 / WOE★EN"), the upside-down
Dragon Mantle turned upright ("U 0041 / WOT • EN"). The retro Squirrel Sovereign's strip shows
only "Illus. Ilse Gor… / © 2021 Wizards of the C…": its number is on the right, as expected.

## Checks

- Device: `StripParityTest` (Kotlin region = `detect_card.py`'s, `testdata/strip_golden.tsv` from
  `strip_golden.py`).
- Device: `PhotoRecognitionTest` frames where the bottom line isn't read today (the live
  frames of 2026-10-15) should come out `via ZOOMED_LINE` without any frame getting worse; time per
  resolve (OCR on a small bitmap: tens of ms expected). Then live: a foil 2015-on card at the
  usual distance should come out foil.

## Open

- Whether ML Kit reads the ★ glyph at all at the larger scale (it did on close-ups).
- Retro and pre-2015 frames: a strip on the right for "Coast 415"-style numbers.
