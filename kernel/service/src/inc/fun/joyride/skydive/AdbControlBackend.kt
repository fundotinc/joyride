package inc.`fun`.joyride.skydive

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import inc.`fun`.joyride.AdbCommandBuilder
import inc.`fun`.joyride.ControlMode
import inc.`fun`.joyride.IShizukuAdbService
import inc.`fun`.joyride.ShizukuAdbBridge
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shizuku-backed ADB control backend.
 *
 * Uses Accessibility overlays if SkydiveWindows is active; otherwise attaches a
 * TYPE_APPLICATION_OVERLAY pointer when the user has granted "Display over other apps".
 * If neither overlay is available, label/ink/cursor calls succeed as no-ops so OpenAI
 * Skydive sessions are not interrupted.
 */
internal class AdbControlBackend(
    private val context: Context,
    private val userApproved: Boolean,
    announcementMs: Long,
    private val clickGlideMs: Long = CLICK_GLIDE_MS,
    private val dragGlideMs: Long = DRAG_GLIDE_MS,
    private val onStatus: (String) -> Unit = {},
) : ControlBackend {
    override val mode = ControlMode.ADB

    private val axOverlay: SkydiveOverlays? = SkydiveWindows.instance?.let {
        runCatching { SkydiveOverlays(it, announcementMs) }.getOrNull()
    }
    private val appOverlay: OverlayPointer? = if (axOverlay == null) {
        runCatching { OverlayPointer(context, announcementMs) }.getOrNull()
    } else null

    override val overlays: SkydiveOverlays? = axOverlay
    override val hasOverlay: Boolean get() = axOverlay != null || appOverlay != null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Joyride-Shizuku-ADB") }
    private val serviceRef = AtomicReference<IShizukuAdbService?>(null)
    private var connection: ServiceConnection? = null
    @Volatile private var readyLatch = CountDownLatch(1)
    @Volatile private var binding = false
    @Volatile private var closed = false

    // Tracks the visible cursor position so taps smoothly glide from the previous coordinate first.
    @Volatile private var lastCursorX = Float.NaN
    @Volatile private var lastCursorY = Float.NaN

    // Buffers a phased drag (down -> move -> up) into one atomic `input swipe`.
    private data class ActiveDrag(val gestureId: Long, val startX: Int, val startY: Int, var lastX: Int, var lastY: Int)
    @Volatile private var activeDrag: ActiveDrag? = null
    @Volatile private var lastCancelledId = 0L

    init {
        ensureBound()
    }

    @Synchronized
    private fun ensureBound() {
        if (closed || binding || serviceRef.get()?.asBinder()?.pingBinder() == true) return
        if (!userApproved || !ShizukuAdbBridge.hasPermission()) {
            readyLatch.countDown()
            onStatus("Shizuku permission missing")
            return
        }
        binding = true
        readyLatch = CountDownLatch(1)
        val conn = ShizukuAdbBridge.bind(
            context = context.applicationContext,
            onReady = { svc ->
                binding = false
                if (!closed) {
                    serviceRef.set(svc)
                    readyLatch.countDown()
                    main.post { onStatus("Shizuku ADB connected") }
                }
            },
            onDisconnected = {
                binding = false
                serviceRef.set(null)
                if (!closed) {
                    readyLatch.countDown()
                    main.post { onStatus("Shizuku ADB disconnected") }
                }
            },
        )
        connection = conn
        if (conn == null) {
            binding = false
            readyLatch.countDown()
            onStatus("Shizuku UserService failed to bind")
        }
    }

    private fun execArgv(args: Array<String>): Boolean {
        if (closed || !userApproved || !ShizukuAdbBridge.hasPermission()) {
            main.post { onStatus("Shizuku permission revoked or unavailable") }
            return false
        }
        if (serviceRef.get()?.asBinder()?.pingBinder() != true) ensureBound()
        val waited = readyLatch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        val svc = serviceRef.get()
        if (!waited || svc == null) {
            Log.w("Joyride", "Shizuku UserService not ready (waited=$waited)")
            main.post { onStatus("Shizuku UserService timed out while binding") }
            return false
        }
        return try {
            if (!svc.asBinder().pingBinder()) {
                main.post { onStatus("Shizuku UserService binder died") }
                return false
            }
            val result = svc.execInput(args)
            val ok = result == "OK"
            if (!ok) {
                Log.w("Joyride", "Shizuku input failed (${args.joinToString(" ")}): $result")
                main.post { onStatus("Shizuku ${args.firstOrNull()}: $result") }
            }
            ok
        } catch (e: Exception) {
            Log.w("Joyride", "Shizuku input execution failed: ${e.javaClass.simpleName}")
            main.post { onStatus("Shizuku error: ${e.javaClass.simpleName}") }
            false
        }
    }

    override fun screenBounds(): Rect {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display?.getRealMetrics(metrics)
        return Rect(0, 0, metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
    }

    override fun currentTarget(): ControlBackend.TargetInfo? {
        if (closed || !userApproved || !ShizukuAdbBridge.hasPermission()) return null
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        if (keyguard?.isKeyguardLocked == true || power?.isInteractive == false) return null
        return ControlBackend.TargetInfo(id = 1, app = "shizuku_adb")
    }

    override fun point(x: Float, y: Float, press: Boolean, travelMs: Long) {
        lastCursorX = x
        lastCursorY = y
        val action = { axOverlay?.point(x, y, press, travelMs) ?: appOverlay?.point(x, y, press, travelMs) ?: Unit }
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private fun needsGlideTo(x: Float, y: Float): Boolean {
        if (!hasOverlay) return false
        if (lastCursorX.isNaN() || lastCursorY.isNaN()) return true
        val dx = x - lastCursorX
        val dy = y - lastCursorY
        return (dx * dx + dy * dy) > GLIDE_THRESHOLD_PX_SQ
    }

    override fun connected(voice: Boolean) {
        axOverlay?.connected(voice) ?: appOverlay?.connected(voice)
    }

    override fun targetChanged(available: Boolean) {
        axOverlay?.targetChanged(available) ?: appOverlay?.targetChanged(available)
    }

    override fun goHome(): Boolean = globalAction("home")

    override fun execApprovedShell(command: String, done: (String) -> Unit) {
        if (closed || !userApproved || !ShizukuAdbBridge.hasPermission()) {
            main.post { done("FAILED: Shizuku permission revoked or unavailable") }
            return
        }
        val valid = AdbCommandBuilder.validateShellCommand(command) ?: run {
            main.post { done("FAILED: Invalid shell command") }
            return
        }
        worker.execute {
            if (closed) {
                main.post { done("FAILED: Session closed") }
                return@execute
            }
            if (serviceRef.get()?.asBinder()?.pingBinder() != true) ensureBound()
            val waited = readyLatch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val svc = serviceRef.get()
            if (!waited || svc == null) {
                main.post { done("FAILED: Shizuku UserService timed out while binding") }
                return@execute
            }
            val result = try {
                if (!svc.asBinder().pingBinder()) {
                    "FAILED: Shizuku UserService binder died"
                } else {
                    val out = svc.execShell(valid)
                    main.post { onStatus("ADB shell: ${out.lineSequence().firstOrNull().orEmpty().take(80)}") }
                    out
                }
            } catch (e: Exception) {
                Log.w("Joyride", "Shizuku execShell failed: ${e.javaClass.simpleName}")
                "FAILED: Shizuku error: ${e.javaClass.simpleName}"
            }
            main.post { done(result) }
        }
    }

    override fun openApp(intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    override fun globalAction(key: String): Boolean {
        if (closed || !userApproved || !ShizukuAdbBridge.hasPermission()) return false
        val code = AdbCommandBuilder.keyCodeFor(key) ?: return false
        worker.execute {
            if (!closed && !execArgv(AdbCommandBuilder.keyEventArgv(code))) {
                Log.w("Joyride", "Shizuku key action failed: $key")
            }
        }
        return true
    }

    override fun cancelGesture(gestureId: Long?) {
        if (gestureId != null) {
            if (gestureId < lastCancelledId) return
            lastCancelledId = gestureId
            if (activeDrag?.gestureId == gestureId) activeDrag = null
        } else {
            activeDrag = null
        }
    }

    override fun dispatch(
        method: String,
        params: JSONObject,
        width: Int,
        height: Int,
        target: ControlBackend.TargetInfo,
        done: (Boolean) -> Unit,
    ) {
        if (closed || !userApproved || !ShizukuAdbBridge.hasPermission()) return done(false)
        val bounds = screenBounds()

        when (method) {
            "skydive_cursor" -> {
                if (params.has("x") && params.has("y")) {
                    val x = params.optInt("x", -1) * bounds.width().toFloat() / width
                    val y = params.optInt("y", -1) * bounds.height().toFloat() / height
                    point(x, y, press = false)
                }
                return done(true)
            }
            "skydive_label" -> {
                val text = params.optString("text", "")
                val shown = axOverlay?.announce(text) ?: appOverlay?.announce(text) ?: true
                return done(shown)
            }
            "skydive_ink" -> {
                val drawn = axOverlay?.draw(params, width, height)
                    ?: appOverlay?.draw(params, width, height)
                    ?: true
                return done(drawn)
            }
        }

        if (method == "press_key" || method == "type_text") {
            axOverlay?.dismissGreeting() ?: appOverlay?.dismissGreeting()
        }

        if (method == "drag" && params.has("phase")) {
            return handlePhasedDrag(params, width, height, bounds, done)
        }

        val argv = AdbCommandBuilder.argvFromDispatch(
            method, params, width, height, bounds.width(), bounds.height(),
        ) ?: return done(false)

        // Smoothly glide the visible cursor from its previous position before dispatching tap/swipe.
        if (method == "click") {
            val pt = AdbCommandBuilder.scalePoint(
                params.optInt("x", -1), params.optInt("y", -1),
                width, height, bounds.width(), bounds.height(),
            )
            if (pt != null && hasOverlay) {
                val tx = pt.first.toFloat()
                val ty = pt.second.toFloat()
                val shouldGlide = needsGlideTo(tx, ty)
                val execTap = {
                    if (closed) {
                        done(false)
                    } else {
                        point(tx, ty, press = true, travelMs = 0L)
                        worker.execute {
                            val ok = !closed && execArgv(argv)
                            main.post { done(ok) }
                        }
                    }
                }
                if (shouldGlide) {
                    point(tx, ty, press = false, travelMs = clickGlideMs)
                    main.postDelayed(execTap, clickGlideMs)
                } else {
                    execTap()
                }
                return
            }
        } else if (method == "drag") {
            val s = AdbCommandBuilder.scalePoint(
                params.optInt("from_x", -1), params.optInt("from_y", -1),
                width, height, bounds.width(), bounds.height(),
            )
            val e = AdbCommandBuilder.scalePoint(
                params.optInt("to_x", -1), params.optInt("to_y", -1),
                width, height, bounds.width(), bounds.height(),
            )
            val swipeMs = params.optInt("duration_ms", AdbCommandBuilder.DEFAULT_SWIPE_DURATION_MS)
                .coerceIn(50, 5000).toLong()
            if (s != null && e != null && hasOverlay) {
                val sx = s.first.toFloat()
                val sy = s.second.toFloat()
                val ex = e.first.toFloat()
                val ey = e.second.toFloat()
                val shouldGlide = needsGlideTo(sx, sy)
                val execSwipe = {
                    if (closed) {
                        done(false)
                    } else {
                        point(sx, sy, press = true, travelMs = 0L)
                        // Animate cursor along the swipe path in sync with Shizuku's atomic swipe.
                        point(ex, ey, press = false, travelMs = swipeMs)
                        worker.execute {
                            val ok = !closed && execArgv(argv)
                            main.post { done(ok) }
                        }
                    }
                }
                if (shouldGlide) {
                    point(sx, sy, press = false, travelMs = dragGlideMs)
                    main.postDelayed(execSwipe, dragGlideMs)
                } else {
                    execSwipe()
                }
                return
            }
        }

        worker.execute {
            val ok = !closed && execArgv(argv)
            main.post { done(ok) }
        }
    }

    private fun handlePhasedDrag(
        params: JSONObject,
        frameWidth: Int,
        frameHeight: Int,
        bounds: Rect,
        done: (Boolean) -> Unit,
    ) {
        val phase = params.optString("phase")
        val gestureId = params.optLong("gesture_id", -1)
        when (phase) {
            "cancel" -> {
                cancelGesture(gestureId)
                done(true)
            }
            "down" -> {
                if (gestureId <= lastCancelledId || activeDrag != null) return done(false)
                val pt = AdbCommandBuilder.scalePoint(
                    params.optInt("x", -1), params.optInt("y", -1),
                    frameWidth, frameHeight, bounds.width(), bounds.height(),
                ) ?: return done(false)
                point(pt.first.toFloat(), pt.second.toFloat(), press = true)
                activeDrag = ActiveDrag(gestureId, pt.first, pt.second, pt.first, pt.second)
                done(true)
            }
            "move" -> {
                val current = activeDrag ?: return done(false)
                if (current.gestureId != gestureId) return done(false)
                val pt = AdbCommandBuilder.scalePoint(
                    params.optInt("x", -1), params.optInt("y", -1),
                    frameWidth, frameHeight, bounds.width(), bounds.height(),
                ) ?: return done(false)
                point(pt.first.toFloat(), pt.second.toFloat(), press = false, travelMs = 32)
                current.lastX = pt.first
                current.lastY = pt.second
                done(true)
            }
            "up" -> {
                val current = activeDrag ?: return done(false)
                if (current.gestureId != gestureId) return done(false)
                activeDrag = null
                val argv = AdbCommandBuilder.swipeArgv(
                    current.startX, current.startY, current.lastX, current.lastY,
                )
                worker.execute {
                    val ok = !closed && execArgv(argv)
                    main.post { done(ok) }
                }
            }
            else -> done(false)
        }
    }

    override fun close() {
        closed = true
        activeDrag = null
        readyLatch.countDown()
        serviceRef.set(null)
        appOverlay?.close()
        axOverlay?.close()
        val conn = connection
        connection = null
        ShizukuAdbBridge.unbind(context.applicationContext, conn)
        worker.shutdownNow()
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val CLICK_GLIDE_MS = 280L
        private const val DRAG_GLIDE_MS = 240L
        private const val GLIDE_THRESHOLD_PX_SQ = 16f // > 4 px triggers smooth glide
    }
}
