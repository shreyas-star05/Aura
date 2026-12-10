package com.aura.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File

/** My voice: records whatever you want to say to rec/<id>.m4a (up to 5 minutes). */
class Recorder(private val ctx: Context, private val send: (String) -> Unit) {
    companion object {
        const val MAX_MS = 300_000
    }

    private val main = Handler(Looper.getMainLooper())
    private var rec: MediaRecorder? = null
    private var tmp: File? = null
    private var id = ""
    private var t0 = 0L

    fun start(recId: String): Boolean {
        cancel()
        id = recId
        val f = File(Store.sub(ctx, "rec"), "$recId.part.m4a")
        f.delete()
        tmp = f
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(ctx) else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioChannels(1)
            r.setMaxDuration(MAX_MS)
            r.setOutputFile(f.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) main.post { stop(limit = true) }
            }
            r.prepare()
            r.start()
            rec = r
            t0 = SystemClock.uptimeMillis()
            send(JSONObject().put("state", "recording").put("id", id).toString())
            main.post(levels)
            true
        } catch (e: Exception) {
            Log.w("Aura", "recording failed", e)
            try {
                r.release()
            } catch (x: Exception) {
                // ignore
            }
            rec = null
            send(JSONObject().put("state", "failed").put("id", id).put("message", "The microphone couldn't start.").toString())
            false
        }
    }

    private val levels = object : Runnable {
        override fun run() {
            val r = rec ?: return
            val amp = try {
                r.maxAmplitude
            } catch (e: Exception) {
                0
            }
            send(
                JSONObject().put("state", "level").put("level", amp / 32767.0)
                    .put("ms", SystemClock.uptimeMillis() - t0).toString(),
            )
            main.postDelayed(this, 90)
        }
    }

    fun stop(limit: Boolean = false): JSONObject {
        val r = rec ?: return JSONObject().put("state", "idle")
        rec = null
        main.removeCallbacks(levels)
        val ms = SystemClock.uptimeMillis() - t0
        var ok = try {
            r.stop()
            true
        } catch (e: Exception) {
            false
        }
        try {
            r.release()
        } catch (e: Exception) {
            // ignore
        }
        val f = tmp
        tmp = null
        val out = Store.recFile(ctx, id)
        if (ok && f != null && f.length() > 0 && ms > 700) {
            out.delete()
            ok = f.renameTo(out)
        } else {
            f?.delete()
            ok = false
        }
        val o = JSONObject().put("state", if (ok) "saved" else "failed").put("id", id).put("ms", ms)
        if (limit) o.put("limit", true)
        if (!ok) o.put("message", "That was too short. Try again.")
        send(o.toString())
        return o
    }

    fun cancel() {
        val r = rec ?: return
        rec = null
        main.removeCallbacks(levels)
        try {
            r.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            r.release()
        } catch (e: Exception) {
            // ignore
        }
        tmp?.delete()
        tmp = null
        send(JSONObject().put("state", "cancelled").put("id", id).toString())
    }
}
