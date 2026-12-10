package com.aura.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Soothing sounds: plays a mix of up to three sounds (nature recordings made to loop, and noises made live) for as
 * long as wanted or until a sleep timer, fading out gently at the end. A foreground service, so it keeps going with
 * the screen locked. Pauses for calls and other apps' audio, and stops when an Aura alarm rings.
 */
class SoundService : Service(), AudioManager.OnAudioFocusChangeListener {

    companion object {
        const val CHANNEL = "aura_sounds_v1"
        private const val NOTIF = 4545
        private const val TAG = "Aura"
        const val ACTION_SET = "com.aura.app.SOUNDS_SET"
        const val ACTION_PAUSE = "com.aura.app.SOUNDS_PAUSE"
        const val ACTION_RESUME = "com.aura.app.SOUNDS_RESUME"
        const val ACTION_STOP = "com.aura.app.SOUNDS_STOP"
        const val SR = 44100
        private const val FADE_MS = 60_000L // the sleep timer fades out over the last minute
        const val MAX_LAYERS = 3

        val NAMES = linkedMapOf(
            "rain" to "Rain", "thunder" to "Thunderstorm", "ocean" to "Ocean", "stream" to "Stream", "forest" to "Forest",
            "night" to "Night", "wind" to "Wind", "white" to "White noise", "pink" to "Pink noise", "brown" to "Brown noise",
            "waves" to "Breathing waves", "tanpura" to "Tanpura",
        )

        @Volatile
        var current: SoundService? = null
            private set

        /** The app's page listens here: (type, json). Called on the main thread. */
        @Volatile
        var listener: ((String, String) -> Unit)? = null

        /** Plays this mix: {layers:[{id, vol}], timer: minutes (0 = until stopped), resetTimer}. */
        fun set(ctx: Context, cfg: String) {
            val i = Intent(ctx, SoundService::class.java).setAction(ACTION_SET).putExtra("cfg", cfg)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "could not start the sounds", e)
            }
        }

        /** An alarm is ringing: the sounds stop (fading quickly). */
        fun stopForAlarm() {
            val s = current ?: return
            s.main.post { s.stopSounds("alarm") }
        }

        fun state(): String = current?.stateJson()?.toString() ?: JSONObject().put("state", "stopped").toString()
    }

    val main = Handler(Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val mixer = SoundMixer(SR)
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private val pauseLock = Object()
    private val loader = Executors.newSingleThreadExecutor()
    private val loops = HashMap<String, AudioDecode.Pcm>()
    private val loading = HashSet<String>()
    private var want = LinkedHashMap<String, Float>() // what the page asked for: id -> volume

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var stopping = false
    @Volatile private var endsAt = 0L // when the sleep timer ends (0: no timer)
    @Volatile private var fadingOut = false
    private var leftWhenPaused = 0L
    private var timerMin = 0
    private var state = "stopped" // playing | paused | stopped
    private var focus: AudioFocusRequest? = null
    private var pausedByFocus = false
    private var ducked = false
    private var wake: PowerManager.WakeLock? = null
    private var generation = 0 // bumps each time playback starts, so a late stop can't end a new start

    private val minuteTick = object : Runnable {
        override fun run() {
            if (state == "playing") {
                notifyState()
                send()
            }
            if (state != "stopped") main.postDelayed(this, 30_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET -> {
                goForeground()
                val cfg = try {
                    JSONObject(intent.getStringExtra("cfg") ?: "{}")
                } catch (e: Exception) {
                    JSONObject()
                }
                apply(cfg)
            }
            ACTION_PAUSE -> pauseSounds()
            ACTION_RESUME -> resumeSounds()
            ACTION_STOP -> stopSounds("user")
        }
        if (state == "stopped" && !running) {
            stopForegroundCompat()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------------- the mix ----------------

    private fun apply(cfg: JSONObject) {
        val arr = cfg.optJSONArray("layers") ?: JSONArray()
        val next = LinkedHashMap<String, Float>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id in NAMES && next.size < MAX_LAYERS) next[id] = o.optDouble("vol", 0.8).toFloat().coerceIn(0f, 1f)
        }
        if (next.isEmpty()) {
            stopSounds("empty")
            return
        }
        val t = cfg.optInt("timer", timerMin).coerceIn(0, 12 * 60)
        if (stopping) teardown() // a sound was picked while the last one was fading out: start afresh
        val fresh = !running || state == "stopped"
        if (fresh || cfg.optBoolean("resetTimer") || t != timerMin) {
            timerMin = t
            endsAt = if (t > 0) System.currentTimeMillis() + t * 60_000L else 0L
            leftWhenPaused = if (t > 0) t * 60_000L else 0L
            fadingOut = false
        }
        for (id in want.keys - next.keys) mixer.remove(id)
        want = next
        for ((id, vol) in next) layer(id, vol)
        when {
            fresh -> startPlayback()
            paused -> resumeSounds()
            fadingOut && endsAt == 0L -> {
                fadingOut = false
                mixer.fadeTo(1f, 1.0)
            }
            fadingOut && endsAt - System.currentTimeMillis() > FADE_MS -> {
                fadingOut = false
                mixer.fadeTo(1f, 1.0)
            }
        }
        notifyState()
        send()
    }

    private fun layer(id: String, vol: Float) {
        when (id) {
            "white", "pink", "brown" -> mixer.set(id, { SoundMixer.Noise(id) }, vol)
            "wind" -> mixer.set(id, { SoundMixer.Wind(SR) }, vol)
            "waves" -> mixer.set(id, { SoundMixer.BreathWaves(SR) }, vol)
            else -> {
                val pcm = loops[id]
                if (pcm != null) {
                    mixer.set(id, { SoundMixer.Loop(pcm.data, pcm.channels, Math.random(), if (id == "tanpura") 0.78f else 1f) }, vol)
                } else if (loading.add(id)) {
                    val path = if (id == "tanpura") "www/audio/tanpura.ogg" else "www/audio/sounds/$id.ogg"
                    val t0 = System.currentTimeMillis()
                    loader.execute {
                        val p = AudioDecode.asset(this, path, SR)
                        main.post {
                            loading.remove(id)
                            if (p == null) {
                                Log.w(TAG, "sounds: $id could not be read")
                                want.remove(id)
                                if (want.isEmpty()) stopSounds("missing") else send("missing")
                                return@post
                            }
                            Log.i(TAG, "sounds: $id ready in ${System.currentTimeMillis() - t0} ms (${p.data.size / p.channels / SR} s)")
                            // keep at most four recordings in memory
                            if (loops.size >= 4) loops.keys.filter { it !in want }.take(loops.size - 3).forEach { loops.remove(it) }
                            loops[id] = p
                            val v = want[id]
                            if (v != null && state != "stopped") layer(id, v)
                            send()
                        }
                    }
                }
            }
        }
    }

    // ---------------- playing ----------------

    private fun startPlayback() {
        requestFocus()
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build(),
                )
                .setBufferSizeInBytes(max(minBuf, SR * 2 * 4 / 3)) // about a third of a second
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "sounds: no audio output", e)
            state = "stopped"
            send("unplayable")
            shutDown()
            return
        }
        track = t
        generation += 1
        running = true
        paused = false
        stopping = false
        state = "playing"
        mixer.fadeTo(1f, 2.0)
        t.play()
        thread = Thread({ render(t) }, "aura-sounds").also { it.start() }
        holdWake()
        main.removeCallbacks(minuteTick)
        main.postDelayed(minuteTick, 30_000)
        Log.i(TAG, "sounds started: ${want.keys.joinToString()} timer=$timerMin")
    }

    private fun render(t: AudioTrack) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val frames = 2048
        val buf = FloatArray(frames * 2)
        var wrote = 0L
        try {
            while (running) {
                if (paused && mixer.level <= 0f) {
                    t.pause()
                    synchronized(pauseLock) {
                        while (paused && running) pauseLock.wait(1000)
                    }
                    if (!running) break
                    t.play()
                }
                mixer.render(buf, frames)
                val w = t.write(buf, 0, frames * 2, AudioTrack.WRITE_BLOCKING)
                if (w < 0) {
                    Log.w(TAG, "sounds: write failed $w")
                    main.post { stopSounds("unplayable") }
                    break
                }
                wrote += frames
                if (wrote % (SR * 60L) < frames || (wrote >= SR * 10L && wrote - frames < SR * 10L)) {
                    Log.i(TAG, "sounds playing ${wrote / SR} s level=${"%.2f".format(mixer.level)} layers=${mixer.ids().joinToString()}")
                }
                val end = endsAt
                if (end > 0 && !paused) {
                    val now = System.currentTimeMillis()
                    if (!fadingOut && now >= end - min(FADE_MS, timerMin * 60_000L / 4)) {
                        fadingOut = true
                        mixer.fadeTo(0f, max(1.0, (end - now) / 1000.0))
                        main.post { notifyState() }
                    }
                    if (fadingOut && now >= end && mixer.level <= 0f) {
                        main.post { stopSounds("timer") }
                        break
                    }
                }
                if (stopping && mixer.level <= 0f) {
                    main.post { if (stopping) finish() }
                    break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "sounds stopped unexpectedly", e)
            main.post { stopSounds("unplayable") }
        }
    }

    fun pauseSounds() {
        if (state != "playing") return
        paused = true
        state = "paused"
        if (endsAt > 0) leftWhenPaused = max(0L, endsAt - System.currentTimeMillis())
        mixer.fadeTo(0f, 0.4)
        releaseWake()
        Log.i(TAG, "sounds paused")
        notifyState()
        send()
    }

    fun resumeSounds() {
        if (state != "paused") return
        requestFocus()
        pausedByFocus = false
        if (endsAt > 0) endsAt = System.currentTimeMillis() + max(leftWhenPaused, 5_000L)
        fadingOut = false
        paused = false
        state = "playing"
        mixer.fadeTo(if (ducked) 0.55f else 1f, 1.0)
        synchronized(pauseLock) { pauseLock.notifyAll() }
        holdWake()
        main.removeCallbacks(minuteTick)
        main.postDelayed(minuteTick, 30_000)
        Log.i(TAG, "sounds resumed")
        notifyState()
        send()
    }

    fun stopSounds(why: String) {
        if (state == "stopped" && !running) {
            shutDown()
            return
        }
        Log.i(TAG, "sounds stopped ($why)")
        val wasPaused = paused
        state = "stopped"
        send(why)
        if (!running || wasPaused) {
            finish()
            return
        }
        stopping = true
        mixer.fadeTo(0f, if (why == "timer") 0.05 else if (why == "alarm") 0.3 else 0.8)
        val gen = generation
        main.postDelayed({ if (stopping && generation == gen) finish() }, 2_500) // in case the player is stuck
    }

    private fun finish() {
        teardown()
        shutDown()
    }

    /** Stops the player thread and lets go of the audio output (the service itself stays). */
    private fun teardown() {
        running = false
        paused = false
        stopping = false
        synchronized(pauseLock) { pauseLock.notifyAll() }
        try {
            thread?.join(1_000)
        } catch (e: InterruptedException) {
            // ignore
        }
        thread = null
        try {
            track?.stop()
        } catch (e: Exception) {
            // ignore
        }
        track?.release()
        track = null
    }

    private fun shutDown() {
        main.removeCallbacks(minuteTick)
        abandonFocus()
        releaseWake()
        loops.clear()
        want.clear()
        state = "stopped"
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        synchronized(pauseLock) { pauseLock.notifyAll() }
        try {
            track?.release()
        } catch (e: Exception) {
            // ignore
        }
        track = null
        loader.shutdownNow()
        releaseWake()
        abandonFocus()
        if (current === this) current = null
        super.onDestroy()
    }

    private fun holdWake() {
        if (wake?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aura:sounds")
        w.setReferenceCounted(false)
        val ms = if (endsAt > 0) endsAt - System.currentTimeMillis() + 10 * 60_000L else 12 * 60 * 60_000L
        w.acquire(max(60_000L, ms))
        wake = w
    }

    private fun releaseWake() {
        try {
            wake?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // ignore
        }
        wake = null
    }

    // ---------------- audio focus: calls and other apps' audio pause the sounds ----------------

    private fun requestFocus(): Boolean {
        val am = getSystemService(AudioManager::class.java) ?: return false
        val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(this, main)
            .setWillPauseWhenDucked(false)
            .build()
        focus = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        val req = focus ?: return
        getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(req)
        focus = null
    }

    override fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> pauseSounds()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (state == "playing") {
                pauseSounds()
                pausedByFocus = true
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (state == "playing") {
                ducked = true
                mixer.fadeTo(0.55f, 0.3)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (ducked) {
                    ducked = false
                    if (state == "playing") mixer.fadeTo(1f, 0.6)
                }
                if (pausedByFocus && state == "paused") resumeSounds()
            }
        }
    }

    // ---------------- notification and page ----------------

    private fun title(): String = want.keys.mapNotNull { NAMES[it] }.joinToString(" · ").ifBlank { "Sounds" }

    private fun text(): String {
        if (state == "paused") return "Paused" + if (endsAt > 0) " · ${ceil(leftWhenPaused / 60_000.0).toInt()} min left" else ""
        if (endsAt <= 0) return "Playing"
        val left = endsAt - System.currentTimeMillis()
        return if (fadingOut || left <= 60_000) "Fading out…" else "Stops in ${ceil(left / 60_000.0).toInt()} min"
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_sounds), NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        ch.setSound(null, null)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    private fun servicePI(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, SoundService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this, 9,
            Intent(this, MainActivity::class.java).putExtra("go", "sounds")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_aura)
            .setColor(0xFFFFB35E.toInt())
            .setContentTitle(title())
            .setContentText(text())
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(true)
        if (state == "paused") b.addAction(0, "Resume", servicePI(ACTION_RESUME)) else b.addAction(0, "Pause", servicePI(ACTION_PAUSE))
        b.addAction(0, "Stop", servicePI(ACTION_STOP))
        return b.build()
    }

    private fun goForeground() {
        ensureChannel()
        ServiceCompat.startForeground(this, NOTIF, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun notifyState() {
        if (state == "stopped") return
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF, build())
        } catch (e: SecurityException) {
            // notifications are off; the sounds still play
        }
    }

    private fun stopForegroundCompat() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // ignore
        }
    }

    fun stateJson(): JSONObject {
        val layers = JSONArray()
        for ((id, v) in want) layers.put(JSONObject().put("id", id).put("vol", v.toDouble()))
        val o = JSONObject().put("state", state).put("layers", layers).put("timer", timerMin)
            .put("loading", JSONArray(loading.toList()))
        if (endsAt > 0) o.put("endsAt", endsAt).put("left", if (state == "paused") leftWhenPaused else max(0L, endsAt - System.currentTimeMillis()))
        if (fadingOut) o.put("fading", true)
        return o
    }

    private fun send(why: String? = null) {
        val o = stateJson()
        if (why != null) o.put("why", why)
        val l = listener ?: return
        main.post { l("sounds", o.toString()) }
    }
}
