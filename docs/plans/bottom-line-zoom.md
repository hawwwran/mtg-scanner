# Bottom line zoom

PLANNED (2026-10-15). Written while the user was away; implementation can be prepared without
the phone, but whether it helps is only known from device runs.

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

- Region: the bottom-left of the straightened card, about 0-60 % of its width and 88-100 % of
  its height (both the 2015-on two-line layout and the older single line sit there; check
  retro frames, which print the number after the copyright on the right: a second, right-hand
  strip may be needed for those).
- Geometry: `CardDetector.expand` already maps fractions of the card's own frame to a quad in
  the photo; shrinking the card quad by (0, 0.88, 0.40, 0) gives the strip's quad, and
  `warpTo` straightens it (about 1200 x 330 px, upright when the match was upside down).
- OCR: `TextRecognizer` on `InputImage.fromBitmap(strip, 0)`, then `CollectorLineParser`.
- Merge: a collector line from the strip goes into the frame's reading when the frame has
  none (or has a set without a number); a ★ in the strip adds its `StarLine`.

## Where it runs

At first only in `CardRecognizer.resolve`, once per accepted card, when the frame's reading
has no collector number and a photo is there: the picture match it needs runs on these paths
anyway (`imageMatch` / `scannedCard`), so the outline can be passed along instead of matching
again. Later, if it proves itself: every few frames while a title is read without a bottom
line, so the star and the number pool before the vote completes.

## Checks

- JVM: the strip quad from a known card quad (axis-aligned and rotated), upright and upside
  down.
- Device: `PhotoRecognitionTest` frames where the bottom line isn't read today (the live
  frames of 2026-10-15) should gain a collector line without any frame losing one; time per
  resolve (OCR on a small bitmap: tens of ms expected). Then live: a foil 2015-on card at the
  usual distance should come out foil.

## Open

- Whether ML Kit reads the ★ glyph at all at the larger scale (it did on close-ups).
- Retro and pre-2015 frames: a strip on the right for "Coast 415"-style numbers.
