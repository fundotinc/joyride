package inc.`fun`.joyride.skydive

import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.InputType
import android.view.*
import android.view.WindowManager.LayoutParams as Window
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.widget.doAfterTextChanged
import inc.`fun`.joyride.R
import kotlin.math.roundToInt

internal const val MAX_TASK_LENGTH = 8192 // typedSession in session.mjs

/** Only the capsule takes touches. The underlying app keeps focus until the user opens it. */
@android.annotation.SuppressLint("ViewConstructor") // Created by the active session, never inflated.
internal class SkydiveComposer(
    context: Context, voice: Boolean,
    private val editing: (Boolean) -> Unit,
    private val submit: (String) -> Unit,
    private val toggle: (Boolean) -> Unit,
    type: Int = Window.TYPE_ACCESSIBILITY_OVERLAY,
) : LinearLayout(context), AutoCloseable {
    private val wm = context.getSystemService(WindowManager::class.java)!!
    private val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
    private val window = Window(0, 0, type, 0, PixelFormat.TRANSLUCENT).apply {
        title = "Joyride input"
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        setFitInsetsTypes(insetTypes)
        setFitInsetsIgnoringVisibility(true)
        // The window changes both size and position. Sliding it clips the field mid-transition.
        if (android.os.Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
        softInputMode = Window.SOFT_INPUT_ADJUST_NOTHING
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private val back = OnBackInvokedCallback { collapse() }
    private var expanded = false
    private var waiting = false
    private var liveMic = voice
    private var imeRequested = false
    private var imeSeen = false
    private var reserved = 0
    private var offset: Point? = null
    private val glass = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xf5353539.toInt(), 0xf5232326.toInt())).apply {
        cornerRadius = dp(32).toFloat()
        setStroke(maxOf(1, dp(1) / 2), 0x50ffffff)
    }

    private fun button(icon: Int, label: Int, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(label)
        background = null
        setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true
        setOnClickListener { click() }
    }
    private val keyboard = ImageView(context).apply { setImageResource(R.drawable.composer_keyboard) }
    private val status = ImageView(context)
    private val minimize = button(R.drawable.back, R.string.collapse_request, ::collapse).apply {
        rotation = 90f
        scaleType = ImageView.ScaleType.CENTER
        alpha = .8f
    }
    private val mic = button(R.drawable.composer_muted, R.string.mic_off) {
        val enable = !liveMic
        toggle(enable)
        if (enable) collapse()
    }
    private val send = button(R.drawable.composer_send, R.string.send_request, ::sendRequest)
    private val field = EditText(context).apply {
        background = null
        setPadding(0, 0, 0, 0)
        setHint(R.string.ask_joy)
        setHintTextColor(0xffb0b0b7.toInt())
        setTextColor(Color.WHITE)
        textSize = 17f
        letterSpacing = -.015f
        gravity = Gravity.CENTER_VERTICAL
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        // A single-line EditText otherwise silently truncates a long paste before validation.
        filters = emptyArray()
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        doAfterTextChanged { validate() }
        setOnEditorActionListener { _, action, key ->
            val enter = key?.keyCode == KeyEvent.KEYCODE_ENTER
            if (action == EditorInfo.IME_ACTION_SEND || enter && key.action == KeyEvent.ACTION_DOWN)
                sendRequest()
            action == EditorInfo.IME_ACTION_SEND || enter
        }
    }
    private val editor = listOf(minimize, field, mic, send)
    init {
        gravity = Gravity.CENTER
        filterTouchesWhenObscured = true
        addView(keyboard, dp(23), dp(23))
        addView(status, LayoutParams(dp(15), dp(15)).apply { marginStart = dp(6) })
        addView(minimize, dp(44), dp(48))
        addView(field, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(mic, dp(44), dp(48))
        addView(send, LayoutParams(dp(44), dp(48)).apply { marginEnd = dp(4) })
        microphone(voice)
        render()
    }

    private fun validate() {
        val text = field.text.trim()
        send.isEnabled = !waiting && text.length in 1..MAX_TASK_LENGTH
        send.alpha = if (send.isEnabled) 1f else .24f
        if (text.length > MAX_TASK_LENGTH) field.error = context.getString(R.string.task_too_long)
    }

    private fun sendRequest() {
        if (!expanded || !send.isEnabled || waiting) return
        val text = field.text.toString().trim()
        if (text.length !in 1..MAX_TASK_LENGTH) return
        waiting = true
        submit(text)
        field.text.clear()
        collapse()
    }

    fun accepted() {
        waiting = false
        validate()
        updateStatus()
    }

    fun microphone(enabled: Boolean) {
        liveMic = enabled
        val icon = if (enabled) R.drawable.composer_mic else R.drawable.composer_muted
        val tint = if (enabled) 0xff72bbff.toInt() else 0xffb9b9bf.toInt()
        mic.contentDescription = context.getString(if (enabled) R.string.mic_on else R.string.mic_off)
        for (image in listOf(mic, status)) {
            image.setImageResource(icon)
            image.setColorFilter(tint)
        }
        updateStatus()
    }

    private fun updateStatus() {
        keyboard.alpha = if (waiting) .5f else 1f
        keyboard.setColorFilter(if (field.text.isNotBlank()) 0xff72bbff.toInt() else Color.WHITE)
        contentDescription = if (expanded) null else context.getString(when {
            waiting -> R.string.sending_request
            field.text.isNotBlank() -> R.string.resume_request
            else -> R.string.type_request
        })
        stateDescription = if (expanded) null else context.getString(if (liveMic) R.string.listening else R.string.mic_muted)
    }

    private fun render() {
        isClickable = !expanded
        keyboard.visibility = if (expanded) GONE else VISIBLE
        status.visibility = keyboard.visibility
        for (view in editor) view.visibility = if (expanded) VISIBLE else GONE
        background = if (expanded) glass else InsetDrawable(glass, dp(3), dp(7), dp(3), dp(7))
        setPadding(0, 0, 0, 0)
        window.flags = Window.FLAG_NOT_TOUCH_MODAL or if (expanded)
            Window.FLAG_WATCH_OUTSIDE_TOUCH or Window.FLAG_SECURE else Window.FLAG_NOT_FOCUSABLE
        validate()
        updateStatus()
        place()
    }

    fun show() = wm.addView(this, window)

    override fun performClick(): Boolean {
        if (expanded) return false
        super.performClick()
        expanded = true
        editing(true)
        render()
        field.requestFocus()
        findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        alpha = .6f
        animate().alpha(1f).setDuration(125).start()
        return true
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            imeRequested = false
            imeSeen = false
            if (!expanded) resumeApp()
        } else if (expanded) field.post {
            if (expanded && field.hasWindowFocus()) {
                imeRequested = true
                windowInsetsController?.show(WindowInsets.Type.ime())
                requestApplyInsets()
            }
        }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        // Ignore the previous editor's keyboard hiding during the focus transfer.
        if (imeRequested && hasWindowFocus()) {
            val visible = insets.isVisible(WindowInsets.Type.ime())
            if (imeSeen && !visible) post { if (imeRequested && !imeSeen) collapse() }
            imeSeen = visible
        }
        return super.onApplyWindowInsets(insets)
    }

    private fun collapse() {
        if (!expanded) return
        expanded = false
        imeRequested = false
        imeSeen = false
        findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
        windowInsetsController?.hide(WindowInsets.Type.ime())
        field.clearFocus()
        render()
        // Wait for WindowManager to give back focus before accepting another picture.
        postOnAnimation { if (!expanded && !hasWindowFocus()) resumeApp() }
    }

    private fun resumeApp() {
        if (isAttachedToWindow) editing(false)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            collapse()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    fun reserveTop(pixels: Int) {
        if (reserved == pixels) return
        reserved = pixels
        place()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        place()
    }

    private fun place() {
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(insetTypes)
        val w = metrics.bounds.width() - insets.left - insets.right
        val h = metrics.bounds.height() - insets.top - insets.bottom
        window.width = minOf(w - dp(20), dp(if (expanded) 408 else 68))
        window.height = dp(if (expanded) 54 else 48)
        val edge = maxOf(0, (w - window.width) / 2 - dp(7))
        window.x = if (expanded) 0 else (offset?.x ?: edge).coerceIn(-edge, edge)
        val top = reserved + dp(if (expanded) 8 else 2)
        window.y = if (expanded) top else (offset?.y ?: top).coerceIn(top, maxOf(top, h - window.height))
        if (parent != null) wm.updateViewLayout(this, window)
    }

    private val start = PointF()
    private val origin = Point()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragging = false
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (expanded) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                start.set(event.rawX, event.rawY)
                origin.set(window.x, window.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - start.x
                val dy = event.rawY - start.y
                if (!dragging && dx * dx + dy * dy <= slop * slop) return true
                dragging = true
                offset = Point(origin.x + dx.roundToInt(), origin.y + dy.roundToInt())
                place()
            }
            MotionEvent.ACTION_UP -> if (!dragging) performClick()
        }
        return true
    }

    override fun close() {
        if (expanded) {
            findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
            windowInsetsController?.hide(WindowInsets.Type.ime())
        }
        if (parent != null) wm.removeViewImmediate(this)
        field.text.clear()
    }
}
