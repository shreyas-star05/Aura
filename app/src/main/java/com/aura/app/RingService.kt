package com.aura.app

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.time.LocalDate

/**
 * Plays the wake-up routine as a foreground service, so it keeps going with the screen off and the
 * app closed. The ringing screen (RingActivity) shows the lines and talks to this service.
 */
class RingService : Service() {

    companion object {
        const val ACTION_RING = "com.aura.app.RING"
        const val ACTION_DONE = "com.aura.app.DONE"
        const val ACTION_SNOOZE = "com.aura.app.SNOOZE"
        private const val NOTIF = 4242
        private const val TAG = "Aura"

        @Volatile
        var current: RingService? = null
            private set

        /** The ringing screen listens here: (type, json). Called on the main thread. */
        @Volatile
        var listener: ((String, String) -> Unit)? = null

        fun start(ctx: Context, id: String) {
            val i = Intent(ctx, RingService::class.java).setAction(ACTION_RING).putExtra("id", id)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "could not start the ring service", e)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var routine: Routine? = null
    private var alarmId = ""
    private var alarm = JSONObject()
    private var wake: PowerManager.WakeLock? = null
    private var completed = false

    private val autoStop = Runnable {
        Log.i(TAG, "auto-stop after the time limit")
        Store.addAction(this, JSONObject().put("type", "missed").put("id", alarmId).put("date", LocalDate.now().toString()))
        finish("timeout")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> ring(intent.getStringExtra("id").orEmpty())
            ACTION_DONE -> complete("notification")
            ACTION_SNOOZE -> snooze()
            else -> if (routine == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun ring(id: String) {
        val a = Store.alarm(this, id)
        goForeground(a ?: JSONObject())
        if (a == null) {
            Log.w(TAG, "alarm $id not found")
            finish("missing")
            return
        }
        routine?.stop()
        main.removeCallbacks(autoStop)
        current = this
        alarmId = id
        alarm = a
        completed = false
        try {
            wake?.release()
        } catch (e: Exception) {
            // ignore
        }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aura:ring")
            .apply { acquire(45 * 60_000L) }

        val ids = Store.linesFor(a, LocalDate.now())
        val lines = ids.map { it to Store.text(this, it) }.filter { it.second.isNotBlank() }
        val settings = Store.plan(this).optJSONObject("settings") ?: JSONObject()
        SoundService.stopForAlarm() // sleep sounds end when the alarm rings
        val r = Routine(this, lines, a, ringing = true, musicVol = settings.optDouble("musicVol", 0.5).toFloat()) { type, o ->
            if (type == "phase") send("phase", state())
        }
        routine = r
        r.start()
        val minutes = (if (a.has("autoStopMin")) a.optInt("autoStopMin") else settings.optInt("autoStopMin", 15)).coerceIn(1, 60)
        main.postDelayed(autoStop, minutes * 60_000L)
        Log.i(TAG, "ringing $id with ${lines.size} lines, stop=${a.optString("stop")}")
    }

    private fun servicePI(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, RingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun goForeground(a: JSONObject) {
        Alarms.ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 7,
            Intent(this, RingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val affirm = a.optBoolean("affirm", true)
        val b = NotificationCompat.Builder(this, Alarms.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_aura)
            .setColor(0xFF8B7BFF.toInt())
            .setContentTitle(a.optString("label").ifBlank { "Good morning" })
            .setContentText(if (affirm) "Your lines are ready. Tap to open." else "Alarm")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
        if (!affirm || a.optString("stop") == "button") b.addAction(0, "I'm awake", servicePI(ACTION_DONE))
        val sn = a.optInt("snooze", 0)
        if (sn > 0) b.addAction(0, "Snooze $sn min", servicePI(ACTION_SNOOZE))
        ServiceCompat.startForeground(this, NOTIF, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun send(type: String, o: JSONObject) {
        val l = listener ?: return
        val s = o.toString()
        main.post { l(type, s) }
    }

    fun state(): JSONObject {
        val r = routine
        val plan = Store.plan(this)
        val settings = plan.optJSONObject("settings") ?: JSONObject()
        return JSONObject()
            .put("id", alarmId)
            .put("label", alarm.optString("label"))
            .put("affirm", alarm.optBoolean("affirm", true))
            .put("stop", alarm.optString("stop", "speak"))
            .put("snooze", alarm.optInt("snooze", 0))
            .put("source", alarm.optString("source", "ai"))
            .put("phase", if (completed) "done" else (r?.phase ?: "end"))
            .put("line", r?.line ?: -1)
            .put("lines", r?.linesJson() ?: org.json.JSONArray())
            .put("free", org.json.JSONArray((r?.ids() ?: emptyList()).map { plan.optJSONObject("free")?.optBoolean(it, false) == true }))
            .put("mornings", plan.optInt("mornings", 0))
            .put("hold", settings.optBoolean("holdStop", true))
            .put("pin", Store.hasPin(this))
            .put("autoStopMin", settings.optInt("autoStopMin", 15))
            .apply { if (alarm.optBoolean("shlok", false)) Store.nextShlok(this@RingService)?.let { put("shlok", it) } }
    }

    // ---- called by the ringing screen (main thread) ----

    fun userActive() {
        routine?.userActive()
    }

    fun setListening(on: Boolean) {
        routine?.setListening(on)
    }

    fun lineOk() {
        routine?.blip("tick", 0.6f)
        routine?.userActive()
    }

    fun complete(method: String) {
        if (completed) return
        completed = true
        main.removeCallbacks(autoStop)
        Store.addAction(
            this,
            JSONObject().put("type", "done").put("id", alarmId).put("date", LocalDate.now().toString()).put("method", method),
        )
        Log.i(TAG, "alarm $alarmId done by $method")
        val r = routine
        if (r == null) {
            finish("done")
            return
        }
        r.complete { finish("done") }
        send("phase", state())
    }

    fun snooze() {
        val minutes = alarm.optInt("snooze", 0).takeIf { it > 0 } ?: 5
        Alarms.snooze(this, alarmId, minutes)
        send("closing", JSONObject().put("why", "snooze").put("minutes", minutes))
        finish("snooze")
    }

    fun emergency(why: String) {
        Store.addAction(this, JSONObject().put("type", "stopped").put("id", alarmId).put("why", why).put("date", LocalDate.now().toString()))
        Log.i(TAG, "emergency stop: $why")
        finish(why)
    }

    private fun finish(why: String) {
        main.removeCallbacks(autoStop)
        routine?.stop()
        routine = null
        try {
            wake?.release()
        } catch (e: Exception) {
            // ignore
        }
        wake = null
        send("close", JSONObject().put("why", why))
        if (current === this) current = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(autoStop)
        routine?.stop()
        routine = null
        try {
            wake?.release()
        } catch (e: Exception) {
            // ignore
        }
        if (current === this) current = null
        super.onDestroy()
    }
}
