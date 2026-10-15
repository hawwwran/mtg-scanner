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
- Printing switcher + emblems/tokens (`6748382`): "Change printing" on the detail screen (same-scan
  printings like Alpha/Beta); "E"/"T" bottom lines resolve in Scryfall's token set, an
  "Emblem" type line looks up "<planeswalker> Emblem".
- Foil (user: "do 1 + 3", `d8ac43e`): a scan is foil when its bottom line shows the star between
  set and language ("DSK ★ EN", 2015-on frames) in any frame of the card, read together with
  its number (a set alone could be a neighbouring card's), or the printing exists only in foil
  (etched-only printings are etched); the detail screen has a finish picker (non-foil / foil /
  etched, as the printing allows) that overrides the star. The scan keeps that evidence, so a
  corrected printing re-decides. Prices everywhere (list, total, detail, scanner banner) follow
  the owned finish. Scan DB version 2 (the phone's development DB was wiped for it). Visual
  foil detection deliberately left out (lighting makes it unreliable).
- Title + set without the number (`d8ac43e`): the picture chooses among the set's printings of the
  title (showcase, borderless; Elrond `ltr/307` was Scryfall's default `ltr/49`); also when the
  number read named another card and the title won.

## In progress

- **Decks and the scan toolbar** (user asked 2026-10-15; plan with the user's answers:
  `docs/plans/decks-and-scan-toolbar.md`). Phase 1 (data: decks, color identity, price age
  and refresh, Scan DB v3, Scryfall rate limits) in `caa361c`. Phases 2-3 (deck list and deck
  screens, deck on the card detail, price ages and refresh buttons, scanner's target deck)
  in `cffc6eb`. Phases 4-5 (post-scan toolbar: image opens a scan vs original slider with the
  card cut out and straightened, set symbol + number open a two-level edition sheet, finish
  chip, price with age, trash with Undo) tried on the phone; the fixes after that (Undo offer
  kept by the view model, crop and set symbol loading) still need a device check.

## Next

- **Bottom line read rate**: with the card about half the frame width (live sessions on
  2026-10-15) the collector line was rarely read; title, small print and picture covered, but
  only the bottom line pins the printing alone (and the foil star; the rainbow-foil Dawn of
  Hope came out non-foil for this). Implemented on branch `bottom-line-zoom`, not device-tested
  (`docs/plans/bottom-line-zoom.md`: OCR an enlarged, straightened crop of the card's
  bottom-left once the picture has its outline; offline the strips show the lines clearly).
- **Text-anchored detection**: title and copyright-line OCR boxes give the card's position,
  rotation and scale regardless of clutter (cases: card among pens, card in hand, and a dark
  card on dark cloth whose edge no detector finds: `LIVE_20261015_1422_showcase2.jpg`, Vampiric
  Rites, recognised by text only).
- Then test with the user's other cards one at a time: top-loader, old-frame unsleeved.
- Scan list cleanup: device test runs add scans of whatever card is under the camera (offer
  the user to delete those).

## Later (user decides)

- Image DB updates from a PHP 8 web host of the user's (its address and FTP login are kept outside
  the repository). `CardDbUpdater` is ready,
  `BuildConfig.CARDDB_URL` still empty. Nothing uploaded yet.
- Other collection features (import/export, legality, settings such as "collapse cards in
  deck"): when the user asks.

## Working rules for this project

- Close the app after every device run (`adb shell am force-stop com.hawwwran.mtgscanner.debug`):
  the camera heats the phone.
- One physical card at a time: solve everything a card shows before asking for the next.
- Phone gone from adb = user left; keep doing what needs no phone, then wait.
- The PC is shared: memory over speed (`--max-workers=2`, stop Gradle/Kotlin daemons after,
  cap Python with `systemd-run --user --scope -p MemoryMax=...`).
- Review (`/review`) before every commit; no AI trailers.
