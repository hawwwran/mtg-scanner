# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is

Single-module Android app (Kotlin, Jetpack Compose, CameraX, ML Kit text recognition, OpenCV 5,
Room, OkHttp, Coil 3) that scans Magic: The Gathering cards. Package `com.hawwwran.mtgscanner`
("MTG Scanner"): releases, signed with the release key (`docs/signing.md`) and published as
GitHub releases by `.project-manager/release` (Project Manager runs it); installed apps update
themselves from them (`update/Updater.kt`: a yellow bar on the decks list). The same release
goes to the F-Droid repo of the hwnhub channel (`~/git/hwnhub`, `publish-apk.sh`); its listing
texts, icon and per-build notes are in `fastlane/metadata/android/en-US/`. Dex and native
libraries are packed compressed (`packaging` in `app/build.gradle.kts`), which keeps the APK
under GitHub's 100 MB file limit for the channel's git push. Debug builds are an
app of their own, `.debug` ("MTG Scanner dev"), signed with the PC's debug key, that never looks
for updates. minSdk 31, targetSdk 35, compileSdk 36. arm64-only APK (`abiFilters`), since ML
Kit's native libs for every ABI triple the size. The repository is public (2026-11-28): nothing
private goes in (device serials, hosting logins, the user's collection's value).

Personal project. Decks are being built on the user's request (2026-10-15,
`docs/plans/decks-and-scan-toolbar.md`), binders too (2026-10-18, `docs/plans/binders.md`);
other collection features only when the user asks.

**The phone holds the user's collection**, in the release app since 2026-11-28 (moved there from
the debug app with a full backup: 3783 scans, 32 decks). The debug app was uninstalled after the
move (the user's wish): a dev install or a device test creates it anew, empty, so they never touch
the collection; cards a check needs are scanned or imported there. A release reaches
the release app only through a GitHub release, the hwnhub channel's F-Droid repo (both carry the
same APK, made by the same release), or `adb install` of a signed build, asked first.
A schema change gets a hand-written migration, rehearsed on a copy of the phone's DB against the
exported schema first (3 to 4 was); Room's destructive fallback is off, so a missing migration
crashes rather than wipes. The release app's DB can't be pulled (not debuggable): rehearse on the
debug app's, or on a backup's data. Nothing there is wiped without asking. The vivo is the user's
real phone: nothing outside the app gets touched.

**`docs/STATUS.md` tracks what is done, in progress and planned: read it first, and keep it
current** (the user asked for it). Designs for bigger work go in `docs/plans/`.

## Build, test, run

Gradle daemon runs on JDK 21 (`gradle.properties`); the machine default JDK 25 is unsupported.

- `./gradlew :app:testDebugUnitTest`: pure-JVM tests for the recognition logic (parser, name
  matcher, voter, repeat guard, printing chooser, likely cards, stall watch) and the deck rules
  (`CardRules`, `DeckValidator`).
- `./gradlew :app:connectedDebugAndroidTest`, results in logcat (`adb logcat -d -s <TestClass>:I`):
  - `PhotoRecognitionTest`: real ML Kit OCR + Scryfall over `testdata/photos/*.jpg`
    (gitignored) against `testdata/expected.tsv`, full size and scaled to a 1440 px frame.
  - `VisualMatchTest`: image matching alone on the same photos.
  - `HashParityTest`: `CardHasher.kt` vs the Python hashes in `testdata/hash_golden.tsv`.
  - `LikelyCardsTest`: the likely cards of each photo as a camera frame; the right card must be
    listed (its rank and printing are reported).
  Image matching in tests uses the database bundled into the app (below), so build it first.
  `gradle.properties` keeps the app installed after a test run; AGP's default uninstall wiped
  the user's scans and removed the app mid-use.
- The image database is bundled: `tools/carddb/build_db.py` writes `out/app-assets/carddb/`,
  which `app/build.gradle.kts` adds as an asset dir (gitignored, ~15 MB). Without it the app
  builds and image matching is off. `VisualDatabase.initialize()` copies it out on first
  launch, or when the bundled `built_at` is newer than the installed one.
