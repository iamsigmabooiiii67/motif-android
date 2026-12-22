# Motif

Motif is a private Android music player for files on your device. Local playback works offline without an account. Playlist imports match songs to your files. They don't stream or download audio from Spotify or SoundCloud.

## Install

Get the APK from [GitHub Releases](https://github.com/iamsigmabooiiii67/motif-android/releases). See the release notes for device QA and known issues.

| APK | Purpose |
| --- | --- |
| `Motif-0.1.0.apk` | The player. Requires `arm64-v8a` or `x86_64` (64-bit). |
| `Motif-Porter-0.1.0.apk` | Optional, separate app for exporting Spotify playlists and Liked Songs to JSON. |

Both apps require Android 8.0 (API 26) or newer and target API 36. Open the downloaded APK and allow installation from your browser or file manager if Android asks. An `.aab` is an Android App Bundle and can't be installed directly.

## Play your first song

1. Tap **Open Motif**. On **Home**, use **Choose files** for individual songs or **Add folder** to include subfolders. Motif remembers read access and plays files in place.
2. Optionally, tap **Scan device**. This requests audio access on Android 13+ or storage read access on older versions. The picker works without this permission. **Library > Add music** lets you add more or **Scan again** after granting access.
3. Open **Library > Songs** or **Search**, tap a track, then tap the mini player to expand it.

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

- Under **Direct audio file**, paste an **HTTPS file link** ending in `.mp3`, `.flac`, `.m4a`, `.ogg`, `.opus`, `.wav` or `.aac` (up to 512 MiB). Omit credentials, query parameters and fragments. Tap **Review download**. Motif uses yt-dlp only for direct HTTPS file transfers. Webpages, streaming services, manifests and DRM-protected audio aren't supported.
- Under **Music catalogs**, search Internet Archive or Jamendo for Creative Commons downloads. Jamendo requires your own [client ID](https://devportal.jamendo.com/).
- Under **Private library**, select the server type. Enter the final **HTTPS server address** including any base path. Redirects are blocked. Use a **User access token** for **Jellyfin** or an **OpenSubsonic API key** for **OpenSubsonic / Navidrome**. Tap **Connect**, enter a track or artist, then **Search library**. The server must support that login method and allow original file downloads.

Confirm permission and tap **Download** to save to `Music/Motif`. Android 8 and 9 require storage write access. Progress notifications are optional. **Wi-Fi only** is on by default. Set **Simultaneous downloads** from 1 to 4 and use **Pause**, **Resume** or **Retry** in the queue.

## Backup and privacy

In **Home > Settings > Library backup**, **Save backup** writes a plain JSON file with track records, file references, favorites, play counts, last-played times and playlists. Back up audio and lyrics separately. Settings, credentials and folder permissions aren't included. **Restore backup** replaces the current library and playlists. You may need to select folders again.

Motif has no ads or usage tracking. Online searches and downloads contact their providers. Imported artwork can load from external hosts. Android Keystore protects saved account credentials.

- **Disconnect** under **Private library** removes the local connection.
- **Settings > Accounts > Disconnect SoundCloud** removes the account, SoundCloud imports and pending SoundCloud review from Motif.
- **Settings > Privacy > Delete Motif data** clears the player's local data and closes it. Shared music and exported backups remain.

## Build from source

Use JDK 21, Python 3.12 on `PATH` and the Gradle 9.6.1 wrapper. Set `ANDROID_HOME` to the Android SDK and run from the project root:

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" 'platforms;android-37.2' 'build-tools;37.0.0'
./gradlew :app:assembleDebug :porter:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease :porter:assembleRelease :porter:bundleRelease
```

`:app` uses `:library`, `:playback`, `:lyrics`, `:import` and `:download`. The player and `:porter` share `:designsystem`. See [optional device benchmarks](benchmark/README.md) for `:benchmark`.

Find APKs and bundles under `app/build/outputs/` and `porter/build/outputs/`. [Android CI](.github/workflows/build.yml) runs on pushes to `main` or manual dispatch. It packages both apps and compiles test targets without running them. Release outputs are unsigned. See [Signing](docs/signing.md).
