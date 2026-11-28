# The release signing key

Android replaces an installed app only by an APK signed with the same key. Every release of
MTG Scanner is signed with one key, and the app updates itself only to builds signed with it
(`update/Updater.kt` hands the APK to Android's installer, which checks). Losing the key means
no installed app can be updated again: each phone would have to move its collection out with a
full backup, uninstall, and install a build signed with a new key.

Debug builds (`com.hawwwran.mtgscanner.debug`, "MTG Scanner dev") are another app, signed with
the computer's own debug key; they don't look for updates.

## Identity

| Field | Value |
|---|---|
| Keystore | `keystore.jks`, PKCS12 |
| Alias | `mtg-scanner` |
| Owner | `CN=MTG Scanner, O=hawwwran` |
| Algorithm | RSA 4096, SHA384withRSA |
| Created | 2026-11-28 |
| Valid until | 2054-04-15 |
| Certificate SHA-256 | `BE:3B:7F:2A:3B:EC:9D:4A:21:A0:C3:9F:96:57:8B:47:CC:D5:9F:E4:B2:5C:05:9D:61:B4:D7:F0:38:0D:30:B5` |
| File SHA-256 | `68c5648d036e08801aedbe396dbed4356f00fc7d9b875a159683d328b37e67cf` |

A PKCS12 keystore has one password for the store and the key, so `MTG_KEYSTORE_PASSWORD` and
`MTG_KEY_PASSWORD` hold the same value.

## Where it lives

| What | Where |
|---|---|
| `keystore.jks` | The root of this checkout. Git ignores it (`*.jks`). |
| The password | `~/.gradle/gradle.properties` (mode 600): `MTG_KEYSTORE_PASSWORD`, `MTG_KEY_ALIAS`, `MTG_KEY_PASSWORD`. |
| The backup of both | KeePass. |

Neither is in the repository or on GitHub. Releases are built and signed on this computer only,
by the release script (`.project-manager/release`), which checks the certificate before anything
is pushed.

## Checking a build

```bash
apksigner=$(ls ~/Android/Sdk/build-tools/*/apksigner | sort -V | tail -n 1)
"$apksigner" verify --print-certs app/build/outputs/apk/release/app-release.apk
```

It must print the certificate SHA-256 from the table, in lower case and without colons:

```
Signer #1 certificate DN: CN=MTG Scanner, O=hawwwran
Signer #1 certificate SHA-256 digest: be3b7f2a3bec9d4a21a0c39f96578b47ccd59fe4b25c059d61b4d7f0380d30b5
```

## A new computer

1. Save `keystore.jks` from KeePass into the root of the checkout, `chmod 600` it, and compare
   `sha256sum keystore.jks` with the table.
2. Add the three `MTG_` lines to `~/.gradle/gradle.properties` and `chmod 600` that file.
3. `.project-manager/release check app` says whether the key, the JDK, the Android SDK and the
   image database are in place.

## If the key leaks or is lost

A leaked key lets its holder build an APK the phones accept as an update, but only if they can
also publish it as a release of this repository, or talk someone into installing it by hand.
Either way the answer is a new key: generate one as below, put the new certificate's SHA-256
into `CERT_SHA256` in `.project-manager/release` and into this page, release, and have every
phone move its collection to the new build with a full backup.

```bash
password=$(openssl rand -hex 24)
keytool -genkeypair -keystore keystore.jks -storetype PKCS12 -alias mtg-scanner \
    -keyalg RSA -keysize 4096 -validity 10000 \
    -dname "CN=MTG Scanner, O=hawwwran" -storepass "$password"
```
