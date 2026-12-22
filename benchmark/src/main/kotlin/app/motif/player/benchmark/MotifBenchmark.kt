package app.motif.player.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class MotifBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test
    fun coldStartupNoPrecompilation() = measureColdStartup(CompilationMode.None())

    @Test
    fun coldStartupWithBaselineProfile() = measureColdStartup(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun measureColdStartup(mode: CompilationMode) = benchmark.measureRepeated(
        packageName = MOTIF_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = {
            // Compilation can reset app data. COLD kills this process after setup.
            if (iteration == 0) launchToHome()
            pressHome()
        },
    ) {
        startActivityAndWait()
        awaitHomeTab()
    }

    @Test
    fun tabNavigation() = benchmark.measureRepeated(
        packageName = MOTIF_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        iterations = 5,
        setupBlock = {
            pressHome()
            launchToHome()
        },
    ) {
        visitTabs()
    }
}
