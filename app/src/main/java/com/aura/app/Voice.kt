package com.aura.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The AI voice, fully offline: Kokoro (sherpa-onnx) turns a line you add into audio once, when
 * you save it, so at alarm time the phone only plays a ready file. Built-in lines ship as audio.
 */
object Voice {
    private const val TAG = "Aura"
    private const val DATA_VERSION = "espeak-ng-1"
    private const val SPEED = 0.85f
    val SIDS = mapOf("heart" to 3, "nicole" to 6, "michael" to 16, "emma" to 21)

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicInteger(0)
    private var tts: OfflineTts? = null
    @Volatile private var lastUse = 0L

    @Volatile
    var status = "idle"
        private set

    fun pending(): Int = pending.get()

    fun render(ctx: Context, id: String, text: String, voice: String, done: (Boolean, String) -> Unit) {
        val app = ctx.applicationContext
        pending.incrementAndGet()
        exec.execute {
            var ok = false
            var info = ""
            try {
                val t0 = SystemClock.uptimeMillis()
                val e = engine(app)
                val audio = e.generate(text.trim(), SIDS[voice] ?: 3, SPEED)
                val out = Store.ttsFile(app, voice, id)
                out.parentFile?.mkdirs()
                val tmp = File(out.parentFile, out.name + ".tmp")
                writeWav(tmp, tidy(audio.samples, audio.sampleRate), audio.sampleRate)
                ok = tmp.length() > 2_000 && tmp.renameTo(out)
                info = "${SystemClock.uptimeMillis() - t0} ms"
                Log.i(TAG, "tts rendered $voice/$id ok=$ok in $info")
            } catch (t: Throwable) {
                status = "failed"
                info = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "tts render failed", t)
            } finally {
                pending.decrementAndGet()
                lastUse = SystemClock.uptimeMillis()
            }
            try {
                done(ok, info)
            } catch (t: Throwable) {
                Log.w(TAG, "render callback", t)
            }
            main.postDelayed({ exec.execute { releaseIfIdle() } }, 95_000)
        }
    }

    fun delete(ctx: Context, id: String) {
        for (v in SIDS.keys) Store.ttsFile(ctx, v, id).delete()
    }

    @Synchronized
    private fun engine(ctx: Context): OfflineTts {
        tts?.let { return it }
        status = "loading"
        val t0 = SystemClock.uptimeMillis()
        val data = espeakDir(ctx)
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "kokoro/model.int8.onnx",
                    voices = "kokoro/voices.bin",
                    tokens = "kokoro/tokens.txt",
                    dataDir = data.absolutePath,
                    lexicon = "kokoro/lexicon-us-en.txt",
                    lang = "en-us",
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            maxNumSentences = 1,
        )
        val t = OfflineTts(assetManager = ctx.assets, config = cfg)
        tts = t
        status = "ready"
        Log.i(TAG, "voice engine loaded in ${SystemClock.uptimeMillis() - t0} ms")
        return t
    }

    @Synchronized
    private fun releaseIfIdle() {
        if (pending.get() > 0 || SystemClock.uptimeMillis() - lastUse < 90_000) return
        try {
            tts?.release()
        } catch (t: Throwable) {
            // ignore
        }
        tts = null
        if (status == "ready") status = "idle"
    }

    /** espeak (used for words missing from the word list) needs real files, so copy them out once. */
    private fun espeakDir(ctx: Context): File {
        val dst = File(Store.dir(ctx), "espeak-ng-data")
        val mark = File(dst, ".version")
        if (mark.exists() && mark.readText() == DATA_VERSION) return dst
        dst.deleteRecursively()
        copyAssets(ctx, "kokoro/espeak-ng-data", dst)
        mark.writeText(DATA_VERSION)
        return dst
    }

    private fun copyAssets(ctx: Context, path: String, dst: File) {
        val children = ctx.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dst.parentFile?.mkdirs()
            ctx.assets.open(path).use { input -> FileOutputStream(dst).use { input.copyTo(it) } }
            return
        }
        dst.mkdirs()
        for (c in children) copyAssets(ctx, "$path/$c", File(dst, c))
    }

    /** Trim silence, add a little air, even out the loudness (same as tools/render_voices.py). */
    private fun tidy(samples: FloatArray, sr: Int): FloatArray {
        var first = samples.indexOfFirst { abs(it) > 0.006f }
        var last = samples.indexOfLast { abs(it) > 0.006f }
        if (first < 0) {
            first = 0
            last = samples.size - 1
        }
        val start = maxOf(0, first - (0.02 * sr).toInt())
        val end = minOf(samples.size, last + (0.08 * sr).toInt())
        val core = samples.copyOfRange(start, maxOf(start, end))
        val lead = (0.06 * sr).toInt()
        val tail = (0.22 * sr).toInt()
        val out = FloatArray(lead + core.size + tail)
        System.arraycopy(core, 0, out, lead, core.size)
        var sum = 0.0
        for (v in out) sum += v * v
        val rms = sqrt(sum / maxOf(1, out.size)) + 1e-9
        var gain = (0.1 / rms).toFloat() // -20 dBFS
        val peak = out.maxOf { abs(it) } * gain
        if (peak > 0.89f) gain *= 0.89f / peak
        for (i in out.indices) out[i] *= gain
        return out
    }

    private fun writeWav(f: File, x: FloatArray, sr: Int) {
        val data = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in x) data.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + x.size * 2).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sr).putInt(sr * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(x.size * 2)
        FileOutputStream(f).use {
            it.write(h.array())
            it.write(data.array())
        }
    }
}
