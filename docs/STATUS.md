# Status

Where the project stands. Read this first; update it whenever something is finished, started
or decided. Designs for bigger pieces of work live in `docs/plans/`.

Last updated: 2026-11-28

## Done

- Continuous OCR scanning (CameraX + ML Kit): bottom collector line (set + number, exact
  printing), title fuzzy match, voting across frames, repeat guard, scan list with photos and
  Scryfall images, prices. Gallery photo import. (`c22b968`)
- Old frames without a set line: printing from artist credit + copyright year, pooled across
  frames.
- Image matching (`b4d89e4`): perceptual hashes (art pHash + full-card dHash) of all 112,780
  paper card faces, bundled in the APK (~16 MB) and copied out on first launch. Used to pick
  the printing of a title-only read (`TITLE_AND_IMAGE`) and to identify a card with no
  readable text (`IMAGE`). Same-scan reprints tie and fall back to small print / regular
  over promo / oldest.
- Device tests on the full database (2026-10-15): photo recognition all pass, image-only
  13/19 right card and none wrong.
- Collector number by the copyright (`ce6adb7`): retro and 2003-2014 frames print it after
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
- Two cards in frame (`9919444`): when the frame reads two card names, or title and bottom line
  disagree, only the text inside the card the picture shows (the one under the middle of the
  frame) is resolved. Lotus photo with "Well Done" behind it gives Black Lotus, flagged.
  Live-tested: Lotus in a magnetic case, split (Room) card `dsk/342`, foil Saga `dsk/75`.
- Printing switcher + emblems/tokens (`396be9d`): "Change printing" on the detail screen (same-scan
  printings like Alpha/Beta); "E"/"T" bottom lines resolve in Scryfall's token set, an
  "Emblem" type line looks up "<planeswalker> Emblem".
