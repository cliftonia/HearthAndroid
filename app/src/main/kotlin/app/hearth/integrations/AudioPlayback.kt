package app.hearth.integrations

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import app.hearth.domain.AudioPlaybackProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Plays clips of speech through the phone's speaker, one at a time.
 *
 * A clip that will not play is passed over in silence, so that one bad sentence does not end a reply.
 *
 * The phone is asked for its sound before a clip is played, for a short while, so that music is turned down under the
 * speech and a call is not talked over: a clip the phone will not give its sound to is passed over too. Losing the
 * sound to a call or to another player ends the clip, and a passing sound, such as a notification's, holds it until
 * the sound comes back. The sound is given up when playing is stopped, or a moment after a clip ends with no other
 * following it, so that music does not rise and fall between the sentences of one reply.
 */
fun AudioPlaybackProvider.Companion.live(context: Context): AudioPlaybackProvider {
    // The player in use, so that stopping can reach it from another coroutine.
    val current = AtomicReference<MediaPlayer?>(null)

    fun release(player: MediaPlayer) {
        current.compareAndSet(player, null)
        runCatching { player.release() }
    }

    val audio = context.getSystemService(AudioManager::class.java)
    val main = Handler(Looper.getMainLooper())
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    // Ends the clip in play before its time, as when a call takes the phone's sound.
    val cutShort = AtomicReference<(() -> Unit)?>(null)
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        // Speech turned down under another sound cannot be followed, so it waits for the other sound to pass.
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(
            { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> cutShort.get()?.invoke()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> current.get()?.let { player -> runCatching { player.pause() } }
                    AudioManager.AUDIOFOCUS_GAIN -> current.get()?.let { player -> runCatching { player.start() } }
                }
            },
            main,
        )
        .build()
    val letGo = Runnable { audio.abandonAudioFocusRequest(focus) }

    /** Asks the phone for its sound, or keeps hold of it between clips. `false` if it is not given, as during a call. */
    fun hold(): Boolean {
        main.removeCallbacks(letGo)
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    return AudioPlaybackProvider(
        play = { clip ->
            if (clip.isNotEmpty()) {
                // The player reads from a file; it is the app's own cache and is removed as soon as the clip ends.
                val file = withContext(Dispatchers.IO) { File.createTempFile("speech", ".mp3", context.cacheDir).apply { writeBytes(clip) } }
                try {
                    withContext(Dispatchers.Main) {
                        try {
                            if (hold()) {
                                suspendCancellableCoroutine { continuation ->
                                    val player = MediaPlayer()
                                    current.set(player)
                                    val end = {
                                        release(player)
                                        if (continuation.isActive) continuation.resume(Unit)
                                    }
                                    cutShort.set(end)
                                    continuation.invokeOnCancellation { release(player) }
                                    player.setAudioAttributes(attributes)
                                    player.setOnCompletionListener { end() }
                                    player.setOnErrorListener { _, _, _ ->
                                        end()
                                        true
                                    }
                                    try {
                                        player.setDataSource(file.path)
                                        player.prepare()
                                        player.start()
                                    } catch (failure: IOException) {
                                        end()
                                    }
                                }
                            }
                        } finally {
                            cutShort.set(null)
                            // The next clip of the same reply takes hold again before this comes due.
                            main.postDelayed(letGo, FOCUS_LINGER_MILLIS)
                        }
                    }
                } finally {
                    file.delete()
                }
            }
        },
        stop = {
            current.getAndSet(null)?.let { player -> runCatching { player.release() } }
            main.removeCallbacks(letGo)
            audio.abandonAudioFocusRequest(focus)
        },
    )
}

/** How long the phone's sound is kept after a clip ends, in milliseconds, in case another follows it. */
private const val FOCUS_LINGER_MILLIS = 1_000L
