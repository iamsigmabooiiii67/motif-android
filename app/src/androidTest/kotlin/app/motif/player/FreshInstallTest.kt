package app.motif.player.verify.test

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.motif.player.MainActivity
import app.motif.player.assertWelcomeAndContinueWithoutPermissions
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FreshInstallTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun freshInstallCompletesWelcomeAndSearchesLibraryOnly() {
        val optedIn = InstrumentationRegistry.getArguments().getString("motif.freshInstall") == "true"
        assumeTrue("Set motif.freshInstall=true and use a fresh QA install with app data never configured", optedIn)

        val welcome = hasText("Welcome to Motif")
        compose.waitUntil(15_000) {
            compose.onAllNodes(welcome or hasText("Home") or hasText("Continue")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "Fresh-install prerequisite unmet: Motif is already configured; reinstall the QA player fresh to run this check",
            compose.onAllNodes(welcome).fetchSemanticsNodes().isNotEmpty(),
        )

        compose.assertWelcomeAndContinueWithoutPermissions()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Home") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(welcome).assertDoesNotExist()
        compose.onNode(hasText("Home") and hasClickAction()).assertIsDisplayed()

        compose.onNodeWithText("Find music").performScrollTo().performClick()
        compose.onNodeWithText("Library only").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("MotifFreshInstallMissingTrack92741")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("No matches.", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNode(hasSetTextAction()).assert(hasText(""))
    }
}
