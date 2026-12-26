# Using Motif

[Search](#first-launch-and-search) · [YouTube playlists](#play-a-public-playlist) · [Local music](#play-local-music) · [Playback](#library-and-playback) · [Lyrics](#lyrics) · [Imports](#import-playlists) · [Downloads](#downloads) · [Backup and privacy](#backup-and-privacy)

## Install

The player requires Android 8.0 or newer and a 64-bit ARM (`arm64-v8a`) or 64-bit x86 (`x86_64`) processor. Open the signed player APK from the [Motif download links](../README.md). Allow installs from your browser or file manager if prompted. Android can't install app bundles (`.aab`) or unsigned builds directly.

The optional [Motif Porter](../porter/README.md) app also requires Android 8.0 or newer. It opens public playlist links in Motif and exports Spotify playlists as JSON.

Updates require a compatible signing certificate. Uninstalling erases the app's private data, so [back up your library](#backup-and-privacy) first.

## First launch and search

On **Welcome to Motif**, you can allow **Device music** to find songs on the phone. On Android 13 or later, **Notifications** lets you follow downloads. Both permissions are optional. Tap **Continue** to open Home. Motif remembers when you've finished setup. For an OLED screen, try **Settings > Appearance > Pure black**.

Open **Search**. Motif selects **YouTube** by default and sends your query after a short pause in typing. To search saved music without sending your query online, choose **Library only** before typing.

Type a title or artist and tap a result to play it. YouTube search works even with an empty library. The bottom dock hides while you type and reappears when you dismiss the keyboard. Your search text stays in place.

YouTube search uses the bundled yt-dlp and shows up to 20 public matches. Playing a result adds its title and permanent link to the library and listening history. Browsing results doesn't import the list. Tap the heart in Now Playing to keep a favorite.

## Play a public playlist

1. In YouTube or YouTube Music, share a public playlist to Motif, or copy its link. Use an HTTPS playlist URL with `list=` in it.
2. If you copied the link, open **Home > Import** and paste it into **Playlist link**. Sharing directly fills it in for you. Tap **Save playlist**. No storage permission is required.
3. Choose **Play all** or tap a song. Open the mini player to see the queue and playback controls. Find the saved list again in **Library > Playlists**.

Motif stores the playlist order and video IDs. Importing the same list again and tapping **Update playlist** replaces your local edits.

Playback requires an internet connection. Motif uses the bundled yt-dlp to read the list and find a stream when Media3 plays each track. YouTube receives requests for playlist metadata, playback and artwork. Motif doesn't save the audio or temporary stream URLs.

Use public playlists of up to 500 entries you have permission to play. Private or sign-in-only videos, DRM, live streams and personalized mixes aren't supported. If YouTube declines a request or stops providing a compatible format, a listed song may be unavailable.

A Spotify link alone doesn't give Motif a track list. [Import Spotify playlists from JSON](#import-playlists).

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

[Add your music](#play-local-music) first, then open **Home > Import**. These imports match songs to files on your device.

- Under **Playlist files**, tap **Choose files** for M3U, M3U8, CSV or JSON (up to 16 MiB per file).
- Under **Paste a list**, give the playlist a name, enter one `Artist - Title` per line and tap **Match pasted songs**. Reusing a name updates that pasted playlist.
- For Spotify, select `Playlist` or `YourLibrary` JSON from your unzipped account export. Or [set up Motif Porter](../porter/README.md#optional-export-from-spotify) with a Spotify Personal app (the owner needs Premium). Select **Liked Songs** or a playlist you own, tap **Save JSON**, then pick that file in Motif. Only the file passes between apps for this import.
- For SoundCloud, [register an API app and deploy your own token Worker](../server/README.md), then tap **Set up SoundCloud**. Use **Import liked tracks** or **Choose a playlist** for a list you own, then **Review local matches**. Re-sync is manual.

In **Review matches**, tap a song to change its match or **Leave unresolved**. Tap **Save playlist**, or **Save and continue** if more playlists are waiting. **Update playlist** replaces an earlier import from the same source. Use **Locate file** later to link missing songs. Playback and **Export M3U8** skip them until then.

## Downloads

Open **Home > Downloads**. Only save files you own or have permission to download. Follow each provider's terms and the license shown for each track.

- Under **Direct audio file**, paste an **HTTPS file link** ending in `.mp3`, `.flac`, `.m4a`, `.ogg`, `.opus`, `.wav` or `.aac` (up to 512 MiB). Omit credentials, query parameters and fragments. Tap **Review download**. This downloader uses yt-dlp for direct HTTPS file transfers. It rejects webpages, streaming services, manifests and DRM-protected audio.
- Under **Music catalogs**, search Internet Archive or Jamendo for Creative Commons downloads. Jamendo requires your own [client ID](https://devportal.jamendo.com/).
- Under **Private library**, select the server type. Enter the final **HTTPS server address** including any base path. Redirects are blocked. Use a **User access token** for **Jellyfin** or an **OpenSubsonic API key** for **OpenSubsonic / Navidrome**. Tap **Connect**, enter a track or artist, then **Search library**. The server must support that login method and allow original file downloads.

Confirm permission and tap **Download** to save to `Music/Motif`. Android 8 and 9 require storage write access. Progress notifications are optional. **Wi-Fi only** is on by default. Set **Simultaneous downloads** from 1 to 4 and use **Pause**, **Resume** or **Retry** in the queue.

## Backup and privacy

In **Home > Settings > Library backup**, **Save backup** writes a plain JSON file with track records, file references, favorites, play counts, last-played times and playlists. Keep this file private. Back up audio and lyrics separately. Settings, credentials and folder permissions aren't included.

**Restore backup** replaces the current library and playlists. You may need to select folders again.

Motif has no ads or usage tracking. Online searches and downloads contact their providers. Imported artwork can load from external hosts. Android Keystore protects saved account credentials.

- **Disconnect** under **Private library** removes the local connection.
- **Settings > Accounts > Disconnect SoundCloud** removes the account, SoundCloud imports and pending SoundCloud review from Motif.
- **Settings > Privacy > Delete Motif data** clears the player's local data and closes it. Shared music and exported backups remain.
