package app.motif.player

import android.content.res.Configuration
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.input.ImeAction
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MotifFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val tabs = listOf("Home", "Library", "Search")

    private fun tab(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
        (hasText(name) or hasContentDescription(name)) and hasClickAction()

    private fun assertTabs(selected: String) {
        for (name in tabs) {
            val node = compose.onNode(tab(name)).assertIsDisplayed()
            if (name == selected) node.assertIsSelected() else node.assertIsNotSelected()
        }
    }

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
        assertTabs("Home")
        compose.onNode(tab("Library")).performClick()
        assertTabs("Library")
        compose.onNode(tab("Search")).performClick()
        assertTabs("Search")
        compose.onNode(tab("Home")).performClick()
        assertTabs("Home")
    }

    @Test
    fun searchHidesBottomDockWhileTypingAndRestoresItAfterImeSearch() {
        compose.onNode(tab("Search")).performClick()
        assertTabs("Search")
        val home = compose.onNode(tab("Home")).fetchSemanticsNode().boundsInRoot
        val search = compose.onNode(tab("Search")).fetchSemanticsNode().boundsInRoot
        assumeFalse("This window uses a navigation rail", home.bottom <= search.top)

        val activity = compose.activity
        fun imeVisible() = compose.runOnUiThread {
            checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                .isVisible(WindowInsetsCompat.Type.ime())
        }

        compose.onNodeWithText("Library only").performClick()
        compose.onNodeWithText("Songs, artists or albums").assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction() and hasImeAction(ImeAction.Search))
        field.assertIsDisplayed().performTouchInput { click() }.assertIsFocused()
        try {
            compose.waitUntil(5_000) { imeVisible() }
        } catch (timeout: ComposeTimeoutException) {
            val config = activity.resources.configuration
            val hardwareKeyboard = config.keyboard == Configuration.KEYBOARD_QWERTY &&
                config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
            val ime = activity.getSystemService(InputMethodManager::class.java)
            assumeFalse("No software keyboard available", hardwareKeyboard || ime?.enabledInputMethodList.isNullOrEmpty())
            throw timeout
        }

        compose.waitUntil(5_000) { !visible(tab("Search")) }
        val query = "MotifMissingTrack5318"
        field.performTextInput(query)
        tabs.forEach { compose.onNode(tab(it)).assertDoesNotExist() }
        compose.onNode(hasText("Search") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        assertTrue("Keyboard closed before IME Search", imeVisible())
        field.performImeAction()

        compose.waitUntil(5_000) { !imeVisible() && visible(tab("Search")) }
        assertTabs("Search")
        field.assertIsNotFocused().assert(hasText(query))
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
