# Decks and the scan toolbar

In progress (2026-10-15): Phases 1-5 done; 4-5 tried on the phone before their last review fixes. The user answered the open questions the same day (see Answers).

## What the user asked for

- Group support (decks): create a group, scan into the group, edit saved cards or delete them,
  name the deck. The list of decks shows icons of the colors in each deck.
- The deck list item shows the deck's combined price.
- After every successful scan, a toolbar shows what was scanned: image, name, set icon, foil
  state, price. All clickable for a quick edit:
  - foil: toggles it;
  - edition: pick another printing from that edition, or change the edition and then pick the
    printing from that one;
  - name: does nothing;
  - trash icon: deletes the scan (a false match).
  After a change, the price shown updates.

- Every price shows a small note of when it was fetched from Scryfall; the card detail and the
  deck screen have a "refresh prices" button (user, added the same day).

## Decisions

- **A deck is a group of scans; each scan is one item in at most one deck.** Scanning the same
  card again, into the same deck or another, makes a new item (user). Scans in no deck are
  listed as **Unsorted** (all scans made so far land there).
- **Deck colors** = the union of the cards' color identity (Scryfall `color_identity`), shown
  in WUBRG order; a deck with only colorless cards shows the colorless pip. Identity, not
  mana cost, so lands count (a G/W deck's Sungrass Prairie is G/W).
- **Color pips are drawn in Compose** (filled circles in the five mana colors plus grey
  colorless). That needs no network and no symbol assets. Scryfall's symbol SVGs could replace
  them later.
- **Set icons** come from Scryfall's set list (`icon_svg_uri`), loaded by Coil with the SVG
  decoder (`io.coil-kt.coil3:coil-svg`, same version as coil-compose) and kept in Coil's disk
  cache. They are monochrome, so they get tinted by rarity (common: grey, uncommon: silver,
  rare: gold, mythic: orange-red; onSurface in the edition sheet).
- **Deck price** = sum of each scan's owned-finish EUR price (`priceEurOwned`, as the list
  total does now), with "+N without €" when some cards have no EUR price (etched).
- **Scanning into a deck**: the scanner shows the target deck ("Unsorted" by default) and
  every add goes there. The target persists across app restarts (SharedPreferences).
  Deleting the target deck sets the target to Unsorted, and an add whose deck was deleted
  while it resolved goes to Unsorted rather than failing on the foreign key.
- **The toolbar replaces the current "Added: …" banner** on the scanner screen.

## Data (Scan DB version 3)

- `DeckEntity(id, name, createdAt)`, table `decks`.
- `ScanEntity.deckId: Long?`, foreign key to `decks.id`, `ON DELETE CASCADE` (deleting a deck
  deletes its cards; the repository reads their photo paths in the same transaction as the
  delete and removes the files after it), indexed.
- `ScanEntity.colorIdentity: String?` ("WG", "" for colorless, null = not known yet).
  `ScryfallCard.colorIdentity` from `color_identity`; set by `withMatch`, so a printing
  change keeps it right.
- Migration 2→3: create `decks`, add the columns (`pricesAt` filled with `createdAt`). Checked
  by hand against Room's generated v3 schema on a copy of the phone's v2 DB, then run on the
  phone itself (no wipe). Room schemas are exported from v3 on (`app/schemas/`), so the next
  migration can be checked against them.
- Backfill: rows with `colorIdentity` null get it from Scryfall in the background at launch,
  75 printings per request (`/cards/collection`), written in one transaction. A printing
  Scryfall no longer has stays null and is asked for again at the next launch.
- Set icons (Phase 4): `ScryfallClient.setIcon(code)` reads every set's symbol from one `/sets`
  request per process (Coil keeps the SVGs on disk); set names and years for the edition sheet
  come with the printings themselves.
- `DeckRepository.observeSummaries()`: per-deck rows. Count, price and colors come from the
  scans in Kotlin, because the owned finish is derived (`PricedCopy.finish`), not a column; a
  lighter row (`DeckCard`, no photo or OCR text) is read for it.
  `observeScans(deckId)`, deck insert/rename/delete; moving a scan is `ScanRepository.moveToDeck`
  (under its lock, false when the deck was deleted meanwhile).

