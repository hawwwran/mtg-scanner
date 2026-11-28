# MTG Scanner

Android app that recognises Magic: The Gathering cards from the camera and keeps a collection:
decks and binders, Cardmarket (EUR) and TCGplayer (USD) prices in the currency you pick, and
how those prices and your decks' value changed over time.

- **Scanning:** point the camera at cards one after another (a scanning box helps); each card is
  added once, with the exact printing read off its bottom line, or picked by title, small print
  and picture when that line isn't there. Foil, language and the number of copies in a binder
  pocket can be set per card.
- **Decks and binders:** commander, main, sideboard and maybe parts; legality checks for
  Standard, Pioneer, Modern, Legacy, Vintage, Pauper, Premodern, Commander and its variants;
  decklists for Arena and Moxfield; Forge `.dck` import.
- **Prices:** every price the app gets is kept. A card shows its price history, a deck or binder
  its value over time (its ⋮ menu), the decks list the whole collection's (the chart icon).
- **Backups:** a full backup (Settings) is a ZIP of everything, photos and price history
  included; it imports on another phone, or into a fresh install.

## Installing

Download the newest `mtg-scanner-X.Y.Z.apk` from
[Releases](https://github.com/hawwwran/mtg-scanner/releases/latest) on the phone and open it;
Android asks to allow installing from the browser first. Android 12 or newer, arm64.

The app then looks for new releases by itself and shows a yellow bar on its first screen when
one is out: Install downloads it, checks it against the release's checksum and hands it to
Android's installer, which asks first (once: to allow MTG Scanner to install apps).

Each release is also in the F-Droid repo of the [hwnhub](https://hawwwran.github.io/hwnhub/)
channel: add that repo to an F-Droid client once, and the client lists the app and updates it.
It is the same APK, signed with the same key, so either way of updating works on the same
install.

## How recognition works

1. ML Kit text recognition (on-device, bundled Latin model) reads every text line in the frame.
2. The collector line printed bottom-left on cards since 2014 (`R 0311` / `WHO • EN`) gives set
   + collector number + language, which is the exact printing. This works on a close-up of just
   the bottom of the card too.
3. The title is matched against all ~35k English card names (exact, then bounded fuzzy match).
   Used when the collector line is missing (older cards) or unreadable.
4. Old frames have no collector line, so for a title-only read the printing is picked from
   Scryfall's printings of that title by the small print: the "Illus." artist credit (reprints
   often have new art) and the copyright year. Continuous mode pools these across frames.
5. Image matching, for what text can't settle: the app carries a database of two image hashes
   per paper printing (~113k card faces, built by `tools/carddb/`). For a title-only read it
   picks the printing whose picture matches; for a card with no readable text it can
   identify the card from the picture alone. It can't tell apart printings that Scryfall
   shows with the same scan (surge foils and their regular printings).
6. Scryfall resolves set/number (or name) to the card, its image and daily prices.

## Building

The Gradle daemon is pinned to JDK 21 in `gradle.properties`.

```
./gradlew :app:testDebugUnitTest          # JVM tests: recognition logic, deck rules, price history
./gradlew :app:installDebug               # installs com.hawwwran.mtgscanner.debug ("MTG Scanner dev")
./gradlew :app:connectedDebugAndroidTest  # real OCR + Scryfall on testdata photos (device + network)
```

A debug build is an app of its own (`com.hawwwran.mtgscanner.debug`), signed with the computer's
debug key, next to the released one; it doesn't look for updates. Releases are built and signed
on the maintainer's computer by `.project-manager/release` (`docs/signing.md`).

The device test reads photos from `testdata/photos/` (gitignored, too large for the repo) and
the expected cards from `testdata/expected.tsv`. The `expect` column states what text
recognition can promise for that photo: `exact` printing, the right `card` (printing best
effort), or `none` (no readable title or collector line; a wrong card still fails the test).

## Data sources

- [Scryfall API](https://scryfall.com/docs/api): card data, images, daily prices, legalities.
  Requests carry a `MtgScanner/...` User-Agent and keep to Scryfall's rate limits.
- [TCGCSV](https://tcgcsv.com): TCGplayer's prices of foils it sells as products of their own
  (surge, ripple, rainbow), which Scryfall doesn't price.
- [Frankfurter](https://frankfurter.dev): the European Central Bank's exchange rates, to show a
  price in GBP or CZK, and in EUR or USD when only the other market has one.

## Image database

`tools/carddb/build_db.py` downloads every paper printing's image from Scryfall (~8 GB, cached,
first run about 1.5 h; updates only fetch new images) and writes the hash database. The app
bundles `tools/carddb/out/app-assets/` (gitignored), so build the database before building the
app, or image matching stays off. See `tools/carddb/README.md`.

## Tools

- `tools/carddb/`: the image database builder and the Python reference implementation of the
  app's card detection and hashing.
- `tools/visual/`: the desktop experiment that chose the hashing method (image hashes vs CNN
  embeddings vs ORB). See its README.
- `tools/device/`: helpers for running the device tests and driving the app over adb.

Magic: The Gathering is a trademark of Wizards of the Coast. Card data and images come from
Scryfall; this app is not affiliated with either.
