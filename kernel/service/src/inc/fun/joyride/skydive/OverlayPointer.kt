package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.widget.FrameLayout
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Draws Joy's pointer, ink, and status banner using TYPE_APPLICATION_OVERLAY so
 * pure Shizuku ADB mode can display the arrow cursor without requiring Accessibility.
 * Only created when the user has manually granted "Display over other apps".
 */
internal class OverlayPointer(context: Context, announcementMs: Long) : AutoCloseable {
    private val wm = context.getSystemService(WindowManager::class.java)!!
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    private val topInset = runCatching {
        wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
        ).top
    }.getOrDefault(0)

    private val banner = SkydiveAnnouncement(context, announcementMs)
    private val ink = SkydiveInk(context)
    private val pointer = SkydivePointer(context)
    private val layer = FrameLayout(context).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        addView(pointer, MATCH_PARENT, MATCH_PARENT)
        addView(
            banner,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(16), topInset + dp(8), dp(16), dp(48)) },
        )
    }

    private var attached = false

    init {
        if (Settings.canDrawOverlays(context)) {
            val params = WindowManager.LayoutParams(
                MATCH_PARENT,
                MATCH_PARENT,
                TYPE_APPLICATION_OVERLAY,
                FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "Joyride pointer overlay"
            }
            try {
                pointer.connecting()
                wm.addView(layer, params)
                attached = true
            } catch (e: RuntimeException) {
                Log.w("Joyride", "Could not attach overlay pointer: ${e.javaClass.simpleName}")
            }
        }
    }

    fun connected(voice: Boolean) {
        if (!attached) return
        if (voice) pointer.greet() else pointer.finishConnecting()
    }

    fun dismissGreeting() {
        if (attached) pointer.dismissGreeting()
    }

    fun announce(value: String): Boolean {
        if (!attached) return false
        return banner.show(value).also { if (it) pointer.dismissGreeting() }
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!attached || !layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            banner.dismiss()
            return true
        }
        return ink.add(params, width, height).also { if (it) pointer.dismissGreeting() }
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        if (attached) pointer.point(x, y, press, travelMs)
    }

    fun targetChanged(available: Boolean) {
        if (!attached) return
        ink.clear()
        pointer.targetChanged(available)
        banner.dismiss()
    }

    override fun close() {
        if (!attached) return
        attached = false
        targetChanged(false)
        runCatching {
            if (layer.parent != null) wm.removeViewImmediate(layer)
        }
    }
}
