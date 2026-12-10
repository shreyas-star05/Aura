package com.aura.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * The wake-up routine: a soft bell, music fading in, the voice reading each line (with the line
 * lighting up on screen), then the "say / type / tap" step. While nobody responds it reads the
 * lines again, a little louder each time. Also used for in-app previews (ringing = false).
 * Everything runs on the main thread; public methods can be called from any thread.
 */
class Routine(
    private val ctx: Context,
    val lines: List<Pair<String, String>>,
    alarm: JSONObject,
    private val ringing: Boolean,
    private val musicVol: Float,
    private val onEvent: (String, JSONObject) -> Unit,
) {
    private sealed class Step {
        class Sfx(val name: String, val vol: Float) : Step()
        class Prompt(val key: String) : Step()
        class Line(val index: Int) : Step()
        class Wait(val ms: Long) : Step()
        class Mark(val phase: String, val line: Int) : Step()
    }

    private val main = Handler(Looper.getMainLooper())
    private val affirm = alarm.optBoolean("affirm", true)
    private val source = alarm.optString("source", "ai")
    private val voice = alarm.optString("voice", "heart").ifBlank { "heart" }
    private val music = alarm.optString("music", "dawn")
    private val stopHow = alarm.optString("stop", "speak")
    private val gentle = alarm.optBoolean("gentle", true)
    private val vibrate = alarm.optBoolean("vibrate", true)
    private val bell = !alarm.optBoolean("noBell", false)
    private val prompts = source != "mine" && !alarm.optBoolean("noPrompts", false)

    @Volatile var phase = "start"
        private set
    @Volatile var line = -1
        private set

    private val queue = ArrayDeque<Step>()
    private var stopped = false
    private var holding = false
    private var speaking = false
    private var waitingNext = false
    private var musicPlayer: MediaPlayer? = null
    private var clip: MediaPlayer? = null
    private var clipVol = 1f
    private var blipPlayer: MediaPlayer? = null
    private val t0 = SystemClock.uptimeMillis()
    private var phaseAt = t0
    private var lastActive = 0L
    private var boost = 0f
    private var master = 1f
    private var fade = 1f
    private var fadingOut = false
    private var afterFade: (() -> Unit)? = null
    private var onFinished: (() -> Unit)? = null
    private var vibrating = false

    private var tts: TextToSpeech? = null
    private var ttsState = 0 // 0 none, 1 starting, 2 ready, 3 failed
    private var ttsPending: Pair<String, () -> Unit>? = null
    private var ttsCont: (() -> Unit)? = null

    private val nextRunnable = Runnable {
        waitingNext = false
        next()
    }

    // ---------------- public ----------------

    fun start() = main.post {
        if (affirm) startMusic() else startTone()
        queue.addAll(pass(first = true))
        if (!affirm) setPhase("respond", -1)
        main.post(ticker)
        next()
    }

    fun userActive() = main.post { lastActive = SystemClock.uptimeMillis() }

    /** While the mic listens, the voice pauses and the music goes quiet so the phone hears you. */
    fun setListening(on: Boolean) = main.post {
        if (stopped || on == holding) return@post
        holding = on
        lastActive = SystemClock.uptimeMillis()
        if (on) {
            main.removeCallbacks(nextRunnable)
            clip?.let {
                try {
                    if (it.isPlaying) it.pause()
                } catch (e: Exception) {
                    // not started yet
                }
            }
            if (ttsCont != null) {
                try {
                    tts?.stop()
                } catch (e: Exception) {
                    // already quiet
                }
            }
        } else {
            val c = clip
            val tc = ttsCont
            when {
                c != null -> try {
                    c.start()
                } catch (e: Exception) {
                    next()
                }
                tc != null -> {
                    ttsCont = null
                    speaking = false
                    tc()
                }
                waitingNext || !speaking -> {
                    waitingNext = false
                    next()
                }
            }
        }
    }

    /** A short chime, e.g. when a line you said back is accepted. */
    fun blip(name: String, vol: Float) = main.post {
        if (stopped) return@post
        try {
            blipPlayer?.release()
        } catch (e: Exception) {
            // ignore
        }
        blipPlayer = player(asset = "audio/sfx/$name.m4a", file = null, speech = false)?.apply {
            setVolume(vol, vol)
            setOnPreparedListener { it.start() }
            prepareAsync()
        }
    }

    /** Lines are done: success chime, a kind word, music fades out, then [done]. */
    fun complete(done: () -> Unit) = main.post {
        if (stopped) return@post
        onFinished = done
        queue.clear()
        main.removeCallbacks(nextRunnable)
        waitingNext = false
        holding = false
        releaseClip()
        stopVibrate()
        setPhase("done", -1)
        queue.add(Step.Sfx("success", 0.8f))
        if (prompts && affirm) queue.add(Step.Prompt("p_done"))
        if (!affirm) musicPlayer?.let { releasePlayer(it); musicPlayer = null }
        next()
    }

    fun stop() = main.post { stopNow() }

    // ---------------- steps ----------------

    private fun pass(first: Boolean): List<Step> {
        val s = mutableListOf<Step>()
        if (!affirm) return s
        if (first && bell) {
            s += Step.Sfx("bell", 0.85f)
            s += Step.Wait(if (ringing) 3500 else 1200)
        }
        if (prompts) {
            s += Step.Mark("intro", -1)
            s += Step.Prompt(if (first) "p_intro" else "p_again")
            s += Step.Wait(900)
            if (first) {
                s += Step.Prompt("p_lines")
                s += Step.Wait(700)
            }
        }
        for (i in lines.indices) {
            s += Step.Mark("reading", i)
            s += Step.Sfx("tick", 0.35f)
            s += Step.Wait(250)
            s += Step.Line(i)
            s += Step.Wait(if (i == lines.lastIndex) 1200 else 2200)
        }
        s += Step.Mark("respond", -1)
        if (prompts) {
            s += Step.Prompt(
                when (stopHow) {
                    "type" -> "p_type"
                    "button" -> "p_tap"
                    else -> "p_say"
                },
            )
        }
        return s
    }

    private fun next() {
        if (stopped || holding) return
        val s = queue.removeFirstOrNull()
        if (s == null) {
            idle()
            return
        }
        when (s) {
            is Step.Sfx -> playClip("asset:audio/sfx/${s.name}.m4a", s.vol) { next() }
            is Step.Wait -> {
                waitingNext = true
                main.postDelayed(nextRunnable, s.ms)
            }
            is Step.Mark -> {
                setPhase(s.phase, s.line)
                next()
            }
            is Step.Prompt -> playClip("asset:audio/voice/$voice/${s.key}.m4a", 1f) { next() }
            is Step.Line -> speakLine(s.index) { next() }
        }
    }

    private fun idle() {
        if (phase == "done") {
            fadeOutThen {
                stopNow()
                onFinished?.invoke()
            }
            return
        }
        if (!ringing) {
            setPhase("end", -1)
            fadeOutThen { stopNow() }
            return
        }
        val now = SystemClock.uptimeMillis()
        val since = now - maxOf(lastActive, phaseAt)
        val window = if (affirm) 45_000L else 60_000L
        if (since >= window) {
            // Nobody answered: go again, a little louder.
            boost = (boost + 0.2f).coerceAtMost(0.7f)
            if (affirm) queue.addAll(pass(first = false))
            phaseAt = now
            next()
        } else {
            waitingNext = true
            main.postDelayed(nextRunnable, window - since)
        }
    }

    private fun setPhase(p: String, l: Int) {
        phase = p
        line = l
        phaseAt = SystemClock.uptimeMillis()
        onEvent("phase", JSONObject().put("phase", p).put("line", l))
    }

    // ---------------- audio ----------------

    private fun attrs(speech: Boolean): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (ringing) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA)
        .setContentType(if (speech) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private fun player(asset: String?, file: String?, speech: Boolean): MediaPlayer? {
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(attrs(speech))
            if (asset != null) {
                ctx.assets.openFd(asset).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            } else {
                mp.setDataSource(file ?: "")
            }
            mp
        } catch (e: Exception) {
            Log.w(TAG, "can't open ${asset ?: file}", e)
            releasePlayer(mp)
            null
        }
    }

    private fun releasePlayer(mp: MediaPlayer) {
        try {
            mp.stop()
        } catch (e: Exception) {
            // not started
        }
        try {
            mp.release()
        } catch (e: Exception) {
            // already released
        }
    }

    private fun startMusic() {
        if (music == "none" || music.isBlank()) return
        val mp = player(asset = "audio/music/$music.ogg", file = null, speech = false) ?: return
        mp.isLooping = true
        mp.setVolume(0f, 0f)
        mp.setOnPreparedListener { if (!stopped) it.start() }
        mp.setOnErrorListener { _, w, x ->
            Log.w(TAG, "music error $w/$x")
            true
        }
        musicPlayer = mp
        mp.prepareAsync()
    }

    /** "Wake with affirmations" off: the phone's normal alarm sound. */
    private fun startTone() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs(false))
            if (uri != null) mp.setDataSource(ctx, uri) else ctx.assets.openFd("audio/sfx/bell.m4a").use {
                mp.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener { if (!stopped) it.start() }
            musicPlayer = mp
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "tone failed", e)
            releasePlayer(mp)
        }
    }

    private fun playClip(src: String, vol: Float, cont: () -> Unit) {
        releaseClip()
        val asset = if (src.startsWith("asset:")) src.substring(6) else null
        val file = if (src.startsWith("file:")) src.substring(5) else null
        val mp = player(asset, file, speech = true)
        if (mp == null) {
            main.post { if (!stopped) cont() }
            return
        }
        clip = mp
        clipVol = vol
        var finished = false
        val finish = {
            if (!finished) {
                finished = true
                if (clip === mp) releaseClip()
                if (!stopped) cont()
            }
        }
        mp.setOnPreparedListener { p ->
            if (clip === p && !stopped) {
                val v = (master * clipVol * fade).coerceIn(0f, 1f)
                p.setVolume(v, v)
                speaking = true
                if (!holding) p.start()
            }
        }
        mp.setOnCompletionListener { main.post { finish() } }
        mp.setOnErrorListener { _, w, x ->
            Log.w(TAG, "clip error $w/$x $src")
            main.post { finish() }
            true
        }
        try {
            mp.prepareAsync()
        } catch (e: Exception) {
            main.post { finish() }
        }
    }

    private fun releaseClip() {
        val c = clip ?: return
        clip = null
        speaking = false
        releasePlayer(c)
    }

    private fun speakLine(i: Int, cont: () -> Unit) {
        val (id, text) = lines[i]
        val src = when {
            source == "mine" -> Store.recFile(ctx, id).takeIf { it.exists() }?.let { "file:${it.path}" }
            Store.isBuiltin(id) -> "asset:audio/voice/$voice/$id.m4a"
            else -> Store.ttsFile(ctx, voice, id).takeIf { it.exists() }?.let { "file:${it.path}" }
        }
        if (src != null) playClip(src, 1f, cont) else sysSpeak(text, cont)
    }

    /** Backup voice: the phone's own text-to-speech, if a line has no audio yet. */
    private fun sysSpeak(text: String, cont: () -> Unit) {
        when (ttsState) {
            0 -> {
                ttsState = 1
                ttsPending = text to cont
                tts = TextToSpeech(ctx.applicationContext) { st ->
                    main.post {
                        ttsState = if (st == TextToSpeech.SUCCESS) 2 else 3
                        val p = ttsPending
                        ttsPending = null
                        if (p != null && !stopped) sysSpeak(p.first, p.second)
                    }
                }
            }
            1 -> ttsPending = text to cont
            2 -> {
                val t = tts ?: return cont()
                val uid = "u${SystemClock.uptimeMillis()}"
                ttsCont = cont
                speaking = true
                t.setAudioAttributes(attrs(true))
                t.setSpeechRate(0.85f)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        main.post { if (utteranceId == uid) ttsDone() }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        main.post { if (utteranceId == uid) ttsDone() }
                    }
                })
                val params = Bundle()
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, (master * fade).coerceIn(0.15f, 1f))
                if (t.speak(text, TextToSpeech.QUEUE_FLUSH, params, uid) != TextToSpeech.SUCCESS) ttsDone()
            }
            else -> main.post { if (!stopped) cont() }
        }
    }

    private fun ttsDone() {
        speaking = false
        if (holding) return // resumed by setListening(false)
        val c = ttsCont ?: return
        ttsCont = null
        if (!stopped) c()
    }

    private fun fadeOutThen(then: () -> Unit) {
        afterFade = then
        fadingOut = true
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (stopped) return
            val now = SystemClock.uptimeMillis()
            val el = now - t0
            val ramp = if (ringing && gentle) (0.2f + 0.8f * el / 60_000f).coerceAtMost(1f) else 1f
            master = (ramp + boost).coerceAtMost(1f)
            if (fadingOut) {
                fade -= 0.045f
                if (fade <= 0f) {
                    fade = 0f
                    fadingOut = false
                    val c = afterFade
                    afterFade = null
                    c?.invoke()
                    if (stopped) return
                }
            }
            val musicIn = (el / 6000f).coerceAtMost(1f)
            val mv = when {
                holding -> 0f
                !affirm -> master * fade
                else -> master * musicVol * musicIn * fade * (if (speaking) 0.55f else 1f)
            }
            try {
                musicPlayer?.setVolume(mv, mv)
            } catch (e: Exception) {
                // not ready
            }
            val cv = (master * clipVol * fade).coerceIn(0f, 1f)
            try {
                clip?.setVolume(cv, cv)
            } catch (e: Exception) {
                // not ready
            }
            if (ringing && vibrate) {
                val quietFor = now - maxOf(lastActive, t0)
                if (!vibrating && el > 25_000 && quietFor > 20_000 && phase != "done") startVibrate()
                else if (vibrating && (quietFor < 2_000 || phase == "done")) stopVibrate()
            }
            main.postDelayed(this, 120)
        }
    }

    private fun vibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Vibrator::class.java)
        }
    } catch (e: Exception) {
        null
    }

    private fun startVibrate() {
        vibrating = true
        try {
            @Suppress("DEPRECATION")
            vibrator()?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 450, 1600), 0),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    private fun stopVibrate() {
        if (!vibrating) return
        vibrating = false
        try {
            vibrator()?.cancel()
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun stopNow() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(nextRunnable)
        main.removeCallbacks(ticker)
        queue.clear()
        stopVibrate()
        releaseClip()
        musicPlayer?.let { releasePlayer(it) }
        musicPlayer = null
        blipPlayer?.let { releasePlayer(it) }
        blipPlayer = null
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            // ignore
        }
        tts = null
        onEvent("stopped", JSONObject())
    }

    fun linesJson(): JSONArray = JSONArray(lines.map { it.second })

    fun ids(): List<String> = lines.map { it.first }

    companion object {
        private const val TAG = "Aura"
    }
}
