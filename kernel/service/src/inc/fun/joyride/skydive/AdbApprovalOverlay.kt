package inc.`fun`.joyride.skydive

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Floating TYPE_APPLICATION_OVERLAY pop-up displaying the full proposed ADB shell command
 * with live voice-passphrase verification status plus explicit Approve / Deny fallbacks.
 * Uses `filterTouchesWhenObscured = true` to guard against tapjacking.
 */
internal class AdbApprovalOverlay(private val context: Context) {
    enum class VoiceTone { IDLE, LISTENING, VERIFIED, WARNING }

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private var activeWm: WindowManager? = null
    private var root: View? = null
    private var voiceRow: LinearLayout? = null
    private var voiceDot: View? = null
    private var voiceLabel: TextView? = null
    private var retryButton: TextView? = null

    fun show(
        command: String,
        timeoutSeconds: Long,
        heading: String = "Approve ADB command?",
        subtitlePrefix: String = "Runs via Shizuku only after verification.",
        voiceHint: String? = null,
        onRetryVoice: (() -> Unit)? = null,
        onAlwaysAllow: (() -> Unit)? = null,
        onApprove: () -> Unit,
        onDeny: () -> Unit,
    ): Boolean {
        dismiss()
        val ax = SkydiveWindows.instance
        val windowType = when {
            Settings.canDrawOverlays(context) -> TYPE_APPLICATION_OVERLAY
            ax != null -> TYPE_ACCESSIBILITY_OVERLAY
            else -> return false
        }
        val hostContext = if (windowType == TYPE_ACCESSIBILITY_OVERLAY) ax!! else context
        val hostWm = hostContext.getSystemService(WindowManager::class.java) ?: return false

        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xff181b22.toInt())
                cornerRadius = dp(28).toFloat()
                setStroke(maxOf(1, dp(1)), 0xff2f3542.toInt())
            }
            val p = dp(22)
            setPadding(p, p, p, dp(18))
        }

        val title = TextView(hostContext).apply {
            text = heading
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xffedf1f8.toInt())
        }

        val subtitle = TextView(hostContext).apply {
            text = "$subtitlePrefix Auto-denies in ${timeoutSeconds}s."
            textSize = 12.5f
            setTextColor(0xff98a2b3.toInt())
            setPadding(0, dp(5), 0, dp(14))
        }

        val commandText = TextView(hostContext).apply {
            text = command
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(0xffd3e3fd.toInt())
            setTextIsSelectable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        val commandBox = ScrollView(hostContext).apply {
            background = GradientDrawable().apply {
                setColor(0xff0d1015.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(maxOf(1, dp(1)), 0xff2c313d.toInt())
            }
            addView(commandText, MATCH_PARENT, WRAP_CONTENT)
        }

        val dot = View(hostContext)
        val statusText = TextView(hostContext).apply {
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xffd3e3fd.toInt())
        }
        val retryBtn = TextView(hostContext).apply {
            text = "Listen"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xffa8c7fa.toInt())
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            filterTouchesWhenObscured = true
            background = RippleDrawable(
                ColorStateList.valueOf(0x33a8c7fa),
                GradientDrawable().apply {
                    cornerRadius = dp(100).toFloat()
                    setColor(0xff1e2d45.toInt())
                },
                GradientDrawable().apply {
                    cornerRadius = dp(100).toFloat()
                    setColor(Color.WHITE)
                },
            )
            setOnClickListener { onRetryVoice?.invoke() }
        }
        val voiceStrip = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(10), dp(9))
            addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(9) })
            addView(statusText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            addView(retryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            visibility = if (voiceHint != null) View.VISIBLE else View.GONE
        }
        voiceRow = voiceStrip
        voiceDot = dot
        voiceLabel = statusText
        retryButton = retryBtn

        fun pill(label: String, fillColor: Int, textColor: Int, onClick: () -> Unit) = Button(hostContext).apply {
            text = label
            isAllCaps = false
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor)
            stateListAnimator = null
            filterTouchesWhenObscured = true
            minimumHeight = dp(48)
            background = RippleDrawable(
                ColorStateList.valueOf(0x33ffffff),
                GradientDrawable().apply {
                    cornerRadius = dp(100).toFloat()
                    setColor(fillColor)
                },
                GradientDrawable().apply {
                    cornerRadius = dp(100).toFloat()
                    setColor(Color.WHITE)
                },
            )
            setOnClickListener { onClick() }
        }

        val actions = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
            addView(
                pill("Deny", 0xff262b36.toInt(), 0xffedf1f8.toInt(), onDeny),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) },
            )
            if (onAlwaysAllow != null) {
                addView(
                    pill("Always", 0xff13261b.toInt(), 0xff7bd99a.toInt(), onAlwaysAllow),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
                    },
                )
            }
            addView(
                pill("Allow", 0xffa8c7fa.toInt(), 0xff062e6f.toInt(), onApprove),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(6) },
            )
        }

        card.addView(title, MATCH_PARENT, WRAP_CONTENT)
        card.addView(subtitle, MATCH_PARENT, WRAP_CONTENT)
        val maxBoxHeight = (hostContext.resources.displayMetrics.heightPixels * 0.25f).roundToInt().coerceAtLeast(dp(72))
        card.addView(commandBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        commandBox.post {
            if (commandBox.height > maxBoxHeight) {
                commandBox.layoutParams = commandBox.layoutParams.apply { height = maxBoxHeight }
            }
        }
        card.addView(voiceStrip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        card.addView(actions, MATCH_PARENT, WRAP_CONTENT)

        if (voiceHint != null) {
            setVoiceState(voiceHint, if (onRetryVoice != null) VoiceTone.LISTENING else VoiceTone.IDLE, showRetry = false)
        }

        val backdrop = FrameLayout(hostContext).apply {
            addView(
                card,
                FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply {
                    val side = dp(20)
                    setMargins(side, dp(24), side, dp(24))
                },
            )
        }

        val params = WindowManager.LayoutParams(
            MATCH_PARENT,
            WRAP_CONTENT,
            windowType,
            FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_DIM_BEHIND or FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.55f
            setTitle("Joyride Plus approval")
        }

        return try {
            hostWm.addView(backdrop, params)
            activeWm = hostWm
            root = backdrop
            true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not show approval overlay: ${e.javaClass.simpleName}")
            false
        }
    }

    fun setVoiceState(text: String, tone: VoiceTone, showRetry: Boolean = false) {
        val row = voiceRow ?: return
        row.visibility = View.VISIBLE
        val (fill, stroke, dotColor, labelColor) = when (tone) {
            VoiceTone.LISTENING -> Quad(0xff141f31.toInt(), 0xff2e4d78.toInt(), 0xff67a7ff.toInt(), 0xffd3e3fd.toInt())
            VoiceTone.VERIFIED -> Quad(0xff13261b.toInt(), 0xff28563a.toInt(), 0xff62d88e.toInt(), 0xffdbf5e4.toInt())
            VoiceTone.WARNING -> Quad(0xff2b2212.toInt(), 0xff6c5323.toInt(), 0xfff6c65b.toInt(), 0xfffae5b4.toInt())
            VoiceTone.IDLE -> Quad(0xff14171e.toInt(), 0xff262a34.toInt(), 0xff98a2b3.toInt(), 0xff98a2b3.toInt())
        }
        row.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(fill)
            setStroke(maxOf(1, dp(1)), stroke)
        }
        voiceDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        voiceLabel?.apply {
            this.text = text
            setTextColor(labelColor)
        }
        retryButton?.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private data class Quad(val fill: Int, val stroke: Int, val dot: Int, val text: Int)

    fun dismiss() {
        voiceRow = null
        voiceDot = null
        voiceLabel = null
        retryButton = null
        val view = root ?: return
        val wm = activeWm
        root = null
        activeWm = null
        runCatching {
            if (view.parent != null) wm?.removeViewImmediate(view)
        }
    }
}
