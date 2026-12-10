package com.aura.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate

/**
 * Everything the alarm needs at ring time lives in device-protected storage, so an alarm can
 * still ring (with its lines, voice and music) after a restart, even before the phone is unlocked.
 *
 *  plan.json    – alarms, line texts and settings, written by the app screen on every change
 *  state.json   – native-only: master PIN hash, snoozes, which alarm numbers are in use
 *  actions.json – things that happened while the app was closed (done, snoozed, missed)
 *  tts/<voice>/<id>.wav – your own lines in the AI voices,  rec/<id>.m4a – your recordings (rec/<id>.raw.m4a: as recorded)
 */
object Store {
    private const val TAG = "Aura"
    private val lock = Any()

    fun dir(ctx: Context): File = ctx.createDeviceProtectedStorageContext().filesDir

    fun sub(ctx: Context, name: String): File = File(dir(ctx), name).apply { mkdirs() }

    private fun readObj(ctx: Context, name: String): JSONObject = synchronized(lock) {
        val f = File(dir(ctx), name)
        try {
            if (f.exists()) JSONObject(f.readText()) else JSONObject()
        } catch (e: Exception) {
            Log.w(TAG, "$name unreadable", e)
            JSONObject()
        }
    }

    private fun write(ctx: Context, name: String, text: String) = synchronized(lock) {
        val f = File(dir(ctx), name)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    fun plan(ctx: Context): JSONObject = readObj(ctx, "plan.json")
    fun savePlan(ctx: Context, json: String) {
        val o = JSONObject(json)
        write(ctx, "plan.json", o.toString())
        // Shlokas marked read on the alarm screen stay skipped until the app's new plan starts after them.
        val list = o.optJSONObject("gita")?.optJSONArray("list")
        val planned = mutableSetOf<String>()
        if (list != null) for (i in 0 until list.length()) list.optJSONObject(i)?.optString("ref")?.let { planned.add(it) }
        editState(ctx) { st ->
            val done = st.optJSONArray("gitaDone")
            if (done != null) {
                val keep = JSONArray()
                for (i in 0 until done.length()) done.optString(i).takeIf { it in planned }?.let { keep.put(it) }
                st.put("gitaDone", keep)
            }
            Unit
        }
    }

    /** A shlok marked as read on the alarm screen (the app counts it when it next opens). */
    fun markGitaDone(ctx: Context, ref: String) {
        editState(ctx) { st ->
            val done = st.optJSONArray("gitaDone") ?: JSONArray()
            var have = false
            for (i in 0 until done.length()) if (done.optString(i) == ref) have = true
            if (!have) done.put(ref)
            st.put("gitaDone", done)
            Unit
        }
    }

    /** Today's shlok for an alarm that ends with one: the first planned verse not yet marked read. */
    fun nextShlok(ctx: Context): JSONObject? {
        val list = plan(ctx).optJSONObject("gita")?.optJSONArray("list") ?: return null
        val done = state(ctx).optJSONArray("gitaDone")
        val seen = mutableSetOf<String>()
        if (done != null) for (i in 0 until done.length()) seen.add(done.optString(i))
        for (i in 0 until list.length()) {
            val v = list.optJSONObject(i) ?: continue
            if (v.optString("ref") !in seen) return v
        }
        return null
    }

    fun state(ctx: Context): JSONObject = readObj(ctx, "state.json")
    fun saveState(ctx: Context, o: JSONObject) = write(ctx, "state.json", o.toString())

    /** Read, change and save state.json in one locked step, so two writers never undo each other. */
    fun <T> editState(ctx: Context, block: (JSONObject) -> T): T = synchronized(lock) {
        val st = state(ctx)
        val r = block(st)
        saveState(ctx, st)
        r
    }

    fun alarm(ctx: Context, id: String): JSONObject? {
        if (id == "test") return state(ctx).optJSONObject("testAlarm")
        val arr = plan(ctx).optJSONArray("alarms") ?: return null
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            if (a.optString("id") == id) return a
        }
        return null
    }

    /** A stable small number per alarm id, so Android can tell the alarms apart. */
    fun reqFor(ctx: Context, id: String): Int = editState(ctx) { st ->
        val reqs = st.optJSONObject("reqs") ?: JSONObject()
        if (reqs.has(id)) {
            reqs.getInt(id)
        } else {
            var max = 100
            val keys = reqs.keys()
            while (keys.hasNext()) max = maxOf(max, reqs.getInt(keys.next()))
            reqs.put(id, max + 1)
            st.put("reqs", reqs)
            max + 1
        }
    }

    fun addAction(ctx: Context, o: JSONObject) = synchronized(lock) {
        val f = File(dir(ctx), "actions.json")
        val arr = try {
            if (f.exists()) JSONArray(f.readText()) else JSONArray()
        } catch (e: Exception) {
            JSONArray()
        }
        arr.put(o.put("at", System.currentTimeMillis()))
        write(ctx, "actions.json", arr.toString())
    }

    fun takeActions(ctx: Context): String = synchronized(lock) {
        val f = File(dir(ctx), "actions.json")
        val s = try {
            if (f.exists()) f.readText() else "[]"
        } catch (e: Exception) {
            "[]"
        }
        f.delete()
        s
    }

    // ---- master PIN (stored only as a salted hash) ----

    private fun hash(pin: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("$salt:$pin".toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun setPin(ctx: Context, pin: String) {
        val salt = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        editState(ctx) { st -> st.put("pinSalt", salt).put("pinHash", hash(pin.trim(), salt)) }
    }

    fun clearPin(ctx: Context) {
        editState(ctx) { st ->
            st.remove("pinSalt")
            st.remove("pinHash")
        }
    }

    fun hasPin(ctx: Context): Boolean = state(ctx).optString("pinHash").isNotEmpty()

    fun checkPin(ctx: Context, pin: String): Boolean {
        val st = state(ctx)
        val h = st.optString("pinHash")
        if (h.isEmpty()) return false
        return hash(pin.trim(), st.optString("pinSalt")) == h
    }

    // ---- which lines ring today ----

    /** Same rule as the app screen (store.js todaysSet): rotate through the pool by day. */
    fun linesFor(alarm: JSONObject, day: LocalDate): List<String> {
        val pool = alarm.optJSONArray("pool") ?: JSONArray()
        val ids = (0 until pool.length()).map { pool.optString(it) }.filter { it.isNotEmpty() }
        if (ids.isEmpty()) return emptyList()
        val count = alarm.optInt("count", 5).coerceIn(1, 10)
        if (ids.size <= count) return ids
        if (alarm.optString("order", "rotate") == "same") return ids.take(count)
        val k = day.toEpochDay()
        val start = Math.floorMod(k * count, ids.size.toLong()).toInt()
        return (0 until count).map { ids[(start + it) % ids.size] }
    }

    fun text(ctx: Context, id: String): String = plan(ctx).optJSONObject("texts")?.optString(id).orEmpty()

    fun isBuiltin(id: String): Boolean = id.length == 3 && id[0] == 'b' && id[1].isDigit() && id[2].isDigit()

    fun ttsFile(ctx: Context, voice: String, id: String): File = File(dir(ctx), "tts/$voice/$id.wav")

    fun recFile(ctx: Context, id: String): File = File(dir(ctx), "rec/$id.m4a")

    /** The recording as it was made, kept so "Smooth my voice" can be turned off or redone. */
    fun recRaw(ctx: Context, id: String): File = File(dir(ctx), "rec/$id.raw.m4a")
}
