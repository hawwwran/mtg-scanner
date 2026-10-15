# Status

Where the project stands. Read this first; update it whenever something is finished, started
or decided. Designs for bigger pieces of work live in `docs/plans/`.

Last updated: 2026-10-15

## Done

- Continuous OCR scanning (CameraX + ML Kit): bottom collector line (set + number, exact
  printing), title fuzzy match, voting across frames, repeat guard, scan list with photos and
  Scryfall images, prices. Gallery photo import. (`ae6a53a`)
- Old frames without a set line: printing from artist credit + copyright year, pooled across
  frames.
- Image matching (`05c9a2d`): perceptual hashes (art pHash + full-card dHash) of all 112,780
  paper card faces, bundled in the APK (~16 MB) and copied out on first launch. Used to pick
  the printing of a title-only read (`TITLE_AND_IMAGE`) and to identify a card with no
  readable text (`IMAGE`). Same-scan reprints tie and fall back to small print / regular
  over promo / oldest.
- Device tests on the full database (2026-10-15): photo recognition all pass, image-only
  13/19 right card and none wrong.
- Collector number by the copyright (`4ab09dd`): retro and 2003-2014 frames print it after
  the copyright; a number only one printing carries decides (`TITLE_AND_NUMBER`) unless the
  artist/year read contradicts it, and a picture never overrules it. Online-only (MTGO/Arena)
  cards and printings are never an answer.
- Card detection rewrite (2026-10-15, design in `docs/plans/card-detection.md`): line source
  (LSD segments into card-shaped quads) next to the contours, GrabCut fallback, then crop
  alignment against the matched card's printings. Picture-only acceptance needs a 40-bit lead
  (no-card images reach 28 at most). Title matching dismisses single words split off running
  text. Device: VisualMatchTest 17/21 right and 0 wrong (misses: 3 partial cards, 1
  sleeve-skewed crop that its title read covers), PhotoRecognitionTest all pass, including the
  live squirrel frames (one recognised by picture alone with no title read).
- Two cards in frame (`9aeee0f`): when the frame reads two card names, or title and bottom line
  disagree, only the text inside the card the picture shows (the one under the middle of the
  frame) is resolved. Lotus photo with "Well Done" behind it gives Black Lotus, flagged.
  Live-tested: Lotus in a magnetic case, split (Room) card `dsk/342`, foil Saga `dsk/75`.

## In progress

- **Printing switcher** (user request; uncommitted, tried on the phone): "Change printing" on
  the scan detail screen lists the card's paper printings (thumbnail, set, number, year,
  rarity); picking one updates set, image and prices, marked "Printing chosen by hand"
  (`Method.MANUAL`). For same-scan printings like Alpha vs Beta (the user's Lotus is Beta:
  €22k vs €34k for Alpha). The user said Alpha/Beta detection itself isn't needed.
- **Emblems and tokens** (uncommitted, device test passes): "E"/"T" rarity on the bottom line
  means Scryfall's token set (`E 0017 DSK` is `tdsk/17`); an "Emblem" type line makes the title
  "<planeswalker> Emblem". Live: the Kaito, Bane of Nightmares emblem.
- All scans on the phone deleted on the user's request (2026-10-15): during development
  scans are disposable.

## Next

- **Bottom line read rate**: with the card about half the frame width (live sessions on
  2026-10-15) the collector line was rarely read; title, small print and picture covered, but
  only the bottom line pins the printing alone (and the foil star). Idea: once the picture
  has the card's outline, OCR an enlarged crop of its bottom-left corner.
- **Text-anchored detection**: title and copyright-line OCR boxes give the card's position,
  rotation and scale regardless of clutter (cases: card among pens, card in hand).
- Then test with the user's other cards one at a time: top-loader, old-frame unsleeved.
- Scan list cleanup: device test runs add scans of whatever card is under the camera (offer
  the user to delete those).

## Later (user decides)

- Image DB updates from a PHP 8 web host of the user's (its address and FTP login are kept outside
  the repository). `CardDbUpdater` is ready,
  `BuildConfig.CARDDB_URL` still empty. Nothing uploaded yet.
- Collection features (decks etc.): only after recognition is proven and the user says so.

## Working rules for this project

- Close the app after every device run (`adb shell am force-stop com.hawwwran.mtgscanner.debug`):
  the camera heats the phone.
- One physical card at a time: solve everything a card shows before asking for the next.
- Phone gone from adb = user left; keep doing what needs no phone, then wait.
- The PC is shared: memory over speed (`--max-workers=2`, stop Gradle/Kotlin daemons after,
  cap Python with `systemd-run --user --scope -p MemoryMax=...`).
- Review (`/review`) before every commit; no AI trailers.
