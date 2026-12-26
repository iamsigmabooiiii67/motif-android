# Motif

![Motif's musical M on a tangerine sleeve with a vinyl record sliding out to the right](docs/assets/banner.svg)

[![Release v0.1.1](https://img.shields.io/badge/release-v0.1.1-FF702D?labelColor=191A17)](https://github.com/iamsigmabooiiii67/motif-android/releases/tag/v0.1.1)
[![Build Android on main](https://github.com/iamsigmabooiiii67/motif-android/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/iamsigmabooiiii67/motif-android/actions/workflows/build.yml)

**[Download the Motif player for Android (signed APK, v0.1.1)](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/Motif-0.1.1.apk)**

[Optional Motif Porter APK](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/Motif-Porter-0.1.1.apk) · [SHA256SUMS](https://github.com/iamsigmabooiiii67/motif-android/releases/download/v0.1.1/SHA256SUMS) · [Release notes](https://github.com/iamsigmabooiiii67/motif-android/releases/tag/v0.1.1)

Motif is a music player for Android. Listen to your files offline or stream public YouTube tracks and playlists without an account. Motif has no ads or usage tracking.

[Install](#install) · [Search](#first-launch-and-search) · [YouTube playlists](#play-a-public-playlist) · [Local music](#play-local-music) · [Privacy](#backup-and-privacy) · [Build](#build-with-github-actions)

- [Match M3U playlists and Spotify exports](#import-playlists) to songs on your phone.
- [Crossfade local tracks](#library-and-playback) or set the sleep timer to stop after the current song.
- [Tap a synced lyric](#lyrics) to jump to that line, or time your own lyrics as you listen.

## Install

Both apps require Android 8.0 or newer. The player needs a 64-bit ARM (`arm64-v8a`) or 64-bit x86 (`x86_64`) device. The optional [Motif Porter](porter/README.md) app opens playlist links in Motif and exports Spotify playlists as JSON.

Open the signed APK and allow installs from your browser or file manager if prompted. Android can't install app bundles (`.aab`) or unsigned builds directly.

Updates require a compatible signing certificate. Uninstalling erases the app's private data, so [back up your library](#backup-and-privacy) first.

## First launch and search

On **Welcome to Motif**, you can allow **Device music** to find songs on the phone. On Android 13 or later, **Notifications** lets you follow downloads. Both permissions are optional. Tap **Continue** to open Home. Motif remembers when you've finished setup.

Open **Search**, leave **YouTube** selected and type a title or artist. The dock hides while you type and reappears when you dismiss the keyboard, with your search text still in place. Tap a result to play that song. You can do this with an empty library. Motif sends the search text to YouTube after a short pause in typing. To search your saved music without sending the query online, choose **Library only** before typing.

Search uses the bundled yt-dlp and shows up to 20 public matches. Playing a result adds its title and permanent link to the library and listening history. Browsing results doesn't import the list. Tap the heart in Now Playing to keep a favorite.

## Play a public playlist

1. In YouTube or YouTube Music, share a public playlist to Motif, or copy its link. Use a playlist URL with `list=` in it.
2. If you copied the link, open **Home > Import** and paste it into **Playlist link**. Sharing directly fills it in for you. Tap **Save playlist**. No storage permission is required.
3. Choose **Play all** or tap a song. Open the mini player to see the queue and playback controls. Find the saved list again in **Library > Playlists**.

Motif stores playlist order and video identities. It uses the bundled yt-dlp to read the public list and find a stream when Media3 plays each track. You need an internet connection for playback. It doesn't save the audio to your device or store temporary stream URLs. YouTube receives requests for playlist metadata, playback and artwork. Pasting the same list again updates it in place and replaces local edits to the list.

Use public playlists of up to 500 entries you have permission to play. Private or sign-in-only videos, DRM, live streams and personalized mixes aren't supported. If YouTube declines a request or stops providing a compatible format, a listed song may be unavailable. Spotify links don't supply an anonymous track list. For Spotify, use the file import below.

## Play local music

1. On **Home**, use **Choose files** for individual songs or **Add folder** to include subfolders. Motif remembers read access and plays files in place, even offline.
2. Optionally, tap **Scan device**. This requests audio access on Android 13+ or storage read access on older versions. The picker works without this permission. **Library > Add music** lets you add more or **Scan again** after granting access.
3. Open **Library > Songs** or **Search > Library only**, tap a track, then tap the mini player to expand it.

Motif looks for MP3, AAC, M4A, FLAC, Ogg, Opus and WAV files. Playback depends on device codec support. Folder scans skip hidden files and folders marked with `.nomedia`.

## Library and playback

- Browse **Albums**, **Artists**, **Genres** or **Folders**. **Duplicates** groups possible copies by title and artist. Under **Playlists**, tap **New playlist** or open a smart playlist such as **Favorites** or **History**.
- Use a song's three-dot menu for **Play next**, **Add to queue**, **Add to playlist** or **Edit tags and cover**. **Save** changes Motif's records. **Export tagged copy** writes a separate file with title, artist, album and optional cover.
- In **Queue**, drag a handle to reorder or swipe to remove. The expanded player has **Shuffle**, **Repeat**, **Speed** (0.5× to 2×) and a **Sleep timer** with an **End of track** option.
- Open **Audio** for **ReplayGain** (track tags), **Crossfade** (1 to 12 seconds between seekable local tracks), **Equalizer** and **Bass boost**. The last two depend on the audio output.

Background playback uses Android media controls. You can add the **Now playing** home screen widget. Compatible Android Auto clients can browse the local library.

## Lyrics

Open **Lyrics** for embedded text or a matching `.lrc` file. Put `Song.lrc` beside `Song.flac` and use **Add folder** so Motif can read both. Tap a timed line to seek. To sync your own lyrics, tap the pencil, enter one line per cue and choose **Set timing**. Tap each line as you hear it, then **Save LRC**.

**Settings > Listening > Online lyrics** is off by default. Enabling it can send titles, artists, albums, durations and searches to LRCLIB, including for upcoming songs. In **Lyric settings**, you can turn off **Prepare the next 3 songs** or adjust timing for **This song** and **Bluetooth delay**. **Clear cached lyrics** in Settings keeps manually chosen and edited lyrics.

## Import playlists

Add your music first, then open **Home > Import**.

- Under **Playlist files**, tap **Choose files** for M3U, M3U8, CSV or JSON (up to 16 MiB per file). Or use **Paste a list** with one `Artist - Title` per line and tap **Match pasted songs**.
- For Spotify, select `Playlist` or `YourLibrary` JSON from your unzipped account export. Or [set up Motif Porter](porter/README.md) with a Spotify Personal app (owner needs Premium). Select **Liked Songs** or a playlist you own, tap **Save JSON**, then pick that file in Motif. Only the file passes between apps.
- For SoundCloud, [register an API app and deploy your own token Worker](server/README.md), then tap **Set up SoundCloud**. Use **Import liked tracks** or **Choose a playlist** for a list you own, then **Review local matches**. Re-sync is manual.

In **Review matches**, tap a song to change its match or **Leave unresolved**. Tap **Save playlist**. **Update playlist** replaces an earlier import from the same source. Use **Locate file** later to link missing songs. Playback and **Export M3U8** skip them until then.

## Downloads

Open **Home > Downloads**. Only save files you own or have permission to download. Follow each provider's terms and the license shown for each track.

- Under **Direct audio file**, paste an **HTTPS file link** ending in `.mp3`, `.flac`, `.m4a`, `.ogg`, `.opus`, `.wav` or `.aac` (up to 512 MiB). Omit credentials, query parameters and fragments. Tap **Review download**. This downloader uses yt-dlp for direct HTTPS file transfers. It rejects webpages, streaming services, manifests and DRM-protected audio.
- Under **Music catalogs**, search Internet Archive or Jamendo for Creative Commons downloads. Jamendo requires your own [client ID](https://devportal.jamendo.com/).
- Under **Private library**, select the server type. Enter the final **HTTPS server address** including any base path. Redirects are blocked. Use a **User access token** for **Jellyfin** or an **OpenSubsonic API key** for **OpenSubsonic / Navidrome**. Tap **Connect**, enter a track or artist, then **Search library**. The server must support that login method and allow original file downloads.

Confirm permission and tap **Download** to save to `Music/Motif`. Android 8 and 9 require storage write access. Progress notifications are optional. **Wi-Fi only** is on by default. Set **Simultaneous downloads** from 1 to 4 and use **Pause**, **Resume** or **Retry** in the queue.

## Backup and privacy

In **Home > Settings > Library backup**, **Save backup** writes a plain JSON file with track records, file references, favorites, play counts, last-played times and playlists. Back up audio and lyrics separately. Settings, credentials and folder permissions aren't included. **Restore backup** replaces the current library and playlists. You may need to select folders again.

Motif has no ads or usage tracking. Online searches and downloads contact their providers. Imported artwork can load from external hosts. Android Keystore protects saved account credentials.

- **Disconnect** under **Private library** removes the local connection.
- **Settings > Accounts > Disconnect SoundCloud** removes the account, SoundCloud imports and pending SoundCloud review from Motif.
- **Settings > Privacy > Delete Motif data** clears the player's local data and closes it. Shared music and exported backups remain.

## Build with GitHub Actions

Android builds and Gradle tasks run only in GitHub Actions. A push to `main` starts [Build Android](.github/workflows/build.yml). To start it manually, open **Actions > Build Android > Run workflow** and select a branch whose latest commit is the one you want to build.

From a checkout of the intended commit, use the authenticated GitHub CLI to find runs for its full SHA:

```sh
sha=$(git rev-parse HEAD)
gh run list --workflow build.yml --commit "$sha" --json databaseId,headSha,status,conclusion,url
```

Use a run only if `headSha` exactly matches `$sha` and `conclusion` is `success`. Use its `databaseId` as `RUN_ID` for [local signing](docs/signing.md). The `unsigned-<sha>` artifact contains release APKs and bundles for both apps and expires after five days. If it's missing, rerun the workflow for that commit.

Build Android runs JVM tests and packages both apps, instrumentation and benchmarks. It doesn't run device tests. Local SDK inspection and ADB testing of signed CI APKs are allowed.

`:app` uses `:library`, `:playback`, `:lyrics`, `:import` and `:download`. The player and `:porter` share `:designsystem`. See [optional device benchmarks](benchmark/README.md) for `:benchmark`.

### Download the isolated QA APKs

In a private repository, Build Android also keeps `qa-<sha>` for five days. It contains `motif-verify.apk` (`app.motif.player.verify`) and `motif-verify-androidTest.apk` (`app.motif.player.verify.test`). The tests target the QA player, which has no launcher entry, share target or OAuth redirect.

Set `RUN_ID` to the `databaseId` from the run list above. From the checkout of the intended commit, verify the run and download both APKs into a fresh directory:

```sh
(
  set -eu
  sha=$(git rev-parse HEAD)
  run_sha=$(gh run view "${RUN_ID:?Set RUN_ID to the Build Android run ID}" \
    --json workflowName,headSha,conclusion \
    --jq 'select(.workflowName == "Build Android" and .conclusion == "success") | .headSha')
  if [ "$run_sha" != "$sha" ]; then
    echo "Expected a successful Build Android run for $sha" >&2
    exit 1
  fi
  out=$(mktemp -d)
  gh run download "$RUN_ID" -n "qa-$sha" -D "$out"
  printf 'QA APKs: %s\n' "$out"
)
```

Both APKs already share a debug certificate, which can change between runs. If you need in-place QA updates across runs, use `apksigner sign` from Android Build Tools 37.0.0 to re-sign both APKs before the first QA install and each update. Use the same dedicated QA key each time. Keep it only on your host, outside the repository and separate from the release key. Run `apksigner verify --print-certs` on each APK and check that both certificate SHA-256 digests match your QA key.

### Run the fresh-install regression check

Install `motif-verify.apk` on a fresh device or emulator where this QA package has never been configured. The test requires the Welcome screen and does not clear or reset app data. Run only the isolated instrumentation APK with this exact opt-in invocation:

```sh
adb install motif-verify.apk
adb install -r motif-verify-androidTest.apk
adb shell am instrument -w -e motif.freshInstall true app.motif.player.verify.test/androidx.test.runner.AndroidJUnitRunner
```

Without `-e motif.freshInstall true`, the test skips. If the app is already configured, it reports the unmet fresh-install prerequisite. The test selects **Library only** before entering its unique missing query, so it makes no network search request.

### Run device QA in GitHub Actions

The manual **Android device QA** workflow accepts a `run_id`. Dispatch it from the exact commit you want to check, and enter the `databaseId` of a successful **Build Android** run whose full `headSha` matches that commit. The workflow checks the run metadata and downloads only `qa-<sha>`. That private-repository artifact expires after five days, so start QA before it expires.

The workflow uses a fresh API 36 `google_apis_ps16k` x86_64 emulator and verifies its 16 KiB page size. It installs both isolated QA APKs, runs the opted-in fresh-install test first on the clean VM without clearing app data or granting permissions, then runs the local-only `MotifFlowTest` and `PlaybackFlowTest`. Those flow tests avoid public network requests. The helper validates raw instrumentation test identities, counts and pass statuses, and fails on skipped, ignored or assumption results.
