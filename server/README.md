# Connect a personal SoundCloud account

Motif uses the [SoundCloud authorization code flow with PKCE](https://developers.soundcloud.com/docs/api/guide#authentication). SoundCloud requires a client secret even for mobile apps. This directory contains a Cloudflare Worker for one person's registration. There is no hosted exchange URL in Motif.

## Register the app

1. Use [Your Apps](https://soundcloud.com/you/apps) to register your integration or edit your existing app. SoundCloud currently requires [Artist Pro for new API credentials](https://developers.soundcloud.com/docs/api/register-app). Describe your personal playlist transfer use and check your approved access against the [API terms](https://developers.soundcloud.com/docs/api/terms-of-use), including the rules on retaining metadata.
2. Register exactly `app.motif.player://soundcloud/callback`, with no final slash. This is a local Android callback. All network requests use HTTPS.
3. Keep the client ID and secret in your password manager. Generate an independent 32-byte Worker key as 64 hex characters, for example with `openssl rand -hex 32`. Save this key too. Only the Worker gets the SoundCloud client secret.

## Set up your Worker

Use a Cloudflare account with Workers enabled and a current Node.js LTS. Run the following from `server/` when you're ready to publish your own endpoint. Check `wrangler.toml` first: use an unused Worker name and an unused [rate limiter namespace ID](https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/) for your account. The default is ten grant requests per minute per Cloudflare location.

```sh
npx wrangler@4 login
npx wrangler@4 deploy
npx wrangler@4 secret put SC_CLIENT_ID
npx wrangler@4 secret put SC_CLIENT_SECRET
npx wrangler@4 secret put MOTIF_KEY
```

Enter each value at the prompt. The Worker returns 503 until all [secret bindings](https://developers.cloudflare.com/workers/configuration/secrets/) and the rate limiter are present. Use the HTTPS deployment address with `/token` appended. Keep request tracing and body logging off. The Worker processes codes and tokens in memory and has no database.

## Connect and transfer

1. In Motif, open Settings > Accounts or Import playlists. Select **Set up SoundCloud**.
2. Enter the same client ID, your own `https://<worker>.<subdomain>.workers.dev/token` URL, and `MOTIF_KEY`. A Worker operator can read the credentials passing through that endpoint. Only use a deployment you control.
3. Choose **Connect with SoundCloud**, sign in through the browser, and return to Motif. Each request has a random state and verifier and expires after ten minutes. If you close the browser, cancel sign-in in Motif before starting again.
4. In Import playlists, select your liked tracks or a playlist you own. Tap a title for its original SoundCloud page, or choose **Review local matches** to match it to files on your device. Saving the same source again updates the existing list, even after a rename. Re-sync is manual.

The phone reads `/me`, `/me/likes/tracks`, `/me/playlists` and the selected owner's playlist details and tracks directly from `https://api.soundcloud.com`. It requests `access=playable` and skips restricted tracks, private tracks by other users, and items without attribution. Counts can differ from SoundCloud. A failed page stops the import. The transfer passes titles, uploader credits, durations, ISRCs when present and HTTPS links to local review. Private tracks link to the uploader's profile. Motif requests no audio. See the [OpenAPI reference](https://developers.soundcloud.com/docs/api/explorer/api.json), [attribution rules](https://developers.soundcloud.com/docs/api/buttons-logos) and [rate limits](https://developers.soundcloud.com/docs/api/rate-limits).

## Exchange and storage

`POST /token` accepts a fixed-length JSON request up to 16 KiB with `Authorization: Bearer <MOTIF_KEY>`. Send `client_id` and either `grant_type=authorization_code` with `code` and `code_verifier`, or `grant_type=refresh_token` with `refresh_token`. The Worker fixes the redirect and upstream endpoint, adds its secret, and returns only `access_token`, `refresh_token` and `expires_in`. It rejects browser-origin requests and other grant types.

Motif encrypts the pending sign-in, Worker settings, tokens and account identity with an Android Keystore AES-GCM key. The encrypted file is outside Android backups. SoundCloud refresh tokens are single-use. If a refresh response is lost during a network or device failure, reconnect. Check the Worker key for a 401, the app credentials and exact redirect for a 400, and wait for the reset time on 429.

**Disconnect SoundCloud** requests `POST /disconnect`, removes local credentials, and deletes SoundCloud-sourced playlists and any pending SoundCloud review. Local music files and previously exported backups are separate. If revocation fails, remove the app's access in [SoundCloud settings](https://soundcloud.com/settings). Disconnect before changing Worker keys or retiring your endpoint.
