# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is

Single-module Android app (Kotlin, Jetpack Compose, CameraX, ML Kit text recognition, Room,
OkHttp, Coil 3) that scans Magic: The Gathering cards. Package `com.hawwwran.mtgscanner`
(debug installs as `.debug`). minSdk 31, targetSdk 35, compileSdk 36. arm64-only APK
(`abiFilters`), since ML Kit's native libs for every ABI triple the size.

Personal project. The user wants recognition proven on real cards before any collection
features (decks etc.); don't add those unprompted.

## Build, test, run

Gradle daemon runs on JDK 21 (`gradle.properties`); the machine default JDK 25 is unsupported.

- `./gradlew :app:testDebugUnitTest`: pure-JVM tests for the recognition logic (parser, name
  matcher, voter, repeat guard, printing chooser).
- `./gradlew :app:connectedDebugAndroidTest`: `PhotoRecognitionTest` runs real ML Kit OCR and
  Scryfall lookups over `testdata/photos/*.jpg` (gitignored) against `testdata/expected.tsv`,
  at full size and scaled to a 1440 px camera frame. AGP uninstalls the app afterwards, so read
  results from logcat: `adb logcat -d -s PhotoRecognitionTest:I`.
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
- ML Kit OCR has stalled for 20+ s a few times in ~150 calls on the test phone (not
  reproducible on demand). The scan screen shows ms/frame so a stall is visible live.

## Conventions

- Commits: identity `hawwwran` on `master`, no AI/co-author trailer.
- `testdata/photos/` and `tools/.venv`, `tools/visual/cache`, `tools/visual/out` are gitignored.
