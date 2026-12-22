package app.motif.player

import android.content.ContentUris
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import app.motif.library.Track
import app.motif.playback.Playback
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
class PlaybackFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun visible(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun indexedWavPlaysInBackgroundPausesSeeksAndLeavesQueue() {
        val home = (hasText("Home") or hasContentDescription("Home")) and hasClickAction()
        val welcome = hasText("Open Motif") and hasClickAction()
        compose.waitUntil(15_000) { visible(home) || visible(welcome) }
        if (visible(welcome)) {
            compose.onNode(welcome).performScrollTo().performClick()
            compose.waitUntil(15_000) { visible(home) }
        }

        val activity = compose.activity
        val model = compose.runOnUiThread { ViewModelProvider(activity)[PlayerViewModel::class.java] }
        val playback = model.playback
        withIndexedWav(model) { track ->
            try {
                playback.play(listOf(track))
                verifyPlayback(playback, track)
            } finally {
                val slot = playback.state.value.queue.indexOfFirst { it.id == track.id }
                if (slot >= 0) {
                    playback.remove(slot)
                    compose.waitUntil(10_000) { playback.state.value.queue.none { it.id == track.id } }
                }
            }
            assertTrue(playback.state.value.queue.isEmpty())
            assertFalse(playback.state.value.playing)
            compose.waitUntil(10_000) { !visible(hasContentDescription("Play")) }
        }
    }

    private fun verifyPlayback(playback: Playback, track: Track) {
        // The playing UI requests a frame continuously. Read the controller without waiting for Compose idle.
        fun position() = compose.runOnUiThread { playback.positionMs() }
        fun ready(playing: Boolean): Boolean {
            val state = playback.state.value
            return state.current?.id == track.id && state.playing == playing && !state.buffering && state.error == null
        }
        fun awaitProgress() {
            val start = position()
            compose.waitUntil(10_000) { ready(true) && position() >= start + 1_000L }
        }

        compose.waitUntil(15_000) { ready(true) }
        awaitProgress()
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            awaitProgress()
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }

        playback.toggle()
        compose.waitUntil(10_000) { ready(false) }
        val play = hasContentDescription("Play") and hasClickAction()
        compose.waitUntil(10_000) { visible(play) }
        compose.onNode(play).assertIsDisplayed()

        val target = if (position() < 15_000L) 22_000L else 8_000L
        val range = (target - 200L)..(target + 200L)
        playback.seek(target)
        // A controller can report the requested position before the service completes the seek.
        var lastUnsettled = SystemClock.elapsedRealtime()
        compose.waitUntil(10_000) {
            val now = SystemClock.elapsedRealtime()
            if (!ready(false) || position() !in range) lastUnsettled = now
            now - lastUnsettled >= 750L
        }
    }

    private fun withIndexedWav(model: PlayerViewModel, test: (Track) -> Unit) {
        val resolver = compose.activity.applicationContext.contentResolver
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, "MotifQA-${UUID.randomUUID()}.wav")
            put(Media.MIME_TYPE, "audio/wav")
            put(Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/MotifQA/")
            put(Media.IS_PENDING, 1)
        }
        val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val entry: Flow<Track?>
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(silentWav()) }
            val published = ContentValues().apply { put(Media.IS_PENDING, 0) }
            assertEquals(1, resolver.update(uri, published, null, null))
            // MusicScanner indexes the combined external collection, even for files on the primary volume.
            val indexedUri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, ContentUris.parseId(uri)).toString()
            entry = model.library.tracks.map { tracks -> tracks.firstOrNull { it.uri == indexedUri } }
            model.scanner.refresh()
            val track = runBlocking { withTimeoutOrNull(30_000) { entry.filterNotNull().first() } }
                ?: throw AssertionError("Scanner did not index $uri: ${model.scanner.status.value}")
            test(track)
        } finally {
            assertEquals(1, resolver.delete(uri, null, null))
            model.scanner.refresh()
        }
        runBlocking { withTimeout(15_000) { entry.first { it == null } } }
    }

    private fun silentWav(): ByteArray {
        val sampleRate = 16_000
        val bytesPerSecond = sampleRate * 2
        val dataSize = 30 * bytesPerSecond
        return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(bytesPerSecond)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
        }.array()
    }
}
