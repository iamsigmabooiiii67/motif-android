# Motif performance tests

Use JDK 21 and the Android 37.2 SDK. Connect an unlocked physical device with
Motif set to English. Keep the media library and animation settings consistent
between runs. API 34 or newer is preferable because resetting compilation on
older devices can reinstall the target and clear its data.

## Measure startup and navigation

From the project root:

```sh
./gradlew :benchmark:connectedBenchmarkAndroidTest
```

The test APK instruments itself. The `:app` benchmark variant must use
`app.motif.player`, inherit release settings, be profileable and non-debuggable,
and include `androidx.profileinstaller:profileinstaller:1.4.1`.

`MotifBenchmark` completes "Open Motif" if needed before timing. Each startup
case measures ten cold launches after onboarding. Compare `timeToInitialDisplayMs`
with no precompilation and with the packaged Baseline Profile required. This
comparison includes library profiles. It cannot isolate the effect of Motif's
manual rules. `timeToFullDisplayMs` depends on the app reporting fully drawn.

`tabNavigation` measures five Home → Library → Search → Home trips. Launch and
onboarding run in setup. Inspect `frameDurationCpuMs` and, on API 31 or newer,
`frameOverrunMs`. Positive overrun means a frame missed its deadline.

## Collect profiles

Use API 33 or newer. This flag selects `BaselineProfileRule` and tells `:app`
to turn off minification and resource shrinking for the benchmark variant so
the captured rules use source names.

```sh
./gradlew :benchmark:connectedBenchmarkAndroidTest -Pmotif.collectBaselineProfile=true
```

`startup` records launch until Home or the onboarding prompt appears. Only this
case requests a Startup Profile for DEX layout. `navigation` records launch,
optional onboarding and the tab trip for the Baseline Profile. Look under
`benchmark/build/outputs/connected_android_test_additional_output/` for the
run's profile text files, or for JSON and Perfetto traces after timing runs.
Collection leaves the app's source files alone.

[`app/src/main/baseline-prof.txt`](../app/src/main/baseline-prof.txt) is a
handwritten starting point for this build. It lists `MainActivity` and marks
only its no-argument constructor and `onCreate(Bundle)` as startup methods
(`S`). These are [manual rules](https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure),
not device measurements. To refresh them, review the `*-baseline-prof.txt`
and `*-startup-prof.txt` captures, merge the relevant rules into the app's
Baseline Profile and repeat the timing run without the collection flag.

See the Android guides for [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)
and [Baseline Profile generation](https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile).
