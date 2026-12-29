package inc.`fun`.joyride

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Explicit one-shot offline speech only. No default/cloud recognizer and no background mic. */
internal class NvidiaSpeech(
    private val activity: Activity,
    private val onTranscript: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val isForeground: () -> Boolean = { activity.hasWindowFocus() },
    private val onRms: (Float) -> Unit = {},
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var closed = false
    private var pendingRead: String? = null
    private val expires = Runnable { stop(); onStatus("Microphone stopped. Tap to speak again.") }

    fun start() {
        if (closed || activity.isFinishing || activity.isDestroyed || !isForeground()) {
            onStatus("Return to Joyride to speak."); return
        }
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onStatus("Enable microphone permission, then tap to speak."); return
        }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
            onStatus("Offline speech recognition is unavailable. Type your command instead."); return
        }
        stop(); tts?.stop(); pendingRead = null
        try {
            val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { if (recognizer === engine) onStatus("Listening on device…") }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) {
                    if (recognizer === engine && isForeground() && rmsdB.isFinite()) onRms(rmsdB)
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { if (recognizer === engine) onStatus("Recognizing on device…") }
                override fun onError(error: Int) {
                    if (recognizer !== engine) return
                    stop(); onStatus("Offline speech unavailable or not understood. Type or try again.")
                }
                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    stop()
                    if (text.isNotEmpty() && isForeground()) {
                        onTranscript(text.take(8000)); onStatus("Review the transcript before sending.")
                    } else onStatus("No speech recognized. Type or try again.")
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            onStatus("Starting offline microphone…")
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
            main.postDelayed(expires, 20_000)
        } catch (_: RuntimeException) {
            stop(); onStatus("Offline speech recognition is unavailable. Type instead.")
        }
    }
    fun stop() {
        main.removeCallbacks(expires)
        val old = recognizer; recognizer = null
        onRms(-20f)
        old?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        tts?.stop(); pendingRead = null
    }
    fun speak(text: String) {
        if (closed || activity.isFinishing || activity.isDestroyed || !isForeground()) return
        stop()
        pendingRead = text.take(3500)
        if (tts != null && ready) return speakPending()
        if (tts == null) {
            tts = TextToSpeech(activity.applicationContext) { status ->
                main.post {
                    if (closed) return@post
                    if (status != TextToSpeech.SUCCESS) {
                        pendingRead = null; onStatus("Offline voice output is unavailable."); return@post
                    }
                    ready = true; speakPending()
                }
            }
        }
    }
    private fun speakPending() {
        val text = pendingRead ?: return
        pendingRead = null
        if (closed || !isForeground()) return
        val engine = tts ?: return
        val locale = if (text.any { it.code in 0x0900..0x097f }) Locale.forLanguageTag("hi-IN") else Locale.getDefault()
        val voice = engine.voices?.filter { !it.isNetworkConnectionRequired && "notInstalled" !in it.features &&
            it.locale.language == locale.language }?.maxByOrNull { it.quality }
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS || engine.voice?.isNetworkConnectionRequired != false) {
            onStatus("No installed offline voice for this language. The text reply is available."); return
        }
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nvidia_read") != TextToSpeech.SUCCESS)
            onStatus("Could not read aloud. The text reply is available.")
    }
    override fun close() {
        closed = true; stop(); tts?.shutdown(); tts = null; ready = false
    }
}
