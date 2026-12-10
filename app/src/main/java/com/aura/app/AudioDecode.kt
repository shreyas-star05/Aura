package com.aura.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Turns a bundled recording into raw 16-bit sound in memory, for seamless looping. */
object AudioDecode {
    private const val TAG = "Aura"

    class Pcm(val data: ShortArray, val channels: Int, val rate: Int)

    /** An asset such as "www/audio/sounds/rain.ogg". Mono or stereo at [rate] (resampled if needed). */
    fun asset(ctx: Context, path: String, rate: Int = 44100): Pcm? {
        val ex = MediaExtractor()
        return try {
            try {
                ctx.assets.openFd(path).use { afd -> ex.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length) }
            } catch (e: Exception) {
                // Stored compressed in the app: copy it out once.
                val f = File(ctx.cacheDir, "snd_" + path.replace('/', '_'))
                if (!f.exists()) ctx.assets.open(path).use { i -> f.outputStream().use { i.copyTo(it) } }
                ex.setDataSource(f.path)
            }
            val p = decode(ex)
            if (p.rate == rate) p else resample(p, rate)
        } catch (e: Throwable) {
            Log.w(TAG, "could not read $path", e)
            null
        } finally {
            ex.release()
        }
    }

    private fun decode(ex: MediaExtractor): Pcm {
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                track = i
                fmt = f
                break
            }
        }
        if (track < 0 || fmt == null) throw IllegalStateException("no audio")
        ex.selectTrack(track)
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = min(2, max(1, fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)))
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        var out = ShortArray(max(sr * ch, ((durUs / 1_000_000.0 * sr).toInt() + sr) * ch))
        var n = 0
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        var shorts = ShortArray(8192)
        var floats = FloatArray(8192)
        val t0 = System.currentTimeMillis()
        try {
            while (!outDone) {
                if (System.currentTimeMillis() - t0 > 60_000) throw IllegalStateException("decoder stuck")
                while (!inDone) {
                    val ii = codec.dequeueInputBuffer(0)
                    if (ii < 0) break
                    val buf = codec.getInputBuffer(ii)!!
                    val sz = ex.readSampleData(buf, 0)
                    if (sz < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
                var oi = codec.dequeueOutputBuffer(info, 5_000)
                while (oi >= 0 || oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (oi >= 0) {
                        val of = codec.getOutputFormat(oi)
                        sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val inCh = max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        val outCh = min(2, inCh)
                        if (n == 0) ch = outCh
                        val isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        val buf = codec.getOutputBuffer(oi)!!
                        if (info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val ordered = buf.order(ByteOrder.nativeOrder())
                            val frames = if (isFloat) info.size / 4 / inCh else info.size / 2 / inCh
                            val count = frames * inCh
                            if (n + frames * ch > out.size) out = out.copyOf(max(n + frames * ch, out.size + out.size / 4 + sr * ch))
                            if (isFloat) {
                                if (floats.size < count) floats = FloatArray(count)
                                ordered.asFloatBuffer().get(floats, 0, count)
                                for (f in 0 until frames) for (c in 0 until ch) {
                                    out[n++] = (floats[f * inCh + min(c, inCh - 1)].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                }
                            } else {
                                if (shorts.size < count) shorts = ShortArray(count)
                                ordered.asShortBuffer().get(shorts, 0, count)
                                if (inCh == ch) {
                                    System.arraycopy(shorts, 0, out, n, count)
                                    n += count
                                } else {
                                    for (f in 0 until frames) for (c in 0 until ch) out[n++] = shorts[f * inCh + min(c, inCh - 1)]
                                }
                            }
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outDone = true
                            break
                        }
                    }
                    oi = codec.dequeueOutputBuffer(info, 0)
                }
            }
        } finally {
            try {
                codec.stop()
            } catch (e: Exception) {
                // ignore
            }
            codec.release()
        }
        return Pcm(out.copyOf(n), ch, sr)
    }

    /** Plain linear resampling (only used if a phone hands back an unexpected rate). */
    private fun resample(p: Pcm, rate: Int): Pcm {
        val ch = p.channels
        val inFrames = p.data.size / ch
        val outFrames = (inFrames.toLong() * rate / p.rate).toInt()
        val o = ShortArray(outFrames * ch)
        val step = p.rate.toDouble() / rate
        for (f in 0 until outFrames) {
            val x = f * step
            val i = x.toInt().coerceAtMost(inFrames - 2)
            val t = (x - i).toFloat()
            for (c in 0 until ch) {
                val a = p.data[i * ch + c]
                val b = p.data[(i + 1) * ch + c]
                o[f * ch + c] = (a + (b - a) * t).toInt().toShort()
            }
        }
        return Pcm(o, ch, rate)
    }
}
