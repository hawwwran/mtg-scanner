# Legality

The user, 2026-10-19: a deck can have a format (Commander, Legacy, ...) or none. The deck is
validated against it and shows the result; refreshing prices refreshes legality too. The format
picker shows the deck's validity in every format listed, and an invalid format can still be
picked. Cards that break the picked format are marked in the deck's list.

Their answers to the first draft's questions, same day (and the overlay, under Freshness):

- Start with the eight formats below; the others later, asked first (see Later formats).
- The decks list shows each deck's format and its result as last checked, not live.
- They use the Maybe part for candidates, so the sideboard follows the format's rules or is a
  problem (Commander: any card there is one).
- A "Problems only" filter in the deck, offered when the deck has problems.
- Legality should come from the card database bundled with the app, validated whenever a deck
  is opened.

Status (2026-10-19): steps 1-6 done (built, 246 unit tests, checked on the phone; see STATUS.md);
five later formats added the same day, Old School left out.

## Size

Medium: about what binders and copies took together. A card table added to the bundled card
database (build script), a small schema change on the phone's DB (decks and one new table; the
scans aren't touched), a rules engine (pure, JVM-tested), and UI on the deck screen, its rows, a
picker and the decks list. The constructed formats are simple; Commander is most of the work.

## Card data: the bundled card database