## Price age and refresh

- `ScanEntity.pricesAt` (epoch ms): when the stored prices came from Scryfall. Set with every
  match (scan, upgrade, printing change) and every refresh; the migration fills it with
  `createdAt` for existing scans.
- Shown next to every price, small: "now", "12 min ago", "3 h ago", "2 d ago", then the date
  (`formatPriceAge`). A deck shows its oldest card's age ("prices up to 5 d old").
- Refresh: Scryfall's `POST /cards/collection` takes 75 ids per request, so a deck refreshes in
  one request per 75 distinct printings, not one per card. The card detail refreshes its one
  card. Only the prices and `pricesAt` change (finish evidence, printing and photo stay).
  Fetches bypass the client's in-memory card cache.
- Scryfall updates prices once a day; refreshing more often changes nothing, so no automatic
  refresh.

## Screens

Routes: `scan`, `decks`, `decks/{deckId}` (Unsorted as its own route value), `scans/{id}`.

1. **Decks** (the scanner's list button opens it; replaces the flat scan list): one row per
   deck with name, card count, color pips and combined price; Unsorted first when it has
   cards. "New deck" button (asks for a name). Row menu: Rename, Delete (confirmation, then the
   deck and all its cards are gone).
2. **Deck**: today's scan list, limited to the deck. Title is the deck name (tap to rename);
   menu: Rename, Delete, "Scan into this deck" (sets the scanner's target, opens the scanner).
   Header: count and combined price.
3. **Scan detail** (exists): adds a "Deck" row with a picker (another deck, Unsorted, or a new
   deck). Change printing, finish and delete stay. "Change printing" opens the same edition
   sheet as the toolbar (below), so both edit the printing one way.
4. **Scanner**: a chip at the top, "Into: <deck> ▾". It opens a menu of decks, Unsorted and
   "New deck…".

Deleting a deck: a confirmation dialog ("Delete <deck> and its N cards?"), then the deck,
its scans and their photos are deleted (user).

**Scan vs original** (user: tapping the toolbar image): the scanned photo and Scryfall's image
in one frame with a draggable vertical divider: left of it the scan, right of it the original
(before/after slider). Both are shown at the card's aspect, so the scan has to be the card
itself, not the whole camera frame:
- the card crop is made when the comparison first opens (`vision/CardCrops`):
  `VisualMatcher.cardImage` finds the card in the stored photo (restricted to the matched
  card's printings, so it finds the right card even with another in view) and straightens it
  at 672x936 (`CardDetector.warpTo`, turned upright if it matched upside down); saved next to
  the photo (`<photo>-card.jpg`), so later opens are instant;
- no card found: the whole photo, centred and cropped to the card's aspect (not searched
  again in the same session);
- Scryfall image: `large` (672x936), the crop's size.
The detail screen's two images open the same view.

## Scan toolbar

Shown after each add or upgrade, for that scan; replaced by the next one; follows the scan in
the DB, so every edit (from here or the detail screen) shows at once.

```
┌───────────────────────────────────────────────────────────────┐
│ [img]  Elrond, Lord of Rivendell                         [🗑] │
│ [img]  [⟐ LTR #307]   [ Foil ]   €0.28                        │
└───────────────────────────────────────────────────────────────┘
```

| Element | Tap |
|---|---|
| Card image (Scryfall's) | Scan vs original slider (below the table) |
| Name | Nothing |
| Set icon + "LTR #307" | Edition sheet |
| Finish chip ("Non-foil" / "Foil" / "Etched") | Next finish the printing comes in (`ScanRepository.stepFinish`, worked out from the stored one in the ordered pick queue, so quick taps add up); disabled when it has one |
| Price | Owned finish's EUR (USD if no EUR); not clickable |
| Trash | Deletes the scan, with a "Deleted · Undo" offer (8 s, kept by the view model; only the newest delete) instead of a confirm dialog. The row goes at once, the photo when the offer runs out (Undo puts the row back); files a killed app left behind are swept at launch |

**Edition sheet** (bottom sheet, two levels, from `scryfall.printings(oracleId)`, grouped by
set):
- Level 1: the printings of the current edition (thumbnail, number, frame/promo note), the
  current one marked; at the bottom "Other edition…". With only one printing in the edition
  it opens on level 2.
- Level 2: the editions the card was printed in (set icon, name, year, how many printings),
  newest first (user), the current one marked. Picking an edition with one printing applies it;
  with several, shows that edition's level 1.
- Picking applies `changePrinting` (Method.MANUAL, language kept as the detail screen does
  now). The new printing brings its own prices, finishes and color identity; the finish
  re-derives (a hand-picked finish the new printing lacks gives way).

The printings loader and `inLanguage` move out of `ScanDetailScreen` into a shared
`ui/printing/` package used by the sheet in both places.

**Scanning while editing**: opening the edition sheet pauses analysis and closing it resumes
(unless the user had paused). Otherwise a new add would replace the toolbar mid-edit.

**Delete and the card still in view**: the voter has accepted the card, so it won't be added
again until it leaves the camera. To rescan a false match, lift the card and put it back
(as now).

**Price updates**: a printing change stores the new printing's prices, and a finish change
switches which price is owned. Both reach the toolbar, list and deck totals through the
observed DB. Refreshing old prices: see Price age and refresh.

## Phases

Each phase is its own commit after `/review`, unit tests and a device check (the app closed
after every run).

1. **Data** (done): DB v3 + migration, deck DAO and repository operations, color identity
   (+ backfill), `pricesAt` and the price refresh (collection endpoint), schema export. JVM
   tests: deck colors (union, WUBRG order, colorless), deck price with unpriced count, price
   age labels.
2. **Decks and Deck screens** (done), navigation, Deck row on the detail screen, deck delete dialog,
   price ages everywhere, refresh buttons (deck screen, card detail).
3. **Scanner target deck** (done): chip, menu, new deck, persisted target; adds go to it.
4. **Toolbar** (done): layout, finish chip, trash + undo, set icons (coil-svg, one `/sets`
   request), the scan vs original slider (also from the detail screen).
5. **Edition sheet** (done): shared printings loader, two levels, pause while open; the detail
   screen's "Change printing" switches to it.
6. Docs: STATUS, CLAUDE.md (architecture: decks, toolbar, sheet).

Device checks: the phone's v2 DB migrates with its scans; create a deck, scan three cards into
it, toggle foil from the toolbar, change printing within the edition and to another edition,
delete from the toolbar and undo, deck list shows colors and the combined price.

## Answers (user, 2026-10-15)

1. Deck colors: color identity, lands included.
2. Deleting a deck: confirm, then delete it with all its cards.
3. Toolbar image tap: the scan vs original slider.
4. One row per physical card. Later, a setting "collapse cards in deck" (not now).
5. Editions newest first.

## Changes after use (user, 2026-10-16)

- The app opens on the decks list. The scanner has a back arrow (to the decks list, however it
  was reached) and its bottom-right button opens the deck it scans into, badged with that
  deck's count. The decks list's top bar has a camera (scan into the current target).
- Unsorted is always listed, tinted, with an inbox icon and a camera button (scan into it) where
  a deck has its menu.
- A deck's cards sort by Added / Name / Price (`DeckSort`, one order for every deck, kept in
  prefs); tapping the current key flips its direction; cards without a EUR price go last.
- A card swiped away in a deck is deleted with an Undo snackbar; its photo goes when the offer
  ends unused (a newer delete or leaving the screen ends it).
- "Your scan" on the detail screen and in the deck rows is the card cut out and straightened
  (`CardCrops`; rows make it only while shown).

## Not in scope

Decklist import/export, format legality, wanted quantities, price history, automatic price
refresh, moving many cards at once (multi-select), settings (first one planned: "collapse cards
in deck").
