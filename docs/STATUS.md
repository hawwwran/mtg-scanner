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

## In progress

- **Two cards in frame** (uncommitted, device tests pass): when the frame reads two card names
  or title and bottom line disagree, `resolve` keeps only the text inside the card the picture
  shows. The Black Lotus photo with "Well Done" behind it now gives Black Lotus, flagged for a
  look. Live: Lotus (Beta; app picks Alpha/Beta by convention, same scan), split card (Room,
  `dsk/342`) and a foil Saga (`dsk/75`) all right by text, and by picture alone too.
- **Printing switcher** (user request, next): on the scan detail screen, pick another printing
  of the same card from a list. Needed for same-scan printings (Alpha vs Beta Lotus). The user
  said Alpha/Beta detection itself isn't needed.

## Next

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
