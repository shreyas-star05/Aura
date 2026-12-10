package com.aura.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * Soothing sounds: mixes up to a few layers (looping nature recordings and live noises) into stereo floats.
 * Every sound sits at about -20 LUFS at full volume (the recordings are levelled to match when they are made).
 * Kept free of Android classes so it can be tested on its own. Volume changes glide; nothing clicks.
 */
class SoundMixer(val sr: Int = 44100) {

    /** Something that can play forever. Adds [frames] stereo frames into [out] (interleaved L, R), scaled by [g]. */
    interface Source {
        fun add(out: FloatArray, frames: Int, g: FloatArray)
    }

    /** A recording made to loop seamlessly (the end flows into the start). Interleaved 16-bit, 1 or 2 channels. */
    class Loop(private val pcm: ShortArray, private val ch: Int, startFrac: Double = 0.0, private val gain: Float = 1f) : Source {
        private val frames = pcm.size / ch
        private var pos = (startFrac.coerceIn(0.0, 1.0) * frames).toInt().coerceIn(0, max(0, frames - 1)) // in frames

        override fun add(out: FloatArray, frames: Int, g: FloatArray) {
            if (this.frames == 0) return
            var o = 0
            for (i in 0 until frames) {
                val k = g[i] * gain / 32768f
                if (ch == 1) {
                    val v = pcm[pos] * k
                    out[o] += v
                    out[o + 1] += v
                } else {
                    out[o] += pcm[pos * 2] * k
                    out[o + 1] += pcm[pos * 2 + 1] * k
                }
                o += 2
                pos += 1
                if (pos >= this.frames) pos = 0
            }
        }
    }

    /** A small fast random generator (xorshift), so noises never repeat and need no files. */
    class Rand(seed: Long) {
        private var s = if (seed == 0L) 0x2545F4914F6CDD1DL else seed
        fun next(): Float {
            s = s xor (s shl 13)
            s = s xor (s ushr 7)
            s = s xor (s shl 17)
            return ((s ushr 40).toInt() / 8388608f) - 1f // -1 .. 1
        }
    }

    /** White, pink or brown noise, different in each ear for a wide, soft sound. */
    class Noise(private val color: String, seed: Long = System.nanoTime()) : Source {
        private val rl = Rand(seed)
        private val rr = Rand(seed * 31 + 7)
        private val pl = FloatArray(7)
        private val pr = FloatArray(7)
        private var bl = 0f
        private var br = 0f

        private fun pink(w: Float, b: FloatArray): Float {
            // Paul Kellet's pink filter (accurate to about ±0.05 dB above 9 Hz at 44.1 kHz).
            b[0] = 0.99886f * b[0] + w * 0.0555179f
            b[1] = 0.99332f * b[1] + w * 0.0750759f
            b[2] = 0.96900f * b[2] + w * 0.1538520f
            b[3] = 0.86650f * b[3] + w * 0.3104856f
            b[4] = 0.55000f * b[4] + w * 0.5329522f
            b[5] = -0.7616f * b[5] - w * 0.0168980f
            val p = b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362f
            b[6] = w * 0.115926f
            return p * 0.0423f
        }

        override fun add(out: FloatArray, frames: Int, g: FloatArray) {
            var o = 0
            for (i in 0 until frames) {
                val wl = rl.next()
                val wr = rr.next()
                val l: Float
                val r: Float
                when (color) {
                    "pink" -> {
                        l = pink(wl, pl)
                        r = pink(wr, pr)
                    }
                    "brown" -> {
                        bl = (bl + 0.02f * wl) / 1.02f
                        br = (br + 0.02f * wr) / 1.02f
                        l = bl * 1.51f
                        r = br * 1.51f
                    }
                    else -> {
                        l = wl * 0.086f
                        r = wr * 0.086f
                    }
                }
                out[o] += l * g[i]
                out[o + 1] += r * g[i]
                o += 2
            }
        }
    }

