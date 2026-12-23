package inc.`fun`.joyride.skydive

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Microphone (16 kHz in) and speaker (24 kHz out) for Gemini Live. Runs only while active. */
internal class LiveAudio(
    private val useHardwareAec: Boolean = false,
    private val echoGateAecMs: Long = 60L,
    private val echoGateFallbackMs: Long = 250L,
    private val onChunk: (ByteArray, Int) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val speech = LinkedBlockingQueue<ByteArray>(64)
    @Volatile private var closed = false
    @Volatile var muted = false
    @Volatile private var paused = false
    @Volatile private var playUntil = 0L
    @Volatile private var flush = false

    /**
     * Releases AudioRecord while local voice-approval SpeechRecognizer listens so the
     * user's spoken passphrase stays strictly on-device and never collides with mic capture.
     */
    fun setPaused(value: Boolean) {
        paused = value
    }

    fun start() {
        Thread({ record() }, "Joy-mic").start()
        Thread({ play() }, "Joy-speaker").start()
    }

    fun enqueue(pcm: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        playUntil = maxOf(now, playUntil) + pcm.size / 48 // 24 kHz, 16-bit mono = 48 bytes per ms
        if (!speech.offer(pcm)) {
            speech.poll()
            speech.offer(pcm)
        }
    }

    fun interrupt() {
        speech.clear()
        playUntil = 0
        flush = true
    }

    fun close() {
        closed = true
        speech.clear()
    }

    @SuppressLint("MissingPermission")
    private fun record() {
        val size = maxOf(6400, AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
        val chunk = ByteArray(1280) // 40 ms
        while (!closed) {
            if (paused) {
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    return
                }
                continue
            }
            var mic: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var opened = false
            try {
                for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)) {
                    if (closed || paused) break
                    val candidate = AudioRecord(source, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
                    if (candidate.state != AudioRecord.STATE_INITIALIZED) {
                        candidate.release()
                        continue
                    }
                    mic = candidate
                    opened = true
                    var aecActive = false
                    if (useHardwareAec && AcousticEchoCanceler.isAvailable()) {
                        aec = runCatching {
                            AcousticEchoCanceler.create(candidate.audioSessionId)?.apply {
                                enabled = true
                                aecActive = enabled
                            }
                        }.getOrNull()
                    }
                    val gateMargin = if (aecActive) echoGateAecMs else echoGateFallbackMs
                    candidate.startRecording()
                    while (!closed && !paused) {
                        val n = candidate.read(chunk, 0, chunk.size)
                        if (n <= 0) throw IllegalStateException("mic read $n")
                        // Avoid feeding the assistant's own voice back into the microphone.
                        if (!muted && SystemClock.elapsedRealtime() > playUntil + gateMargin) onChunk(chunk, n)
                    }
                    break
                }
                if (!closed && !paused && !opened) {
                    onFailure("Microphone is unavailable.")
                    return
                }
            } catch (_: RuntimeException) {
                if (!closed && !paused) {
                    onFailure("Microphone stopped.")
                    return
                }
            } finally {
                runCatching { aec?.release() }
                try { mic?.stop() } catch (_: RuntimeException) {}
                mic?.release()
            }
        }
    }

    private fun play() {
        var track: AudioTrack? = null
        try {
            val bufferSize = maxOf(
                9600,
                AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT),
            )
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(24000)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                throw IllegalStateException("AudioTrack not initialized")
            }
            track.play()
            while (!closed) {
                val sound = speech.poll(200, TimeUnit.MILLISECONDS)
                if (flush) {
                    flush = false
                    track.pause()
                    track.flush()
                    track.play()
                }
                if (sound != null) {
                    val written = track.write(sound, 0, sound.size)
                    if (written < 0) Log.w("Joyride", "AudioTrack write error: $written")
                }
            }
        } catch (_: Exception) {
            if (!closed) onFailure("Speaker stopped.")
        } finally {
            try { track?.stop() } catch (_: RuntimeException) {}
            track?.release()
        }
    }
}
