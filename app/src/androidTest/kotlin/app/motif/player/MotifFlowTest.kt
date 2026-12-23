package app.motif.player

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MotifFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun tab(name: String) = (hasText(name) or hasContentDescription(name)) and hasClickAction()

    private fun visible(matcher: SemanticsMatcher): Boolean =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    @Before
    fun openPlayer() {
        compose.openHome()
    }

    @Test
    fun unknownPlaylistHostShowsInlineFeedback() {
        compose.onNodeWithText("Import").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Playlist link"))
            .performTextInput("https://example.org/playlist?list=PL0123456789")
        compose.onNodeWithText("Save playlist").performScrollTo().performClick()
        compose.onNodeWithText("Paste a public YouTube playlist URL that includes list=.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun browseWithoutGrantingAudioPermission() {
        compose.onNode(tab("Library")).performClick()
        compose.onNode(tab("Library")).assertIsSelected()
        compose.onNode(tab("Search")).performClick()
        compose.onNode(tab("Search")).assertIsSelected()
        compose.onNode(tab("Home")).performClick()
        compose.onNode(tab("Home")).assertIsSelected()
    }

    @Test
    fun onlineSearchDefaultsToYouTubeAndCanBeClearedOrSwitchedToLibrary() {
        compose.onNode(tab("Search")).performClick()
        compose.onNodeWithText("Search YouTube").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("x".repeat(161))
        compose.waitUntil(10_000) { visible(hasText("1 to 160 characters", substring = true)) }
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Library only").performClick()
        compose.onNodeWithText("Songs, artists or albums").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("MotifMissingTrack5318")
        compose.waitUntil(10_000) { visible(hasText("No matches.", substring = true)) }
        compose.onNodeWithText("Searching YouTube…").assertDoesNotExist()
    }

    @Test
    fun appearanceAndNavigationSurviveActivityRecreation() {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Pure black").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            visible(hasText("Pure black") and androidx.compose.ui.test.isSelected())
        }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { visible(hasText("Pure black")) }
        compose.onNodeWithText("Pure black").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Follow system").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performScrollTo().performClick()
        compose.onNode(tab("Home")).assertIsDisplayed()
    }
}
