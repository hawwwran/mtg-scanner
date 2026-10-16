# Likely cards: picking another card in the scan vs original view

Implemented and device-tested (2026-10-16).

## What the user asked for

- After a scan, tapping the toolbar's image (and now its name too) opens the scan vs original
  slider. That view also offers the other cards the app weighed, so a false positive can be
  corrected by picking the right one.
- When the scanner can't identify the card in view for too long, a bar says so and shows the
  likeliest card (image and name). Tapping it opens the same view with the likeliest card
  selected and the others to browse; picking one adds it. Picking nothing is fine too.

## Answers (user, 2026-10-16)

1. The view offers other cards and, for each, the printings the picture ranked close
   (showcase vs regular and the like); the edition sheet still lists every printing.
2. "None of these" on a card already added deletes the scan (the toolbar's Undo offer).
3. The bar shows after 5 s of the camera reading text with no card accepted, or when the
   card it accepted isn't found. A card with no readable text at all doesn't trigger it
   (running the picture search on idle frames heats the phone).

## Where the likely cards come from

The same evidence recognition decides from, gathered for one photo
(`CardRecognizer.alternatives`):

- **Chosen**: the scan's card (after a scan); listed first and selected.
- **Set line**: the card the bottom line names (set + number).
- **Titles**: every line read as a card name, exactly or fuzzily (`NameMatcher.matches`); in
  the stalled case also the titles read in the frames before the stall (`StallWatch`).
- **Picture**: the card found in the photo (`VisualMatcher.lookalikes`, the same detection and
  alignment as matching) and the nearest card names to it (`VisualIndex.nearestNames`, best
  printing per name), plus the printings of every name above ranked against the same crop
  (`VisualIndex.printingsBy`).

Ranking (`Alternatives`, pure, JVM-tested), likeliest first:

1. the chosen card;
2. text and picture agree (a title or the set line, and the picture within
   `VisualMatcher.MAX_DISTANCE`);
3. the picture alone, confidently (within the distance and leading the next name by
   `MIN_NAME_MARGIN`: what image-only recognition accepts);
4. the set line;
5. titles, exact before fuzzy;
6. the picture alone, nearest first, up to `PICTURE_CAP` bits (no-card images come
   closest at 141-200 bits, so further than that is noise).

Within a step, picture distance decides, then the title's score. At most 8 cards.

Printings per card: the chosen or set-line printing first, then the picture's nearest
printings of that name within `PRINTING_SLACK` (50) bits of its best. Same-art reprints are
0-9 bits apart, the same art in another frame 30+, new art 100+, so the slack keeps frame
variants and drops other art. At most 6 per card. The slack holds for cards the picture barely
places too: a tighter one there (same-art ties only, or the nearest alone) lost the right
printing of 3 of 37 photos (Black Lotus in its case, a Squirrel Sovereign the picture missed).
Each card's printings are scored against the crop as detected and as aligned (alignment aims
at the picture's own best card), the nearer kept. A name the image database lacks (newer than
the database) gets Scryfall's default printing.

Cards come from Scryfall by id in one `/cards/collection` request (`ScryfallClient.cardsById`,
cached ones skipped); names without a printing from the picture via `/cards/named`.

## Stall detection (`StallWatch`, pure)

- Frames with text (10+ letters over all lines, `FrameReading.readsText`) while the card in
  view isn't the voter's accepted one start an unidentified presence; after 5 s of it the watch
  fires once. No text for 1.2 s, or the accepted card seen, ends the presence. Scanning held (a
  picker open) restarts the clock. "The accepted card" is `ScanVoter.identified(now)`: seen
  within 1.2 s. Another card's misreads keep the voter's presence going, so a hard card swapped
  in without a gap still stalls.
- On firing, the frame and its reading go to `alternatives`; the bar shows when it returns
  cards, else a "Can't identify this card" message. A lookup that finds no card (the voter
  accepted a misread) goes the same way instead of only the "No card ..." message, once per
  card in view (a number misread differently each time wins vote after vote), with the title
  the voter saw in earlier frames.
- The bar stays until a card is added, the user picks, or dismisses it (×, "none of these":
  not offered again for that presence).

## Picking

- After a scan: picking another printing or card is `changePrinting` (`Method.MANUAL`, the
  scan's language kept when Scryfall has it), the same as the edition sheet. A re-read of the
  card picked in place of another, while it is still in view, is no second copy (the view
  model checks the hand-picked scan, `correctedTo`). Another card drops the card crop (cut by
  looking for the old card in the photo) and the title check (a title that agreed with the old
  card disagrees with the new one; one that disagreed is unknown).
- Unidentified: the pick is added as a new scan with the stalled frame as its photo
  (`Method.MANUAL`), into the deck targeted when it stalled. If its card is still in view, the
  voter adopts it (`ScanVoter.adopt`) and the repeat guard records it, so it isn't added again.
  An adopted card's frames read no card text, so any text in view counts as it; without that
  the voter let it go after 1.2 s and the bar came back (seen live).
- Scanning holds while the view is open.

## The view

```
 Your scan                    Scryfall  ✕
 ┌───────────────────────────────────┐
 │      scan  |  original slider     │
 └───────────────────────────────────┘
 Glamorous Outlaw
 SNC #309 · title, picture 84 bits
 [⟐ SNC #309] [⟐ SNC #121]            printings (when more than one)
 [img][img][img][img]  →              cards, the selected one outlined
 [None of these]        [Use this card]
```

The detail screen's images open the same view; there "None of these" asks to delete, as its
delete button does. A stored scan's list is worked out again from its photo (OCR and picture,
1-3 s); the last 4 are kept (`LikelyCards`), so reopening is instant.

## Device checks (2026-10-16)

- `LikelyCardsTest`: the right card first on all 37 card photos, its printing among those
  offered on all 37, 1.2-3.5 s each. Below the right card the list is mostly picture-only
  lookalikes at 170-200 bits (near chance), sorted last.
- Live, Glamorous Outlaw under the box: the toolbar's view lists SNC #309 and #374 and the
  picture's lookalikes. With paper over the title and the bottom line, the bar came after 5 s
  with it as the likeliest of 5; picking added it once, and nothing more was added in 25 s.
  "None of these" on the added card deleted it with Undo.
- Found on the way: with the title covered, the copyright line split before "Coast"
  ("AWizarda of the") fuzzy-matched Unfinity's "Wizards of the _____" and was added twice;
  such lines are no title now. And the toolbar's name and price were black on the dark bar in
  dark mode (no `Surface`); both bars set their text color now.

## Known limits

- A second unreadable card swapped in within 1.2 s of the first (no text-free frames between
  them) continues the first one's presence: no bar of its own, and after a pick it counts as
  the picked card. Telling them apart would take their text or picture; in a scanning box
  the swap usually leaves the floor in view long enough.
- Opening the view on a stored scan the first time looks for the card in the photo twice (the
  crop, restricted to the scan's card, and the likely cards, unrestricted).

## Not in scope

Persisting the candidates with the scan (they are worked out again from the stored photo,
1-3 s), language variants in the list, picture search on frames without text.
