package com.aura.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Speech to text with the phone's own recogniser (the same engine as the Google keyboard mic).
 * The recogniser stops at every pause, so this restarts it until Stop and sends each finished
 * piece (and live partial text) to the page as JSON. Call from the main thread.
 * [askMic] asks for the microphone permission; null means don't ask (the ringing screen).
 */
class Mic(
    private val act: ComponentActivity,
    private val sendJson: (String) -> Unit,
    private val askMic: (((Boolean) -> Unit) -> Unit)?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wanted = false
    private var finished = true
    private var lang = "en-IN"
    private var partial = ""
    private var errorsInARow = 0
    private var lastLevelAt = 0L

    fun available(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(act)
    } catch (e: Exception) {
        false
    }

    fun start(language: String) {
        if (!finished) {
            wanted = false
            finish(null)
        }
        lang = language.ifBlank { "en-IN" }
        if (ContextCompat.checkSelfPermission(act, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val ask = askMic
            if (ask == null) {
                send("error", "message" to "Microphone permission is off.", "code" to "permission")
                state("stopped")
                return
            }
            ask { granted ->
                if (granted) start(lang) else {
                    send("error", "message" to "Microphone permission is off. Allow it in Settings > Apps > Aura > Permissions.", "code" to "permission")
                    state("stopped")
                }
            }
            return
        }
        val r = try {
            if (available()) SpeechRecognizer.createSpeechRecognizer(act) else null
        } catch (e: Exception) {
            null
        }
        if (r == null) {
            send("error", "message" to "This phone has no speech recogniser. Use the mic on your keyboard instead.", "code" to "none")
            state("stopped")
            return
        }
        recognizer = r
        r.setRecognitionListener(listener)
        wanted = true
        finished = false
        errorsInARow = 0
        partial = ""
        state("listening")
        listen()
    }

    fun stop() {
        if (finished) return
        wanted = false
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
            // already stopped
        }
        handler.postDelayed({ finish(null) }, 1500)
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.packageName)
    }

    private fun listen() {
        if (!wanted || finished) return
        try {
            recognizer?.startListening(intent())
        } catch (e: Exception) {
            finish("The mic could not start.")
        }
    }

    private fun give(text: String?) {
        val t = text?.trim().orEmpty()
        if (t.isNotEmpty()) send("piece", "text" to t)
        partial = ""
    }

    private fun ended() {
        if (wanted) handler.postDelayed({ listen() }, 150) else finish(null)
    }

    private fun finish(problem: String?) {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        if (partial.isNotEmpty()) give(partial)
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            // already gone
        }
        recognizer = null
        if (problem != null) send("error", "message" to problem)
        state("stopped")
    }

    private fun state(s: String) = send("state", "state" to s)

    private fun send(kind: String, vararg kv: Pair<String, Any>) {
        val o = JSONObject().put("kind", kind)
        for ((k, v) in kv) o.put(k, v)
        sendJson(o.toString())
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            errorsInARow = 0
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            val now = SystemClock.uptimeMillis()
            if (now - lastLevelAt > 90) {
                lastLevelAt = now
                send("level", "level" to rmsdB.toDouble())
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            send("partial", "text" to partial)
        }

        override fun onResults(results: Bundle?) {
            give(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
            ended()
        }

        override fun onError(error: Int) {
            if (partial.isNotEmpty()) give(partial)
            if (!wanted) {
                finish(null)
                return
            }
            val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            val network = error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                error == SpeechRecognizer.ERROR_SERVER || error == 13 /* language pack not downloaded */
            when {
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    finish("Microphone permission is off.")
                    return
                }
                network && ++errorsInARow >= 2 -> {
                    finish("Voice typing needs internet, or your phone's offline speech pack. Get it in Aura Settings.")
                    return
                }
                !silence && !network && ++errorsInARow >= 4 -> {
                    finish("The mic stopped. Your words so far are saved.")
                    return
                }
            }
            handler.postDelayed({ listen() }, if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 600L else 250L)
        }
    }

    /** Asks the phone to download its offline speech pack for this language (Android 13+). */
    fun downloadPack(language: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return "On this phone, open Settings, search \"offline speech\" and download your language."
        }
        return try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(act)) {
                "This phone can't fetch it from here. Open Settings and search \"offline speech\"."
            } else {
                val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(act)
                r.triggerModelDownload(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, language))
                handler.postDelayed({
                    try {
                        r.destroy()
                    } catch (e: Exception) {
                        // already gone
                    }
                }, 8000)
                "Asked your phone to download the offline pack. It can take a few minutes on Wi-Fi."
            }
        } catch (e: Exception) {
            "Couldn't start the download. Open Settings and search \"offline speech\"."
        }
    }
}
