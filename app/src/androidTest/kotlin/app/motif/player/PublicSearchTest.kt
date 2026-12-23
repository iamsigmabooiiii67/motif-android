package app.motif.player

import android.content.ComponentName
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.motif.library.youtubeId
import app.motif.playback.MotifService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PublicSearchTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun findAndPlayOnePublicSongWithoutImportingAPlaylist() {
        val args = InstrumentationRegistry.getArguments()
        val query = args.getString("motif.searchQuery").orEmpty()
        val title = args.getString("motif.searchTitle").orEmpty()
        assumeTrue("Supply a public search query and expected title", query.isNotBlank() && title.isNotBlank())
        compose.openHome()
        val activity = compose.activity
        val model = compose.runOnUiThread { ViewModelProvider(activity)[PlayerViewModel::class.java] }
        val library = model.library
        val player = model.playback
        val existing = runBlocking { library.tracks.first().map { it.id }.toSet() }
        val token = SessionToken(activity, ComponentName(activity, MotifService::class.java))
        val connection = compose.runOnUiThread { MediaController.Builder(activity, token).buildAsync() }
        val controller = connection.get(15, TimeUnit.SECONDS)
        val volume = compose.runOnUiThread { controller.volume }
        var started = false
        try {
            assumeTrue("Use an empty test queue", compose.runOnUiThread { controller.mediaItemCount == 0 })
            if (existing.isEmpty()) compose.onNodeWithText("Find music").performScrollTo().performClick()
            else compose.onNode(hasText("Search") and hasClickAction()).performClick()
            compose.onNode(hasSetTextAction()).performTextInput(query)
            compose.onNode(hasSetTextAction()).performImeAction()
            val song = hasText(title, substring = true, ignoreCase = true) and hasClickAction()
            compose.waitUntil(60_000) {
                check(compose.onAllNodes(hasText("Retry")).fetchSemanticsNodes().isEmpty()) { "Online search failed" }
                compose.onAllNodes(song).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(existing, runBlocking { library.tracks.first().map { it.id }.toSet() })
            compose.runOnUiThread { controller.volume = 0f }
            compose.waitUntil(5_000) { compose.runOnUiThread { controller.volume == 0f } }
            started = true
            compose.onAllNodes(song)[0].performScrollTo().performClick()
            compose.waitUntil(90_000) {
                val state = player.state.value
                state.error?.let { throw AssertionError(it) }
                state.playing && !state.buffering && compose.runOnUiThread { player.positionMs() } > 1_200
            }
            val played = player.state.value.queue.single()
            assertTrue(played.title.contains(title, ignoreCase = true))
            assertTrue(played.youtubeId != null)
            player.toggle()
            compose.waitUntil(10_000) { !player.state.value.playing }
            val songs = runBlocking {
                withTimeout(10_000) { library.tracks.first { rows -> rows.any { it.id == played.id && it.lastPlayed > 0 } } }
            }
            assertEquals(existing + played.id, songs.map { it.id }.toSet())
        } finally {
            compose.runOnUiThread {
                if (started) {
                    controller.pause()
                    controller.clearMediaItems()
                }
                controller.volume = volume
                controller.release()
            }
        }
    }
}
