# Motif performance tests

Android builds and Gradle tasks run only in GitHub Actions. Use
[Build Android](../README.md#build-with-github-actions) on a push to `main` or
by manual dispatch. Verify that `headSha` matches the full intended commit SHA
and `conclusion` is `success`. The workflow packages the benchmark APK but
doesn't run benchmarks or collect profiles.

Measurements and profile collection require a dedicated GitHub Actions device
runner and a device job, which the current workflow lacks. The runner needs
JDK 21, the Android 37.2 SDK and an unlocked physical device with Motif set to
English. Keep the media library and animation settings consistent between runs.
API 34 or newer is preferable because resetting compilation on older devices
can reinstall the target and clear its data.

## Measure startup and navigation

For timing runs, the device job should run `:benchmark:connectedBenchmarkAndroidTest`
with `motif.collectBaselineProfile` unset to select `Macrobenchmark`.

The test APK instruments itself. The `:app` benchmark variant must use
`app.motif.player`, inherit release settings, be profileable and non-debuggable,
and include `androidx.profileinstaller:profileinstaller:1.4.1`.

Setup taps **Continue** if the welcome screen appears. It doesn't grant permissions.
Each `MotifBenchmark` startup case measures ten cold launches to Home.
Compare `timeToInitialDisplayMs`
with no precompilation and with the packaged Baseline Profile required. This
comparison includes library profiles. It cannot isolate the effect of Motif's
manual rules. `timeToFullDisplayMs` depends on the app reporting fully drawn.

`tabNavigation` measures five Home → Library → Search → Home trips. Launch runs
in setup. Inspect `frameDurationCpuMs` and, on API 31 or newer,
`frameOverrunMs`. Positive overrun means a frame missed its deadline.

## Collect profiles

Use API 33 or newer. In the device job, set the Gradle project property
`motif.collectBaselineProfile=true` for the same connected test task. This
selects `BaselineProfileRule` and tells `:app` to turn off minification and
resource shrinking for the benchmark variant so the captured rules use source
names.

`startup` records launch until Home appears. Only this
case requests a Startup Profile for DEX layout. `navigation` records launch
and the tab trip for the Baseline Profile. The device job should upload
`benchmark/build/outputs/connected_android_test_additional_output/` from the
runner for the exact commit tested. It contains profile text files after
collection, or JSON and Perfetto traces after timing runs.
Collection leaves the app's source files alone.

[`app/src/main/baseline-prof.txt`](../app/src/main/baseline-prof.txt) is a
handwritten starting point for this build. It lists `MainActivity` and marks
only its no-argument constructor and `onCreate(Bundle)` as startup methods
(`S`). These are [manual rules](https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure),
not device measurements. To refresh them, review the `*-baseline-prof.txt`
and `*-startup-prof.txt` captures, merge the relevant rules into the app's
Baseline Profile and repeat the CI timing run with the collection property unset.

See the Android guides for [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)
and [Baseline Profile generation](https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile).
