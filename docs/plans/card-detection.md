# Card detection: line source + crop alignment

Status: implemented 2026-10-15 (see `docs/STATUS.md`).

## Problem

Live frames of a sleeved retro-frame Squirrel Sovereign on grey cloth gave no card outline at
all: glare and a Rubik's cube touching the card broke every closed contour, and GrabCut
outlined the sleeve (which sticks out on two sides) rather than the card. The art box then
landed shifted and the hash was ~190-230 bits from every reference, i.e. noise.

## Detection: three sources

`tools/carddb/detect_card.py` (reference) and `CardDetector.kt` (port):

1. **Closed contours** (as before): exact on plain backgrounds.
2. **Lines** (new): OpenCV's LSD finds straight segments; collinear ones are merged into lines
   (angle within 2°, offset within 4 px at the 1000 px detection size); pairs of near-parallel
   lines (within 8°, their separation measured at the lines' middles so a card in perspective
   still fits) combined with a roughly perpendicular pair (within 15°) form quads with a card's
   aspect. A quad is kept when every side is at least 30 % covered by segments and the mean is
   at least 50 %. Kept: the 4 largest (the sleeve, the card edge and its inner frame are the
   largest well-drawn rectangles, boxes inside the card smaller ones) plus the 4 best-drawn (so
   larger card-shaped blocks of a binder page's grid can't crowd out the card itself).
   One LSD instance per process on Android: each holds image-sized native buffers.
3. **GrabCut** (as before): only when the fast sources (1 + 2) gave no confident match.

Every source keeps the corners in their cyclic order (re-deriving the order from coordinate
extremes picked one corner twice for a card near 45°). Every candidate is warped once and
hashed upright and turned 180°; the database decides which crop is the card. Ranking by edge coverage alone picked boxes inside the card; size alone could
lose the card in a grid; both together cover both.

## Alignment

After the best candidate, its four sides are nudged (coordinate descent: each side ±1 % of the
card's size, step halved when nothing improves, down to 0.25 %, at most 80 tries) to minimise
the distance to the printings of the matched card: the title read, or the card the picture
names by a 30+ bit lead even if its distance is still over the limit. The best try's hashes
give the final search (distance, margin, ties); the result is kept only if at least as
convincing as the start (a lower distance with a thinner name margin isn't). A confident crop
already within 90 bits is left alone. A crop a few percent off costs dozens of bits: the live
frames went 110 → 85, the sleeved scan 164 → 106.

The lead re-measured on an aligned crop is biased upwards (the crop was tuned for that card),
so alignment only aims at a card with a 30-bit lead, above every no-card image measured
(at most 28). The real cards' leads before alignment were 28-98, after 65-123; the one at 28
(a sleeve-skewed crop) is only recognised with its title read. A picture never overrules a
number read by the copyright (a "decisive picture" margin was tried: aligning inflates it).
Ties come from the aligned crop: telling printings apart is what aligning is for.

Because only a handful of references take part, each try is one warp + hash; the user's
suggestion ("knowing the name, filter out all other guesses to perfect the art picker").

## Results (eval_photos.py, full DB of 112,780 faces)

- 19 photos showing a whole card: 18 right by picture alone, the right printing among the
  ties; 58-116 bits, 65-123 bits ahead of the next card name; the 19th with its title read.
  On the phone (`VisualMatchTest`) ~1-2 s per photo.
- 33 images without a card: none accepted; closest 141 bits, lead at most 24 (28, a near-blank
  placeholder card, in an earlier run); restricted to a title, 190+ bits (their printing
  margins reached 46, so for those only the distance cap decides). With the real cards
  now 65+ ahead, the acceptance lead went from 25 to 40.
- Partial cards (top cut off, half out of frame) are still rejected: whole-card hashes need a
  whole card. Text-anchored detection (title + copyright line positions) is the idea for those.

## Open

- More real photos for calibration (unsleeved, top-loaders, foils, split cards).
- Placeholder cards (substitute cards, blank cards) in the database attract non-card images;
  exclude them in build_db.py (needs a rebuild).
- More no-card images, to keep the 30-bit aiming threshold above them.
- Text-anchored detection for cluttered scenes and partial cards.
- Two cards in frame: prefer the title the picture agrees with.