- Test runs on the vivo stall (seconds to many minutes) because Android's cached-app freezer
  freezes the instrumentation process, which has no visible activity:
  `/sys/fs/cgroup/uid_<uid>/pid_<pid>/cgroup.freeze` reads 1, and `am unfreeze` doesn't help.
  A request in flight when it freezes times out (`SocketTimeoutException`). Bring the app to
  the front once the run has started (`am start -n
  com.hawwwran.mtgscanner.debug/com.hawwwran.mtgscanner.MainActivity` after logcat shows
  `TestRunner: run started`).
- Close the app after every device run or live check (`adb shell am force-stop
  com.hawwwran.mtgscanner.debug`): the camera left running heats the phone.
- Test device: vivo V2145 (Android 15, FunTouch). Take screenshots to
  `/data/local/tmp/` (not `/sdcard/`, which the media scanner may index into the user's gallery):
  `adb shell screencap -p /data/local/tmp/s.png && adb pull /data/local/tmp/s.png`.
  Get tap coordinates from `uiautomator dump`, not from the scaled screenshot.

## Architecture

- `recognition/`: the pipeline. `CardRecognizer.read()` runs ML Kit and `interpret()`s the
  lines into a `FrameReading` (collector info + title match); `resolve()` turns that into a
  Scryfall card. `ScanVoter` decides when continuous scanning adds a card; `RepeatGuard` keeps
  one physical card from being added twice (or upgrades a title-only add to the exact
  printing). `PrintingChooser` picks the printing of a title-only read from the small print:
  the number after the copyright, artist credit, copyright year; `DetailsPool` collects that
  small print across frames. All of these take plain `OcrLine`s or
  model objects, so they are JVM-testable without ML Kit.
- `data/scryfall/`: `ScryfallClient` (Scryfall's rate limits: 2/s each for search, named,
  random and collection, 10/s otherwise, a 30 s pause after a 429; in-memory cache) and `CardCatalog` (paper set
  codes, card names and the online-only names to drop from them, cached in files dir, 3-day
  refresh, stale cache used when offline).
- `data/`: Room `ScanEntity` + `ScanRepository`, which also stores the scan photo (JPEG, long
  side ≤ 2000 px) in files dir.
  Decks (`DeckEntity`; a scan is one physical card in at most one deck, deleting a deck
  deletes its scans; `inTotal` false leaves a deck of proxies out of the sum over all decks)
  via `DeckRepository`; the deck list reads a lighter row (`DeckCard`) that
  shares the finish and price logic (`PricedCopy`) with `ScanEntity`. A scan's own `inTotal`
  (the card's screen) leaves one card out of every sum (`PriceTotals`: deck, part, decks list);
  it still counts as a card. Scan rows are updated
  only through `ScanRepository`, under its lock (upgrade and changePrinting write whole rows),
  including `refreshPrices` and the color identity backfill, which fetch through Scryfall's
  `/cards/collection` (75 ids per request); `pricesAt` says when a scan's prices were fetched.
- Navigation (`MainActivity`): the decks list is the start; every way into the scanner pops
  back to the decks list first, so back from the scanner is the list.
- `ui/scan`: `CardAnalyzer` (CameraX analyzer; closing the `ImageProxy` only after OCR is what
  throttles frames; `requestPhoto` hands over the next frame still showing the accepted card,
  which replaces an added scan's photo: the frame a card is recognised on often has the hand on
  it, by the beep it has settled) and `ScanViewModel`, which belongs to the activity: each scanner visit is
  a new back stack entry, and a view model per visit forgot the card under the camera and
  added it again. Back within 60 s the card in view is still the one scanned; after longer
  it may be another copy (`ScanVoter.forget`).
  The toolbar row (`ScanHistory`) pages through the target deck's newest scans, the newest
  shown; an earlier one holds the scanner while the user fixes it, and the next add returns
  to the newest. `ScanStateOverlay`: pause icon while not reading, play blink on start, check
  blink with the beep. A fresh start takes the scan whose card the last run still saw
  (`CardInView`, under 30 min) as the card in view (`RepeatGuard.recordedEarlier`), so the card
  left under the box isn't added again.
  `ScanToolbar` shows a scan for quick edits (finish step, edition sheet,
  delete with Undo: the scan goes to Recently deleted at once, the view model's Undo offer
  brings it back for a moment, the bin later); the scanner holds
  (`holdScanning`, per holder) while a picker or sheet is open.
- Likely cards (`docs/plans/likely-cards.md`): `CardRecognizer.alternatives` gathers what a
  photo may show (titles read, the set line's card, `VisualMatcher.lookalikes`: the picture's
  nearest names and each name's printings against one crop) and `Alternatives` ranks it
  (pure). `StallWatch` fires when text stays in view 5 s with no card accepted; the scanner
  then offers the likeliest cards in a bar (`UnidentifiedBar`), and a pick is added as a scan
  (`Method.MANUAL`) that the voter adopts.
- `ui/printing`: `EditionSheet` (pick a printing edition first; also the detail screen's
  "Change printing"), `SetIcon`, printing list loading. `ui/compare`: the scan vs original
  slider; `vision/CardCrops` cuts the card out of the stored photo (picture match restricted to
  the scan's card) and keeps `<photo>-card.jpg` next to it. `ui/decks` (deck list with its own sort bar, Unsorted always first, `sortDecks`; a deck's cards with the sort bar and swipe-to-delete; `DeckPicker`), `ui/detail`: Compose screens.
  Search (`ListBar`, `ListSearch`; matching in `data/Search.kt`, pure): filters a list by card
  names, the decks list also by deck names, marked which (`DeckMatch`); a deck kept for its
  cards alone opens with the search (the deck route's `search` argument).
  A swipe-to-delete row uses a plain `remember`ed `SwipeToDismissBoxState`:
  `rememberSwipeToDismissBoxState` is saved per list key, and a row brought back by Undo (same
  id) came back swiped and was deleted again at once. It deletes only from right to left past
  40 % of the row: M3 also dismisses on any quick flick, which deleted cards when a scroll
  drifted sideways, so `confirmValueChange` vetoes a release short of the distance.
- Deleting a card (swipe, the scanner's trash, the detail screen) moves it to Recently deleted
  (`ScanRepository.remove`: a `trash` row with the scan as a backup's JSON, its files kept);
  Undo and the bin's Restore put it back with its id (`restore`, into Unsorted if its deck is
  gone: the deck is looked up first, since a failed insert caught inside the transaction rolls
  the whole restore back silently); entries go after `TRASH_DAYS` or when emptied
  (`purgeOldTrash` at launch, `emptyTrash`). The bin stores a scan as a `BackupScan`, so a new
  `ScanEntity` column goes there too. Deleting a deck still deletes its cards for good, and so
  does emptying Unsorted (its ⋮ menu).
  Work that must outlive a screen (refresh, deck changes, deletes) runs through
  `AppContainer.inBackground`.
- `vision/`: image matching (`tools/carddb/README.md` has the design). `CardHasher` and
  `CardDetector` are ports of `tools/carddb/cardhash.py` / `detect_card.py` and must stay in
  step with them. `VisualIndex` holds the hash database in memory; `VisualMatcher` combines
  detection, hashing and search; `CardDbUpdater` installs new databases from
  `BuildConfig.CARDDB_URL` (empty = off). `MatScope` releases OpenCV Mats: their pixels are
  native memory the GC doesn't account for.
- Binders (`docs/plans/binders.md`): a deck row with `kind` BINDER (`DeckKind`); the decks
  list's title switches between the decks and the binders, Unsorted shows in both. A binder has
  no parts: `DeckEntity.hasParts` hides the part toggles, and every way in stores main
  (`ScanRepository.partIn` for adds, `moveToDeck`'s SQL, the bin's restore, imports via
  `toEntity(hasParts)`); a deck made a binder (`setDeckKind`) has its cards moved to main.
  A binder pocket can hold several copies: `ScanEntity.copies` (1 to `MAX_COPIES`), stepped by
  the scanner toolbar's "×N" (under the trash, while scanning into a binder) and the detail
  screen (`ScanRepository.addCopies`: relative SQL, under the lock); elsewhere only a scan with
  several shows it. Counts, totals (`PriceTotals`, `DeckSummary`), decklists, the scanner's
  badge and backups count copies; a row's price is one copy's ("each").
- Legality (`docs/plans/legality.md`): a deck's `format` (`Format`, null for none; binders and
  Unsorted have none): seven 60-card formats and five with a command zone (`Style`: Commander,
  Duel Commander, PreDH; Pauper Commander by paper rarities only; Standard Brawl; Oathbreaker). Card rules come by name from the bundled card database's `cards` table
  (Scryfall's legalities, type line, rules text; `build_db.py` copies them, `CardRules` reads
  the facts) or from `card_rules`, Scryfall's answer kept on every add and refresh, which wins
  when fetched after the bundle's build (`CardRulesRepository`, waiting for the startup install
  of a newer bundle). The deck screen checks the deck against every format whenever it shows it
  (`DeckValidator`, milliseconds): the format chip and picker, row marks, "⚠ N" (Problems only),
  and `decks.formatProblems` for the decks list (`FORMAT_UNKNOWN`: nothing found, cards not
  checked). Maybe cards get marks but never make a deck invalid.
- Tokens (`Board.TOKENS`): every card of a Scryfall token set (`CardCatalog.tokenSets`, set type
  "token": tokens, emblems, the Monarch) in a deck goes to this part by itself
  (`ScanRepository.sortTokens`: after adds, moves, imports, restores, and when the token sets are
  read at launch); no deck card: out of the legality check, the card counts ("N tokens") and the
  decklist, its prices in the totals. Never offered by hand.
- Deck parts (`Board`: commander, main, side, maybe): a scan's `board`; the scanner adds to the
  target deck's part (`DeckRepository.destination()`, taken when a card is accepted; never
  commander, which only the detail screen sets, for any number of cards; moved to another deck
  it is main there), Unsorted has none. A
  deck lists its parts apart, commanders first; decklists export them under Commander / Deck /
  Sideboard / Maybeboard.
- Retake photo (`ui/photo/PhotoScreens.kt`, from the detail screen): a new photo of a scan's
  card, or a first one for a card added by name (`ScanRepository.replacePhoto`); the card crop
  follows the new file. It and the scanner share the camera (`ui/scan/BackCamera.kt`: preview,
  resolution, tap to focus, and the zoom kept for a scanning box).
- Deck covers (`DeckCoverScreen` in the same file, from a deck's ⋮ or the empty slot on its
  row; the camera or a gallery pick): the user's photo of the deck's box, shown at the start of
  its row in the decks list.
  `decks.coverPath`, saved in the scans' photo dir (`DeckRepository.setCover`), so the orphan
  sweep keeps it, deleting the deck deletes it, and backups carry it as a `photos/` entry
  (`BackupDeck.cover`). Starts at 1× and leaves the scanner's zoom alone.
- Add by name (`ui/search/AddByNameDialog`): `NameSearch` over the catalog's names, thumbnails
  from Scryfall's image server by a printing id from the image database (no API request), the
  edition sheet for the printing (`CurrentPrinting`: a scan's or the picked one). Such a scan
  (`Method.SEARCH`) has no photo: `photoPath` is empty, and the screens showing "your scan" skip it.
- Backups (`data/BackupFile.kt` the format, `Backups` the file and database side): a ZIP of
  `backup.json` (every scan column but ids and the photo path, decks by a key) and the photos
  under `photos/`; a new `ScanEntity` column has to go into `BackupScan` too. Import stages
  first and inserts in one transaction.
- Forge decks (`.dck`; `data/ForgeDeck.kt` parses and resolves, pure; `ForgeImport` reads the
  file and adds): the same pickers as backups take them (a ZIP is a backup, anything else is
  parsed as a Forge deck): a deck's ⋮ imports into it, Settings makes a new deck (its format
  from `Deck Type` where the app has it). Nothing is imported before the user confirms the
  deck's name, format and card count (`ForgeImportDialog`, at the app's root, asked through
  `ForgeImport.awaiting`, so either screen can ask and a configuration change keeps it). `[Main]`, `[Sideboard]`, `[Commander]` become parts;
  the variants' sections (`[Planes]`, ...) are left out and counted. Printings are looked up
  through `/cards/collection` in rounds (set + number, name in the set with the art index of
  older files, name alone, then `cardByName` one by one); split cards go by their first half
  there (Scryfall finds "Fire", not "Fire // Ice"). Cards come in without photos
  (`ScanSource.IMPORT`, `Method.SEARCH` or `SEARCH_DEFAULT`), a "+" after the name as the
  foil pick; names Scryfall doesn't know are left out and named in the toast.
- A scan keeps the English printing's data (`scryfallId`, prices: Scryfall prices no other
  language; the user: "use EN prices"); `lang` is the physical card's language and `imageUrl` its
  picture in it when Scryfall has one (`Localized`, `ScryfallClient.localized`); `printingLang`
  is the stored printing's (not English for printings Scryfall has only in Japanese, like NEO's
  basics). Recognition reading a "DE" bottom line, a printing picked by hand and the language set
  by hand (detail screen, the toolbar's chip) all store it so; a price whose printing's language
  isn't the card's says so ("EN price", `priceNote`). An upgrade from a frame that read no
  language keeps the scan's (the user may have set it).
- Prices show through `Pricing` (`AppContainer.pricing`: the currency from `Settings` and the
  `ExchangeRates`), never a market's column directly: totals, sorting, the toolbar and rows.
  The detail screen also lists both markets' own prices. A foil TCGplayer sells as a product of
  its own (surge, ripple, rainbow foils: "Arcane Signet (0191) (Surge Foil)") has no price on
  Scryfall, which links the plain product; `TcgplayerFoils` reads it from TCGCSV (TCGplayer's
  data copied daily; the set's group id from Scryfall's `/sets`) into `priceUsdFoil`, after an
  add in the background and on refresh.
- Price history (`docs/plans/price-history.md`): `PriceHistory` keeps every price
  `ScanRepository` stores (and imports bring) by printing, one `PricePoint` per printing and local
  day, the day's newest retrieval (`merged`); deleting cards leaves it. Charts read it
  compactly (`PrintingHistory`: arrays, not a row object each; it grows with every refresh): a
  card's prices (`ui/history/CardPriceHistory`, its screen), a deck's or the collection's value
  (`ValueHistoryScreen`, from a deck's ⋮ and the decks list's chart icon). `valueOver` (pure)
  counts each card from its `createdAt` at the price known then (the first known standing in
  before it), at each local day's end (`dayEnds`), and now at its row's own price, so a line ends
  on the totals. `LineChart` is the Canvas chart. Full backups carry the history as an entry of
  their own (`prices.json`, `BackupPrices`). Which price column a finish reads is `Finish.eurColumn` / `usdColumn`.
- Updates (`update/Updater.kt`, `ui/update/UpdateBar.kt`): release builds read the latest GitHub
  release's `update.json` (version, APK address, size, SHA-256; `.project-manager/release` writes
  it) at launch, at most every 6 h, and Settings' "Check for updates"; a newer one shows a yellow
  bar on the decks list. Install downloads the APK into the cache (resuming a download the
  background freezer cut short), checks it, and hands it to Android's installer through a
  FileProvider (`res/xml/update_paths.xml`) once the decks list is shown; without the right to
  install apps it opens that setting instead. `BuildConfig.UPDATE_URL` is empty in debug builds.
