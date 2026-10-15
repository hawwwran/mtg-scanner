# Bottom line zoom

DONE (2026-10-15): device runs show 16 of the test frames' printings read off the strip, the two
foils' stars with them, none worse; merged. Retro frames (number on the right) and a sturdier
foil-star check (below) are open.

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
  upright at twice its size in the frame (600-1400 px wide, height to its shape); only the
  strip's bounding box is converted from the bitmap. `detect_card.py` mirrors both
  (`StripParityTest` checks the region). Picture matches made during one resolve are kept by
  restriction (`CardRecognizer.Pictures`), so the zoom's match is the one the printing choice used.
- Reading: OCR garbles the strip's small font in consistent ways (see the device results), so
  `ZoomedLine` reads it against the printings of the card already found instead of parsing it
  blind: the set line is a candidate set's code (look-alikes allowed, closest wins) followed by
  a language code in capitals; the number is the one on the set line or the line right above
  it, and counts when one printing of that set is uniquely closest, at most one character off
  (exactly, when only the card's own printing can be compared: the printings list unavailable).
- Evidence, not the answer: the card stays the one text and picture found. The zoom runs only
  when its printing wasn't read off the card, only in the set the frames read if they read one;
  a pinned printing must pass the small print's veto (`PrintingChooser.contradicted`) and gives
  `Method.ZOOMED_LINE`, rank 1, so a bottom line the frames read later still corrects it. The
  strip's language picks the printing's language; its ★ ("A" in the strip) counts for the pinned
  printing. The strip's text is kept in the scan's OCR text.

## Where it runs

In `CardRecognizer.resolve`, once per accepted card, after the text's lookups, when the printing
wasn't read off the card and a photo is there (zooming exact reads to settle the star was tried
and dropped, see the device results).

## Offline check (2026-10-15)

The same strip cut in Python (`tools/carddb/bottom_strips.py`: `eval_photos.best_match` with the
full card DB, `detect_card.expand`, cubic warp to the strip size) on the 19 live frames of the day:
16 matched confidently, and every 2015-on card's strip shows its collector line large and
straight, the foil stars included ("C 0037 / WOE★EN", "U 0188 / WOE★EN"), the upside-down
Dragon Mantle turned upright ("U 0041 / WOT • EN"). The retro Squirrel Sovereign's strip shows
only "Illus. Ilse Gor… / © 2021 Wizards of the C…": its number is on the right, as expected.

## Device results (2026-10-15)

First run: the strips were read, but OCR garbled the small font in consistent ways ("U 0307 /
LTR • EN" → "V9397 / LIR EN"; "C 0037 / WOE ★ EN" → "9937 / wOEEN"), so the strict collector
line parser found nothing. An experiment on the 16 live frames compared strip preparations: twice
the strip's size in the frame read best (3x, sharpening and grayscale + CLAHE didn't help); "0"
reads as "9" whatever is done, and on foils the ★ comes out as "A" between set and language
("WOEAEN"; plain bullets as a space or "I").

So the strip is now read against the printings of the card already found (`ZoomedLine`: the set
line must carry a language code; look-alikes 0/9/O/Q/D, 1/I/L, T/I/J etc.; a number counts when
one printing of the set is uniquely closest, at most one character off). Second run: 16
resolutions came out `via ZOOMED_LINE` (adventure, showcase, Unfinity, upside-down, two foils
with their ★ ...), every one the same printing the test expects, none worse; misses are the
expected ones (old frames, the retro Squirrel's number on the right, the split card's sideways
line) and a few still-garbled strips (Elrond, two rainbow foils).

Live, a foil Rocco (SNC #218): the frames read its separator as "*" once and not at all once, so
the zoom also runs when the frames read "*" (OCR's reading of both the bullet and the star); the
strip then read "SNC*EN" once and "SNCEN" once. In the strip "*" has only come from foils so far
and counts as the star there. The star of that frame style is too small for OCR to read reliably;
next idea: judge the separator's shape in the strip image (a round dot vs a larger pointed star)
between the set code's and the language's OCR boxes, instead of asking OCR.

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
