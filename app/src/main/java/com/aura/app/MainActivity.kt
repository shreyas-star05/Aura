package com.aura.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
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
import java.io.File
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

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
    @Volatile private var volCount = false // jaap: the volume buttons add one instead of changing the volume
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
    private var pickAudioFor: String? = null
    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> audioPicked(uri) }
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
        Web.setup(this, web, Bridge(), "AuraNative", chants = true)
        ChantService.listener = { type, json -> emit(type, json) }
        SoundService.listener = { type, json -> emit(type, json) }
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
        // Tapping the sounds notification opens the Sounds screen.
        if (i?.getStringExtra("go") == "sounds") {
            launch.put("sheet", "sounds")
            i.removeExtra("go")
        }
        if (i == null || !BuildConfig.DEBUG) return
        // Test build only: sample data, screens and a real alarm for the automatic emulator check.
        if (i.getBooleanExtra("demo", false)) launch.put("demo", true)
        if (i.hasExtra("lite")) launch.put("lite", i.getBooleanExtra("lite", false))
        if (i.getBooleanExtra("quiet", false)) launch.put("quiet", true)
        i.getStringExtra("screen")?.let { launch.put("screen", it) }
        i.getStringExtra("sheet")?.let { launch.put("sheet", it) }
        val s = i.getIntExtra("test_alarm", 0)
        if (s > 0) main.postDelayed({ Alarms.testRing(this, s, i.getStringExtra("test_stop") ?: "speak") }, 1500)
        // A recording counted by itself, three times, with the screen off (test build only: a 2-second tone).
        i.getStringExtra("test_chant")?.let { file ->
            try {
                val dir = ChantService.dir(this).apply { mkdirs() }
                assets.open("ci/test-chant.m4a").use { inp -> File(dir, file).outputStream().use { inp.copyTo(it) } }
            } catch (e: Exception) {
                Log.w(TAG, "test chant file", e)
            }
            main.postDelayed({
                ChantService.play(
                    this,
                    JSONObject().put("id", "test").put("file", file).put("per", 1).put("target", 3).put("title", "Test chant").toString(),
                )
            }, 1500)
        }
        // Soothing sounds with the screen off (test build only): rain, brown noise and wind; timer in minutes (0: none).
        val sm = i.getIntExtra("test_sounds_min", -1)
        if (sm >= 0) {
            main.postDelayed({
                SoundService.set(this, """{"layers":[{"id":"rain","vol":0.8},{"id":"brown","vol":0.6},{"id":"wind","vol":0.5}],"timer":$sm,"resetTimer":true}""")
            }, 500)
        }
        // "Smooth my voice" on a bundled phone-like recording (test build only).
        if (i.getBooleanExtra("test_polish", false)) {
            polisher.execute {
                val id = "t_polish"
                try {
                    Store.recRaw(this, id).delete()
                    assets.open("ci/test-voice.m4a").use { inp -> Store.recFile(this, id).apply { parentFile?.mkdirs() }.outputStream().use { inp.copyTo(it) } }
                    val before = durationMs(Store.recFile(this, id))
                    val t0 = System.currentTimeMillis()
                    val o = polishNow(id, true)
                    val f = Store.recFile(this, id)
                    Log.i(TAG, "POLISH_TEST ok=${o.optBoolean("ok")} smooth=${o.optBoolean("smooth")} before=$before after=${durationMs(f)} " +
                        "ms=${System.currentTimeMillis() - t0} bytes=${f.length()} raw=${Store.recRaw(this, id).exists()}")
                    val off = polishNow(id, false)
                    Log.i(TAG, "POLISH_TEST_OFF ok=${off.optBoolean("ok")} smooth=${off.optBoolean("smooth")} after=${durationMs(f)}")
                    // A minute-long one, to see how long smoothing takes.
                    val long = "t_polish60"
                    Store.recRaw(this, long).delete()
                    assets.open("ci/test-voice-60.m4a").use { inp -> Store.recFile(this, long).outputStream().use { inp.copyTo(it) } }
                    val t1 = System.currentTimeMillis()
                    val lo = polishNow(long, true)
                    Log.i(TAG, "POLISH_LONG ok=${lo.optBoolean("ok")} in=${durationMs(Store.recRaw(this, long))} ms=${System.currentTimeMillis() - t1}")
                    Store.recFile(this, long).delete()
                    Store.recRaw(this, long).delete()
                } catch (e: Exception) {
                    Log.w(TAG, "POLISH_TEST failed", e)
                }
            }
        }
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val vol = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (volCount && vol && pageReady) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.i(TAG, "jaap volume count")
                emit("vol", "{}")
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Vibrator::class.java)
    }

    override fun onPause() {
        emit("pause", "{}")
        super.onPause()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        ChantService.listener = null
        SoundService.listener = null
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

    /** A song file picked for a chant: copied into the app's own storage (files/chants/<id>.<ext>). */
    private fun audioPicked(uri: Uri?) {
        val id = pickAudioFor ?: return
        pickAudioFor = null
        if (uri == null) {
            emit("audioPicked", JSONObject().put("id", id).put("ok", false).put("cancelled", true).toString())
            return
        }
        Thread {
            val out = JSONObject().put("id", id)
            try {
                val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60)
                val name = displayName(uri) ?: "recording"
                val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,5}")) } ?: "m4a"
                val dir = ChantService.dir(this).apply { mkdirs() }
                val tmp = File(dir, "$safe.part")
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("can't read the file")
                input.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                val r = MediaMetadataRetriever()
                val ms = try {
                    r.setDataSource(tmp.path)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } catch (e: Exception) {
                    0L
                } finally {
                    r.release()
                }
                if (ms <= 0) {
                    tmp.delete()
                    out.put("ok", false).put("error", "not audio")
                } else {
                    dir.listFiles()?.filter { it.name.startsWith("$safe.") && it.name != tmp.name }?.forEach { it.delete() }
                    val f = File(dir, "$safe.$ext")
                    if (!tmp.renameTo(f)) throw IllegalStateException("can't save the file")
                    out.put("ok", true).put("file", f.name).put("name", name).put("dur", ms / 1000.0).put("bytes", f.length())
                }
            } catch (e: Exception) {
                Log.w(TAG, "audio pick failed", e)
                out.put("ok", false).put("error", e.message ?: "failed")
            }
            emit("audioPicked", out.toString())
        }.start()
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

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

    /** One recording at a time is smoothed, in the background. */
    private val polisher = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun polishNow(id: String, on: Boolean): JSONObject {
        val cur = Store.recFile(this, id)
        val raw = Store.recRaw(this, id)
        val o = JSONObject().put("state", "polished").put("id", id)
        try {
            // Keep the recording as made the first time, so smoothing can be turned off or redone later.
            if (!raw.exists()) {
                if (!cur.exists()) {
                    o.put("ok", false).put("smooth", false).put("message", "The recording is missing.")
                    emit("rec", o.toString())
                    return o
                }
                if (!cur.renameTo(raw)) cur.copyTo(raw, overwrite = true)
            }
            var smooth = false
            var ms = 0L
            if (on) {
                val r = VoicePolish.run(raw, cur)
                if (r.ok) {
                    smooth = true
                    ms = r.outMs
                } else {
                    o.put("message", if (r.error == "silent") "Couldn’t hear a voice in it, so it’s kept as recorded." else "Couldn’t smooth it, so it’s kept as recorded.")
                    if (r.error == "silent") o.put("silent", true)
                }
            }
            if (!smooth) {
                raw.copyTo(cur, overwrite = true)
                ms = durationMs(cur)
            }
            o.put("ok", on == smooth).put("smooth", smooth).put("ms", ms)
        } catch (e: Exception) {
            Log.w(TAG, "polish $id", e)
            if (!cur.exists() && raw.exists()) {
                try {
                    raw.copyTo(cur, overwrite = true)
                } catch (x: Exception) {
                    // ignore
                }
            }
            o.put("ok", false).put("smooth", false).put("message", "Couldn’t smooth it, so it’s kept as recorded.")
        }
        emit("rec", o.toString())
        return o
    }

    private fun durationMs(f: File): Long = try {
        val m = android.media.MediaMetadataRetriever()
        try {
            m.setDataSource(f.path)
            m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            m.release()
        }
    } catch (e: Exception) {
        0L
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
            polisher.execute {
                Store.recFile(this@MainActivity, id).delete()
                Store.recRaw(this@MainActivity, id).delete()
            }
        }

        /** Smooth my voice on (cleaned copy plays) or off (the recording as made plays). Answers with a 'rec' event. */
        @JavascriptInterface
        fun recPolish(id: String, on: Boolean) {
            polisher.execute { polishNow(id, on) }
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

        /** Jaap and breathing: keep the screen on, and (if wanted) count with the volume buttons. */
        @JavascriptInterface
        fun jaapMode(on: Boolean, volKeys: Boolean) = runOnUiThread {
            volCount = on && volKeys
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        /** A short buzz for each count; a longer one at the end of a mala. */
        @JavascriptInterface
        fun buzz(ms: Int) {
            val v = vibrator() ?: return
            try {
                val effect = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ms <= 20 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ms <= 60 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                    else -> VibrationEffect.createOneShot(ms.coerceIn(10, 400).toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
                }
                v.vibrate(effect)
            } catch (e: Exception) {
                Log.w(TAG, "buzz", e)
            }
        }

        /** Shares a shlok picture made by the page (JPEG, base64) with any app. */
        @JavascriptInterface
        fun shareImage(b64: String, text: String): Boolean = try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val dir = File(cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, "aura_shlok_${System.currentTimeMillis()}.jpg")
            f.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, text)
                clipData = ClipData.newRawUri("", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runOnUiThread {
                try {
                    startActivity(Intent.createChooser(send, "Share this shlok"))
                } catch (e: Exception) {
                    Log.w(TAG, "share failed", e)
                    emit("openfail", JSONObject().put("what", "share").toString())
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "share failed", e)
            false
        }

        /** Opens a web page in the phone's own apps (YouTube, a browser). Aura itself stays offline. */
        @JavascriptInterface
        fun openUrl(url: String): Boolean {
            if (!url.startsWith("https://")) return false
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Log.w(TAG, "open url failed", e)
                    emit("openfail", JSONObject().put("what", "url").toString())
                }
            }
            return true
        }

        /** Jaap with a singer's recording: pick the file, then play, pause, resume, stop. */
        @JavascriptInterface
        fun pickAudio(id: String) = runOnUiThread {
            pickAudioFor = id
            try {
                pickAudio.launch(arrayOf("audio/*"))
            } catch (e: Exception) {
                pickAudioFor = null
                emit("audioPicked", JSONObject().put("id", id).put("ok", false).put("error", "no file picker").toString())
            }
        }

        @JavascriptInterface
        fun removeAudio(file: String) {
            val dir = ChantService.dir(this@MainActivity)
            val f = File(dir, file)
            if (f.parentFile?.canonicalPath == dir.canonicalPath) f.delete()
        }

        @JavascriptInterface
        fun chantPlay(cfg: String) = ChantService.play(this@MainActivity, cfg)

        @JavascriptInterface
        fun chantPause() = runOnUiThread { ChantService.current?.pauseChant() }

        @JavascriptInterface
        fun chantResume() = runOnUiThread { ChantService.current?.resumeChant() }

        @JavascriptInterface
        fun chantStop() = runOnUiThread { ChantService.current?.stopChant("user") }

        @JavascriptInterface
        fun chantState(): String = ChantService.state()

        /** Soothing sounds: {layers:[{id, vol}], timer: minutes (0 = until stopped), resetTimer}. */
        @JavascriptInterface
        fun soundsSet(cfg: String) = runOnUiThread { SoundService.set(this@MainActivity, cfg) }

        @JavascriptInterface
        fun soundsPause() = runOnUiThread { SoundService.current?.pauseSounds() }

        @JavascriptInterface
        fun soundsResume() = runOnUiThread { SoundService.current?.resumeSounds() }

        @JavascriptInterface
        fun soundsStop() = runOnUiThread { SoundService.current?.stopSounds("user") }

        @JavascriptInterface
        fun soundsState(): String = SoundService.state()

        @JavascriptInterface
        fun exitApp() = runOnUiThread { moveTaskToBack(true) }
    }
}
