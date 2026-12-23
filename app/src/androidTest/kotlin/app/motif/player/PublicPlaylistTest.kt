package app.motif.player

import android.content.ComponentName
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.motif.download.YouTubeClient
import app.motif.library.youtubeId
import app.motif.playback.MotifService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PublicPlaylistTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun pasteSaveAndPlayOnline() {
        val link = InstrumentationRegistry.getArguments().getString("motif.publicPlaylist").orEmpty()
        assumeTrue("Supply an authorized public playlist URL to run the network check", link.isNotBlank())
        val id = requireNotNull(YouTubeClient.playlistId(link))
        compose.openHome()
        compose.onNodeWithText("Import").performScrollTo().performClick()
        val activity = compose.activity
        val model = compose.runOnUiThread { ViewModelProvider(activity)[PlayerViewModel::class.java] }
        val library = model.library
        val player = model.playback
        val source = "youtube:playlist:$id"
        assumeTrue(runBlocking { library.playlists.first().none { it.source == source } })
        val token = SessionToken(activity, ComponentName(activity, MotifService::class.java))
        val connection = compose.runOnUiThread { MediaController.Builder(activity, token).buildAsync() }
        val controller = connection.get(15, TimeUnit.SECONDS)
        val volume = compose.runOnUiThread { controller.volume }
        var started = false
        try {
            assumeTrue("Use a fresh debug install", compose.runOnUiThread { controller.mediaItemCount == 0 })
            val linkField = hasSetTextAction() and hasText("Playlist link")
            compose.waitUntil(15_000) { compose.onAllNodes(linkField).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(linkField).performTextInput(link)
            compose.onNodeWithText("Save playlist").performScrollTo().performClick()
            compose.waitUntil(90_000) {
                model.playlistLink.problem?.let { throw AssertionError(it) }
                compose.onAllNodes(hasText("Export M3U8")).fetchSemanticsNodes().isNotEmpty()
            }
            val playlist = runBlocking { library.playlists.first().single { it.source == source } }
            val entries = runBlocking { library.entries(playlist.id).first() }
            assertTrue(entries.isNotEmpty())
            assertTrue(entries.all { it.trackId?.startsWith("youtube:") == true && it.link?.contains("watch?v=") == true })
            // Change only the app's player gain. Never change the phone's media volume.
            compose.runOnUiThread { controller.volume = 0f }
            compose.waitUntil(5_000) { compose.runOnUiThread { controller.volume == 0f } }
            started = true
            compose.onNodeWithText("Play all").performScrollTo().performClick()
            compose.waitUntil(90_000) {
                val state = player.state.value
                state.error?.let { throw AssertionError(it) }
                state.playing && compose.runOnUiThread { player.positionMs() } > 1_200
            }
            assertEquals(entries.map { it.trackId }, player.state.value.queue.map { it.id })
            assertTrue(player.state.value.current?.youtubeId != null)
            player.toggle()
            compose.waitUntil(10_000) { !player.state.value.playing }
        } finally {
            compose.runOnUiThread {
                if (started) {
                    controller.pause()
                    controller.clearMediaItems()
                }
                controller.volume = volume
                controller.release()
            }
            runBlocking {
                library.playlists.first().singleOrNull { it.source == source }?.let { library.deletePlaylist(it.id) }
            }
        }
    }
}
