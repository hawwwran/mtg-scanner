# Price history

The user, 2026-11-28 (asked to build it while away): each time the app gets a card's price,
record it and keep the history. The card's screen shows a chart of the prices the app knows; a
deck or binder has the same chart of its value, from its menu; the whole collection has one with
a line for all binders, all decks and their sum.

Status (2026-11-28): built, unit-tested, checked on the phone (see STATUS.md).

## What is kept

Prices belong to a printing (`scans.scryfallId`): every scan of it shows the same, and a refresh
updates them all. So the history is kept by printing, not by scan, in `price_history` (DB v13):

    price_history(scryfallId, day, at, eur, eurFoil, usd, usdFoil, usdEtched)  PK (scryfallId, day)

- The columns are the scans' price columns as Scryfall gave them; `at` is the retrieval
  (`ScryfallCard.fetchedAt`, so a cached copy keeps its original time).
- One row per printing and local day: Scryfall changes prices once a day, so a second retrieval
  the same day would only add a copy (a year of daily refreshes of 3000 printings is a million
  rows as it is). The day's newest retrieval is its row, whole (`PricePoint.merged`: a price it
  lacks is one the market dropped); the same retrieval recorded again (a restored or imported
  card's prices) only fills what the row lacks, and an older one (a cached copy arriving late)
  changes nothing. A time a clock got wrong isn't kept: before October 2026 (`HISTORY_BEGINS`,
  one that said 1970) or after now (one that was ahead, whose point would outrank the day's real
  ones). The
  local date, not UTC's, since the charts read each local day's end: a refresh at 00:30 mustn't
  replace the price the day before ended with. (The first build on the phone keyed by UTC day;
  none of its 2916 rows fell between local and UTC midnight, so every key is the local date.)
- The history grows with every refresh (a deck's refresh adds a row per printing in it and day:
  the user's 2842 printings refreshed weekly are 150 000 rows a year). So charts and backups
  hold it compactly (`PrintingHistory`, `BackupPrices`: arrays per printing, about 50 bytes a
  row, not an object each), read it a page of 4000 rows at a time by key (a cursor re-running
  its query while a refresh writes would skip rows otherwise); a full backup builds it whole,
  compactly, writes it streamed, and reads it back a printing at a time, as an entry of its own.
  An import adds the file's history after its cards are in, before it tells the result, best
  effort: a history that can't be written (a full disk) mustn't cost the cards. Past a few
  hundred thousand rows the charts' reads would want summing in SQL.
- A retrieval without any price (a printing Scryfall doesn't price) is not kept.
- Deleting a card or a deck leaves its printing's history: it is knowledge, not collection.

Recorded wherever `ScanRepository` stores Scryfall's prices: adds (scanner, by name, Forge
import), upgrades, printing and language changes, refreshes (with the TCGplayer foil price when
there is one; when it can't be read the scans keep their older one, and the point records that
one, as the scans show it; an add does the same in the background: the printing's older copies
take the newest prices, a TCGplayer foil price read now goes onto every copy, then one point with
it; known
limit: for a copy the client cached on an earlier day, today's TCGplayer foil price is filed
under that day, with the rest of its retrieval), and a card restored
from Recently deleted (one deleted before the history began had none; a card's stored prices,
restored or imported, only add a day the history lacks: a foil price filled in on an old card
later mustn't be dated back; such a copy keeps the prices it was stored with until its
printing's next refresh or add, as before). Best effort: a failure loses the points, never the scan's prices.

The migration starts the history with what the scans hold: each scan's prices at its
`pricesAt` (scans of one printing added on different days kept different ones), the newest of a
day per printing. On the phone: 2915 points for all 2842 priced printings, from 2026-10-16 on.

Backups: a full backup carries the history as an entry of its own, `prices.json` (`BackupPrices`
by printing; a backup whose history can't be read goes without it and says so; an entry that
can't be read on import ends the history there, never the cards); the JSON is deflated (the
photos stay stored). Files from this version's first builds held it inside `backup.json`: read
without it. Any import adds the file's history and its scans' prices to the history here, also
when replacing everything (prices are knowledge). A deck's
backup doesn't carry it: deleting a deck leaves the history, so re-importing it finds it.

## Charts

All in the chosen currency through `Pricing` (the owned finish, the other market converted when
one lacks a price), converted at today's rates: the app keeps no history of exchange rates.

- **Card** (at the bottom of its screen, above the OCR text, under the controls it would
  otherwise push down as it loads): its printing's retrievals in the scan's finish,
  one copy; a dot on each known price (the line between two is no price the app had), low and
  high under it.
- **Deck / binder / Unsorted** (⋮ "Value history": a deck's or binder's in the decks list and on
  its screen, Unsorted's on its screen): the
  value of the cards in it now, each from the day it was added (`createdAt`), at the price known
  then: the latest by then, else the first known after it (it stands in for the days before the
  app knew one, which the migration's start needs: a refresh overwrote the price a card was
  added with). Read at the end of each local day; the last point, now, takes each card's own
  row's price, so the line ends on the deck's total (copies of one printing added on different
  days can hold different prices until a refresh). Cards left out of the total by hand are left
  out, as in the deck's own total, and the chart starts at the first card counted, but not
  before the first price known of them (a card added while the clock said 1970 would stretch it
  over decades). So the line rises with cards added and
  moves with prices; a card moved in from elsewhere counts from when it was added anywhere.
- **Collection** (the chart icon on the decks list): Decks, Binders, Unsorted (only when it has
  cards: otherwise the sum would not be the lines' sum) and All. Decks and binders out of the
  total are left out, as the decks list's sums leave them.

The deck and collection screens list the days a value changed under the chart (the table view
the chart's values are also readable in), each with its change and, for the collection, the
lines' values.

Considered and not done: snapshots of each deck's total over time (would record the deck as it
was, moves included, but only from now on, and only when the app runs); a range picker (the
history is six weeks old).
