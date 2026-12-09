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
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Jaap with a singer's recording: plays the file again and again and counts the chants by itself from
 * where the recording is, so nobody has to tap. A foreground service, so locking the screen doesn't
 * stop it. Stops with a bell when the chosen count is reached and leaves the count for the app as a
 * 'jaap' action (the app adds it to today's and all-time totals).
 *
 * The file is the user's own, picked on the phone and kept in the app's private storage (files/chants).
 */
class ChantService : Service(), AudioManager.OnAudioFocusChangeListener {

    companion object {
        const val CHANNEL = "aura_chant_v1"
        private const val NOTIF = 4343
        private const val NOTIF_DONE = 4344
        private const val TAG = "Aura"
        const val ACTION_PLAY = "com.aura.app.CHANT_PLAY"
        const val ACTION_PAUSE = "com.aura.app.CHANT_PAUSE"
        const val ACTION_RESUME = "com.aura.app.CHANT_RESUME"
        const val ACTION_STOP = "com.aura.app.CHANT_STOP"

        @Volatile
        var current: ChantService? = null
            private set

        /** The app's page listens here: (type, json). Called on the main thread. */
        @Volatile
        var listener: ((String, String) -> Unit)? = null

        fun dir(ctx: Context) = File(ctx.filesDir, "chants")

        fun play(ctx: Context, cfg: String) {
            val i = Intent(ctx, ChantService::class.java).setAction(ACTION_PLAY).putExtra("cfg", cfg)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "could not start the chant player", e)
            }
        }

        fun state(): String = current?.stateJson()?.toString() ?: JSONObject().put("state", "idle").toString()
    }

    private val main = Handler(Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var player: MediaPlayer? = null
    private var bell: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var pausedByFocus = false

    private var id = ""
    private var title = "Jaap"
    private var startMs = 0 // where the chanting starts in the file
    private var endMs = 0 // and where it ends
    private var per = 1 // chants between those two points
    private var target = 108
    private var base = 0 // count before this session
    private var skip = 0 // chants skipped in the first pass, to carry on from where the count was
    private var loops = 0
    private var count = 0
    private var saved = 0 // count already handed to the app
    private var frac = 0.0
    private var state = "idle" // playing | paused | done | stopped

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            if (state == "playing") main.postDelayed(this, 200)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val cfg = try {
                    JSONObject(intent.getStringExtra("cfg") ?: "{}")
                } catch (e: Exception) {
                    JSONObject()
                }
                title = cfg.optString("title").ifBlank { "Jaap" }
                goForeground("Starting…")
                begin(cfg)
            }
            ACTION_PAUSE -> pauseChant()
            ACTION_RESUME -> resumeChant()
            ACTION_STOP -> stopChant("user")
        }
        if (state == "idle") stopSelf() // a stale notification button with nothing playing
        return START_NOT_STICKY
    }

    // ---------------- playing ----------------

    private fun begin(c: JSONObject) {
        releasePlayer()
        id = c.optString("id")
        val f = File(dir(this), c.optString("file"))
        if (id.isEmpty() || !f.exists() || f.parentFile?.canonicalPath != dir(this).canonicalPath) {
            fail("missing")
            return
        }
        per = c.optInt("per", 1).coerceIn(1, 100_000)
        target = c.optInt("target", 108).coerceIn(1, 100_000)
        base = c.optInt("startCount", 0).coerceIn(0, target - 1)
        skip = base % per
        loops = 0
        count = base
        saved = base
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK) // keeps counting with the screen off
            mp.setDataSource(f.path)
            mp.prepare()
        } catch (e: Exception) {
            Log.w(TAG, "chant file won't play", e)
            mp.release()
            fail("unplayable")
            return
        }
        val dur = mp.duration
        startMs = (c.optDouble("start", 0.0) * 1000).toInt().coerceIn(0, max(0, dur - 500))
        val end = c.optDouble("end", 0.0)
        endMs = (if (end > 0) (end * 1000).toInt() else dur).coerceIn(min(dur, startMs + 500), dur)
        mp.setOnCompletionListener { passEnded() }
        mp.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "chant player error $what/$extra")
            stopChant("error")
            true
        }
        player = mp
        // A "108 times" file with some already done: start at the next chant in the file.
        val span = endMs - startMs
        mp.seekTo(startMs + (span.toLong() * skip / per).toInt())
        frac = skip.toDouble() / per
        if (!requestFocus()) Log.w(TAG, "chant: audio focus not granted, playing anyway")
        mp.start()
        state = "playing"
        Log.i(TAG, "chant started: $id per=$per target=$target from=$base")
        notifyProgress()
        send()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    private fun tick() {
        val mp = player ?: return
        if (state != "playing") return
        val pos = try {
            mp.currentPosition
        } catch (e: Exception) {
            return
        }
        if (endMs < mp.duration - 60 && pos >= endMs) {
            passEnded()
            return
        }
        frac = ((pos - startMs).toDouble() / max(1, endMs - startMs)).coerceIn(0.0, 1.0)
        setCount(base - skip + floor((loops + frac) * per).toInt())
        if (state == "playing") send()
    }

    /** One pass through the chanting part of the file is over: go round again unless the count is done. */
    private fun passEnded() {
        if (state != "playing") return
        loops += 1
        frac = 0.0
        setCount(base - skip + loops * per)
        if (state != "playing") return
        try {
            player?.seekTo(startMs)
            player?.start()
        } catch (e: Exception) {
            Log.w(TAG, "chant loop", e)
        }
        send()
    }

    private fun setCount(n: Int) {
        if (n <= count) return
        count = min(n, target)
        Log.i(TAG, "chant count $count/$target")
        if (count >= target) {
            done()
            return
        }
        val mala = min(target, 108)
        if (count % mala == 0) ringBell()
        notifyProgress()
    }

    private fun done() {
        state = "done"
        try {
            player?.pause()
        } catch (e: Exception) {
            // ignore
        }
        main.removeCallbacks(ticker)
        Log.i(TAG, "chant done count=$count")
        ringBell()
        saveCount()
        send()
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(NOTIF_DONE, build("$count complete ✦", ongoing = false))
        } catch (e: SecurityException) {
            // notifications are off
        }
        // Let the bell ring out, then let go.
        main.postDelayed({ shutDown() }, 6000)
    }

    fun pauseChant() {
        if (state != "playing") return
        try {
            player?.pause()
        } catch (e: Exception) {
            // ignore
        }
        state = "paused"
        main.removeCallbacks(ticker)
        notifyProgress()
        send()
    }

    fun resumeChant() {
        if (state != "paused") return
        pausedByFocus = false
        requestFocus()
        try {
            player?.start()
        } catch (e: Exception) {
            Log.w(TAG, "chant resume", e)
            return
        }
        state = "playing"
        notifyProgress()
        send()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    fun stopChant(why: String) {
        if (state == "idle" || state == "stopped") {
            shutDown()
            return
        }
        if (state != "done") {
            saveCount()
            state = "stopped"
            Log.i(TAG, "chant stopped ($why) at $count")
            send(why)
        }
        shutDown()
    }

    private fun fail(why: String) {
        state = "stopped"
        send(why)
        shutDown()
    }

    /** Hands this session's chants to the app (it adds them to the totals when it next looks). */
    private fun saveCount() {
        val n = count - saved
        if (n <= 0) return
        Store.addAction(
            this,
            JSONObject().put("type", "jaap").put("id", id).put("n", max(0, n)).put("at", count)
                .put("target", target).put("date", LocalDate.now().toString()),
        )
        saved = count
    }

    private fun ringBell() {
        try {
            val afd = assets.openFd("audio/sfx/bell.m4a")
            val b = MediaPlayer()
            b.setAudioAttributes(attrs)
            b.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            b.setOnCompletionListener {
                it.release()
                if (bell === it) bell = null
            }
            b.prepare()
            b.start()
            bell?.release()
            bell = b
        } catch (e: Exception) {
            Log.w(TAG, "bell", e)
        }
    }

    // ---------------- audio focus: a call or another app's audio pauses the chant ----------------

    private fun requestFocus(): Boolean {
        val am = getSystemService(AudioManager::class.java) ?: return false
        val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(this, main)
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
            AudioManager.AUDIOFOCUS_LOSS -> pauseChant()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (state == "playing") {
                pausedByFocus = true
                pauseChant()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedByFocus && state == "paused") resumeChant()
        }
    }

    // ---------------- notification and page ----------------

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_chant), NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        ch.setSound(null, null)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    private fun servicePI(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, ChantService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun build(text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 8,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_aura)
            .setColor(0xFFFFB35E.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(ongoing)
        if (ongoing) {
            if (state == "paused") b.addAction(0, "Resume", servicePI(ACTION_RESUME))
            else b.addAction(0, "Pause", servicePI(ACTION_PAUSE))
            b.addAction(0, "Stop", servicePI(ACTION_STOP))
            b.setProgress(target, count, false)
        } else {
            b.setAutoCancel(true)
        }
        return b.build()
    }

    private fun goForeground(text: String) {
        ensureChannel()
        ServiceCompat.startForeground(this, NOTIF, build(text, ongoing = true), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun notifyProgress() {
        if (state == "done" || state == "stopped") return
        val text = (if (state == "paused") "Paused · " else "") + "$count of $target"
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF, build(text, ongoing = true))
        } catch (e: SecurityException) {
            // notifications are off; the chant still plays
        }
    }

    fun stateJson(why: String? = null): JSONObject = JSONObject()
        .put("id", id).put("state", state).put("count", count).put("target", target)
        .put("per", per).put("loops", loops).put("frac", frac).put("saved", saved)
        .apply { if (why != null) put("why", why) }

    private fun send(why: String? = null) {
        val l = listener ?: return
        val s = stateJson(why).toString()
        main.post { l("chant", s) }
    }

    // ---------------- ending ----------------

    private fun releasePlayer() {
        main.removeCallbacks(ticker)
        try {
            player?.release()
        } catch (e: Exception) {
            // ignore
        }
        player = null
    }

    private fun shutDown() {
        releasePlayer()
        abandonFocus()
        if (state != "done") {
            try {
                bell?.release()
            } catch (e: Exception) {
                // ignore
            }
            bell = null
        }
        if (current === this) current = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (state == "playing" || state == "paused") saveCount()
        releasePlayer()
        abandonFocus()
        try {
            bell?.release()
        } catch (e: Exception) {
            // ignore
        }
        bell = null
        if (current === this) current = null
        super.onDestroy()
    }
}
