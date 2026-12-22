package app.motif.player.benchmark

import android.view.accessibility.AccessibilityNodeInfo
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.textAsString

internal const val MOTIF_PACKAGE = "app.motif.player"
private const val OPEN_MOTIF = "Open Motif"
private const val HOME = "Home"

private fun AccessibilityNodeInfo.hasLabel(label: String): Boolean =
    isVisibleToUser && packageName?.toString() == MOTIF_PACKAGE &&
        (textAsString() == label || contentDescription?.toString() == label)

// Compose can expose the label as a child of the tab's clickable semantics node.
private fun AccessibilityNodeInfo.isTab(label: String): Boolean =
    hasLabel(label) && (isClickable || isSelected || parent?.let { it.isClickable || it.isSelected } == true)

internal fun MacrobenchmarkScope.awaitLanding(): UiObject2 =
    onElement { hasLabel(OPEN_MOTIF) || isTab(HOME) }

internal fun MacrobenchmarkScope.awaitHomeTab(): UiObject2 = onElement { isTab(HOME) }

internal fun MacrobenchmarkScope.launchToHome() {
    startActivityAndWait()
    val landing = awaitLanding()
    if (landing.text == OPEN_MOTIF || landing.contentDescription == OPEN_MOTIF) {
        landing.click()
    }
    val home = awaitHomeTab()
    if (!home.isSelected && home.parent?.isSelected != true) home.click()
    awaitTransition(HOME)
}

internal fun MacrobenchmarkScope.visitTabs() {
    val home = awaitHomeTab()
    val reportsSelection = home.isSelected || home.parent?.isSelected == true
    for (label in listOf("Library", "Search", HOME)) {
        onElement { isTab(label) }.click()
        if (reportsSelection) {
            onElement { hasLabel(label) && (isSelected || parent?.isSelected == true) }
        }
        awaitTransition(label)
    }
}

private fun MacrobenchmarkScope.awaitTransition(label: String) {
    val result = waitForStableInActiveWindow(requireStableScreenshot = false)
    check(!result.isTimeout && result.node.packageName?.toString() == MOTIF_PACKAGE) {
        "Motif did not settle on $label"
    }
}
