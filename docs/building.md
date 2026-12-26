# Building Motif

Run Android builds and all Gradle work only in GitHub Actions, including sync, task discovery, lint, tests and benchmarks. If CI is unavailable or fails, report the blocker. [AGENTS.md](../AGENTS.md) allows local SDK inspection, signing and verification of downloaded CI outputs, and ADB testing of CI-built APKs.

## Start a build

A push to `main` starts [Build Android](../.github/workflows/build.yml). For a manual run, open **Actions > Build Android > Run workflow**, choose a branch whose tip is the intended commit and select **Run workflow**. Leave `run_device_qa` off for the default checks or enable it for [device QA](#optional-device-qa). Opening a pull request doesn't start this workflow.

## Default checks and outputs

The `build` job uses Ubuntu 24.04, Temurin JDK 21, Python 3.12, Android SDK 37.2 and Build Tools 37.0.0. It runs these steps even when device QA is off:

1. Run the offline Python tests for the YouTube module and ELF alignment checker, plus JVM unit tests for `:library`, `:playback`, `:lyrics`, `:import` and `:download`.
2. Package release APKs, release app bundles and debug APKs for the player and Porter. Build the player's instrumentation APK and the benchmark APK.
3. Check native libraries in all four release packages for 16 KiB ELF alignment. Upload only those releases as `unsigned-<sha>` for five days.
4. Verify the isolated QA player (`app.motif.player.verify`) and instrumentation package (`app.motif.player.verify.test`). Check the test target and matching signing certificates. Reject any QA player with a launcher entry, share target, OAuth redirect or widget.

The job stages the QA pair on the runner. There is no downloadable debug or instrumentation artifact. The default run ends without starting an emulator.

## Optional device QA

Enable `run_device_qa` on a manual dispatch. This adds conditional steps to the same `build` job. There is no separate QA workflow. The job starts a fresh API 36 `google_apis_ps16k` `x86_64` emulator. [The device script](../tools/run-device-qa) verifies a 16 KiB page size, installs the two staged APKs and runs the suites in this order:

1. `FreshInstallTest` runs first with `motif.freshInstall=true`. It needs the untouched Welcome screen, continues without granting permissions, checks that setup survives activity recreation and selects **Library only** before typing. It never clears app data.
2. `MotifFlowTest` checks navigation, search, appearance and invalid playlist links.
3. `PlaybackFlowTest` uses a local WAV file to check background playback, pause, seeking and queue removal.

The suites avoid public network requests. [The instrumentation helper](../tools/run-emulator-qa) checks test identities, counts and pass statuses. It rejects skipped or ignored tests and assumption failures.

## Verify the run

From a checkout of the intended commit, use the authenticated GitHub CLI to find runs for its full SHA:

```sh
sha=$(git rev-parse HEAD)
gh run list --workflow build.yml --commit "$sha" --json databaseId,headSha,status,conclusion,url
```

Before reporting success or using `unsigned-<sha>`, require a **Build Android** run whose `headSha` exactly matches `$sha` and whose `conclusion` is `success`. The release upload happens before QA verification, so an artifact alone doesn't prove success. Never pick a run by recency alone.

To report device QA results, open that run's `url` and confirm the **Run isolated APKs on API 36 emulator** step passed. A successful default build skips this step.

Use the verified run's `databaseId` as `RUN_ID` for [downloading and signing the releases](signing.md#download-and-sign-the-github-actions-build). If the artifact is missing or expired, rerun the workflow for the same commit and repeat the checks.

## Benchmarks and profiles

Running the packaged benchmarks or generating Baseline and Startup Profiles requires a [dedicated GitHub Actions device runner](../benchmark/README.md). The optional QA emulator doesn't run those tasks.
