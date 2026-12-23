package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Floating non-touchable live caption pill displaying Joy's spoken replies and status text
 * over other apps. Uses TYPE_APPLICATION_OVERLAY when Display over other apps is granted,
 * or falls back to TYPE_ACCESSIBILITY_OVERLAY when Accessibility is active.
 */
internal class CaptionOverlay(private val context: Context) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    private var activeWm: WindowManager? = null
    private var root: LinearLayout? = null
    private var speakerView: TextView? = null
    private var captionView: TextView? = null
    private val transcriptBuffer = StringBuilder()

    private val autoHide = Runnable {
        root?.animate()?.alpha(0f)?.setDuration(220)?.withEndAction {
            root?.visibility = View.GONE
            transcriptBuffer.setLength(0)
        }?.start()
    }

    private fun resolveHost(): Pair<WindowManager, Int>? {
        val ax = SkydiveWindows.instance
        return when {
            Settings.canDrawOverlays(context) -> {
                context.getSystemService(WindowManager::class.java)?.let { it to TYPE_APPLICATION_OVERLAY }
            }
            ax != null -> {
                ax.getSystemService(WindowManager::class.java)?.let { it to TYPE_ACCESSIBILITY_OVERLAY }
            }
            else -> null
        }
    }

    private fun ensureAttached(): Boolean {
        if (root?.parent != null) return true
        val (wm, windowType) = resolveHost() ?: return false
        val hostContext = if (windowType == TYPE_ACCESSIBILITY_OVERLAY) SkydiveWindows.instance ?: context else context

        val speaker = TextView(hostContext).apply {
            text = "JOY"
            textSize = 10f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xffa8c7fa.toInt())
            setPadding(dp(2), 0, 0, dp(2))
        }
        val text = TextView(hostContext).apply {
            textSize = 14f
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.START
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(0xfff1f4fa.toInt())
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val pill = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = GradientDrawable().apply {
                setColor(0xe614171f.toInt())
                cornerRadius = dp(20).toFloat()
                setStroke(maxOf(1, dp(1)), 0x38a8c7fa)
            }
            setPadding(dp(16), dp(10), dp(16), dp(11))
            addView(speaker, WRAP_CONTENT, WRAP_CONTENT)
            addView(text, WRAP_CONTENT, WRAP_CONTENT)
        }

        val maxWidth = (hostContext.resources.displayMetrics.widthPixels - dp(40)).coerceAtLeast(dp(180))
        val params = WindowManager.LayoutParams(
            maxWidth,
            WRAP_CONTENT,
            windowType,
            FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(76)
            setTitle("Joyride Plus captions")
        }

        return try {
            wm.addView(pill, params)
            activeWm = wm
            root = pill
            speakerView = speaker
            captionView = text
            true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not attach caption overlay: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Append a spoken transcript chunk from Joy, auto-clearing after silence. */
    fun appendTranscript(chunk: String) {
        val clean = chunk.trim()
        if (clean.isEmpty()) return
        if (transcriptBuffer.isNotEmpty() && !clean.startsWith(" ")) transcriptBuffer.append(' ')
        transcriptBuffer.append(clean)
        if (transcriptBuffer.length > 220) {
            val trimmed = transcriptBuffer.substring(transcriptBuffer.length - 190)
            transcriptBuffer.setLength(0)
            transcriptBuffer.append(trimmed.substringAfter(' ', trimmed))
        }
        showInternal("JOY", transcriptBuffer.toString(), 0xffa8c7fa.toInt(), AUTO_HIDE_MS)
    }

    /** Show a short status or action caption (replaces current transcript buffer). */
    fun showStatus(label: String, text: String, accentColor: Int = 0xff7bd99a.toInt()) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        transcriptBuffer.setLength(0)
        showInternal(label, clean.take(160), accentColor, STATUS_HIDE_MS)
    }

    private fun showInternal(speaker: String, body: String, accent: Int, hideMs: Long) {
        main.post {
            if (!ensureAttached()) return@post
            val pill = root ?: return@post
            speakerView?.apply {
                text = speaker
                setTextColor(accent)
            }
            captionView?.text = body
            main.removeCallbacks(autoHide)
            if (pill.visibility != View.VISIBLE || pill.alpha < 1f) {
                pill.visibility = View.VISIBLE
                pill.animate().cancel()
                pill.animate().alpha(1f).setDuration(140).start()
            }
            main.postDelayed(autoHide, hideMs)
        }
    }

    override fun close() {
        main.removeCallbacksAndMessages(null)
        transcriptBuffer.setLength(0)
        val view = root ?: return
        val wm = activeWm
        root = null
        activeWm = null
        speakerView = null
        captionView = null
        runCatching {
            if (view.parent != null) wm?.removeViewImmediate(view)
        }
    }

    companion object {
        private const val AUTO_HIDE_MS = 5_500L
        private const val STATUS_HIDE_MS = 3_500L
    }
}
