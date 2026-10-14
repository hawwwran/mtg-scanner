# MTG Scanner

Android app that recognises Magic: The Gathering cards from the camera and shows what Scryfall
matched, with Cardmarket (EUR) and TCGplayer (USD) prices.

Status: proof of concept. It scans, keeps a list of scanned cards, and shows your photo next to
Scryfall's image so a match can be checked by eye. Collection features (decks, export) come
after recognition is proven on real cards.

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
5. Scryfall resolves set/number (or name) to the card, its image and daily prices.

Continuous mode adds a card after two agreeing frames (three for title-only reads), and won't
add it again until no card text has been seen for 1.2 s. Two copies of the same card stacked
directly on top of each other therefore count once; lift the first one out of view. If a
title-only add is followed by a close-up of the collector line, the first add is upgraded to
the exact printing instead of adding the card twice.

## Build and run

The Gradle daemon is pinned to JDK 21 in `gradle.properties`.

```
./gradlew :app:testDebugUnitTest          # JVM tests: parser, name matcher, voter
./gradlew :app:installDebug               # installs com.hawwwran.mtgscanner.debug
./gradlew :app:connectedDebugAndroidTest  # real OCR + Scryfall on testdata photos (device + network)
```

The device test reads photos from `testdata/photos/` (gitignored, too large for the repo) and
the expected cards from `testdata/expected.tsv`. Pull new photos from the phone into
`testdata/photos/` and add a row per photo. The `expect` column states what text recognition
can promise for that photo: `exact` printing, the right `card` (printing best effort), or
`none` (no readable title or collector line; a wrong card still fails the test).

## Data sources

- [Scryfall API](https://scryfall.com/docs/api): card data, images, daily prices. Requests carry
  a `MtgScanner/...` User-Agent and are throttled to one per 100 ms, as Scryfall asks.
- Set codes and card names are cached in the app's files dir and refreshed every 3 days.

## Tools

`tools/visual/` holds a desktop experiment that tests purely visual matching (image hashes,
CNN embeddings, ORB) of the test photos against Scryfall images. See its README.
