# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is

Single-module Android app (Kotlin, Jetpack Compose, CameraX, ML Kit text recognition, OpenCV 5,
Room, OkHttp, Coil 3) that scans Magic: The Gathering cards. Package `com.hawwwran.mtgscanner`
(debug installs as `.debug`). minSdk 31, targetSdk 35, compileSdk 36. arm64-only APK
(`abiFilters`), since ML Kit's native libs for every ABI triple the size.

Personal project. The user wants recognition proven on real cards before any collection
features (decks etc.); don't add those unprompted.

## Build, test, run

Gradle daemon runs on JDK 21 (`gradle.properties`); the machine default JDK 25 is unsupported.

- `./gradlew :app:testDebugUnitTest`: pure-JVM tests for the recognition logic (parser, name
  matcher, voter, repeat guard, printing chooser).
- `./gradlew :app:connectedDebugAndroidTest`, results in logcat (`adb logcat -d -s <TestClass>:I`):
  - `PhotoRecognitionTest`: real ML Kit OCR + Scryfall over `testdata/photos/*.jpg`
    (gitignored) against `testdata/expected.tsv`, full size and scaled to a 1440 px frame.
  - `VisualMatchTest`: image matching alone on the same photos.
  - `HashParityTest`: `CardHasher.kt` vs the Python hashes in `testdata/hash_golden.tsv`.
  Image matching in tests uses the database bundled into the app (below), so build it first.
  `gradle.properties` keeps the app installed after a test run; AGP's default uninstall wiped
  the user's scans and removed the app mid-use.
- The image database is bundled: `tools/carddb/build_db.py` writes `out/app-assets/carddb/`,
  which `app/build.gradle.kts` adds as an asset dir (gitignored, ~15 MB). Without it the app
  builds and image matching is off. `VisualDatabase.initialize()` copies it out on first
  launch, or when the bundled `built_at` is newer than the installed one.
- Test runs on the vivo occasionally stall 20-60 s at random steps (one 9.5 min). The
  instrumentation process has no visible activity, so FunTouch most likely treats it as
  background and starves it of CPU; the log shows "NativeAlloc concurrent copying GC ... total
  23s". Detection timed in isolation is steady (contour 25-200 ms, GrabCut ~0.5 s).
- Test device: vivo V2145 (Android 15, FunTouch). Take screenshots to
  `/data/local/tmp/` (not `/sdcard/`, which the media scanner may index into the user's gallery):
  `adb shell screencap -p /data/local/tmp/s.png && adb pull /data/local/tmp/s.png`.
  Get tap coordinates from `uiautomator dump`, not from the scaled screenshot.

## Architecture

- `recognition/`: the pipeline. `CardRecognizer.read()` runs ML Kit and `interpret()`s the
  lines into a `FrameReading` (collector info + title match); `resolve()` turns that into a
  Scryfall card. `ScanVoter` decides when continuous scanning adds a card; `RepeatGuard` keeps
  one physical card from being added twice (or upgrades a title-only add to the exact
  printing). `PrintingChooser` picks an old-frame printing from artist credit + copyright year;
  `DetailsPool` collects that small print across frames. All of these take plain `OcrLine`s or
  model objects, so they are JVM-testable without ML Kit.
- `data/scryfall/`: `ScryfallClient` (throttled, in-memory cache) and `CardCatalog` (set codes
  + card names cached in files dir, 3-day refresh, stale cache used when offline).
- `data/`: Room `ScanEntity` + `ScanRepository`, which also stores the scan photo (JPEG, long
  side ≤ 2000 px) in files dir.
- `ui/scan`: `CardAnalyzer` (CameraX analyzer; closing the `ImageProxy` only after OCR is what
  throttles frames) and `ScanViewModel`. `ui/list`, `ui/detail`: Compose screens.
- `vision/`: image matching (`tools/carddb/README.md` has the design). `CardHasher` and
  `CardDetector` are ports of `tools/carddb/cardhash.py` / `detect_card.py` and must stay in
  step with them. `VisualIndex` holds the hash database in memory; `VisualMatcher` combines
  detection, hashing and search; `CardDbUpdater` installs new databases from
  `BuildConfig.CARDDB_URL` (empty = off). `MatScope` releases OpenCV Mats: their pixels are
  native memory the GC doesn't account for.
- `AppContainer`: hand-wired singletons, no DI framework. The shared OkHttp client sets the
  Scryfall User-Agent for API and image (Coil) requests.

## Recognition decisions worth knowing

- The collector line is the primary signal; it identifies the exact printing without the
  title. Set code and language are matched case-sensitively (OCR keeps that line in capitals;
  rules text is mixed case).
- Title matching skips lines starting with a dash: flavor attributions like "—Bill Potts" are
  often names of other cards. A title read only overrides the collector line when it sits in
  title-bar position (far above the collector line).
- Scryfall's default printing for a title is often a recent reprint with different art, so a
  title-only read uses `PrintingChooser` before falling back to that default.
- Image matching runs only where text falls short: picking the printing of a title-only read
  (`TITLE_AND_IMAGE`, before the artist/year heuristic) and identifying a card with no
  readable text (`IMAGE`). It can't split printings Scryfall shows with the same scan.
- OpenCV 5 moved `contourArea`, `convexHull`, `arcLength`, `approxPolyDP` and
  `getPerspectiveTransform` from `Imgproc` to `org.opencv.geometry.Geometry`, and
  `approxPolyDP` returns a 1xN row (check `total()`, not `rows()`).

## Conventions

- Commits: identity `hawwwran` on `master`, no AI/co-author trailer.
- `testdata/photos/` and `tools/.venv`, `tools/visual/cache`, `tools/visual/out` are gitignored.
