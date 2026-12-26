# Motif

![Motif's musical M on a tangerine sleeve with a vinyl record sliding out to the right](docs/assets/banner.svg)

[![Release v0.1.1](https://img.shields.io/badge/release-v0.1.1-FF702D?labelColor=191A17)](https://github.com/iamsigmabooiiii67/motif-android/releases/tag/v0.1.1)
[![Build Android on main](https://github.com/iamsigmabooiiii67/motif-android/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/iamsigmabooiiii67/motif-android/actions/workflows/build.yml)

**[Download the Motif player for Android (signed APK, v0.1.1)](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/Motif-0.1.1.apk)**

[Optional Motif Porter APK](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/Motif-Porter-0.1.1.apk) · [SHA256SUMS](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/SHA256SUMS) · [Release notes](https://github.com/iamsigmabooiiii67/motif-android/releases/tag/v0.1.1)

Motif is a music player for Android. Listen to your files offline or stream public YouTube tracks and playlists without an account.

## Install

Both apps require Android 8.0 or newer. The player needs a 64-bit ARM (`arm64-v8a`) or 64-bit x86 (`x86_64`) device. The optional [Motif Porter](porter/README.md) app opens playlist links in Motif and exports Spotify playlists as JSON.

Open the signed APK and allow installs from your browser or file manager if prompted. Updates require a compatible signing certificate. Uninstalling erases the app's private data, so [back up your library](docs/usage.md#backup-and-privacy) first.

## Quick start

You'll see **Welcome to Motif** once. **Device music** and **Notifications** (Android 13+) are optional. Tap **Continue** to open Home.

- **Search** uses **YouTube** by default. Type a title or artist and tap a result to play. To keep your query on the device, choose **Library only** before typing.
- Share a public YouTube or YouTube Music playlist to Motif, or paste its link in **Home > Import**. Tap **Save playlist**, then **Play all**.
- For music on your device, use **Home > Choose files** or **Add folder**, then tap a song in **Library > Songs**.
- For OLED screens, try **Settings > Appearance > Pure black**.

[User guide](docs/usage.md) · [Playback controls](docs/usage.md#library-and-playback) · [Lyrics](docs/usage.md#lyrics) · [Playlist imports](docs/usage.md#import-playlists) · [Downloads](docs/usage.md#downloads)

## Limitations and privacy

YouTube playback needs an internet connection, even for saved playlists. Motif accepts [public playlists](docs/usage.md#play-a-public-playlist) of up to 500 entries. Private or sign-in-only videos, live streams, DRM and personalized mixes aren't supported. Spotify and SoundCloud imports match songs to files on your device.

Motif has no ads or usage tracking. With **YouTube** selected, Motif sends your search text to YouTube after a short pause in typing. Downloads and optional online lyrics contact their providers. Imported artwork can load from external hosts.

## Build with GitHub Actions

All Android builds and Gradle work run only in GitHub Actions. [Build Android](.github/workflows/build.yml) runs on pushes to `main` or manual dispatch. Before reporting success or using `unsigned-<sha>`, [verify the run](docs/building.md#verify-the-run): `headSha` must exactly match the full intended commit SHA and `conclusion` must be `success`.

[Build and device QA](docs/building.md) · [Signing](docs/signing.md) · [Benchmarks](benchmark/README.md) · [Contributing](CONTRIBUTING.md) · [AGENTS.md](AGENTS.md)
