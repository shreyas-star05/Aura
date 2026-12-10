package com.aura.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The sound clean-up behind "Smooth my voice", kept free of Android classes so it can be tested on its own.
 * Works in place on mono floats. Gains are worked out on short blocks and blended sample by sample, so
 * even a 5-minute recording needs only small extra arrays.
 */
object VoiceDsp {
    private const val SPEECH_DB = -20.0 // where speech sits while it is being cleaned
    private const val FINAL_DB = -18.0 // and at the end

    /** Cleans y[0, n) in place and returns the part to keep, [a, b). */
    fun process(y: FloatArray, n: Int, sr: Int): Pair<Int, Int> {
        val frame = max(1, sr / 50) // 20 ms
        val nF = n / frame
        if (nF < 8) return 0 to n

        // 1) Where the speech starts and ends.
        val rms = frameRms(y, 0, nF * frame, frame)
        val sorted = rms.sortedArray()
        val floor = max(sorted[(nF * 0.10).toInt()], 1e-5f) // background noise
        val loud = sorted[min(nF - 1, (nF * 0.98).toInt())] // loud speech
        val thr = max(floor * 3f, loud * 0.06f)
        var fa = rms.indexOfFirst { it > thr }
        var fb = rms.indexOfLast { it > thr }
        if (fa < 0 || fb < fa) {
            fa = 0
            fb = nF - 1
        }
        val a = max(0, fa * frame - sr / 5) // keep 200 ms before the first word
        val b = min(n, (fb + 1) * frame + sr * 2 / 5) // and 400 ms after the last (room for the warmth to fade)

        // 2) Tone: no rumble or hum, a little less boom, a little more clarity, no harsh top.
        Biquad.highpass(sr, 90.0, 0.707).run(y, a, b)
        Biquad.highpass(sr, 90.0, 0.707).run(y, a, b)
        Biquad.lowShelf(sr, 220.0, -2.5).run(y, a, b)
        Biquad.peaking(sr, 3200.0, 1.0, 2.5).run(y, a, b)
        Biquad.lowpass(sr, min(11_000.0, sr * 0.45), 0.707).run(y, a, b)

        gainTo(y, a, b, sr, SPEECH_DB)
        // 3) Softer hiss between words. 4) Quiet and loud sentences brought to one level.
        // 5) Loud syllables evened out.
        expand(y, a, b, sr)
        level(y, a, b, sr)
        compress(y, a, b, sr)
        // 6) A little room warmth.
        room(y, a, b, sr, wet = 0.12f)
        // 7) Final level and peaks kept under about -1 dBFS. 8) Gentle fades.
        gainTo(y, a, b, sr, FINAL_DB)
        softLimit(y, a, b)
        fade(y, a, b, sr, inMs = 40, outMs = 350)
        return a to b
    }

    private fun frameRms(y: FloatArray, a: Int, b: Int, frame: Int): FloatArray {
        val nF = (b - a) / frame
        return FloatArray(nF) { f ->
            var s = 0.0
            val o = a + f * frame
            for (i in o until o + frame) s += (y[i] * y[i]).toDouble()
            sqrt(s / frame).toFloat()
        }
    }

    private fun dbOf(v: Double) = 20 * log10(max(v, 1e-9))
    private fun gainOf(db: Double) = 10.0.pow(db / 20)

    /** Scales so the louder 60% of 20 ms frames sit at [db] RMS. */
    private fun gainTo(y: FloatArray, a: Int, b: Int, sr: Int, db: Double) {
        val frame = max(1, sr / 50)
        val r = frameRms(y, a, b, frame)
        if (r.isEmpty()) return
        r.sortDescending()
        val k = max(1, (r.size * 0.6).toInt())
        var s = 0.0
        for (i in 0 until k) s += (r[i] * r[i]).toDouble()
        val level = sqrt(s / k)
        if (level < 1e-6) return
        val g = (gainOf(db) / level).coerceIn(0.05, 30.0).toFloat()
        for (i in a until b) y[i] *= g
    }

    /** Multiplies y[a, b) by a gain curve given per block (block k centred at a + k*blk + blk/2). */
    private fun applyBlocks(y: FloatArray, a: Int, b: Int, blk: Int, g: FloatArray) {
        if (g.isEmpty()) return
        for (i in a until b) {
            val p = (i - a - blk / 2).toFloat() / blk
            val k = p.toInt().coerceIn(0, g.size - 1)
            val t = (p - k).coerceIn(0f, 1f)
            val k2 = min(g.size - 1, k + 1)
            y[i] *= g[k] + (g[k2] - g[k]) * t
        }
    }

