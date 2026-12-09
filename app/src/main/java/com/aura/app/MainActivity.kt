package com.aura.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/**
 * Hosts the app screens (assets/www) and gives them what a web page can't do: real alarms, the
 * offline AI voice, the mic, recordings, reading text from photos, previews and permissions.
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "Aura"

        @Volatile
        private var current: WeakReference<MainActivity>? = null
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pageReady = false
    private var launch = JSONObject()
    private val mic by lazy { Mic(this, { emit("speech", it) }, { answer -> requestMic(answer) }) }
    private val recorder by lazy { Recorder(this) { emit("rec", it) } }
    private var preview: Routine? = null
    private var sampler: MediaPlayer? = null
    private var micAnswer: ((Boolean) -> Unit)? = null
    private var cameraUri: Uri? = null

    private val askMicLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micAnswer?.invoke(ok)
        micAnswer = null
        emit("permissions", "{}")
    }
    private val askNotifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        emit("permissions", "{}")
        if (!Alarms.canExact(this)) openSettingsFor("exact")
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> readText(uri) }
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        readText(if (ok) cameraUri else null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor(Web.BG))
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        Web.setup(this, web, Bridge(), "AuraNative")
        readLaunch(intent)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!pageReady) {
                    moveTaskToBack(true)
                    return
                }
                web.evaluateJavascript("(window.Aura&&window.Aura.back)?window.Aura.back():false") { r ->
                    if (r != "true") moveTaskToBack(true)
                }
            }
        })
        Alarms.ensureChannel(this)
        web.loadUrl("https://${Web.HOST}/index.html")
    }

    /** Sends an event to the page: window.Aura.onNative(type, json). */
    fun emit(type: String, json: String) {
        if (!pageReady) return
        val js = "window.Aura&&window.Aura.onNative&&window.Aura.onNative(${JSONObject.quote(type)},${JSONObject.quote(json)})"
        runOnUiThread {
            try {
                web.evaluateJavascript(js, null)
            } catch (e: Exception) {
                Log.w(TAG, "emit failed", e)
            }
        }
    }

    private fun requestMic(answer: (Boolean) -> Unit) {
        micAnswer = answer
        askMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun readLaunch(i: Intent?) {
        if (i == null || !BuildConfig.DEBUG) return
        // Test build only: sample data, screens and a real alarm for the automatic emulator check.
        if (i.getBooleanExtra("demo", false)) launch.put("demo", true)
        if (i.hasExtra("lite")) launch.put("lite", i.getBooleanExtra("lite", false))
        if (i.getBooleanExtra("quiet", false)) launch.put("quiet", true)
        i.getStringExtra("screen")?.let { launch.put("screen", it) }
        i.getStringExtra("sheet")?.let { launch.put("sheet", it) }
        val s = i.getIntExtra("test_alarm", 0)
        if (s > 0) main.postDelayed({ Alarms.testRing(this, s, i.getStringExtra("test_stop") ?: "speak") }, 1500)
        if (i.getBooleanExtra("test_tts", false)) {
            Voice.render(this, "t_test", "This is my morning voice, made right here on this phone.", "heart") { ok, info ->
                val f = Store.ttsFile(this, "heart", "t_test")
                Log.i(TAG, "TTS_TEST ok=$ok info=$info bytes=${f.length()}")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readLaunch(intent)
        if (pageReady && launch.length() > 0) {
            val o = launch
            launch = JSONObject()
            emit("open", o.toString())
        }
    }

    override fun onResume() {
        super.onResume()
        emit("resume", "{}")
    }

    override fun onPause() {
        emit("pause", "{}")
        super.onPause()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        try {
            mic.stop()
            recorder.cancel()
            preview?.stop()
            stopSampleNow()
            web.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "cleanup", e)
        }
        super.onDestroy()
    }

    // ---------------- helpers ----------------

    private fun alarmStatus(): String {
        val nm = getSystemService(NotificationManager::class.java)
        val full = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) nm.canUseFullScreenIntent() else true
        val pm = getSystemService(PowerManager::class.java)
        return JSONObject()
            .put("notifications", NotificationManagerCompat.from(this).areNotificationsEnabled())
            .put("exact", Alarms.canExact(this))
            .put("fullScreen", full)
            .put("battery", pm.isIgnoringBatteryOptimizations(packageName))
            .put("mic", hasMic())
            .put("brand", Build.MANUFACTURER)
            .toString()
    }

    private fun requestAlarmPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        when {
            !NotificationManagerCompat.from(this).areNotificationsEnabled() -> openSettingsFor("notifications")
            !Alarms.canExact(this) -> openSettingsFor("exact")
        }
    }

    @SuppressLint("BatteryLife")
    private fun openSettingsFor(which: String) {
        val pkg = Uri.parse("package:$packageName")
        val tries = mutableListOf<Intent>()
        when (which) {
            "notifications" -> tries += Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            "exact" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) tries += Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)
            "fullscreen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                tries += Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg)
            }
            "battery" -> {
                tries += Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)
                tries += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
        }
        tries += Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        for (i in tries) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) {
                Log.w(TAG, "settings screen not available: ${i.action}")
            }
        }
    }

    private fun readText(uri: Uri?) {
        if (uri == null) {
            emit("ocr", JSONObject().put("ok", false).put("cancelled", true).toString())
            return
        }
        Ocr.read(this, uri) { ok, text -> emit("ocr", JSONObject().put("ok", ok).put("text", text).toString()) }
    }

    private fun startPreview(json: String) {
        preview?.stop()
        val o = JSONObject(json)
        val arr = o.optJSONArray("lines") ?: JSONArray()
        val lines = (0 until arr.length()).mapNotNull { i ->
            val p = arr.optJSONArray(i) ?: return@mapNotNull null
            p.optString(0) to p.optString(1)
        }
        val r = Routine(this, lines, o.optJSONObject("alarm") ?: JSONObject(), ringing = false,
            musicVol = o.optDouble("musicVol", 0.5).toFloat()) { type, ev -> emit("preview", ev.put("type", type).toString()) }
        preview = r
        r.start()
    }

    private fun stopSampleNow() {
        main.removeCallbacksAndMessages("sample")
        sampler?.let {
            try {
                it.stop()
            } catch (e: Exception) {
                // ignore
            }
            it.release()
        }
        sampler = null
    }

    private fun playSample(kind: String, key: String) {
        stopSampleNow()
        val asset: String?
        val file: File?
        when (kind) {
            "voice" -> { asset = "audio/voice/$key/p_sample.m4a"; file = null }
            "music" -> { asset = "audio/music/$key.ogg"; file = null }
            "rec" -> { asset = null; file = Store.recFile(this, key) }
            else -> {
                val voice = key.substringBefore('|')
                val id = key.substringAfter('|')
                if (Store.isBuiltin(id)) { asset = "audio/voice/$voice/$id.m4a"; file = null } else { asset = null; file = Store.ttsFile(this, voice, id) }
            }
        }
        if (file != null && !file.exists()) {
            emit("sample", JSONObject().put("state", "missing").put("kind", kind).put("key", key).toString())
            return
        }
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            if (asset != null) assets.openFd(asset).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) } else mp.setDataSource(file!!.path)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener {
                if (sampler === it) stopSampleNow()
                emit("sample", JSONObject().put("state", "end").put("kind", kind).put("key", key).toString())
            }
            sampler = mp
            mp.prepareAsync()
            emit("sample", JSONObject().put("state", "playing").put("kind", kind).put("key", key).toString())
            if (kind == "music") {
                // A short taste of the track, faded out.
                for (step in 0..20) {
                    main.postAtTime({
                        if (sampler === mp) try {
                            val v = 1f - step / 20f
                            mp.setVolume(v, v)
                        } catch (e: Exception) {
                            // ignore
                        }
                        if (step == 20 && sampler === mp) {
                            stopSampleNow()
                            emit("sample", JSONObject().put("state", "end").put("kind", kind).put("key", key).toString())
                        }
                    }, "sample", android.os.SystemClock.uptimeMillis() + 12_000 + step * 150L)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "sample failed", e)
            mp.release()
            emit("sample", JSONObject().put("state", "end").put("kind", kind).put("key", key).toString())
        }
    }

    /** Everything the page can call, as window.AuraNative.*. Runs on a background thread. */
    inner class Bridge {
        @JavascriptInterface
        fun ready(): String {
            pageReady = true
            val o = JSONObject()
                .put("inApp", true)
                .put("version", BuildConfig.VERSION_NAME)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("debug", BuildConfig.DEBUG)
            val keys = launch.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                o.put(k, launch.get(k))
            }
            launch = JSONObject()
            return o.toString()
        }

        @JavascriptInterface
        fun sync(json: String): String = try {
            Store.savePlan(this@MainActivity, json)
            Alarms.rescheduleAll(this@MainActivity, "app").toString()
        } catch (e: Exception) {
            Log.w(TAG, "sync failed", e)
            JSONObject().put("error", e.message ?: "sync failed").toString()
        }

        @JavascriptInterface
        fun takeActions(): String = Store.takeActions(this@MainActivity)

        @JavascriptInterface
        fun alarmStatus(): String = this@MainActivity.alarmStatus()

        @JavascriptInterface
        fun requestAlarmPermissions() = runOnUiThread { this@MainActivity.requestAlarmPermissions() }

        @JavascriptInterface
        fun openSettings(which: String) = runOnUiThread { openSettingsFor(which) }

        @JavascriptInterface
        fun askMic() = runOnUiThread {
            if (hasMic()) emit("permissions", "{}") else requestMic { }
        }

        @JavascriptInterface
        fun preview(json: String) = runOnUiThread {
            try {
                startPreview(json)
            } catch (e: Exception) {
                Log.w(TAG, "preview failed", e)
            }
        }

        @JavascriptInterface
        fun stopPreview() = runOnUiThread {
            preview?.stop()
            preview = null
        }

        @JavascriptInterface
        fun sample(kind: String, key: String) = runOnUiThread { playSample(kind, key) }

        @JavascriptInterface
        fun stopSample() = runOnUiThread { stopSampleNow() }

        @JavascriptInterface
        fun render(id: String, text: String, voice: String) {
            Voice.render(this@MainActivity, id, text, voice) { ok, info ->
                emit("rendered", JSONObject().put("id", id).put("voice", voice).put("ok", ok).put("info", info).toString())
            }
        }

        @JavascriptInterface
        fun hasAudio(id: String, voice: String): Boolean = Store.ttsFile(this@MainActivity, voice, id).exists()

        @JavascriptInterface
        fun dropAudio(id: String) = Voice.delete(this@MainActivity, id)

        @JavascriptInterface
        fun engine(): String = JSONObject().put("status", Voice.status).put("pending", Voice.pending()).toString()

        @JavascriptInterface
        fun speechAvailable(): Boolean = mic.available()

        @JavascriptInterface
        fun startListening(lang: String) = runOnUiThread { mic.start(lang) }

        @JavascriptInterface
        fun stopListening() = runOnUiThread { mic.stop() }

        @JavascriptInterface
        fun ocr(source: String) = runOnUiThread {
            try {
                if (source == "camera") {
                    val dir = File(cacheDir, "camera").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    val f = File(dir, "photo_${System.currentTimeMillis()}.jpg")
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                    cameraUri = uri
                    takePhoto.launch(uri)
                } else {
                    pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            } catch (e: Exception) {
                Log.w(TAG, "picker failed", e)
                readText(null)
            }
        }

        @JavascriptInterface
        fun recStart(id: String) = runOnUiThread {
            if (hasMic()) recorder.start(id) else requestMic { ok ->
                if (ok) recorder.start(id) else emit("rec", JSONObject().put("state", "failed").put("message", "Microphone permission is off.").toString())
            }
        }

        @JavascriptInterface
        fun recStop() = runOnUiThread { recorder.stop() }

        @JavascriptInterface
        fun recCancel() = runOnUiThread { recorder.cancel() }

        @JavascriptInterface
        fun recDelete(id: String) {
            Store.recFile(this@MainActivity, id).delete()
        }

        @JavascriptInterface
        fun setPin(pin: String) = Store.setPin(this@MainActivity, pin)

        @JavascriptInterface
        fun clearPin() = Store.clearPin(this@MainActivity)

        @JavascriptInterface
        fun hasPin(): Boolean = Store.hasPin(this@MainActivity)

        @JavascriptInterface
        fun haptic(kind: String) = runOnUiThread {
            val c = when (kind) {
                "confirm" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
                "reject" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
                else -> HapticFeedbackConstants.CLOCK_TICK
            }
            web.performHapticFeedback(c)
        }

        @JavascriptInterface
        fun exitApp() = runOnUiThread { moveTaskToBack(true) }
    }
}
