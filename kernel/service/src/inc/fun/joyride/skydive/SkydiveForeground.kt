package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.*
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.R
import inc.`fun`.joyride.StartWidget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class SkydiveForeground : android.app.Service() {
    companion object {
        private val current = MutableStateFlow<SkydiveForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
    }
    private val main = Handler(Looper.getMainLooper())
    private val timing by lazy { JSONObject(assets.open("skydive/timing.json").bufferedReader()
        .use { it.readText() }) }
    private val transport get() = timing.getJSONObject("transport")
    val handshake get() = transport.getInt("skydiveHandshakeMs")
    private val deadline = Runnable { end("Connection timed out") }
    private val start = SystemClock.elapsedRealtime()
    private lateinit var ax: SkydiveWindows
    private lateinit var screen: Rect
    private var controls: SkydiveOverlays? = null
    private lateinit var notification: Notification
    private var hasMicService = false
    private var composing = false
    private var permissionRequest: String? = null
    private val permissionTimeout = Runnable { permissionRequest?.let { voicePermission(it, false) } }
    private var gesture: SkydiveGesture? = null
    private var peer: SkydivePeer? = null
    private var target: SkydiveWindows.Target? = null
    private var serial = 0L
    private var w = 0
    private var h = 0
    private var count = 0
    // Use the encoder clock. Main-thread delivery can batch several callbacks.
    private var secondStart = 0L
    private var inSecond = 0
    private var peak = 0
    @Volatile var generation = -1L
        private set
    private val power by lazy { getSystemService(PowerManager::class.java)!! }
    private var saving = false
    private var thermal = PowerManager.THERMAL_STATUS_NONE
    private var watchingTemperature = false
    private var idle = false
    private var limits: SessionLimits? = null
    private val settle = Runnable {
        idle = true
        updateLimits()
    }
    private val temperature = PowerManager.OnThermalStatusChangedListener { status ->
        thermal = status
        updateLimits()
    }
    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> end("Screen locked")
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    saving = power.isPowerSaveMode
                    updateLimits()
                }
            }
        }
    }

    private fun updateLimits() {
        if (active !== this) return
        val next = SessionLimits.forState(idle, saving, thermal)
        if (next == limits) return
        limits = next
        peer?.limit(next)
        try {
            controls?.applyLimits(next) { end() }
        } catch (e: RuntimeException) {
            // A revoked accessibility token can prevent the critical warning from appearing.
            Log.w("Joyride", "Cannot update session overlay", e)
            end("Could not update Joyride controls")
        }
    }

    fun interaction() {
        if (active !== this) return
        main.removeCallbacks(settle)
        main.postDelayed(settle, SessionLimits.IDLE_MS)
        if (idle) {
            idle = false
            updateLimits()
        }
    }

    // A still display may stop emitting frames after a command consumes its picture.
    // Ask for a real redraw. Never give an old capture a new timestamp.
    private var redraws = 0
    private val refreshPicture = object : Runnable {
        override fun run() {
            if (generation < 0 || redraws == 0) return
            controls?.redraw()
            if (--redraws > 0) main.postDelayed(this, 200)
        }
    }

    fun expectPicture() {
        if (generation < 0 || redraws > 0) return
        redraws = 2
        main.postDelayed(refreshPicture, 150)
    }

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { end(); stopSelf(); return START_NOT_STICKY }
        if (active != null) return START_NOT_STICKY
        val projection = intent?.getParcelableExtra("projection", Intent::class.java)
        val task = intent?.getStringExtra("task")
        val access = SkydiveWindows.instance
        if (access == null || task == null || projection == null) { stopSelf(); return START_NOT_STICKY }
        ax = access
        ax.dismissEndAlert()
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("session", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        notification = Notification.Builder(this, "session").setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active)).setContentText("Tap to stop sharing and control")
            .setContentIntent(stop).setOngoing(true).build()
        hasMicService = task.isEmpty()
        startSharing(hasMicService)
        current.value = this
        registerReceiver(systemChanges, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }, RECEIVER_NOT_EXPORTED)
        try {
            screen = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
            controls = SkydiveOverlays(ax, timing.getJSONObject("overlay").getLong("announcementMs"))
            power.addThermalStatusListener(mainExecutor, temperature)
            watchingTemperature = true
            thermal = power.currentThermalStatus
            saving = power.isPowerSaveMode
            updateLimits()
            if (active !== this) return START_NOT_STICKY
            gesture = SkydiveGesture(ax, screen, controls!!, timing.getJSONObject("input").getLong("skydiveHoldMs"))
            MainActivity.update(getString(R.string.connecting))
            StartWidget.refresh(this)
            check(ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            peer = SkydivePeer(this, task, projection, captureSize(), checkNotNull(limits)).also { it.start() }
            main.postDelayed(deadline, handshake.toLong())
            main.postDelayed({ end(getString(R.string.pill_timeout), timedOut = true) },
                transport.getLong("skydiveCallMs"))
        } catch (_: Exception) { end("Could not start screen sharing. Check app control and try again.") }
        return START_NOT_STICKY
    }

    fun connected(voice: Boolean) {
        if (active !== this) return
        main.removeCallbacks(deadline)
        interaction()
        try {
            controls?.connected(voice, ::editing, { peer?.append(it) }, ::toggleMicrophone)
        } catch (_: RuntimeException) { return end("Could not open Joyride controls") }
        MainActivity.update(getString(if (voice) R.string.listening else R.string.working))
        observe()
        expectPicture()
        Log.i("Joyride", "Connected in ${SystemClock.elapsedRealtime()-start} ms")
    }

    private fun editing(open: Boolean) {
        if (active !== this || composing == open) return
        composing = open
        if (open) observe() else resumeObservation()
    }

    private fun resumeObservation() {
        observe()
        // Focus can still belong to our window until Android finishes dismissing it.
        main.postDelayed({ observe() }, 200)
    }

    internal fun accepted() {
        if (active !== this) return
        controls?.composer?.accepted()
        expectPicture()
    }

    private fun startSharing(microphone: Boolean) {
        val audio = if (microphone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or audio)
    }

    private fun toggleMicrophone(enabled: Boolean) {
        if (active !== this || permissionRequest != null) return
        if (!enabled || hasMicService) {
            peer?.microphone(enabled)
            return
        }
        // Android requires a visible activity to add a while-in-use microphone grant.
        val token = java.util.UUID.randomUUID().toString()
        permissionRequest = token
        try {
            ax.startActivity(Intent(ax, VoicePermission::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("request", token))
            main.postDelayed(permissionTimeout, 45_000)
        } catch (_: RuntimeException) { voicePermission(token, false) }
    }

    internal fun requestingVoice(token: String) = active === this && permissionRequest == token

    internal fun voicePermission(token: String, granted: Boolean) {
        if (!requestingVoice(token)) return
        main.removeCallbacks(permissionTimeout)
        permissionRequest = null
        if (granted && runCatching { startSharing(true) }.isSuccess) {
            hasMicService = true
            peer?.microphone(true)
        } else Toast.makeText(this, R.string.mic_unavailable, Toast.LENGTH_SHORT).show()
        resumeObservation()
    }

    internal fun microphoneChanged(enabled: Boolean) {
        if (active !== this) return
        controls?.composer?.microphone(enabled)
        MainActivity.update(getString(if (enabled) R.string.listening else R.string.working))
    }

    private fun captureSize() = SkydiveVideo.captureSize(screen.width(), screen.height())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::screen.isInitialized) observe()
    }

    fun observe() {
        if (active !== this) return
        val bounds = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val resized = bounds != screen
        // Close the input gate synchronously, before WindowManager moves focus.
        val next = if (composing || permissionRequest != null) null else runCatching { ax.target() }.getOrNull()
        if (!resized && target == next) return
        if (resized) {
            // The gesture mapper shares this Rect. Invalidate old coordinates even
            // when the same app and focused view survive rotation.
            screen.set(bounds)
            w = 0
            h = 0
            peer?.resize(captureSize())
        }
        controls?.targetChanged(next != null)
        target = next
        interruptInput()
        // Gesture navigation and rotation need not emit a click or scroll event.
        interaction()
    }

    fun interruptInput() {
        generation = if (target == null) -1L else ++serial
        gesture?.cancel()
        peer?.interrupt()
        main.removeCallbacks(refreshPicture)
        redraws = 0
        expectPicture()
    }

    fun frame(epoch: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || epoch != generation || epoch < 0) return false
        // The encoder can still have a picture from the previous orientation queued.
        if ((width > height) != (screen.width() > screen.height())) return false
        if (w != 0 && (w != width || h != height)) {
            end("Video resolution changed")
            return false
        }
        w = width
        h = height
        if (redraws > 0) {
            main.removeCallbacks(refreshPicture)
            redraws = 0
        }
        if (stamp - secondStart >= 1000) {
            secondStart = stamp
            inSecond = 0
        }
        peak = maxOf(peak, ++inSecond)
        if (++count == 1) Log.i("Joyride", "First picture ${w}x$h in ${SystemClock.elapsedRealtime()-start} ms")
        return true
    }

    fun dispatch(method: String, p: JSONObject, done: (Boolean) -> Unit) {
        if (active !== this) return done(false)
        if (method == "drag" && p.optString("phase") == "cancel") {
            gesture?.cancel(p.optLong("gesture_id", -1))
            return done(true)
        }
        observe()
        val window = target ?: return done(false)
        if (p.optLong("input_window", -1) != generation || w == 0) return done(false)
        interaction()
        // Shortcuts and typing can start an action without moving the pointer.
        if (method == "press_key" || method == "type_text") controls?.dismissGreeting()
        try {
            when (method) {
                "skydive_label" -> done(controls?.announce(p.getString("text")) == true)
                "skydive_ink" -> done(controls?.draw(p, w, h) == true)
                "type_text" -> done(SkydiveEditor.apply(ax, window, p, p.getString("text")))
                "press_key" -> done(when (p.getString("key").lowercase()) {
                    "back","esc","escape","browser_back","browserback","alt+left" ->
                        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "spotlight" -> {
                        val home = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                        val pkg = home?.activityInfo?.packageName ?: return done(false)
                        ax.startActivity(Intent(Intent.ACTION_ALL_APPS).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }
                    else -> SkydiveEditor.apply(ax, window, p, null)
                })
                else -> gesture!!.apply(method, p, w, h, done)
            }
        } catch (_: Exception) { done(false) }
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        current.value = null
        ax.clearBinding()
        generation = -1
        main.removeCallbacksAndMessages(null)
        gesture?.cancel()
        unregisterReceiver(systemChanges)
        if (watchingTemperature) power.removeThermalStatusListener(temperature)
        peer?.close()
        val pillShown = try {
            timedOut && reason != null && controls?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not show timeout message", e)
            false
        }
        if (!pillShown) controls?.close()
        StartWidget.refresh(this)
        if (reason == null && count > 0) StartWidget.sessionCompleted(this)
        if (accessDenied) {
            MainActivity.skydiveDenied()
            // We sent the user home for startup. Don't interrupt another app
            // if they moved on while waiting for the server.
            runCatching {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val launcher = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
                if (launcher != null && ax.target()?.app == launcher) {
                    ax.startActivity(Intent(ax, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure { Log.w("Joyride", "Could not return to Joyride") }
        } else MainActivity.update(reason.orEmpty())
        val message = reason ?: "Session ended"
        if (reason != null && !pillShown && !accessDenied) Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        Log.i("Joyride", "$message · $count usable frames · peak $peak in one second")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { end(); super.onDestroy() }
}
