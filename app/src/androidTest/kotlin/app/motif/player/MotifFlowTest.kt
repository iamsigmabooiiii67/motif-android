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
        compose.waitUntil(10_000) { visible(tab("Home")) }
    }

    @Test
    fun unknownPlaylistHostShowsInlineFeedback() {
        compose.onNode(hasSetTextAction()).performTextInput("https://example.org/playlist?list=PL0123456789")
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