- `AppContainer`: hand-wired singletons, no DI framework. The shared OkHttp client sets the
  Scryfall User-Agent for API and image (Coil) requests.

## Recognition decisions worth knowing

- The collector line is the primary signal; it identifies the exact printing without the
  title. Set code and language are matched case-sensitively (OCR keeps that line in capitals;
  rules text is mixed case). A number naming no card in the set read goes to the title's
  printing there with the one nearest number, a character off at most after look-alikes
  (`nearNumber`): OCR read LTR Forest's "L 0280" as "L9280", and the set's default Forest, the
  foil-only surge foil 721 with the same picture, took its place. A basic land's printings list
  is cut off (4 pages), so the bottom line zoom and picture ties use the set's own
  (`ScryfallClient.printingsIn`).
- Title matching dismisses a single-word line with text (2+ letters/digits) right above it or
  right before or after it on the same row: OCR can split off a lone word of running text that
  is a card name ("who" is a face of "Who // What // When // Where // Why"; "When" off the
  start of a rules line). Multi-word lines are
  never dismissed (flavor-named cards print the real name in small type right under the
  title). Lines starting with a dash are skipped too: flavor attributions like "—Bill Potts"
  are often names of other cards, and so are copyright lines OCR split before "Coast"
  ("AWizarda of the" passed for Unfinity's "Wizards of the _____"). A title read only overrides the collector line when it sits in
  title-bar position (far above the collector line). OCR runs the mana cost into a long title
  ("Glamorous OutlawA0G0)", "Glamorous Outlaw 309"): the top line of the text is also tried
  without a tail of capitals, digits and brackets after its last lowercase letter, if what's
  left has several words (keyword lines like "Dredge 3" stay unmatched).
- An exact title anywhere beats a fuzzy one, so lines lower on the card that spell a card name
  are dismissed rather than outranked (the user's Goblin deck, 2026-10-17: a misread title lost
  to flavor text, an attribution, a type line, a rules word): a line with two words the name
  capitalises read in lowercase ("out of the way."; OCR drops one title capital in 1.5 % of
  reads, never two), the subtypes after a card type on the same row ("Creature" | "Goblin
  Wizard"), a line right under one ending in a closing quote (an attribution without its dash),
  and a single word with a paragraph right under it ("Sacrifice" a Goblin). A card's own name
  wins over another card's face ("Lightning Bolt" is also the back of "Emeritus of Conflict //
  Lightning Bolt"). When an exact title in title-bar position isn't in the set the collector
  line names, the title's printing nearest the line wins (`titleNearLine`: a set one letter off,
  MM2 read as MH2; a promo with that number, FNM 3 filed by Scryfall under F15).
- The accepted card's set line read without its number keeps the card in view (`ScanVoter`'s
  `setCode`; the set comes from the collector key or the resolved card): from a scanning box,
  OCR missed a showcase title for over a second at a time and the card was re-added as a
  second copy every few seconds.
