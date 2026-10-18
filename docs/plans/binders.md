# Binders

The user, 2026-10-18: "I need to add binders support. I want my binders and decks separated."
Their picks: a binder is a plain card list, Unsorted shows in both lists, the decks list's title
switches between Decks and Binders (a dropdown), and the "All:" total sums the list shown.

## Model

A binder is a deck row of another kind: `decks.kind`, `DECK` or `BINDER` (DB v9, every existing
deck stays a deck). Everything a deck has, a binder has: cards, cover, price and its age, sort,
"Count in the total", export and import, scanning and adding by name into it, the bin.

What it lacks is parts. Its cards are always in the main part, so a binder screen, row, export
and decklist look like Unsorted's: one list, no Main / Side / Maybe / Commander. That holds at
every way in:

- the scanner and add by name: no part toggle while the target is a binder, and
  `ScanRepository.add` / `addByName` store main for a binder whatever they are given;
- moving a card into a binder (`moveToDeck`'s SQL, as for Unsorted);
- a card coming back from the bin into a binder;
- importing: a binder in the file, or cards imported into a binder.

## Deck to binder and back

A deck's menu has "Move to Binders" (a binder's "Move to Decks"): decks made before binders
existed may be binders. Deck to binder moves its sideboard, maybe and commander cards into the
main list, asked first when it has any; binder to deck keeps every card in main.

## Screens

- Decks list: the title is "Decks ▾" / "Binders ▾", a menu picks the other (remembered). The list
  is Unsorted and the decks or binders; the "All:" line, the sort bar and New deck / New binder
  follow the list shown. A new order or a switched list starts at its top.
- Deck pickers (the scanner's "Into:", the card's screen): Unsorted, the decks, then the binders
  under a "Binders" label; "New deck…" and "New binder…".
- Texts say "binder" for a binder (rename, delete, export, scan into).

## Backups

`BackupDeck.kind`, `DECK` when missing (files from before).

## Copies

The user, same day: "If I scan in binder, I want to be able to set number on scanned card. In
scanner and in card detail too. Because I scan pocket and might have more cards there."

A scan has `copies` (DB v10, 1 for every scan before; `BackupScan.copies`, 1 when missing). In
a binder the scanner's toolbar shows "×1" under the trash, opening a − N + stepper, and the card's
screen has "Copies − N +". A card with several moved into a deck keeps them, so the controls also
show for any scan with more than one. Everything that counts cards counts copies (deck and binder
rows, "All:", a deck's title and parts, the scanner's badge, decklists, export and import
messages, the bin); a row reads "3× Forest" and its price is one copy's, marked "each".
