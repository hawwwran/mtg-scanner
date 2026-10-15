# Handoff (2026-10-15, end of day)

Where to pick up. `docs/STATUS.md` is the tracker (done / in progress / next) and `CLAUDE.md` has
the build, test and design notes; this file is the short version of the day plus what the next
session needs to know first.

## State

Master builds, all unit tests pass (119), the device suite passes on the vivo (PhotoRecognition,
VisualMatch 31/38 right and 0 wrong, HashParity, StripParity). Nothing uncommitted. Remote:
`github.com/hawwwran/mtg-scanner` (private).

Done today, in order:

- Foil: the scan keeps evidence (finishes, star lines, the user's pick); `ScanEntity.finish`
  derives it. Picture chooses among a set's printings when the number isn't read.
- Decks (`docs/plans/decks-and-scan-toolbar.md`, phases 1-5): decks with color pips, combined
  price, price ages and refresh; scanning into a deck; per-card deck picker; deleting a deck
  deletes its cards (the user's choice).
- Post-scan toolbar: image → scan vs original slider (card cut out and straightened), set
  symbol + number → edition sheet (edition first, newest first), finish chip, price with age,
  trash with Undo (offer kept by the view model, 8 s).
- Scryfall rate limits: search / named / random / collection are 2 per second each; the client
  was sending 10. Fixed, with a 30 s pause after a 429.
- Bottom line zoom (`docs/plans/bottom-line-zoom.md`): when the frames read no number, the
  card's bottom-left strip is OCR'd at twice its size and read against the card's printings.
  16 test-frame printings now come off the card itself, two foils' stars with them, none worse.

## The user's rules that matter most

- **Development:** the app's data (scan DB, photos) is disposable; wipe it whenever convenient,
  no data-keeping migrations. This holds until the user says they keep real data.
- **Phone:** the vivo is the user's real phone. Touch nothing outside the app, and close the app
  after every device run or live check (the camera heats the phone).
- **Live testing:** one card at a time, solving what it shows, then the user places the next.
- **Builds:** memory-lean (`--no-parallel --max-workers=2`, then `./gradlew --stop`; Python
  under `systemd-run --user --scope -p MemoryMax=...`).
- **Commits:** `/review` before every commit, fix what it finds. Identity hawwwran
  <github@hawwwran.com>, no AI trailers.

## Open, roughly in order

1. Foil star on frames OCR can't read even zoomed (Rocco, SNC #218, came out "SNCEN" /
   "SNC*EN"): judge the separator's shape in the straightened strip (round dot vs larger pointed
   star) between the set code's and the language's OCR boxes, instead of asking OCR.
2. Retro frames print the number after the copyright on the right: a second, right-hand strip.
3. Text-anchored detection (STATUS "Next"): dark card on dark cloth.
4. Toolbar polish once the user has used it for a while (they haven't commented on it yet).

## Device test routine

`tools/device/devrun.sh N` runs the device suite, brings the app to the front every minute (the
vivo freezes the instrumentation process otherwise), force-stops the app and stops Gradle
afterwards. Results: `adb logcat -d -s PhotoRecognitionTest:I VisualMatchTest:I`;
compare per-photo methods and printings with a previous run before calling a change harmless.
Live checks: launch MainActivity, wait ~14 s, dump the UI (`tools/device/ui.sh dump`, or
`ui.sh tap "<text>"`), force-stop.
