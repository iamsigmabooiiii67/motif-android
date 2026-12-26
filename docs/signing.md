# Sign an Android release

All Android builds run in GitHub Actions. For local signing, use only the unsigned APKs and Android App Bundles downloaded from **Build Android**. Keep keystores, passwords and tokens private. Publish only the signed APKs, signed bundles and `SHA256SUMS` from `dist/<version>/` to GitHub Releases.

## Signing identity

Use the existing PKCS#12 store for an update. Back up the keystore and password separately in secure storage. Android rejects in-place updates signed by a different key. A debug APK uses a different certificate, even when it has the same package name.

For a new, independent installation only, create a signing identity outside the checkout. Use an empty directory for `MOTIF_SIGNING_DIR`, with permissions `0700`. Save the password as a single line in `store.pass`, mode `0600`, without putting it in a shell command. Then run:

```sh
umask 077
keytool -genkeypair -storetype PKCS12 -alias motif -keyalg RSA -keysize 4096 \
  -validity 10950 -dname 'CN=Motif Android' \
  -keystore "$MOTIF_SIGNING_DIR/motif.p12" -storepass:file "$MOTIF_SIGNING_DIR/store.pass"
```

## Download and sign the GitHub Actions build

Check out the exact release commit and [find its Build Android run](../README.md#build-with-github-actions). Set `RUN_ID` to the run's numeric `databaseId`. You need JDK 21, Android build tools 37.0.0, Python 3.12 and authenticated GitHub CLI access to the repository.

Run this from the repository root. The check stops before download unless **Build Android** succeeded for the full SHA of `HEAD`.

```sh
(
  set -eu
  export ANDROID_HOME="$HOME/android-sdk"
  export MOTIF_SIGNING_DIR="$HOME/.local/share/motif/signing"
  sha=$(git rev-parse HEAD)
  run_sha=$(gh run view "${RUN_ID:?Set RUN_ID to the Build Android run ID}" \
    --json workflowName,headSha,conclusion \
    --jq 'select(.workflowName == "Build Android" and .conclusion == "success") | .headSha')
  if [ "$run_sha" != "$sha" ]; then
    echo "Expected a successful Build Android run for $sha" >&2
    exit 1
  fi
  out=$(mktemp -d)
  gh run download "$RUN_ID" -n "unsigned-$sha" -D "$out"
  bash tools/sign-release 0.1.1 "$out"
)
```

If the artifact has expired, rerun Build Android for the same commit and repeat the checks.

Build Android checks the player and Porter APKs and AABs before upload. `tools/sign-release` repeats the check on all four downloads before signing any of them. Each package must contain native libraries. Every `PT_LOAD` segment in each little-endian ELF32 or ELF64 `.so` must have a power-of-two alignment of at least 16 KiB. This includes libraries inside `assets/chaquopy/*.imy` in APKs and `base/assets/chaquopy/*.imy` in bundles.

To repeat the check on signed files, run `python3 tools/elf_alignment.py dist/0.1.1/*.apk dist/0.1.1/*.aab` or pass a single package path. The checker prints the library count and smallest alignment per package. On failure, it names the package and affected entry, such as `base/assets/chaquopy/stdlib-arm64-v8a.imy!_asyncio.cpython-312.so`. APK ZIP alignment is a separate check. `zipalign` can't fix a misaligned ELF segment.

The signing script also checks package IDs, version names, APK signing certificates, bundle signatures and ZIP alignment. The store uses the alias `motif`. The script won't overwrite a previous output directory.

Download all five release assets into an empty directory to verify them with `sha256sum -c SHA256SUMS`. For a certificate fingerprint use `"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs Motif-0.1.1.apk`. The same command for Porter prints the SHA-1 fingerprint for optional Spotify registration.

After verifying each release, update the [README](../README.md) links for both APKs, `SHA256SUMS` and the release notes to match the published tag and filenames. Update the release badge's alt text, image URL and link to the same version.

For a bad build, take the release out of distribution and ship a corrected build signed with the same key and a higher `versionCode`. Uninstalling to downgrade erases app-private data. Save a library backup first if the app opens.
