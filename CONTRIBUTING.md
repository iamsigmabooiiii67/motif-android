# Contributing to Motif

Keep each pull request focused on one problem. Describe the behavior before and after the change, add a regression test when appropriate and update the [user guide](docs/usage.md) if the steps change.

Treat issues and pull requests as public. Use fictional examples. Keep personal data, device IDs, private URLs, raw logs, tokens, passwords and signing materials out of reports, screenshots, commits and artifacts. Never attach a library backup or account export.

## Module map

| Area | Code |
| --- | --- |
| Player and shared UI | `:app` contains the player screens and navigation. `:designsystem` is shared with `:porter`. |
| Music | `:library` scans and stores music records. `:playback` handles audio and media controls. `:lyrics` displays and edits lyrics. |
| Imports and downloads | `:import` matches playlists to local music. `:download` handles downloads and YouTube access. |
| Integrations | [Porter](porter/README.md) (`:porter`) opens playlist links and exports Spotify lists. [The SoundCloud Worker](server/README.md) lives in `server/`. |
| Performance | `:benchmark` contains [device benchmarks and profile collection](benchmark/README.md). |

## Verification

Follow [AGENTS.md](AGENTS.md). Run Android builds, lint, tests and all Gradle work only in GitHub Actions. [Build Android](docs/building.md) runs on pushes to `main` or manual dispatch. Enable `run_device_qa` on dispatch for the emulator suites.

Include the run URL and full commit SHA in the pull request. Report success only when `headSha` exactly matches that SHA and `conclusion` is `success`. If CI hasn't run or is blocked, say so.