    /**
     * Breathing waves: a soft swell that rises for 4 s and falls for 6 s — six breaths a minute, the pace of
     * "resonance" breathing. Brown and pink noise through a gliding low-pass, like a slow wave on the shore.
     */
    class BreathWaves(private val sr: Int, seed: Long = System.nanoTime(), private val inS: Double = 4.0, private val outS: Double = 6.0) : Source {
        private val bn = Noise("brown", seed)
        private val pn = Noise("pink", seed * 17 + 3)
        private var t = 0L
        private val buf = FloatArray(512 * 2)
        private val hiss = FloatArray(512 * 2)
        private val ones = FloatArray(512) { 1f }
        private var lpL = 0f
        private var lpR = 0f

        /** 0 at the bottom of a breath, 1 at the top, eased. */
        fun level(sec: Double): Double {
            val cyc = inS + outS
            val p = sec % cyc
            val x = if (p < inS) p / inS else 1 - (p - inS) / outS
            return 0.5 - 0.5 * cos(PI * x)
        }

        override fun add(out: FloatArray, frames: Int, g: FloatArray) {
            var done = 0
            while (done < frames) {
                val n = min(512, frames - done)
                java.util.Arrays.fill(buf, 0, n * 2, 0f)
                java.util.Arrays.fill(hiss, 0, n * 2, 0f)
                bn.add(buf, n, ones)
                pn.add(hiss, n, ones) // a little pink on top for the hiss of the wash
                val lv = level(t.toDouble() / sr).toFloat()
                // cut-off glides from about 250 Hz (low tide) to about 1.8 kHz (the wave in)
                val fc = 250f + 1550f * lv * lv
                val a = (1 - exp(-2 * PI * fc / sr)).toFloat()
                val amp = 0.22f + 0.78f * lv
                var o = 0
                for (i in 0 until n) {
                    val inL = buf[o] * 0.9f + hiss[o] * 0.35f * lv
                    val inR = buf[o + 1] * 0.9f + hiss[o + 1] * 0.35f * lv
                    lpL += a * (inL - lpL)
                    lpR += a * (inR - lpR)
                    val k = g[done + i] * amp * 1.64f
                    out[(done + i) * 2] += lpL * k
                    out[(done + i) * 2 + 1] += lpR * k
                    o += 2
                }
                t += n
                done += n
            }
        }
    }

    /** A band-pass filter that can glide (state-variable, stable while its centre moves). */
    private class Svf {
        private var ic1 = 0f
        private var ic2 = 0f
        private var a1 = 0f
        private var a2 = 0f
        private var a3 = 0f
        private var k = 1f

        fun tune(fc: Double, q: Double, sr: Int) {
            val g = kotlin.math.tan(PI * fc.coerceIn(20.0, sr * 0.45) / sr)
            k = (1.0 / q).toFloat()
            a1 = (1.0 / (1.0 + g * (g + k))).toFloat()
            a2 = (g * a1).toFloat()
            a3 = (g * a2).toFloat()
        }

        fun band(v0: Float): Float {
            val v3 = v0 - ic2
            val v1 = a1 * ic1 + a2 * v3
            val v2 = ic2 + a2 * ic1 + a3 * v3
            ic1 = 2 * v1 - ic1
            ic2 = 2 * v2 - ic2
            return v1 * k // peak gain 1
        }
    }

    /** A slow random wander between 0 and 1 (new aim every few seconds, glided to). */
    private class Drift(private val rnd: Rand, private val sr: Int, private val minS: Double, private val maxS: Double, private val tauS: Double) {
        private var v = 0.5 + 0.3 * rnd.next()
        private var aim = v
        private var left = 0
        fun step(n: Int): Double {
            left -= n
            if (left <= 0) {
                aim = 0.5 + 0.5 * rnd.next()
                left = ((minS + (maxS - minS) * (0.5 + 0.5 * rnd.next())) * sr).toInt()
            }
            v += (aim - v) * (1 - exp(-n / (tauS * sr)))
            return v
        }
    }