    /**
     * A gentle downward expander: the gaps between words get up to 15 dB quieter, speech is untouched.
     * Looks 10 ms ahead so the start of a word is never clipped, and holds open briefly after it.
     */
    private fun expand(y: FloatArray, a: Int, b: Int, sr: Int) {
        val blk = max(1, sr / 200) // 5 ms
        val e = frameRms(y, a, b, blk)
        if (e.size < 16) return
        val frames = frameRms(y, a, b, max(1, sr / 50)).apply { sort() }
        val noise = frames[(frames.size * 0.10).toInt()].toDouble()
        // Open above the noise; never above 22 dB under normal speech, so soft words in continuous talk stay.
        val t = (noise * 2.5).coerceIn(1e-4, gainOf(SPEECH_DB - 22))
        val target = FloatArray(e.size) { k ->
            val q = e[k] / t
            if (q >= 1.0) 1f else max(0.18, q * sqrt(q)).toFloat()
        }
        val ahead = 2 // blocks of lookahead
        val holdBlocks = 10 // 50 ms
        val down = exp(-1.0 / 24).toFloat() // ~120 ms to close
        val g = FloatArray(e.size)
        var cur = target[0]
        var hold = 0
        for (k in e.indices) {
            var want = target[k]
            for (j in 1..ahead) if (k + j < e.size) want = max(want, target[k + j])
            if (want >= cur) {
                cur = want // opens at once (already 10 ms early)
                if (want >= 0.999f) hold = holdBlocks
            } else if (hold > 0) {
                hold--
            } else {
                cur = want + (cur - want) * down
            }
            g[k] = cur
        }
        applyBlocks(y, a, b, blk, g)
    }

    /**
     * A slow leveller: quiet sentences come up and loud ones go down (by up to 12 / 10 dB). The level at each
     * moment is the average of the speech within 0.6 s either side, so a sentence is level from its first word.
     * A pause keeps the smaller of the gains around it, so its hiss is never lifted towards a quiet sentence.
     */
    private fun level(y: FloatArray, a: Int, b: Int, sr: Int) {
        val frame = max(1, sr / 50)
        val r = frameRms(y, a, b, frame)
        val nF = r.size
        if (nF < 8) return
        val gate = gainOf(SPEECH_DB - 20)
        val speech = BooleanArray(nF) { r[it] > gate }
        if (speech.none { it }) return
        val w = 30 // frames either side (0.6 s)
        val sum = DoubleArray(nF + 1)
        val cnt = IntArray(nF + 1)
        for (f in 0 until nF) {
            sum[f + 1] = sum[f] + if (speech[f]) dbOf(r[f].toDouble()) else 0.0
            cnt[f + 1] = cnt[f] + if (speech[f]) 1 else 0
        }
        val gdb = DoubleArray(nF) { f ->
            val lo = max(0, f - w)
            val hi = min(nF, f + w + 1)
            val c = cnt[hi] - cnt[lo]
            if (c >= 5) (SPEECH_DB - (sum[hi] - sum[lo]) / c).coerceIn(-10.0, 12.0) else Double.NaN
        }
        var f = 0
        while (f < nF) {
            if (speech[f]) {
                f++
                continue
            }
            var e = f
            while (e < nF && !speech[e]) e++
            if (e - f >= 15) { // a pause of 300 ms or more
                val before = if (f > 0) gdb[f - 1] else Double.NaN
                val after = if (e < nF) gdb[e] else Double.NaN
                val pg = listOf(before, after).filter { !it.isNaN() }.minOrNull() ?: 0.0
                for (k in f until e) {
                    val fromStart = k - f
                    val toEnd = e - 1 - k
                    val near = (if (fromStart <= toEnd) before else after).let { if (it.isNaN()) pg else it }
                    val t = min(1.0, min(fromStart, toEnd) / 5.0) // 100 ms ramps
                    gdb[k] = near + (pg - near) * t
                }
            }
            f = e
        }
        val g = FloatArray(nF) { k -> gainOf(if (gdb[k].isNaN()) 0.0 else gdb[k]).toFloat() }
        // A light blur so the gain never steps.
        val s = FloatArray(nF) { k -> (g[max(0, k - 1)] + g[k] + g[min(nF - 1, k + 1)]) / 3f }
        applyBlocks(y, a, b, frame, s)
    }

