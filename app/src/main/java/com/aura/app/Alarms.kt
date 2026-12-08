package com.aura.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Puts the alarms from plan.json into Android's alarm clock, and brings them back after a restart. */
object Alarms {
    const val ACTION_FIRE = "com.aura.app.action.FIRE"
    const val CHANNEL = "aura_ring_v1"
    private const val TAG = "Aura"
    private const val SNOOZE_REQ = 50_000
    private val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun canExact(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun firePI(ctx: Context, id: String, snooze: Boolean): PendingIntent {
        val req = Store.reqFor(ctx, id) + if (snooze) SNOOZE_REQ else 0
        val i = Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE).putExtra("id", id).putExtra("snooze", snooze)
        return PendingIntent.getBroadcast(ctx, req, i, FLAGS)
    }

    private fun showPI(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS,
    )

    /** Next time this alarm should ring after [from]. Days use 0 = Sunday … 6 = Saturday; none = once. */
    fun nextTrigger(a: JSONObject, from: Long): Long? {
        val h = a.optInt("h", 7)
        val m = a.optInt("m", 0)
        val days = mutableSetOf<Int>()
        val arr = a.optJSONArray("days") ?: JSONArray()
        for (i in 0 until arr.length()) days.add(arr.optInt(i))
        val cal = Calendar.getInstance()
        cal.timeInMillis = from
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.set(Calendar.HOUR_OF_DAY, h)
        cal.set(Calendar.MINUTE, m)
        if (cal.timeInMillis <= from) cal.add(Calendar.DAY_OF_MONTH, 1)
        if (days.isEmpty()) return cal.timeInMillis
        repeat(8) {
            if ((cal.get(Calendar.DAY_OF_WEEK) - 1) in days) return cal.timeInMillis
            cal.add(Calendar.DAY_OF_MONTH, 1)
            cal.set(Calendar.HOUR_OF_DAY, h)
            cal.set(Calendar.MINUTE, m)
        }
        return null
    }

    /** Returns false if Android only allowed an inexact alarm. */
    private fun arm(ctx: Context, id: String, at: Long, snooze: Boolean): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = firePI(ctx, id, snooze)
        return try {
            if (canExact(ctx)) {
                // Alarm-clock alarms ring on time even in deep sleep and show the alarm icon.
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showPI(ctx)), pi)
                true
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                false
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm refused", e)
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (e2: Exception) {
                Log.w(TAG, "alarm refused", e2)
            }
            false
        }
    }

    private fun disarm(ctx: Context, id: String, snooze: Boolean) {
        try {
            ctx.getSystemService(AlarmManager::class.java).cancel(firePI(ctx, id, snooze))
        } catch (e: Exception) {
            Log.w(TAG, "cancel failed", e)
        }
    }

    /** Arms every switched-on alarm in plan.json and cancels the ones that were removed or switched off. */
    @Synchronized
    fun rescheduleAll(ctx: Context, reason: String): JSONObject {
        val arr = Store.plan(ctx).optJSONArray("alarms") ?: JSONArray()
        val now = System.currentTimeMillis()
        val armed = JSONObject()
        var exact = true
        var next = 0L
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val id = a.optString("id")
            if (id.isEmpty() || !a.optBoolean("on", true)) continue
            val at = nextTrigger(a, now + 1000) ?: continue
            exact = arm(ctx, id, at, false) && exact
            armed.put(id, at)
            if (next == 0L || at < next) next = at
        }
        val before = Store.state(ctx).optJSONObject("armed") ?: JSONObject()
        val old = before.keys().asSequence().toList()
        for (id in old) if (!armed.has(id)) disarm(ctx, id, false)
        // Snoozes survive a restart too; drop the ones whose alarm is gone or whose time has passed.
        val snoozes = Store.state(ctx).optJSONObject("snoozes") ?: JSONObject()
        val keep = JSONObject()
        for (id in snoozes.keys().asSequence().toList()) {
            val at = snoozes.optLong(id)
            if (at > now && (id == "test" || Store.alarm(ctx, id) != null)) {
                arm(ctx, id, at, true)
                keep.put(id, at)
                if (next == 0L || at < next) next = at
            } else {
                disarm(ctx, id, true)
            }
        }
        Store.editState(ctx) { st -> st.put("armed", armed).put("snoozes", keep) }
        Log.i(TAG, "alarms armed (${armed.length()}) after $reason; next=$next exact=$exact")
        return JSONObject().put("count", armed.length()).put("exact", exact).put("next", next)
    }

    /** Called right after an alarm rings: a one-time alarm switches itself off, a repeating one arms its next day. */
    fun afterFire(ctx: Context, id: String) {
        if (id == "test") return
        val a = Store.alarm(ctx, id) ?: return
        val days = a.optJSONArray("days")
        if (days == null || days.length() == 0) {
            // One-time alarm: switch it off here and tell the app screen next time it opens.
            val plan = Store.plan(ctx)
            val arr = plan.optJSONArray("alarms") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("id") == id) o.put("on", false)
            }
            Store.savePlan(ctx, plan.toString())
            Store.addAction(ctx, JSONObject().put("type", "once").put("id", id))
        }
        rescheduleAll(ctx, "after ring")
    }

    fun snooze(ctx: Context, id: String, minutes: Int) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        Store.editState(ctx) { st ->
            val s = st.optJSONObject("snoozes") ?: JSONObject()
            st.put("snoozes", s.put(id, at))
        }
        arm(ctx, id, at, true)
        Store.addAction(ctx, JSONObject().put("type", "snooze").put("id", id).put("until", at))
    }

    fun clearSnooze(ctx: Context, id: String) {
        Store.editState(ctx) { st -> st.optJSONObject("snoozes")?.remove(id) }
    }

    /** Test builds only: ring a sample alarm in [seconds] through the real alarm path. */
    fun testRing(ctx: Context, seconds: Int, stop: String) {
        val first = (Store.plan(ctx).optJSONArray("alarms") ?: JSONArray()).optJSONObject(0)
        val a = JSONObject(first?.toString() ?: "{}")
            .put("id", "test").put("label", "Test alarm").put("on", true).put("affirm", true)
            .put("stop", stop).put("gentle", false).put("autoStopMin", 2)
        if (!a.has("pool")) a.put("pool", JSONArray(listOf("b01", "b09", "b13", "b17", "b31")))
        if (!a.has("voice")) a.put("voice", "heart")
        if (!a.has("music")) a.put("music", "dawn")
        Store.editState(ctx) { st -> st.put("testAlarm", a) }
        arm(ctx, "test", System.currentTimeMillis() + seconds * 1000L, false)
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, ctx.getString(R.string.channel_ring), NotificationManager.IMPORTANCE_HIGH)
        ch.description = ctx.getString(R.string.channel_ring_desc)
        ch.setSound(null, null) // Aura plays its own voice and music
        ch.enableVibration(false)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        ch.setBypassDnd(true)
        nm.createNotificationChannel(ch)
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Alarms.ACTION_FIRE) return
        val id = intent.getStringExtra("id") ?: return
        val snooze = intent.getBooleanExtra("snooze", false)
        Log.i("Aura", "alarm fired: $id snooze=$snooze")
        RingService.start(context, id)
        if (snooze) Alarms.clearSnooze(context, id) else Alarms.afterFire(context, id)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> Alarms.rescheduleAll(context, intent.action ?: "")
        }
    }
}
