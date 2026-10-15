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

## In progress (uncommitted, 2026-10-15)

Card under the camera: Squirrel Sovereign, retro frame `mh2/415`, sleeved. Live scans saved
the regular printing `mh2/175`.

1. **Number by the copyright** (`TITLE_AND_NUMBER`): retro and 2003-2014 frames print the
   collector number after the copyright ("Wizards of the Coast 415", "... Inc. 123/249").
   A number that only one printing carries decides, unless an artist another printing has, a
   year that doesn't fit, or a decisive picture match contradicts it. The number is the
   majority over the frames read before the card was added; one read after the add doesn't
   change it (a re-vote on it was tried and removed: too fragile). Device test: all 4 squirrel
   scans give `mh2/415`. Shown as an exact printing; only a set + number read (bottom line)
   ranks higher.
2. **Online-only cards ignored everywhere** (user requirement): name catalog drops the 885
   cards never printed on paper, set list drops digital sets, `ScryfallClient` never returns a
   digital printing (Scryfall's default Black Lotus is MTGO's Vintage Masters; a paper one
   comes back). The image DB was already paper-only. JVM tests with a faked Scryfall.
3. Four code-review rounds done on 1 and 2; a final check of the last fixes, then commit.

## Next

- **Card detection rewrite** (image matching is the most important part for real use),
  prepared in `temp/detection-wip/` (design: `card-detection.md` there, goes to
  `docs/plans/`): a line source (LSD segments assembled into card-shaped quads) next to the
  contours, GrabCut as fallback, then crop alignment against the matched card's printings
  (the user's idea). Python eval on the full DB: all 19 whole-card photos right (incl. the
  live squirrel frames and the Black Lotus in a stand, which got nothing before), no false
  accepts among 33 no-card images (closest margin 18 vs threshold 25: less headroom than
  before). To do: copy into `tools/carddb/`, port to Kotlin (drafts ready), device test.
- **Text-anchored detection**: title and copyright-line OCR boxes give the card's position,
  rotation and scale regardless of clutter (cases: card among pens, card in hand).
- **Two cards in frame**: the title read can belong to a second card (Black Lotus photo
  read "Well Done" from a card behind it); prefer the title the picture agrees with.
- **Split cards** (two halves on one face, titles sideways): user has one to test.
- Then test with the user's other cards one at a time: Black Lotus in a stand, unsleeved,
  top-loader / protective box.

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
