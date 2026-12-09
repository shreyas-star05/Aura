package com.aura.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.util.Date

/**
 * The ringing screen, shown over the lock screen: the lines light up as they are read, then you
 * say / type / tap them back. Emergency stop (hold or master PIN) is always one tap away.
 */
class RingActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    @Volatile private var pageReady = false
    private var mic: Mic? = null
    private var fallbackLine: TextView? = null
    @Volatile private var holdOpen = false // the page is showing today's shlok after the alarm

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (RingService.current == null) {
            finish()
            return
        }
        RingService.listener = { type, json -> onService(type, json) }
        val unlocked = getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        if (unlocked) showWeb() else showFallback()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // The alarm can't be dismissed with Back.
                RingService.current?.userActive()
            }
        })
    }

    private fun showWeb() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor(Web.BG))
        val w = WebView(this)
        root.addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        web = w
        mic = Mic(this, { emit("speech", it) }, null)
        Web.setup(this, w, RingBridge(), "AuraRing")
        w.loadUrl("https://${Web.HOST}/ring.html")
    }

    private fun emit(type: String, json: String) {
        val w = web ?: return
        if (!pageReady) return
        val js = "window.Ring&&window.Ring.onNative(${JSONObject.quote(type)},${JSONObject.quote(json)})"
        runOnUiThread {
            try {
                w.evaluateJavascript(js, null)
            } catch (e: Exception) {
                Log.w("Aura", "ring emit failed", e)
            }
        }
    }

    private fun onService(type: String, json: String) {
        if (web != null) emit(type, json) else updateFallback(type, json)
        if (type == "close") {
            mic?.stop()
            // Let the page show "done" or "snoozed" for a moment.
            val why = try {
                JSONObject(json).optString("why")
            } catch (e: Exception) {
                ""
            }
            val wait = when {
                why == "done" && holdOpen -> 5 * 60_000L // time to read the shlok; Close or Mark as read ends it sooner
                why == "done" -> 600L
                else -> 1800L
            }
            main.postDelayed({ if (!isFinishing) finishAndRemoveTask() }, wait)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        RingService.current?.userActive()
    }

    override fun onDestroy() {
        if (RingService.listener != null) RingService.listener = null
        mic?.stop()
        try {
            web?.destroy()
        } catch (e: Exception) {
            // ignore
        }
        super.onDestroy()
    }

    // ---------- plain screen used only before the phone's first unlock after a restart ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun showFallback() {
        val s = RingService.current?.state() ?: JSONObject()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor(Web.BG))
            setPadding(dp(28), dp(48), dp(28), dp(48))
        }
        fun text(t: String, size: Float, alpha: Float = 1f) = TextView(this).apply {
            text = t
            textSize = size
            setTextColor(Color.WHITE)
            this.alpha = alpha
            gravity = Gravity.CENTER
        }
        col.addView(text(DateFormat.getTimeFormat(this).format(Date()), 56f).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
        col.addView(text("Good morning", 20f, 0.8f))
        val line = text(s.optJSONArray("lines")?.optString(0).orEmpty(), 24f)
        line.setPadding(0, dp(36), 0, dp(36))
        fallbackLine = line
        col.addView(line)
        val btn = text("Hold to stop", 18f).apply {
            setPadding(dp(24), dp(18), dp(24), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(40).toFloat()
                setColor(Color.parseColor("#33FFFFFF"))
                setStroke(dp(1), Color.parseColor("#66FFFFFF"))
            }
        }
        var down = 0L
        btn.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    down = e.eventTime
                    v.alpha = 0.6f
                    main.postDelayed({
                        if (down != 0L) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            RingService.current?.complete("hold")
                        }
                    }, 2000)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    down = 0L
                    v.alpha = 1f
                    main.removeCallbacksAndMessages(null)
                }
            }
            true
        }
        col.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(col)
    }

    private fun updateFallback(type: String, json: String) {
        if (type != "phase") return
        val o = try {
            JSONObject(json)
        } catch (e: Exception) {
            return
        }
        val i = o.optInt("line", -1)
        if (i >= 0) fallbackLine?.text = o.optJSONArray("lines")?.optString(i).orEmpty()
        if (o.optString("phase") == "done") fallbackLine?.text = "Have a wonderful day."
    }

    /** window.AuraRing.* for ring.html. Runs on a background thread. */
    inner class RingBridge {
        @JavascriptInterface
        fun ready(): String {
            pageReady = true
            return state()
        }

        @JavascriptInterface
        fun state(): String = RingService.current?.state()?.toString() ?: JSONObject().put("phase", "end").toString()

        @JavascriptInterface
        fun active() = runOnUiThread { RingService.current?.userActive() }

        @JavascriptInterface
        fun listen(on: Boolean) = runOnUiThread {
            RingService.current?.setListening(on)
            if (on) mic?.start("en-IN") else mic?.stop()
        }

        @JavascriptInterface
        fun speechAvailable(): Boolean = mic?.available() ?: false

        @JavascriptInterface
        fun lineOk(i: Int) = runOnUiThread { RingService.current?.lineOk() }

        @JavascriptInterface
        fun complete(method: String) = runOnUiThread { RingService.current?.complete(method) }

        @JavascriptInterface
        fun snooze() = runOnUiThread { RingService.current?.snooze() }

        @JavascriptInterface
        fun hold() = runOnUiThread { RingService.current?.emergency("hold") }

        @JavascriptInterface
        fun pin(p: String): Boolean {
            val ok = Store.checkPin(this@RingActivity, p)
            if (ok) runOnUiThread { RingService.current?.emergency("pin") }
            return ok
        }

        @JavascriptInterface
        fun keepOpen() {
            holdOpen = true
        }

        @JavascriptInterface
        fun gitaRead(ref: String) {
            Store.addAction(this@RingActivity, JSONObject().put("type", "gita").put("ref", ref).put("date", java.time.LocalDate.now().toString()))
            Store.markGitaDone(this@RingActivity, ref)
        }

        @JavascriptInterface
        fun dismiss() = runOnUiThread { if (!isFinishing) finishAndRemoveTask() }

        @JavascriptInterface
        fun haptic(kind: String) = runOnUiThread {
            web?.performHapticFeedback(
                if (kind == "confirm" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.CLOCK_TICK,
            )
        }
    }
}