- Once a card was accepted in the presence, another is accepted only 1.2 s after text
  contradicting it (another collector line or title, `Observation.conflictsWith`) was last read
  (`ScanVoter.settleMs`): the card before it, a misread of the card in view, two cards read as
  one while one is put over the other. The first card of a presence goes by its 2-3 frames as
  before (a line misread now and then would hold it back for good). Misreads of
  a card lying still won 2-3 frames in a row, and a card being put down over another read as a
  third card on the way. A card deleted from the scanner stays out, in any printing, until the
  next card is added or the presence ends (`RepeatGuard`; the user: "until next card"): covering
  the camera reads it afresh, and a stack is one presence that can hold a real copy later.
- Online-only (MTGO/Arena) cards and printings are never an answer: the catalog drops their
  names and set codes, and `ScryfallClient` never returns a digital printing (set/number and id
  lookups treat one as not found; a title whose default is digital gets a paper printing, e.g.
  Scryfall's default Black Lotus is Vintage Masters, an MTGO set). The image database holds
  paper printings only.
- Scryfall's default printing for a title is often a recent reprint with different art, so a
  title-only read looks further. Frames without a set line still print the collector number
  after the copyright (2003-2014 "Wizards of the Coast, Inc. 123/249", retro reprints "...Coast
  415"). A number that only one printing carries decides (`TITLE_AND_NUMBER`), unless an
  artist another printing has, or a year that doesn't fit, contradicts it: a misread digit (or
  a "2/2" joined to the line) can name another real printing. A picture never overrules it (a
  "decisive picture" margin was tried; aligning the crop toward one printing inflates any such
  margin). The number is the majority over the frames pooled before the add; a number read
  only after the add doesn't re-vote (tried: the tiny, intermittent read made voting fragile).
  `Method.printingRank` orders how directly a printing was read, and `RepeatGuard` lets a more
  direct read correct the last add, unless both photos show their own printing's art, the last
  add's (read, picked or chosen by picture) and the new frame's (`isAnotherCopy`): two Forests
  swapped without a gap are one presence, and the second overwrote the first. A misread
  corrected by the new read fails that test (its photo shows the new printing's art), and no
  verdict means a correction. A printing the user picked on the detail screen
  (`Method.MANUAL`, "Change printing") counts as exact and is never overwritten by a re-read.
- Foil: a scan stores the evidence, not the result: the printing's `finishes`, the bottom lines
  read with the ★ (`starLines`; "*" doesn't count, OCR reads the plain bullet that way) and
  the finish the user picked (`finishByHand`). `ScanEntity.finish` (`finishOf`): the pick,
  else a printing's only finish, else the star (foil, or etched where the printing has no
  foil). A star line counts only with its number and only while it `isOf` the matched
  printing: that rules out another card's line in view (a set alone can't, on a binder page
  of one set), and a corrected printing re-decides. So every numbered star line read while a
  card is in view goes to the scans added meanwhile (`StarTracker`: the last few; the previous
  presence is kept for a slow lookup), including lines read after the add, which the voter no
  longer passes on. Tried and dropped: tying lines to cards
  by observation, and set-only lines under the title: each fix opened another case of a
  neighbour's star or a lost one. Prices shown are the owned finish's (`priceEurOwned`;
  Scryfall has no EUR price for etched). Scan DB is version 13 (4: deck parts, 5: the `trash`
  table, 6: `decks.inTotal`, 7: `scans.printingLang`, 8: `decks.coverPath`, 9: `decks.kind`,
  10: `scans.copies`, 11: `decks.format` and the `card_rules` table, 12: `scans.inTotal`,
  13: the `price_history` table); Room schemas are exported
  from v3 on (`app/schemas/`).
- Bottom line zoom: when the frames read no number, the card's bottom-left strip (found by the
  picture) is OCR'd at twice its size and read against the card's printings (`ZoomedLine`, in
  the frames' set if read); a pinned printing passes the small print's veto and becomes
  `Method.ZOOMED_LINE` (rank 1). In the strip the ★ reads as "A"; "*" is no star anywhere (OCR
  makes it of plain bullets too). `docs/plans/bottom-line-zoom.md`.
- Image matching runs where text falls short: picking the printing of a title-only read
  (`TITLE_AND_IMAGE`, before the artist/year heuristic) or of a title + set read whose number
  wasn't read or named another card (`titleInSet`: only among that set's printings; showcase
  and borderless frames share a set),
  identifying a card with no readable text (`IMAGE`), and telling which card the text
  belongs to when another card is in view
  (the frame reads two card names, or title and bottom line disagree): `resolve` then keeps
  only the text inside the outline of the card the picture shows (`VisualHit.outline`; OCR
  boxes and the photo share coordinates) and resolves that. Two whole cards side by side: the
  one nearer the middle of the frame. It can't split printings Scryfall shows with the same
  scan.
- OpenCV 5 moved `contourArea`, `convexHull`, `arcLength`, `approxPolyDP` and
  `getPerspectiveTransform` from `Imgproc` to `org.opencv.geometry.Geometry`, and
  `approxPolyDP` returns a 1xN row (check `total()`, not `rows()`).

## Conventions

- Commits: identity `hawwwran` <github@hawwwran.com> on `master`, no AI/co-author trailer.
  Remote: `github.com/hawwwran/mtg-scanner` (private). `docs/HANDOFF.md` is the latest session's
  handoff; `tools/device/` has the device test and UI helpers.
- `testdata/photos/` and `tools/.venv`, `tools/visual/cache`, `tools/visual/out` are gitignored.
- `temp/` (gitignored, survives reboots) is for working files: drafts in progress, extra test
  photos (`temp/photos-extra/`, listed in its own `expected.tsv`), no-card images for threshold
  checks (`temp/negatives/`). Prefer it over `/tmp` for anything worth keeping.