`tools/carddb/build_db.py` already reads Scryfall's `default_cards` bulk file, which has every
card's legality, type line and oracle text, but keeps only what image matching needs
(id, name, set, number, language, hashes). It gets a second table, one row per card name (the
English name scans store; Scryfall's names are unique per card, which the script checks). Tokens,
emblems and art cards are left out: no deck format allows them, and a token can share a real
card's name:

    cards(name TEXT PRIMARY KEY, legalities TEXT, type_line TEXT, oracle_text TEXT)

- `legalities`: one letter per format (`l` legal, `n` not legal, `b` banned, `r` restricted) in
  an order the `meta` table lists, every format Scryfall has, so a format added later needs no
  rebuild. About 20 bytes a card.
- `type_line`, `oracle_text` (a double-faced card's faces joined): copied as they are.
  Scryfall's `keywords` list isn't kept: it calls every partner variant "Partner" and spells
  "Choose a background" in lowercase, so the rules text is the source.

The script copies, it doesn't interpret. The app reads the facts the rules need from these
fields in one place (`CardRules`, Kotlin, unit-tested), the same way for the bundle and for
Scryfall's answers (Freshness below):

- basic land: "Basic" in the type line (no copy limit);
- deck limit: "A deck can have any number of cards named ..." (Relentless Rats, Persistent
  Petitioners, ...), "up to seven" (Seven Dwarves), "up to nine" (Nazgûl);
- can be a commander: a legendary creature, or "can be your commander" in the text; a Background;
- pairing, from the rules text's line (the 2026-10-19 cards): Partner; Partner with <name>;
  Partner—<group> (Friends forever, Character select, Survivors, Father & son: only within the
  group); Choose a Background with a Background; Doctor's companion with the Doctor (a legendary
  creature that is a Time Lord Doctor and nothing else).
- deck limit also covers "A deck can have only one card named ..." (Once More with Feeling).

Color identity is the scan's own (stored and backfilled already). 34,257 cards (2026-10-19); the
rules text is most of the size: the card database grew from 15.9 to 24.4 MB (15.6 MB compressed
in the APK). One row per card is enough: Scryfall gives legality per card, the same for every
paper printing.

The app reads it next to `VisualDatabase` (same file; a lookup by names, one query per deck). An
installed database from before the table exists has no rules: every card is "not checked",
never invalid, until the next build installs the new one.

### Freshness

The bundled data is as new as the last `build_db.py` run: the script downloads the bulk file,
writes `tools/carddb/out/app-assets/carddb/`, the next Gradle build bundles it, and the app
installs it at launch when its `built_at` is newer (`VisualDatabase.initialize`). The database
installed now is from 2026-10-14. (`CardDbUpdater` could also fetch new builds from the server
once `CARDDB_URL` is set; it is still empty.)

Bans, unbans, Standard rotation and new sets all come after a snapshot, so the refresh matters
(the user's "it would do both"): the deck screen's refresh already downloads each card from
Scryfall (`/cards/collection`), and the answer has the same fields as the bundle. They go into a
table in the app's own DB, `card_rules`: the same columns as the bundle's `cards`, plus
`fetchedAt`. A card is written there on every refresh and when it is added (scanned, picked,
added by name: its card object comes from Scryfall then), which also gives rules to cards
printed after the bundled build.

Such cards do get in: only picture matching needs the bundle. The scanner reads the title
against Scryfall's name list (`CardCatalog`, refreshed every 3 days) and looks set and number up
on Scryfall, and add by name searches the same list. A card imported from a file isn't fetched,
so one the bundle doesn't know is "not checked" until the deck's next refresh. A reprint of a
known card in a new set needs nothing: the rules go by name.

Refreshed data wins over the built-in database (the user, 2026-10-19, after the caveat was
explained: "updated data being more correct than built-in db"). A card's row is taken whole from
the newer source, by `fetchedAt` against the bundle's `built_at`: a refresh is newer than the
build the phone has, so it wins; only a build made after that refresh (a newer snapshot of the
same source) takes over again.

The refresh button becomes "Refresh prices and legality"; the deck shows "legality as of
<date>", the older of the bundle's date and the deck's oldest refresh. Decks not refreshed
keep the bundle's legality until they are, or a newer build is installed.

## When it validates

Whenever the deck screen shows a deck: on opening, and again on every change while it is open
(a card added, moved, its copies changed, a refresh). It reads the rules of the deck's card names
in one query, off the main thread, and validates in memory: for 100 cards that is milliseconds
(measured when built; shown as "checking..." if it ever takes over a second). The picker
validates against every format at once from the same data.

The decks list doesn't validate: it shows what the deck screen last found
(`decks.formatProblems`, `decks.formatCheckedAt`, written when the result changes). Cards added
from the scanner without opening the deck leave it as it was until the deck is opened.

## Formats

The deck's format is `decks.format` (nullable, a Scryfall format key; null = none). A binder has
none: the picker isn't offered, and a deck moved to Binders keeps the column but doesn't show it
(it comes back if moved back).

First: Standard, Pioneer, Modern, Legacy, Vintage, Pauper, Premodern, Commander; then (Later
formats) Duel Commander, PreDH, Pauper Commander, Standard Brawl, Oathbreaker.

Online-only formats (Historic, Timeless, Alchemy, Explorer) are left out, as the app leaves
online-only cards out.

## Rules

`DeckValidator` (pure, in `data/`): the deck's cards (name, part, copies, color identity, and the
card's rules) and a format give the deck's problems and each scan's.

Maybe never counts. A Maybe card still gets its card marks (Banned, Not legal), so a candidate's
legality is visible, but they don't make the deck invalid.

Constructed (Standard, Pioneer, Modern, Legacy, Vintage, Pauper, Premodern):

- Main at least 60; Sideboard at most 15.
- At most 4 of a name across Main and Sideboard; a restricted card at most 1 (Vintage); basic
  lands and "any number" cards unlimited; "up to seven / nine" as printed.
- No card `banned` or `not_legal`.
- A card in the Commander part counts as Main.

Commander:

- 1 commander, or 2 that may pair: both have Partner; "Partner with" naming each other; both
  Friends forever; Choose a Background with a Background; Doctor's companion with a Time Lord
  Doctor; newer partner kinds as their rules text says (checked against the cards when built).
  Each commander one that can be (see Card data; a Background only as the second).
- Commanders plus Main exactly 100.
- Singleton: 1 of each name, but basic lands and the cards with their own deck limit.
- Every card's color identity within the commanders' combined one. An unknown identity is
  unknown, not a problem.
- No card `banned` or `not_legal` in Commander.
- Sideboard: Commander has none. Each card there is marked ("Sideboard in Commander"), counted
  once (not also as a deck problem); Maybe is the place for candidates.

Companions, the Commander brackets and "game changers" are out of scope.

## Screens

- Deck screen, under the title: a format chip, "Format: none" or "Commander ✓" / "Commander ✗ 3
  problems". Tapping it opens the picker.
- Picker (bottom sheet): "None", then every format with this deck's result next to it (✓; ✗ with
  its first problem: "59 cards", "2 banned"; "?" while some cards have no rules). Any can be
  picked, an invalid one too. The deck's problems listed under the current format ("Main has 59
  cards, needs 60") with how many cards are marked.
- Rows: a card breaking the format gets a red line under its set line: "Banned", "Not legal in
  Commander", "5 copies, at most 4", "Outside the commander's colors", "Can't be a commander",
  "Sideboard in Commander". Every copy of an over-limit name is marked: there is no telling which
  one is the extra.
- Problems only: a chip with a warning icon and the count ("⚠ 3") in the sort bar, next to the
  search, while the deck has marked cards. It narrows the list to them; together with the search
  both apply. Compact, since the bar also holds the three sort chips and the search toggle.
- Card screen: the same mark, and the card's legality in the deck's format.
- Decks list: a deck with a format shows it on its row with the last result ("Commander ✓",
  "Modern ✗ 2"); nothing for a deck without one.

## Data and backups

- Card database: the `cards` table (build script), read-only, no migration.
- App DB v11: `decks.format`, `decks.formatProblems`, `decks.formatCheckedAt` (all null), the
  `card_rules` table. No change to `scans`: the phone's 1500 scans aren't touched. Rehearsed
  on a copy of the phone's DB first, backup before migrating.
- `BackupDeck.format` (the check is redone on opening). `card_rules` isn't backed up: a refresh
  fills it again.

## Order of work

1. Build script: the `cards` table, a rebuild (the image cache makes it a rerun, not a full
   download of the images), check the size. Done 2026-10-19: names shared by two cards (Un-set
   variants, planes, Jumpstart's theme cards "Inferno", "Blink") keep the card legal in the most
   formats, theme cards (`front_card`) are left out.
2. `CardRules` and `DeckValidator` with unit tests: the facts from real cards' text, constructed
   limits, restricted, basics and own deck limits, commander count and pairs, color identity,
   sideboard in Commander, missing rules.
3. App DB v11 and migration (rehearsed), `CardRules` lookup with the overlay, refresh and add
   writing the overlay, `BackupDeck.format`.
4. Deck screen: chip, picker with every format's result, problems, row marks, Problems only;
   card screen; decks list's remembered result.
5. On the phone: back up, install, migrate; the user's Commander deck (Dr. Who) and a 60-card
   deck against a few formats; timing of the check on the biggest deck.
6. Ask the user about the later formats.

## Later formats

Asked when the first eight worked; the user, 2026-10-19: "add all, except the old school", and
for Pauper Commander "no MTGO prints". Added the same day, each an entry in `Format` (with its
`Style` and size) and its rules in `DeckValidator`, all on Scryfall's data:

- Duel Commander (`duel`): Commander's rules. Its cards banned only as a commander are in
  Scryfall's data as `restricted` (28 legends on 2026-10-19: Derevi, Arahbo, Dihada, ...): fine
  in the 99, "Banned as a commander" in the Commander part.
- PreDH (`predh`): Commander with the Premodern card pool; Commander's rules as they are.
- Pauper Commander (`paupercommander`): 100 cards; the commander any creature printed at
  uncommon (legendary or not; a Background too, next to one that chooses it), the 99 printed at
  common. Paper printings only (the user): Scryfall's own legality there counts MTGO's commons
  (Chainer's Edict), so the card table has `common` / `uncommon` flags from the bulk file's paper
  printings, and the 99 need both Scryfall's legal and a paper common. A newer row from a refresh
  keeps the bundle's flags; a card the bundle lacks goes by the scanned printing's rarity.
- Standard Brawl (`standardbrawl`): 60 cards with the commander, singleton, color identity; the
  commander may be a legendary planeswalker. Scryfall's `brawl` is Arena's Historic Brawl: left
  out with the other Arena formats. Not handled: a colorless commander's deck may hold basic
  lands of one type.
- Oathbreaker (`oathbreaker`): 60 cards; the Commander part holds a planeswalker (two that pair)
  and one instant or sorcery per planeswalker (its signature spell), in the planeswalkers'
  colors. One ban list, in Scryfall's data (211 banned).

Not added:

- Old School (`oldschool`): 60 cards, 4 copies, the restricted list, and the one format whose
  legality goes by printing (only the 1993-94 printings; a Forest from Bloomburrow isn't). The
  bulk file has it per printing and a refresh returns the scan's own printing's, but a non-English
  card's scan keeps the English printing's id, and in Old School the printing decides.
