package dev.send.matrix.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import dev.send.matrix.R
import java.io.File

/**
 * What Element Call has no sound of its own for, or none Samtal wants: a call being placed, and ringing at the other
 * end. Its joining, leaving, declined and unanswered sounds are replaced by resources of the same names.
 */
internal class CallTones(private val speaker: Speaker, private val soundsOn: () -> Boolean) {
    interface Speaker {
        fun placed()
        /** [clip] over and over, or the usual ringback without one. */
        fun ring(clip: File?)
        fun stop()
    }

    private var ringing = false

    fun placed() {
        if (soundsOn()) speaker.placed()
    }

    /** The other end rings, or has stopped to. It sounds whatever the settings say: without it the call seems dead. */
    fun ringing(now: Boolean, clip: () -> File? = { null }) {
        if (now == ringing) return
        ringing = now
        if (now) speaker.ring(clip()) else speaker.stop()
    }
}

/** Plays on the call's own stream, so it comes out of whatever the call does (earpiece, speaker, headset). */
internal class MediaSpeaker(private val context: Context) : CallTones.Speaker {
    private var ringback: MediaPlayer? = null

    override fun placed() {
        player { raw(R.raw.send_connecting) }?.apply {
            setOnCompletionListener { it.release() }
            start()
        }
    }

    override fun ring(clip: File?) {
        stop()
        // A clip that can't be played leaves the usual tone.
        ringback = (clip?.let { file -> player { setDataSource(file.path) } } ?: player { raw(R.raw.send_ringback) })?.apply {
            isLooping = true
            start()
        }
    }

    override fun stop() {
        ringback?.release()
        ringback = null
    }

    private fun MediaPlayer.raw(id: Int) = context.resources.openRawResourceFd(id).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }

    private fun player(source: MediaPlayer.() -> Unit): MediaPlayer? {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            player.source()
            player.prepare()
            player
        } catch (failure: Exception) {
            Log.w("CallTones", "Could not play a call tone", failure)
            player.release()
            null
        }
    }
}