    /**
     * Wind, shaped on real recordings: most of its energy low (below 500 Hz) and falling away above 1 kHz, slow gusts
     * every several seconds, and quick turbulence (1–3 flutters a second) inside them; a faint howl on strong gusts.
     */
    class Wind(private val sr: Int, seed: Long = System.nanoTime()) : Source {
        private val rnd = Rand(seed * 7 + 11)
        private val nl = Rand(seed + 1)
        private val nr = Rand(seed + 2)
        private var bl = 0f
        private var br = 0f
        private val pl = FloatArray(7)
        private val pr = FloatArray(7)
        private val bodyL = Svf()
        private val bodyR = Svf()
        private val howl = Svf()
        private var lpL = 0f
        private var lpR = 0f
        private val gust = Drift(rnd, sr, 4.0, 12.0, 2.2)
        private val swell = Drift(rnd, sr, 12.0, 30.0, 6.0)
        private val turbL = Drift(rnd, sr, 0.12, 0.6, 0.08)
        private val turbR = Drift(rnd, sr, 0.12, 0.6, 0.08)
        private val turb2 = Drift(rnd, sr, 0.4, 1.5, 0.25)

        private fun pink(w: Float, b: FloatArray): Float {
            b[0] = 0.99886f * b[0] + w * 0.0555179f
            b[1] = 0.99332f * b[1] + w * 0.0750759f
            b[2] = 0.96900f * b[2] + w * 0.1538520f
            b[3] = 0.86650f * b[3] + w * 0.3104856f
            b[4] = 0.55000f * b[4] + w * 0.5329522f
            b[5] = -0.7616f * b[5] - w * 0.0168980f
            val p = b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362f
            b[6] = w * 0.115926f
            return p * 0.11f
        }

        override fun add(out: FloatArray, frames: Int, g: FloatArray) {
            var done = 0
            while (done < frames) {
                val n = min(32, frames - done)
                val gu = gust.step(n)
                val sw = swell.step(n)
                val strength = (0.6 * gu + 0.4 * sw).coerceIn(0.0, 1.0)
                // turbulence: quick flutters, a little different in each ear
                val tl = turbL.step(n)
                val tr = turbR.step(n)
                val t2 = turb2.step(n)
                val base = 0.2 + 0.8 * strength * strength
                val ampL = (base * (0.3 + 1.0 * tl * tl) * (0.6 + 0.6 * t2)).toFloat()
                val ampR = (base * (0.3 + 1.0 * tr * tr) * (0.6 + 0.6 * t2)).toFloat()
                bodyL.tune(170 + 260 * strength + 60 * tl, 0.8, sr)
                bodyR.tune(180 + 250 * strength + 60 * tr, 0.8, sr)
                howl.tune(420 + 380 * strength, 9.0, sr)
                val cut = 500 + 700 * strength
                val a = (1 - exp(-2 * PI * cut / sr)).toFloat()
                val hw = (0.35 * kotlin.math.max(0.0, strength - 0.6) / 0.4).toFloat()
                for (i in 0 until n) {
                    val wl = nl.next()
                    val wr = nr.next()
                    bl = (bl + 0.02f * wl) / 1.02f
                    br = (br + 0.02f * wr) / 1.02f
                    val xl = bl * 3.5f + pink(wl, pl) * 0.5f
                    val xr = br * 3.5f + pink(wr, pr) * 0.5f
                    lpL += a * (xl - lpL)
                    lpR += a * (xr - lpR)
                    val h = howl.band(lpL + lpR) * hw
                    val l = (lpL * 0.6f + bodyL.band(xl) * 0.9f) * ampL + h
                    val r = (lpR * 0.6f + bodyR.band(xr) * 0.9f) * ampR + h
                    val k = g[done + i] * 1.083f
                    out[(done + i) * 2] += l * k
                    out[(done + i) * 2 + 1] += r * k
                }
                done += n
            }
        }
    }

