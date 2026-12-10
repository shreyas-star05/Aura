package com.aura.app

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * "Smooth my voice" for a recording: trims the silence at both ends, cuts rumble, evens out loud and soft
 * words, softens the hiss between words, adds a little room warmth, sets a comfortable level and fades in
 * and out. Reads any audio file the phone can decode and writes AAC (.m4a), all on the phone.
 *
 * Works in place on one copy of the audio (5 minutes at 44.1 kHz is about 53 MB of floats).
 */
object VoicePolish {
    private const val TAG = "Aura"

    class Result(val ok: Boolean, val inMs: Long, val outMs: Long, val error: String? = null)

    private class Pcm(val data: FloatArray, val n: Int, val sr: Int)

    fun run(src: File, dst: File): Result {
        val t0 = System.currentTimeMillis()
        return try {
            val p = decode(src)
            if (p.n < p.sr / 2) return Result(false, 0, 0, "too short")
            var peak = 0f
            for (i in 0 until p.n) peak = max(peak, kotlin.math.abs(p.data[i]))
            if (peak < 0.003f) return Result(false, 0, 0, "silent") // nothing but silence (about -50 dBFS)
            val inMs = p.n * 1000L / p.sr
            val (a, b) = VoiceDsp.process(p.data, p.n, p.sr)
            val tmp = File(dst.parentFile, dst.name + ".tmp")
            encode(p.data, a, b, p.sr, tmp)
            dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            val outMs = (b - a) * 1000L / p.sr
            Log.i(TAG, "voice polished ok in ${System.currentTimeMillis() - t0} ms: $inMs ms -> $outMs ms")
            Result(true, inMs, outMs)
        } catch (e: Throwable) {
            // OutOfMemoryError included: the original recording is kept either way.
            Log.w(TAG, "voice polish failed", e)
            Result(false, 0, 0, e.message ?: e.javaClass.simpleName)
        }
    }

    // ---------------- decode and encode ----------------

    /** Any audio file the phone can read -> mono floats. */
    private fun decode(src: File): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(src.path)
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
        if (track < 0 || fmt == null) {
            ex.release()
            throw IllegalStateException("no audio in the file")
        }
        ex.selectTrack(track)
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        // Sized from the file's length (plus a second), so a long recording isn't copied while it grows.
        var data = FloatArray(max(sr * 2, (durUs / 1_000_000.0 * sr).toInt() + sr))
        var n = 0
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        val t0 = System.currentTimeMillis()
        try {
            while (!outDone) {
                if (System.currentTimeMillis() - t0 > 90_000) throw IllegalStateException("decoder stuck")
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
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
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val of = codec.getOutputFormat(oi)
                    sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val ch = max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    val isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    val buf = codec.getOutputBuffer(oi)!!
                    if (info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val ordered = buf.order(ByteOrder.nativeOrder())
                        val frames = if (isFloat) info.size / 4 / ch else info.size / 2 / ch
                        if (n + frames > data.size) data = data.copyOf(max(n + frames, data.size + data.size / 4 + sr))
                        if (isFloat) {
                            val fb = ordered.asFloatBuffer()
                            for (f in 0 until frames) {
                                var s = 0f
                                for (c in 0 until ch) s += fb.get()
                                data[n++] = s / ch
                            }
                        } else {
                            val sb = ordered.asShortBuffer()
                            for (f in 0 until frames) {
                                var s = 0
                                for (c in 0 until ch) s += sb.get().toInt()
                                data[n++] = s.toFloat() / ch / 32768f
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
        } finally {
            try {
                codec.stop()
            } catch (e: Exception) {
                // ignore
            }
            codec.release()
            ex.release()
        }
        return Pcm(data, n, sr)
    }

    /** Mono floats y[a, b) -> AAC in an .m4a file. */
    private fun encode(y: FloatArray, a: Int, b: Int, sr: Int, dst: File) {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 1)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 112_000)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        dst.delete()
        val mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var started = false
        var wrote = false
        val info = MediaCodec.BufferInfo()
        var pos = a
        var inDone = false
        var outDone = false
        val t0 = System.currentTimeMillis()
        try {
            while (!outDone) {
                if (System.currentTimeMillis() - t0 > 120_000) throw IllegalStateException("encoder stuck")
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        buf.clear()
                        buf.order(ByteOrder.nativeOrder())
                        val cnt = min(buf.remaining() / 2, b - pos)
                        val pts = (pos - a).toLong() * 1_000_000L / sr
                        if (cnt <= 0) {
                            codec.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            for (k in 0 until cnt) buf.putShort((y[pos + k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                            codec.queueInputBuffer(ii, 0, cnt * 2, pts, 0)
                            pos += cnt
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(codec.outputFormat)
                    mux.start()
                    started = true
                } else if (oi >= 0) {
                    val buf = codec.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        mux.writeSampleData(track, buf, info)
                        wrote = true
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
        } finally {
            try {
                codec.stop()
            } catch (e: Exception) {
                // ignore
            }
            codec.release()
            try {
                if (started && wrote) mux.stop()
            } catch (e: Exception) {
                Log.w(TAG, "muxer stop", e)
            }
            mux.release()
        }
        if (!wrote || dst.length() == 0L) throw IllegalStateException("nothing was written")
    }
}
