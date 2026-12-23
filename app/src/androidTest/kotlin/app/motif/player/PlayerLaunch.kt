package app.motif.player

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

internal fun ComposeTestRule.openHome() {
    val home = (hasText("Home") or hasContentDescription("Home")) and hasClickAction()
    val welcome = hasText("Welcome to Motif")
    waitUntil(15_000) { onAllNodes(home or welcome).fetchSemanticsNodes().isNotEmpty() }
    if (onAllNodes(welcome).fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithText("Device music").performScrollTo().assertIsDisplayed()
        if (Build.VERSION.SDK_INT >= 33) onNodeWithText("Notifications").performScrollTo().assertIsDisplayed()
        onNodeWithText("Playlist link").assertDoesNotExist()
        onNodeWithText("Continue").assertIsDisplayed().performClick()
        waitUntil(10_000) { onAllNodes(home).fetchSemanticsNodes().isNotEmpty() }
    }
    onNode(home).assertIsDisplayed()
    onNodeWithText("Playlist link").assertDoesNotExist()
}

internal fun ComposeTestRule.assertWelcomeAndContinueWithoutPermissions() {
    onNodeWithText("Welcome to Motif").assertIsDisplayed()
    onNodeWithText("Device music").performScrollTo().assertIsDisplayed()
    if (Build.VERSION.SDK_INT >= 33) onNodeWithText("Notifications").performScrollTo().assertIsDisplayed()
    else onNodeWithText("Notifications").assertDoesNotExist()
    onNodeWithText("Continue").performScrollTo().assertIsDisplayed().performClick()
    val home = (hasText("Home") or hasContentDescription("Home")) and hasClickAction()
    waitUntil(10_000) { onAllNodes(home).fetchSemanticsNodes().isNotEmpty() }
    onNode(home).assertIsDisplayed()
    onNodeWithText("Welcome to Motif").assertDoesNotExist()
}