    /** Evens out loud syllables: 2.5:1 above -23 dB, measured on a short RMS window. */
    private fun compress(y: FloatArray, a: Int, b: Int, sr: Int) {
        val blk = max(1, sr / 400) // 2.5 ms
        val e = frameRms(y, a, b, blk)
        if (e.isEmpty()) return
        val att = exp(-1.0 / 4) // ~10 ms
        val rel = exp(-1.0 / 60) // ~150 ms
        val thr = -23.0
        val slope = 1 - 1 / 2.5
        val g = FloatArray(e.size)
        var env = -120.0
        for (k in e.indices) {
            val lv = dbOf(e[k].toDouble())
            env = if (lv > env) att * env + (1 - att) * lv else rel * env + (1 - rel) * lv
            val over = env - thr
            g[k] = if (over > 0) gainOf(-over * slope).toFloat() else 1f
        }
        applyBlocks(y, a, b, blk, g)
    }

    /** A small Schroeder room (four damped combs into two allpasses), mixed in lightly, in place. */
    private fun room(y: FloatArray, a: Int, b: Int, sr: Int, wet: Float) {
        val combs = doubleArrayOf(29.7, 37.1, 41.1, 43.7).map { ms -> FloatArray(max(1, (ms / 1000 * sr).toInt())) }
        val idx = IntArray(combs.size)
        val low = FloatArray(combs.size)
        val fb = 0.72f
        val damp = 0.3f
        val ap = listOf(FloatArray(max(1, (0.005 * sr).toInt())), FloatArray(max(1, (0.0017 * sr).toInt())))
        val apIdx = IntArray(ap.size)
        val dry = 1 - wet * 0.5f
        for (i in a until b) {
            val inp = y[i]
            var s = 0f
            for (c in combs.indices) {
                val buf = combs[c]
                val o = buf[idx[c]]
                low[c] = o * (1 - damp) + low[c] * damp
                buf[idx[c]] = inp + low[c] * fb
                idx[c] = (idx[c] + 1) % buf.size
                s += o
            }
            s *= 0.25f
            for (k in ap.indices) {
                val buf = ap[k]
                val o = buf[apIdx[k]]
                val v = s + o * 0.5f
                buf[apIdx[k]] = v
                apIdx[k] = (apIdx[k] + 1) % buf.size
                s = o - v * 0.5f
            }
            y[i] = inp * dry + s * wet
        }
    }

    private fun softLimit(y: FloatArray, a: Int, b: Int) {
        val knee = 0.80f
        val room = 0.09f // peaks end below about 0.89 (-1 dBFS)
        for (i in a until b) {
            val v = abs(y[i])
            if (v > knee) y[i] = (if (y[i] < 0) -1 else 1) * (knee + room * tanh(((v - knee) / room).toDouble()).toFloat())
        }
    }

    private fun fade(y: FloatArray, a: Int, b: Int, sr: Int, inMs: Int, outMs: Int) {
        val len = b - a
        val fi = min(len, sr * inMs / 1000)
        for (i in 0 until fi) y[a + i] *= i.toFloat() / fi
        val fo = min(len, sr * outMs / 1000)
        for (i in 0 until fo) y[b - 1 - i] *= i.toFloat() / fo
    }

    // ---------------- filters ----------------

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        fun run(x: FloatArray, a: Int, b: Int) {
            var x1 = 0.0
            var x2 = 0.0
            var y1 = 0.0
            var y2 = 0.0
            for (i in a until b) {
                val v = x[i].toDouble()
                val o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1
                x1 = v
                y2 = y1
                y1 = o
                x[i] = o.toFloat()
            }
        }

        companion object {
            private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
                Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

            fun highpass(sr: Int, f: Double, q: Double): Biquad {
                val w = 2 * PI * f / sr
                val al = sin(w) / (2 * q)
                val c = cos(w)
                return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
            }

            fun lowpass(sr: Int, f: Double, q: Double): Biquad {
                val w = 2 * PI * f / sr
                val al = sin(w) / (2 * q)
                val c = cos(w)
                return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
            }

            fun peaking(sr: Int, f: Double, q: Double, db: Double): Biquad {
                val a = 10.0.pow(db / 40)
                val w = 2 * PI * f / sr
                val al = sin(w) / (2 * q)
                val c = cos(w)
                return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
            }

            fun lowShelf(sr: Int, f: Double, db: Double): Biquad {
                val a = 10.0.pow(db / 40)
                val w = 2 * PI * f / sr
                val c = cos(w)
                val sa = 2 * sqrt(a) * (sin(w) / 2 * sqrt(2.0))
                return make(
                    a * ((a + 1) - (a - 1) * c + sa), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - sa),
                    (a + 1) + (a - 1) * c + sa, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - sa,
                )
            }
        }
    }
}
