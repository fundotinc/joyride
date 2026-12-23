package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.WindowManager
import inc.`fun`.joyride.ControlMode
import org.json.JSONObject

/** Abstraction over device observation, overlay cursor, and input dispatch. */
internal interface ControlBackend : AutoCloseable {
    data class TargetInfo(
        val id: Int,
        val app: String,
        val axTarget: SkydiveWindows.Target? = null,
    )

    val mode: ControlMode
    val hasOverlay: Boolean
    val overlays: SkydiveOverlays?
    val canTakeScreenshotDirectly: Boolean get() = false
    val prefersUiTree: Boolean get() = false

    fun screenBounds(): Rect
    fun currentTarget(): TargetInfo?
    fun goHome(): Boolean
    fun openApp(intent: Intent): Boolean
    fun globalAction(key: String): Boolean
    fun takeScreenshot(done: (ByteArray?, Boolean) -> Unit, onError: ((Int) -> Unit)? = null) = done(null, false)
    /** Returns a compact structured UI node tree snapshot + hash (Accessibility mode only). */
    fun captureUiTree(reason: String = "sync"): Pair<String, Int>? = null
    /** Returns the structured UI node snapshot including normalized bounds for risk inspection. */
    fun captureUiSnapshot(reason: String = "sync"): UiTreeSnapshot.Snapshot? = null
    /** Must only be invoked after explicit one-time user approval via [inc.fun.joyride.AdbApprovalGate]. */
    fun execApprovedShell(command: String, done: (String) -> Unit) =
        done("FAILED: Background ADB shell requires Connect with ADB (Shizuku) mode.")
    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) = Unit
    fun connected(voice: Boolean) = Unit
    fun targetChanged(available: Boolean) = Unit
    fun cancelGesture(gestureId: Long? = null)
    fun dispatch(
        method: String,
        params: JSONObject,
        width: Int,
        height: Int,
        target: TargetInfo,
        done: (Boolean) -> Unit,
    )
    override fun close() = Unit
}

/** Preserves the original AccessibilityService + overlay + editor + gesture behavior verbatim. */
internal class AccessibilityControlBackend(
    private val ax: SkydiveWindows,
    announcementMs: Long,
    holdLimitMs: Long,
) : ControlBackend {
    override val mode = ControlMode.ACCESSIBILITY
    override val hasOverlay = true
    override val canTakeScreenshotDirectly = true
    private val screen = Rect(ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds)
    override val overlays = SkydiveOverlays(ax, announcementMs)
    private val gesture = SkydiveGesture(ax, screen, overlays, holdLimitMs)

    override fun screenBounds(): Rect {
        val bounds = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        screen.set(bounds)
        return Rect(bounds)
    }

    override fun currentTarget(): ControlBackend.TargetInfo? {
        val t = runCatching { ax.target() }.getOrNull() ?: return null
        return ControlBackend.TargetInfo(t.id, t.app, t)
    }

    override fun goHome(): Boolean = ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

    override fun openApp(intent: Intent): Boolean = runCatching {
        ax.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    override fun globalAction(key: String): Boolean {
        val action = when (key.trim().lowercase()) {
            "back", "esc", "escape" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return ax.performGlobalAction(action)
    }

    override fun takeScreenshot(done: (ByteArray?, Boolean) -> Unit, onError: ((Int) -> Unit)?) =
        LiveScreen.capture(ax, done, onError)

    override fun captureUiTree(reason: String): Pair<String, Int>? =
        UiTreeSnapshot.capture(ax, screenBounds(), reason)

    override fun captureUiSnapshot(reason: String): UiTreeSnapshot.Snapshot? =
        UiTreeSnapshot.captureSnapshot(ax, screenBounds(), reason)

    override fun point(x: Float, y: Float, press: Boolean, travelMs: Long) {
        overlays.point(x, y, press, travelMs)
    }

    override fun connected(voice: Boolean) = overlays.connected(voice)

    override fun targetChanged(available: Boolean) = overlays.targetChanged(available)

    override fun cancelGesture(gestureId: Long?) {
        if (gestureId == null) gesture.cancel() else gesture.cancel(gestureId)
    }

    override fun dispatch(
        method: String,
        params: JSONObject,
        width: Int,
        height: Int,
        target: ControlBackend.TargetInfo,
        done: (Boolean) -> Unit,
    ) {
        val window = target.axTarget ?: return done(false)
        if (method == "press_key" || method == "type_text") overlays.dismissGreeting()
        try {
            when (method) {
                "skydive_label" -> done(overlays.announce(params.getString("text")))
                "skydive_ink" -> done(overlays.draw(params, width, height))
                "type_text" -> done(SkydiveEditor.apply(ax, window, params, params.getString("text")))
                "press_key" -> done(when (params.getString("key").lowercase()) {
                    "back", "esc", "escape", "browser_back", "browserback", "alt+left" ->
                        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "home" -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    "recents" -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    "notifications" -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    "spotlight" -> {
                        val home = ax.packageManager.resolveActivity(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
                        )
                        val pkg = home?.activityInfo?.packageName ?: return done(false)
                        ax.startActivity(
                            Intent(Intent.ACTION_ALL_APPS).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                        true
                    }
                    else -> SkydiveEditor.apply(ax, window, params, null)
                })
                else -> gesture.apply(method, params, width, height, done)
            }
        } catch (_: Exception) {
            done(false)
        }
    }

    override fun close() {
        ax.clearBinding()
        gesture.cancel()
    }
}
