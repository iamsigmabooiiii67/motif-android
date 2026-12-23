# Android builds: GitHub Actions only

This rule applies to the entire repository, including all future agents and subagents. Run Android builds and all Gradle work only in GitHub Actions.

- Never run Gradle locally, including `gradle`, `gradlew`, `gradlew.bat` or the wrapper JAR. This includes sync, task discovery, dependency reports, compilation, packaging, lint, Gradle tests and benchmarks.
- Never use a helper script, IDE, container, another directory, copy, checkout or worktree to run Gradle or build Android locally. If CI is unavailable or fails, report the blocker. There is no local fallback.
- Use [Build Android](.github/workflows/build.yml) on a push to `main` or by manual dispatch. Follow the [run checks](README.md#build-with-github-actions). Require `conclusion` of `success` and `headSha` equal to the full intended commit SHA before reporting a successful build or using `unsigned-<sha>`. Never select a run by recency alone.
- Build Android packages benchmarks. Running them or collecting profiles requires a [dedicated GitHub Actions device runner](benchmark/README.md).

Local Android SDK inspection, [signing and verifying downloaded CI outputs](docs/signing.md) and ADB testing of CI-built APKs are allowed. Keep keystores, passwords and tokens private and out of the repository, logs, chat and uploaded artifacts.