- Foil (user: "do 1 + 3", `d63d867`): a scan is foil when its bottom line shows the star between
  set and language ("DSK ★ EN", 2015-on frames) in any frame of the card, read together with
  its number (a set alone could be a neighbouring card's), or the printing exists only in foil
  (etched-only printings are etched); the detail screen has a finish picker (non-foil / foil /
  etched, as the printing allows) that overrides the star. The scan keeps that evidence, so a
  corrected printing re-decides. Prices everywhere (list, total, detail, scanner banner) follow
  the owned finish. Scan DB version 2 (the phone's development DB was wiped for it). Visual
  foil detection deliberately left out (lighting makes it unreliable).
- Decks and the post-scan toolbar (`d44261d`, `b8c3b62`, `3efcd1b`;
  `docs/plans/decks-and-scan-toolbar.md`): decks with colors, combined price and price ages,
  refresh, scanning into a deck, the toolbar (scan vs original slider, edition sheet, finish
  chip, delete with Undo). Scryfall's per-endpoint rate limits.
- Bottom line zoom (`docs/plans/bottom-line-zoom.md`): when the frames don't read the number, the
  card's bottom-left strip is cut out at twice its size and read against the card's printings;
  on the test frames 16 printings now come off the card itself and two foils' stars with them,
  none worse. Open: retro frames (number on the right), and the foil star of some frames (Rocco,
  SNC) that OCR doesn't read even zoomed (idea: judge the separator's shape in the image).
- Title + set without the number (`d63d867`): the picture chooses among the set's printings of the
  title (showcase, borderless; Elrond `ltr/307` was Scryfall's default `ltr/49`); also when the
  number read named another card and the title won.

- Scanning box (2026-10-16; the user printed one, lens ~17 cm above the card): the zoom is
  remembered (2× suits the box; at 1× the card fills a third of the frame) and set again each
  time the camera reopens (CameraX drops it when the screen goes off). From the box the
  showcase Glamorous Outlaw was added 9 times in 95 s: OCR ran the mana cost into the title
  ("Glamorous OutlawA0G0)", "Glamorous Outlaw 309"), so the title read in a third of the frames
  and every gap over 1.2 s counted as a new copy. The title matcher now also tries the top line
  without a cost-like tail, and the card's own set line read alone keeps it in view; replaying the 346
  logged frames gives 1 add (title read in 320, longest gap 0.9 s). A lone "When" split off the
  start of a rules line ("Who // What // When // Where // Why" was added) is dismissed like one
  split off the end. Device: 2× kept across a relaunch and home/back, one add per minute-long
  box run. Frame log kept in `temp/diag_box.log`.

## In progress

- Decks-first navigation, deck sort, swipe-to-delete with Undo, cropped "Your scan", Unsorted
  with a camera (user, 2026-10-16; `docs/plans/decks-and-scan-toolbar.md`, "Changes after
  use"). Checked on the phone. Found while testing: Undo brought a row back already swiped,
  so it was deleted again (5 Green test cards lost before the fix: Weather the Storm STA 58,
  since rescanned, Elephant Guide EMA 163, Savage Swipe MH1 178 twice, Forest CMA 313), and
  each scanner visit re-added the card under the box (the view model is the activity's now).

- Likely cards (user, 2026-10-16; `docs/plans/likely-cards.md`): the scan vs original view
  (toolbar image or name, detail screen) lists the other cards recognition weighed (titles
  read, set line, the picture's nearest cards) with the printings the picture ranked close; a
  pick changes the scan, "None of these" deletes it. A card in view 5 s without being
  identified, or one whose lookup found nothing, gets a "Can't reliably identify" bar with the
  likeliest card; picking adds it. Device: LikelyCardsTest lists the right card first on all
  37 card photos (its printing always offered, 1.2-3.5 s each); live on Glamorous Outlaw, the
  post-scan view, and with paper over its title and bottom line the bar, the pick (added
  once) and "None of these". Found on the way: the copyright line split before "Coast" was
  read as the card "Wizards of the _____" (fixed), and the toolbar's text was black in dark
  mode (fixed). Open: a second unreadable card swapped in without a text-free moment gets no
  bar of its own (plan, Known limits).
- Another copy, not a correction (user, 2026-10-16): two Forests swapped under the box were one
  presence; the second's bottom line (DDU 31) "upgraded" the first's zoomed read (HOU 189), so
  one scan held the second's printing and the first's photo. An upgrade to another printing,
  when the earlier one was read, picked or chosen by picture, is another copy if both photos
  show their own printing's art by 60+ bits (the real Forest pair: 163 and 167); a misread
  being corrected fails that, and without a verdict it is a correction as before.
  Live: the user's two Forests, rescanned the same way, are two scans (HOU 189, DDU 31).
- Settled photo (user, 2026-10-16: the stored photo often had their hand on the card). The frame
  a card is recognised on is early; after the add (the beep, once the lookup is done) the next
  frame still showing that card replaces the photo. Upgrades keep theirs (often close-ups); a
  card already lifted keeps the first. The user's 13 live scans: each photo taken 0-1 s after
  its add, the user saw the settled cards.
- Recently deleted, safer swipe, mana symbols (user, 2026-10-16: a card deleted by accident
  while scrolling). A deleted card goes to a bin (DB v5, migrated on the phone after a rehearsal
  on a copy), restorable from Settings for 30 days; Undo stays. Swiping deletes only from right
  to left past 40 % of the row, however fast (a quick short flick deleted before). The decks
  list shows Scryfall's mana symbols, bundled in assets/symbols. Checked on the phone (short
  flicks keep the card, a full swipe deletes, Undo and the bin restore, a card whose deck was
  deleted comes back into Unsorted, Empty clears it). Also: deleting a deck from its own screen
  now returns to the list (the screen stayed open, empty).
- Deck parts and add by name (user, 2026-10-16). A scan is in a deck's main, side or maybe part
  (DB v4, migrated on the phone: 706 scans kept); the scanner's toggle beside "Into: deck" picks
  the part new cards go to (none for Unsorted), the deck screen lists the parts apart with
  counts and totals, the detail screen moves a card, decklists export the parts under their
  headings, backups keep them. Add by name (search icon on the scanner and each deck): typing
  narrows the matching cards (thumbnails from Scryfall's image server), the picked one shows
  big, its printing chip opens the edition sheet, Add puts it in the deck's chosen part and
  clears the search for the next. Such a card has no photo. Checked on the phone (Lightning
  Bolt into Unsorted, a Forest into a deck's sideboard; both removed again).
- Import / export (user, 2026-10-16): a deck's menu exports the deck (a ZIP: `backup.json` with
  every column of its scans, and the photos and crops), its decklist as text ("4 Lightning
  Bolt (M10) 146", Arena / Moxfield) to a file or the clipboard, and imports a deck file's cards
  into it. Settings exports everything (with the settings) and imports either kind: a deck
  file comes back as its deck, a full backup replaces everything or is added. An import is
  staged first (photos under new names, the file read whole) and put in the database in one
  transaction. Device: "green test 2" exported, imported as a copy: 64 rows identical but for
  ids and paths, photos present; the copy deleted again.
- Settings (user, 2026-10-16; cog on the decks list): currency EUR / USD / GBP / CZK, the
  system's by default (else USD); EUR shows Cardmarket, USD TCGplayer, GBP and CZK Cardmarket
  converted at the ECB's rates (Frankfurter, cached in `rates.json`, refreshed after 12 h); a
  market's missing price comes from the other converted. Beep and vibration switches; image
  database and card list info. Checked on the phone (cs-CZ: CZK).
- Settling, and deleted misreads staying out (user, 2026-10-17). The user saw two kinds of false
  adds: a card being put down over the last one read as a third card on its way (the hand over
  both), added next to the right one; and a card lying still misread as another for a moment,
  added, deleted, and added again. Now, once a card was accepted in the presence, another is
  accepted only 1.2 s after text contradicting it (another title or collector line) was last
  read (the first card of a presence is as fast as before: the box log's 346 frames give the
  same adds at the same times), and a card deleted from the scanner stays out, in any printing,
  until the next card is added or the presence ends (covering the camera; the user: not for the
  whole stack, "until next card"). The repeat guard remembers every add of the presence, so a
  deleted misread no longer makes the right card's next read a second copy. The bin's 21 quick
  deletes (`temp/false-adds/analyze.py` on a copy of the DB) showed the main cause was the title
  matcher, not timing: a misread title lost to an exact name lower on the card (flavor text,
  attribution, type line, rules word; 11 adds), a back face named like a real card (2), and a
  misread collector line beating a clear title (5). Fixed (see CLAUDE.md); on the 809 kept scans
  whose title agreed the matcher reads the same. Device, 2026-10-17 19:49-20:02, stacking in the
  box: 180 adds, 2 upgrades, nothing deleted (the user's "Veverky" deck has playsets). Open: Fan
  Bearer / Court of Grace (a number misread to another card of the title's own set while the
  title didn't override; the resolver now logs why), and a false card that is the first of a
  fresh presence is still added.
- Decks list sorting (user, 2026-10-17): the Added / Name / Price bar of a deck's cards above the
  decks list too (tap again flips the direction), remembered apart from the cards' order;
  Unsorted stays first, ties go newest first. One comparator serves cards and decks, and a new
  order starts at the list's top without the one-frame jump. Checked on the phone (price, name
  and added orders).
- Card language (user, 2026-10-17). The detail screen's "Language: XX" and a chip in the scanner's
  toolbar set the physical card's language. Scryfall prices only English printings (a German or
  Japanese printing has every price null), so the user asked for English prices with a mark: a
  scan keeps the English printing's id and prices, the language, and the card's picture in that
  language when Scryfall has it; prices then read "EN price". Recognition of a non-English
  bottom line and "Change printing" store cards the same way (before, they took the unpriced
  foreign printing). The note goes by the stored printing's language (`printingLang`, DB v7):
  NEO's Japanese basics exist only in Japanese and carry their own prices. On the phone: v7
  migrated after a backup (`temp/db-backup-v6-1017-2205`), 1378 scans kept (a Spanish Island
  still holds its unpriced Spanish printing until its language is picked again); a card set to
  German and back showed the German picture with "317,66 Kč (EN price)".
- Empty Unsorted (user, 2026-10-17: decks can be deleted, Unsorted couldn't be cleared). Its ⋮
  menu has "Empty", confirmed; the cards and photos go for good, as a deleted deck's do.
- Decks out of the total (user, 2026-10-17: decks of printed proxies). A deck's menu has "Count
  in the total" (checked by default); unchecked, the decks list shows its price greyed with
  "not in total" and the "All:" sum leaves its price out (its cards still count). DB v6
  (`decks.inTotal`), rehearsed on a copy of the phone's DB (schema as Room expects, all scans
  and decks kept, all counted); backups carry it. On the phone: migrated after a backup
  (`temp/db-backup-v5-1017-2018`), 1013 scans and 12 decks kept.
- Retake photo (user, 2026-10-17: a photo with fingers on the card; a repainted card added by
  name has none). The detail screen's "Retake photo" ("Take photo" without one) opens a camera
  screen with the scanner's zoom, torch and a shutter; the picture replaces the stored photo
  (its crop is made anew) in the background and the screen closes. Installed; not yet tried.
- Commanders (user, 2026-10-17): the detail screen's part toggle has "Cmdr" next to Main / Side
  / Maybe, for any number of cards (partners, a background). A commander is a deck part of its
  own (`Board.COMMANDER`: no schema change, backups and the bin keep it), listed above the main
  deck with its count and total, and exported first under "Commander" in the decklist. The
  scanner and add by name don't offer it; moved to another deck, a commander is main there.
  Checked on the phone (Goblin Lackey marked, listed on top, put back into Main).
- Scanner history and overlays (user, 2026-10-16): the toolbar swipes back through the target
  deck's 30 newest scans to fix one (scanning holds while an earlier one shows, "N back"), and
  returns to the newest on the next add. Big pause icon while not reading, play blink when it
  starts, check blink with the beep. A fresh start no longer re-adds the card left under the
  box: while the scanner keeps seeing the card it added, that scan is saved (`CardInView`, with
  its printing and whether the user deleted it), and the next start within 30 min takes it as
  the card in view; the card leaving clears it. Checked live (restarts with a card under the
  box, no add; a trashed one stays out after a restart).
- Deck covers (user, 2026-10-18: a photo of the deck's box on the left in the decks list). A
  deck's ⋮ (in the list and on its screen) has "Take cover photo" / "Retake cover photo" and
  "Remove cover photo"; a deck without one shows an empty slot with a camera icon that opens
  the same camera screen (shared with "Retake photo"; starts at 1×, the scanner's zoom is left
  alone). Its gallery button (user, same day) takes a picture from the photo picker instead. The
  cover is kept as taken (long side 1200 px); the row shows 3:4, so a camera cover shows whole,
  as previewed, and a gallery picture of another shape is cut to its middle. DB v8 (`decks.coverPath`), rehearsed on a copy of the phone's DB (table
  as Room expects, 1512 scans and 20 decks kept); deck and full backups carry the cover. On the
  phone: migrated after a backup (`temp/db-backup-v7-1018`); a test deck took a cover from the
  menu, from the slot and from the gallery (vivo's picker wants "Hotovo" after the tap), lost it
  with Remove, and its file went with the deck.
  Tapping a cover (user, same day) shows it big under the deck's name with "Open deck" / "Open
  binder" and a camera button that retakes it; Back or a tap outside closes it. Checked on the phone on the user's Angels cover.
- Binders (user, 2026-10-18; `docs/plans/binders.md`): decks and binders apart. The decks list's
  title is "Decks ▾" / "Binders ▾" (remembered); each list has Unsorted on top, its own "All:"
  total, sort and New deck / New binder. A binder is a plain list of cards: no Main / Side /
  Maybe / Commander anywhere (toggles hidden, cards stored main however they come in), card
  list instead of decklist in its menu. A deck's menu moves it to Binders (asked first when
  cards would leave its parts) and back. Deck pickers list the binders under their own label
  and can make either. DB v9 (`decks.kind`), rehearsed on a copy (1512 scans, 20 decks, all
  decks; moving a sideboard card into a binder makes it main); migrated on the phone after a
  backup (`temp/db-backup-v8-1018`). Checked on the phone with a test binder: the switch, the
  empty Binders list, creating one, its menu, add by name and the scanner without parts, the
  picker's Binders section, Move to Decks, and back with a sideboard Forest: asked, then the
  card was main, the card's screen without the part toggle. Test binder deleted, the scanner's
  target set back to Angels.
- Copies in a binder pocket (user, 2026-10-18: "I scan pocket and might have more cards there").
  A scan in a binder can stand for several copies: "×1" under the scanner toolbar's trash opens
  a − N + stepper (scanning holds meanwhile), and the card's screen has "Copies − N +". Outside
  a binder they show only for a scan that has several (moved out of one keeps its count). Deck
  and binder counts and totals, the decklist ("3 Forest"), the scanner's badge, exports, imports
  and the bin count copies; a row reads "3× Forest" with its price "each". Add by name still adds
  one (then the stepper). DB v10 (`scans.copies`, default 1), rehearsed on a copy of the phone's
  DB (scans as Room expects, but for the old `pricesAt` default that v9 has too; 1512 scans, 20
  decks, 53 deleted kept); migrated on the phone after a backup (`temp/db-backup-v9-1018`).
  Checked on the phone with a test binder: the card's stepper to 3 ("4,86 Kč each · 14,59 Kč for
  3"), the row "3× Llanowar Elves" and "3 cards", the scanner's ×3, its menu down to 2, the
  badge. Test binder deleted, the scanner's target set back to Angels (Side).
- LTR Forest stuck on foil (user, 2026-10-18: "can't be set as non-foil"). The scan was LTR 721,
  the foil-only surge foil with 280's picture: OCR read "L 0280" as "L9280", no such card, so
  title + set took Scryfall's default Forest in LTR (721), and neither the picture tie nor the
  bottom line zoom could correct it, because a basic land's printings list stops at 4 pages,
  before 2023. Now a number naming no card in the set goes to the title's printing there with the
  one nearest number (`nearNumber`, `ZoomedLine.closest`), and the zoom and picture ties use the
  set's own printings when the list is cut off (`ScryfallClient.printingsIn`). Photo test: 72
  pass, the new Forest photos included, but for the blurry stored frame (no text, picture alone:
  721; the picture tie fix came after, not re-run on it yet). The user rescanned both copies: 280
  non-foil by picture, 280 foil by zoom.
  Open: the LTR 281 pair (#2263/#2264) has the star on the wrong row (non-foil photo marked foil).
- Search (user, 2026-10-19: a filter, in the decks or binders list and in an opened deck). The
  filter icon at the end of the sort bar opens a field; rows that don't match go. A card or deck
  name matches when the text is anywhere in it or every typed word starts one of its words
  ("bolt light"), ignoring case and accents. The decks list keeps a deck for its name (the
  name marked like a highlighter) or its cards (a line of the matching cards, marked); Unsorted
  only for its cards. A deck kept for its cards alone opens with the search, so it shows them,
  and Back returns to the list at once; one kept for its name opens whole. The X, or Back for a
  search opened on that screen, closes the search and clears it; it stays across the Decks /
  Binders switch. Not a magnifier: a deck's top bar has that for Add by name.
  Checked on the phone ("angel": Angels by name and card, Dr. Who by Weeping Angel, the binders;
  the deck opened filtered and whole; the keyboard leaves the last rows reachable). Back from a
  deck opened with the search returns to the list at once (the review's fix, checked 2026-10-19).
- Legality (user, 2026-10-19; `docs/plans/legality.md`): a deck's format (Standard, Pioneer,
  Modern, Legacy, Vintage, Pauper, Premodern, Commander, or none), checked whenever the deck is
  shown; the chip under its title opens a picker with the deck's result in every format, the
  cards breaking it are marked (and "⚠ N" lists only them), the decks list shows the last
  result. Card rules from the bundled card database (rebuilt today from Scryfall's 2026-10-19
  bulk file: 34,257 cards), Scryfall's answer on every add and refresh taking over when newer
  (the user: "updated data being more correct than built-in db"). DB v11 (`decks.format`, the
  `card_rules` table; scans untouched), rehearsed on a fresh copy of the phone's DB and migrated
  there after a backup (`temp/db-backup-v10-1019`): 2188 scans (2362 cards), 23 decks, 176
  deleted, all kept. Checked on the phone (the user allowed formats on real decks if set back
  to none, which they are): Dreadnaught in Legacy (Mental Misstep and Gitaxian Probe banned),
  Vintage (Mental Misstep ×2 and Brainstorm ×3 over the restricted limit), the picker's eight
  results, Problems only, the card screen's line, the decks list's "Vintage ✗ 5", a refresh
  keeping Scryfall's rules for the deck's 20 names; Dr. Who in Commander: 101 cards with
  Davros (one too many), colors and singleton fine. Later formats (user, same day: all but Old
  School): Duel Commander (its "banned as commander" list is Scryfall's `restricted`), PreDH,
  Pauper Commander (paper printings only, the user: "no MTGO prints"; the card database's new
  `common` / `uncommon` flags), Standard Brawl, Oathbreaker. On the phone (picker only, no
  format set): Dr. Who's 13 results (Duel Commander, PreDH, Pauper Commander, Brawl, Oathbreaker
  each with its own first problem), legality dated by Scryfall's data; the user's Goblin
  commander deck has a non-basic card twice ("2 over the copy limit" in Commander).

- Forge deck import (user, 2026-10-21): `.dck` files (Forge, the MTG rules engine) go
  through the same Import as backups: a deck's ⋮ "Import cards…" adds the file's cards to it,
  Settings' "Import…" makes a new deck named as the file says (format set for Forge's
  Commander and Oathbreaker; its Brawl may be either kind, its Pauper is a singleton variant). Main, sideboard and commander keep their parts (a binder
  or Unsorted takes them all as main; a binder one row per printing with its copies); planes,
  schemes and the like are left out and counted in the toast. Printings as the file names them
  (set and number, or the art index of older files), else Scryfall's paper default; cards Scryfall
  doesn't know (Alchemy's "A-" cards, typos) are left out and named. No photos, as cards added by
  name. Checked against real Scryfall on a sample deck (BLC commander, M10 Plains by art index
  3 = #232, Fire // Ice, Delver, Bonecrusher, Æther Vial, the MTGO default of Black Lotus to
  LEA, an Alchemy card and a made-up name reported). On the phone (a test deck, deleted after;
  counts as before): the picker offers `.dck` files; Settings' import made the deck as written
  (Commander format, the commander, four foil Bolts, Plains #232, sideboard), the deck menu's
  added the same cards to it again. The toast counts before it names (Android cuts it after two
  lines): "Added 12 cards to …, 1 from other sections left out, 2 not found: …". The user's own
  `Tayam_The_Living_Toolbox.dck` (names only, no sets) resolves whole off the phone: 100 cards
  in 7 s, Scryfall's default printings.
  Confirm first (user, same day: "I want to see that I chose the correct file"): a picked
  `.dck` shows its name, format and cards per part ("100 cards: 1 commander, 99 main deck"),
  what stays out, and where it goes (into a deck it keeps its own format; a binder or Unsorted
  takes every part as one list); Import adds it, Cancel nothing, a second tap on Import nothing
  more (the full backup's Replace / Add had that double import too, fixed). The scanner holds
  while it is asked. Checked on the phone with Cancel on both (the user's Tayam file; counts
  unchanged).
- A card out of the total (user, 2026-10-21: "opt-out single card from the price sum"). The
  card's screen has "Count in the price total"; off, its price is greyed with "not in total" in
  its deck's list, the card's screen and the scanner's toolbar, and left out of the part's, the
  deck's and the decks list's sums (it still counts as a card; the deck's line and its row in
  the decks list say how many are out). The switch flips in the database, so a double tap ends
  where it started. Backups and the bin keep it. DB v12 (`scans.inTotal`, default counted), rehearsed on a
  copy of the phone's DB (every table as Room's v12 schema, 2328 scans, 26 decks, 188 deleted,
  716 card rules kept) and migrated on the phone after a backup (`temp/db-backup-v11-1021`), all
  kept. Checked on the phone: Bayou in the user's Tayam deck off (main deck's total down by its
  price, the row marked, "1 not in total" in the decks list), on again, then a double tap (still
  on).
- Foils TCGplayer sells apart (user, 2026-10-23: the Goblin deck's Arcane Signet, MSC #191, a
  surge foil, had no price). Scryfall counts surge, ripple and rainbow foils as plain `foil` and
  links the printing only to TCGplayer's plain product; TCGplayer lists "Arcane Signet (0191)
  (Surge Foil)" as a product of its own, so Scryfall's foil prices stay empty (both markets).
  About 1600 printings from 2024 on (MSC, FIC, M3C, TMC precons, Secret Lair). Such a foil now
  gets TCGplayer's market price from TCGCSV (`TcgplayerFoils`: the set's products and prices,
  kept until TCGCSV's next daily copy; the one product with the card's number and name ending
  "Foil)", other than Scryfall's link, with a foil price: 1349 of the 1600 have one, none two),
  on add in the background and on refresh, where a failed download keeps the stored price. No Cardmarket price: other currencies convert from USD. Checked on
  the phone: the Signet's refresh gave 3,56 US$ (77,08 Kč), the deck's "+1 without a price"
  went; counts unchanged.

- Price history (user, 2026-11-28, built while they were away; `docs/plans/price-history.md`).
  Every price the app gets from Scryfall is kept by printing (DB v13, `price_history`: one row per
  printing and local day, the day's newest retrieval): adds, matches, refreshes, the
  TCGplayer foil price filled in later, restores from the bin, and imports. An add now also gives
  the printing's older copies its newest prices, as a refresh does (copies added on other days
  held their own until a refresh: 101 printings on the phone). The card's screen has a "Price history" chart (its
  finish, one copy, a dot per known price, low and high). A deck's, binder's or Unsorted's ⋮ has
  "Value history": the value of its cards over time, each from the day it was added at the price
  known then (the first known one standing in before). The chart icon on the decks list shows the
  collection's: Decks, Binders, Unsorted (when it has cards) and All, out-of-total decks and cards
  left out as in the sums. Both list the days the value changed. In the chosen currency at today's
  rates. Full backups carry the history; imports add to it. DB v13 rehearsed on a copy of the
  phone's DB (every table as Room's v13 schema; 3783 scans, 32 decks, 3 deleted, 2193 card rules
  kept; history started with 2915 points for all 2842 priced printings) and migrated on the phone
  after a backup (`temp/db-backup-v12-1128`, with its WAL), all kept. Checked on the phone: the
  collection chart ends on the app's totals (Decks + Unsorted is the decks list's All, Binders +
  Unsorted the binders list's, to the haléř; a deck out of the total left out), a drag reading
  1 Nov, a deck's value history from its ⋮ (as its row says), Badlands' chart before and after
  Refresh price (a second point; the collection's Decks and Binders and the deck's value each up by
  the same amount, one copy in a deck and one in a binder). Not tried on the phone: a backup's export and import (unit-tested), a
  restore from the bin.

- Releases and updates (user, 2026-11-28: "release script for project-manager ... make the project
  public ... detect new version, show yellow bar ... install new version"). Release builds are
  `com.hawwwran.mtgscanner` ("MTG Scanner"), signed with a new release key (`docs/signing.md`; the
  keystore and its passwords stay outside git, the user keeps them in KeePass); debug builds stay
  `.debug` ("MTG Scanner dev"), a separate app that doesn't look for updates (uninstalled from the
  phone after the move, the user's wish; dev installs create it anew, empty). The user backed the
  keystore and its passwords up in KeePass.
  `.project-manager/release` (Project Manager's spec 1, action `app`, tag `v{version}`, dry run)
  checks gh, the SDK, the JDK, the key and the image database, bumps the version, runs the unit
  tests, builds and signs the APK, verifies its id, version and certificate, writes `update.json`,
  then pushes and makes the GitHub release with both. The app reads the latest release's
  `update.json` at launch (at most every 6 h) and from Settings' "Check for updates"; a newer
  version shows a yellow bar on the decks list: Install downloads it (a download cut short by the
  app frozen in the background goes on from there next time), checks its SHA-256 and opens
  Android's installer once the screen is shown (the first time Android asks to allow installing
  apps); the cross hides it until the next.
  Before going public the history was cleaned of the phone's serial and the hosting's FTP login
  (filter-branch over all 45 commits; nothing else private found, no secrets ever committed); the
  hashes STATUS mentions were mapped to the new ones. The collection moved to the release app: a
  full backup from the debug app (`MTG scanner backup 2026-11-28-3.zip`, also in
  `temp/phone-backups/`), the signed build installed by adb, the backup imported (the user picked
  the file): the decks and binders lists' totals the same to the haléř as the debug app's, and the
  price history there. Tested the same evening: the script released v0.1.1 from a fresh clone as
  Project Manager would (tests, signed build, certificate checked, master and tag pushed, the GitHub
  release with the APK and `update.json`); the phone's release app, started anew, showed the yellow
  bar, downloaded the 123 MB in about 40 s, asked once to allow installing apps, and Android's
  installer updated it to 0.1.1 (build 2) with the collection kept. The release and its tag were
  removed after (the user's word: try a release, then remove it); the "Release v0.1.1" commit
  stays, so the next release is build 3. A process alive since before a release checks only at its
  next start (or from Settings). Review follow-ups (minor, left for later): a check time from a clock that was
  ahead delays the automatic checks until the clock passes it; the first Install downloads before
  asking for the right to install apps; a ready APK the system cleared from the cache isn't
  noticed before the installer; `check` verifies the store password only, not `MTG_KEY_ALIAS` /
  `MTG_KEY_PASSWORD`; `docs/signing.md`'s new-key snippet puts the password on the command line
  and doesn't save it; after a key change, old installs keep offering a release Android refuses.

- Tokens part (user, 2026-11-28: "automatically put tokens in new section Tokens in the deck ... star
  trek commander ... still says it's not legal commander"). A deck's tokens, emblems and helper
  cards (the Monarch, dungeons) go to a part of their own, by themselves: every card of a Scryfall
  token set (set type "token", a list the catalog now keeps with the paper sets) in a deck, after
  adds, moves, imports, restores, and at launch for the cards already there; another printing
  picked takes a card out of it. The part is no deck card: left out of the legality check, of the
  deck's card count ("100 cards + 10 tokens", "100 cards · 10 tokens" in the list) and of
  decklists; its prices count. Its cards show no part toggle. Checked on the phone (dev app):
  Star Trek - Klingon Fury went from not legal to "Commander ✓", its ten tokens (Klingon Warriors,
  Tribbles, Treasure, Copy) in Tokens; the decks list counts 40 tokens fewer cards, the same total.
  Review follow-ups (minor): an added token reaches Tokens only after the add's background pass
  (seconds; it counts as a card meanwhile); a token's color still adds a pip to the deck's colors
  and an unpriced token counts in "+N without a price"; making a deck a binder counts tokens as
  cards leaving its parts; the scanner's count still includes tokens; the catalog downloads
  Scryfall's set list twice per refresh (paper and token sets).
- Backup progress (user, same day: "It should show some processing spinner"): writing, reading
  and importing a full backup shows a spinner with what it does, over whichever screen started it.
  Follow-ups (minor): a deck's own export shows none; between reading and importing a deck backup
  it closes and opens again; it can't be dismissed, so a read stuck in a cloud provider waits.

## Next

- **Text-anchored detection**: title and copyright-line OCR boxes give the card's position,
  rotation and scale regardless of clutter (cases: card among pens, card in hand, and a dark
  card on dark cloth whose edge no detector finds: `LIVE_20261015_1422_showcase2.jpg`, Vampiric
  Rites, recognised by text only).
- Then test with the user's other cards one at a time: top-loader, old-frame unsleeved.
- Box frames read the number alone ("309", rarity "C" not read) and the set line joined to the
  artist ("SNCENONA RIcHARDS"), so the frames never pair set + number; the bottom line zoom
  pinned the printing only in some adds. Candidates: a number without rarity directly above a
  set line, and a set line whose language runs into the artist's name.
- Scan list cleanup: device test runs add scans of whatever card is under the camera (offer
  the user to delete those).

## Later (user decides)

- Image DB updates from a PHP 8 web host of the user's (its address and FTP login are kept outside
  the repository). `CardDbUpdater` is ready,
  `BuildConfig.CARDDB_URL` still empty. Nothing uploaded yet.
- Other collection features (legality, more settings such as "collapse cards in deck"): when
  the user asks. Import/export and the settings screen are done.
- Lens picker (asked 2026-10-16): not possible on the vivo. Apps see only camera 0 (main, 23 mm
  equiv., focus from 11 cm; what the scanner already uses) and 1 (front). The ultrawide (focus
  from 3.5 cm), 2× and 5× tele are system-only cameras: `getCameraCharacteristics("2")` throws
  "system only device", and only `com.android.camera` uses them. Worth building only for
  another phone.

## Working rules for this project

- Close the app after every device run (`adb shell am force-stop com.hawwwran.mtgscanner.debug`):
  the camera heats the phone.
- One physical card at a time: solve everything a card shows before asking for the next.
- Phone gone from adb = user left; keep doing what needs no phone, then wait.
- The PC is shared: memory over speed (`--max-workers=2`, stop Gradle/Kotlin daemons after,
  cap Python with `systemd-run --user --scope -p MemoryMax=...`).
- Review (`/review`) before every commit; no AI trailers.
