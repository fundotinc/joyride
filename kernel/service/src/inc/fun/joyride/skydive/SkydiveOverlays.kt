package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import inc.`fun`.joyride.R
import org.json.JSONObject
import kotlin.math.roundToInt

/** The cursor, ink and messages never intercept user touches. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, announcementMs: Long) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset get() = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner = SkydiveAnnouncement(ax, announcementMs)
    private val ink = SkydiveInk(ax)
    private val pointer = SkydivePointer(ax)
    private var warning: View? = null
    var composer: SkydiveComposer? = null
        private set
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        addView(pointer, MATCH_PARENT, MATCH_PARENT)
        addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { setMargins(dp(16), topInset + dp(8), dp(16), dp(48)) })
    }
    init {
        pointer.connecting()
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
    }

    fun applyLimits(limits: SessionLimits, end: () -> Unit) {
        pointer.setRocking(limits.animateCursor)
        if (!limits.heatWarning) return dismissWarning()
        if (warning != null) return
        // Only the banner is touchable. Android fits it below the cutout even on rotation.
        val notice = thermalWarning(ax, end)
        notice.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> reserveWarningSpace() }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCH_MODAL).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            y = dp(6)
            title = "Joyride temperature warning"
        })
        warning = notice
        reserveWarningSpace()
    }

    private fun reserveWarningSpace() {
        composer?.reserveTop(warning?.let { dp(8) + maxOf(it.height, dp(56)) } ?: 0)
    }

    private fun dismissWarning() {
        warning?.let { if (it.parent != null) wm.removeViewImmediate(it) }
        warning = null
        reserveWarningSpace()
    }

    fun connected(voice: Boolean, editing: (Boolean) -> Unit, submit: (String) -> Unit, toggle: (Boolean) -> Unit) {
        composer = SkydiveComposer(ax, voice, editing, submit, toggle)
        reserveWarningSpace()
        composer?.show()
        if (voice) pointer.greet() else pointer.finishConnecting()
    }

    // Injected gestures land on the topmost touchable window, even if it has no focus.
    fun covers(x: Float, y: Float) = composer.coversTouch(x, y) || warning.coversTouch(x, y)

    fun dismissGreeting() = pointer.dismissGreeting()

    fun redraw() = layer.invalidate()

    fun announce(value: String): Boolean {
        val params = banner.layoutParams as FrameLayout.LayoutParams
        params.topMargin = topInset + (warning?.height ?: 0) + dp(62)
        banner.layoutParams = params
        return banner.show(value).also { if (it) pointer.dismissGreeting() }
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            banner.dismiss()
            return true
        }
        return ink.add(params, width, height).also { if (it) pointer.dismissGreeting() }
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        pointer.point(x, y, press, travelMs)
    }

    fun targetChanged(available: Boolean) {
        ink.clear()
        pointer.targetChanged(available)
        banner.dismiss()
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        close()
        val icon = ax.getDrawable(R.drawable.cursor)!!.apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xff101014.toInt())
                cornerRadius = dp(32).toFloat()
                setStroke(maxOf(1, dp(1) - 1), 0x55ffffff)
            }
            text = message
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(7)
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Joyride session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        composer?.close()
        composer = null
        dismissWarning()
        targetChanged(false)
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }
}

internal fun View?.coversTouch(x: Float, y: Float): Boolean {
    if (this == null || !isShown) return false
    val at = IntArray(2)
    getLocationOnScreen(at)
    return x >= at[0] && y >= at[1] && x < at[0] + width && y < at[1] + height
}

internal fun thermalWarning(context: Context, end: () -> Unit) =
    LinearLayout(context).apply {
        fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
        gravity = Gravity.CENTER_VERTICAL
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        setPadding(dp(16), dp(4), dp(4), dp(4))
        background = GradientDrawable().apply {
            setColor(0xff321912.toInt())
            setStroke(dp(1), 0xffffab80.toInt())
            cornerRadius = dp(20).toFloat()
        }
        addView(TextView(context).apply {
            setText(R.string.phone_overheating)
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(0, 0, dp(12), 0)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        addView(Button(context).apply {
            setText(R.string.end_session)
            setTextColor(0xff321912.toInt())
            isAllCaps = false
            minimumHeight = dp(48)
            setPadding(dp(14), dp(4), dp(14), dp(4))
            background = GradientDrawable().apply {
                setColor(0xffffbc97.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener { end() }
        }, WRAP_CONTENT, WRAP_CONTENT)
    }