    private class Layer(val id: String, val src: Source, var gain: Float, var target: Float, var dropping: Boolean = false, var fresh: Boolean = true)

    private val layers = ArrayList<Layer>()
    private val lock = Any()
    private var master = 0f
    private var masterTarget = 0f
    private var masterStep = 0f // per frame, toward the target
    private var gbuf = FloatArray(0)

    /** Adds a layer or changes its volume (0..1). Volume glides over about 0.3 s; a new layer fades in over 1.5 s. */
    fun set(id: String, src: () -> Source, vol: Float) {
        synchronized(lock) {
            val l = layers.firstOrNull { it.id == id }
            if (l != null) {
                l.target = vol.coerceIn(0f, 1f)
                if (l.dropping) l.fresh = true
                l.dropping = false
            } else {
                layers.add(Layer(id, src(), 0f, vol.coerceIn(0f, 1f)))
            }
        }
    }

    /** Fades a layer out (0.8 s) and then lets it go. */
    fun remove(id: String) {
        synchronized(lock) {
            layers.firstOrNull { it.id == id }?.let {
                it.target = 0f
                it.dropping = true
            }
        }
    }

    fun ids(): List<String> = synchronized(lock) { layers.filter { !it.dropping }.map { it.id } }

    /** Overall level glides to [to] over [seconds] (fade in, fade out for the sleep timer, pause). */
    fun fadeTo(to: Float, seconds: Double) {
        synchronized(lock) {
            masterTarget = to.coerceIn(0f, 1f)
            val frames = max(1.0, seconds * sr)
            masterStep = (abs(masterTarget - master) / frames).toFloat()
            if (masterStep == 0f) master = masterTarget
        }
    }

    val level: Float get() = master
    val faded: Boolean get() = synchronized(lock) { master == masterTarget }

    /** Fills [out] with [frames] stereo frames. */
    fun render(out: FloatArray, frames: Int) {
        java.util.Arrays.fill(out, 0, frames * 2, 0f)
        if (gbuf.size < frames) gbuf = FloatArray(frames)
        synchronized(lock) {
            val up = 1f / (1.5f * sr)
            val down = 1f / (0.8f * sr)
            val glide = 1f / (0.3f * sr)
            val it = layers.iterator()
            while (it.hasNext()) {
                val l = it.next()
                var gg = l.gain
                val rise = if (l.fresh) up else glide
                val fall = if (l.dropping) down else glide
                for (i in 0 until frames) {
                    if (gg < l.target) gg = min(l.target, gg + rise) else if (gg > l.target) gg = max(l.target, gg - fall)
                    gbuf[i] = gg * gg // a gentle curve: the slider feels even
                }
                l.gain = gg
                if (gg >= l.target) l.fresh = false
                if (gg > 0f || l.target > 0f) l.src.add(out, frames, gbuf)
                if (l.dropping && gg <= 0f) it.remove()
            }
            // overall level, then a soft ceiling so a loud mix never clips
            var m = master
            for (i in 0 until frames) {
                if (m < masterTarget) m = min(masterTarget, m + masterStep) else if (m > masterTarget) m = max(masterTarget, m - masterStep)
                val k = m * m
                out[i * 2] = soft(out[i * 2] * k)
                out[i * 2 + 1] = soft(out[i * 2 + 1] * k)
            }
            master = m
        }
    }

    private fun soft(v: Float): Float = if (abs(v) < 0.7f) v else (if (v < 0) -1 else 1) * (0.7f + 0.29f * tanh(((abs(v) - 0.7f) / 0.29f).toDouble()).toFloat())

    companion object {
        /** The breathing waves' shape: 0 at the bottom of a breath, 1 at the top. */
        fun breathLevel(sec: Double) = BreathWaves(44100).level(sec)
    }
}
