# Motif Porter

Motif Porter (`app.motif.porter`) opens on a playlist link field. You can use it without a Spotify account or Client ID. Porter never downloads audio.

## Open a public playlist in Motif

1. Install Porter and the Motif player on Android 8.0 or later. Both APKs are on [GitHub Releases](https://github.com/iamsigmabooiiii67/motif-android/releases).
2. Copy a public playlist link from YouTube or YouTube Music and paste it into **Playlist link**. Use an HTTPS link with a `list` parameter, such as `https://music.youtube.com/playlist?list=PLAYLIST_ID`. A video link without `list` won't work. Private playlists and lists that require sign-in aren't supported.
3. Tap **Open in Motif**. On the first launch, tap **Continue** on the welcome screen. Both permissions are optional. The player opens Import with the link filled in. Tap **Save playlist**, then **Play all** or a song title.

Porter checks the link locally and sends only the canonical playlist URL to `app.motif.player/.MainActivity`. The player checks whether it can load the list. Porter doesn't read the clipboard automatically. If Android can't open the player, Porter shows a **GitHub Releases** button so you can install it and try again. The playlist link stays in Porter until you retry.

## Optional: export from Spotify

Tap **Export from Spotify** to set up Spotify or reopen a saved connection. When idle, use the back arrow or Android Back to return to the link field. This keeps your Spotify connection.

### Connect your Spotify account

1. In **Export from Spotify**, tap **Copy redirect URI**.
2. Open the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard) and create a dedicated app for personal use. Choose Web API if prompted. The [Personal tier](https://developer.spotify.com/personal/documentation/web-api/concepts/access-tiers) requires the app owner to have Spotify Premium.
3. Register exactly `app.motif.porter://oauth/callback` under **Redirect URIs**. There is no trailing slash. If the dashboard asks for Android details, use `app.motif.porter` and the SHA-1 fingerprint of the certificate that signed your installed APK. Save the settings.
4. Copy the **Client ID** from the app overview. Paste it into Porter's **Client ID** field. Leave the client secret in the dashboard. Porter doesn't use it.
5. Tap **Connect to Spotify**, approve access in your browser, and choose Motif Porter if Android asks which app to open. For a sign-in account other than the app owner, check **User Management** in the dashboard first.

Porter requests `playlist-read-private`, `playlist-read-collaborative` and `user-library-read`. It compares the signed-in user ID with each playlist's owner ID and checks ownership again before export. A collaborative playlist appears only if you own it. Playlists you follow and Spotify editorial lists are excluded.

### Export a list

1. Tap **Liked Songs** or the name of a playlist. The Spotify icon beside a list opens its original page. Use the refresh button to load recent changes.
2. Keep Porter open while it reads the pages. Check the track count and any skipped items. **Cancel** stops preparation. **Choose another list** discards a prepared copy.
3. Tap **Save JSON**. Choose a folder and filename in Android's file picker, then confirm. Repeat for another list. Canceling the picker keeps the draft ready to save.
4. To use the file in Motif, open its import screen, select **Choose files** under **Playlist files**, and pick the JSON file. Review the matches against your local music. Spotify exports use UTF-8 JSON files, not the public playlist link field.

The root fields are `name`, `source` and `entries`. Playlist sources use `spotify:<playlist ID>`. Liked Songs uses `spotify:liked` followed by an alphanumeric digest of the account identifier, so repeated exports have the same source without including the raw account ID.

Entries keep Spotify's order and duplicates. Each has `title`, `artist`, `album`, `durationMs`, `isrc`, `artwork` and `link`. Artwork is a URL, which may expire. Missing artwork and ISRC are `null`. Named local tracks without a catalog ID link back to the list. Porter counts and skips unavailable entries, episodes and tracks without a title. Saved albums and podcasts are outside this export.

### Privacy and disconnecting

Porter contacts Spotify directly. Sign-in uses [authorization code with S256 PKCE](https://developer.spotify.com/personal/documentation/web-api/concepts/authorization-code-pkce-flow) and a single-use, state-checked [mobile redirect](https://developer.spotify.com/personal/documentation/web-api/concepts/redirect_uri). Pending sign-ins expire after ten minutes. Android Keystore protects the encryption key for the pending sign-in or saved session. Porter refreshes access when needed. It never includes credentials in exports.

Porter keeps the playlist index in memory. It builds a private temporary draft before opening the picker and writes the finished file to the storage provider you choose. It doesn't retain folder access. If Android stops Porter during an export, select the list again.

Tap **Disconnect** to remove the connection, local session key, list data and any unsaved draft. To revoke the Spotify grant too, tap **Manage access on Spotify** and remove your dashboard app on [Spotify's apps page](https://www.spotify.com/account/apps/). Delete any exported files yourself in Android's Files app.

### Spotify troubleshooting

- **Invalid redirect URI:** Compare the saved URI to `app.motif.porter://oauth/callback` character for character. Cancel sign-in in Porter and start again.
- **Access denied:** Check the app owner's Premium subscription, the signed-in account and the app's User Management list. Reconnect after changing permissions.
- **Too many requests or quota reached:** Wait for the interval Porter displays before trying again. [Personal quotas](https://developer.spotify.com/personal/documentation/web-api/concepts/rate-limits-personal) apply across the developer account.
- **Write failed:** Remove any partial file from the destination, then tap **Save JSON** again and choose another location.
