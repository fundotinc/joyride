package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import inc.`fun`.joyride.art.dp
import inc.`fun`.joyride.skydive.NvidiaPhoneTask
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.VoiceBars
import org.json.JSONArray
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Local/native Joyride treatment for the independent NVIDIA provider.
 * Nothing here creates a screen-sharing session or submits an observed screen.
 * A command is only executed after the user explicitly confirms its description.
 */
internal object NvidiaChatUi {
    private val ink = 0xffe6e6e6.toInt()
    private val muted = 0xffa1a1a6.toInt()
    private val quiet = 0xffc5c5cb.toInt()
    private val blue = 0xff459dff.toInt()
    private val panel = 0xff222225.toInt()
    private val tile = 0xff303034.toInt()
    private val canvas = 0xff111114.toInt()
    private val outline = 0x44ffffff
    private const val fill = ViewGroup.LayoutParams.MATCH_PARENT
    private const val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private const val micPermission = 8112
    private val dialogs = WeakHashMap<Activity, Dialog>()
    private val confirmations = WeakHashMap<Dialog, AlertDialog>()
    private val requestInFlight = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

    private fun Context.rounded(color: Int, radius: Int = 24, border: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            border?.let { setStroke(dp(1).coerceAtLeast(1), it) }
        }

    private fun Context.text(value: CharSequence, size: Int = 15, color: Int = ink, weight: Int = 500) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            typeface = Typeface.create(Typeface.DEFAULT, weight, false)
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(dp(2).toFloat(), 1f)
            setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
        }

    private fun Context.button(label: String, primary: Boolean = false, accent: Boolean = false, action: () -> Unit) =
        object : Button(this) {
            override fun setPressed(pressed: Boolean) {
                super.setPressed(pressed)
                animate().cancel()
                val scale = if (pressed && ValueAnimator.areAnimatorsEnabled()) .97f else 1f
                if (ValueAnimator.areAnimatorsEnabled())
                    animate().scaleX(scale).scaleY(scale).setDuration(if (pressed) 80 else 180).start()
                else { scaleX = 1f; scaleY = 1f }
            }
        }.apply {
            text = label
            isAllCaps = false
            textSize = 15f
            letterSpacing = 0f
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setTextColor(if (primary || accent) Color.BLACK else ink)
            background = rounded(if (accent) blue else if (primary) Color.WHITE else tile, 100)
            stateListAnimator = null
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            includeFontPadding = false
            gravity = Gravity.CENTER
            filterTouchesWhenObscured = true
            setOnClickListener { action() }
        }

    private fun LinearLayout.addGap(dp: Int = 12) {
        addView(Space(context), LinearLayout.LayoutParams(fill, context.dp(dp)))
    }

    fun isOpen(a: Activity) = dialogs[a]?.isShowing == true
    private fun dismissConfirmation(parent: Dialog) { confirmations.remove(parent)?.dismiss() }
    fun close(a: Activity) {
        dialogs.remove(a)?.let { parent -> dismissConfirmation(parent); parent.dismiss() }
    }

    private fun Activity.freshDialog(): Dialog {
        // One provider surface at a time. A new explicit entry retires the old one.
        close(this)
        val a = this
        val dialog = Dialog(a).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(false)
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        dialogs[a] = dialog
        return dialog
    }

    private fun Activity.showSized(dialog: Dialog, chat: Boolean = false) {
        if (isFinishing || isDestroyed) return
        dialog.show()
        val metrics = windowManager.currentWindowMetrics
        val inset = metrics.windowInsets.getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
        val availableWidth = metrics.bounds.width() - inset.left - inset.right
        val availableHeight = metrics.bounds.height() - inset.top - inset.bottom
        val width = minOf(dp(520), (availableWidth - dp(32)).coerceAtLeast(dp(220)))
        val preferredHeight = (availableHeight * if (chat) .88f else .83f).roundToInt()
        dialog.window?.setLayout(width, preferredHeight.coerceAtLeast(dp(240)))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun Activity.shell() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = rounded(panel, 24)
        clipToOutline = true
        isFocusableInTouchMode = true
    }

    private fun Activity.header(title: String, subtitle: String, close: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            addView(ImageView(this@header).apply {
                setImageResource(R.drawable.cursor)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = rounded(canvas, 16)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(LinearLayout(this@header).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(4), 0)
                addView(text(title, 23, ink, 600).apply { isAccessibilityHeading = true }, fill, wrap)
                addView(text(subtitle, 12, muted, 500), fill, wrap)
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(button("×", action = close).apply {
                textSize = 24f
                contentDescription = "Close"
                setPadding(0, 0, 0, 0)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }

    private fun Activity.confirm(parent: Dialog, title: String, message: String, actionLabel: String, action: () -> Unit) {
        if (isFinishing || isDestroyed || !parent.isShowing || dialogs[this] !== parent) return
        dismissConfirmation(parent)
        val owner = this
        lateinit var confirmation: AlertDialog
        confirmation = AlertDialog.Builder(owner, R.style.OptionsDialog)
            .setTitle(title).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(actionLabel) { _, _ ->
                // A detached/background confirmation must never mutate account state,
                // send a request or execute a phone action.
                if (dialogs[owner] === parent && parent.isShowing && confirmations[parent] === confirmation &&
                    !owner.isFinishing && !owner.isDestroyed && confirmation.window?.decorView?.hasWindowFocus() == true) action()
            }.create()
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(activity: Activity) { if (activity === owner) confirmation.dismiss() }
            override fun onActivityDestroyed(activity: Activity) { if (activity === owner) confirmation.dismiss() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        }
        confirmations[parent] = confirmation
        owner.application.registerActivityLifecycleCallbacks(lifecycle)
        confirmation.setOnDismissListener {
            if (confirmations[parent] === confirmation) confirmations.remove(parent)
            owner.application.unregisterActivityLifecycleCallbacks(lifecycle)
        }
        confirmation.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        confirmation.show()
        confirmation.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
        confirmation.getButton(AlertDialog.BUTTON_NEGATIVE)?.filterTouchesWhenObscured = true
    }

    fun settings(a: Activity, onConnected: (() -> Unit)? = null, onClosed: (() -> Unit)? = null): Dialog? {
        if (a.isFinishing || a.isDestroyed) return null
        val dialog = a.freshDialog()
        val body = a.shell()
        var accepted = false
        body.addView(a.header("NVIDIA NIM", "Independent provider · Joyride") { dialog.dismiss() }, fill, wrap)
        body.addGap(16)
        val scroll = ScrollView(a).apply { isFillViewport = false; isVerticalScrollBarEnabled = false }
        val content = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, fill, wrap)
        body.addView(scroll, LinearLayout.LayoutParams(fill, 0, 1f))
        val badge = a.text("", 14, ink, 600).apply {
            background = a.rounded(canvas, 16)
            setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(badge, fill, wrap)
        content.addGap()
        content.addView(a.text("API key", 17, ink, 600).apply { isAccessibilityHeading = true })
        content.addGap(6)
        val input = EditText(a).apply {
            hint = "Paste NVIDIA API key"
            setTextColor(ink)
            setHintTextColor(muted)
            textSize = 16f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setAutofillHints()
            background = a.rounded(canvas, 18, outline)
            setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12))
            minimumHeight = a.dp(56)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filterTouchesWhenObscured = true
            contentDescription = "NVIDIA API key, password"
        }
        content.addView(input, fill, wrap)
        content.addGap(8)
        content.addView(a.text("The key is encrypted on this device. Saving does not test the network. Replacing or removing a key also clears remembered chat. Messages you send go to NVIDIA; the phone screen is not sent by text chat.", 13, quiet))
        content.addGap(16)
        lateinit var floating: Switch
        lateinit var clear: Button
        lateinit var cancel: Button
        clear = a.button("Remove saved key") {
            a.confirm(dialog, "Remove NVIDIA key?", "This removes the saved key and the encrypted local chat history from this device. You can add another key later.", "Remove") {
                try {
                    NvidiaCore.clearKey(a)
                    NvidiaFloatingShortcut.setEnabled(a, false)
                    input.text.clear()
                    badge.text = "No key saved"
                    floating.isChecked = false
                    floating.visibility = View.GONE
                    clear.visibility = View.GONE
                    cancel.text = "Cancel"
                    Toast.makeText(a, "Saved key removed", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) { badge.text = "Could not remove the key. Try again." }
            }
        }
        content.addView(clear, fill, wrap)
        content.addGap(16)
        floating = Switch(a).apply {
            text = "Floating Ask AI shortcut"
            setTextColor(ink); textSize = 15f
            minimumHeight = a.dp(48)
            isChecked = NvidiaFloatingShortcut.enabled(a)
            filterTouchesWhenObscured = true
            setOnCheckedChangeListener { button, checked ->
                if (checked && !NvidiaCore.hasKey(a)) {
                    button.isChecked = false
                    badge.text = "Save a key before enabling the floating shortcut."
                } else {
                    NvidiaFloatingShortcut.setEnabled(a, checked)
                    if (checked && SkydiveWindows.instance == null)
                        badge.text = "Shortcut enabled. Allow Joyride Controls in Android Accessibility to show it."
                }
            }
        }
        content.addView(floating, fill, wrap)
        content.addView(a.text("Optional small cursor button. Touch and hold to open Ask AI on an allowed screen. It is hidden during ChatGPT screen-sharing sessions and on protected screens.", 13, muted))
        val saved = NvidiaCore.hasKey(a)
        badge.text = if (saved) "Key saved securely · checked when you send" else "No key saved"
        clear.visibility = if (saved) View.VISIBLE else View.GONE
        floating.visibility = if (saved) View.VISIBLE else View.GONE
        body.addGap(12)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        cancel = a.button(if (saved && onConnected != null) "Use saved key" else "Cancel") {
            if (saved && onConnected != null && NvidiaCore.hasKey(a)) {
                accepted = true; dialog.dismiss(); onConnected()
            } else dialog.dismiss()
        }
        row.addView(cancel, LinearLayout.LayoutParams(0, wrap, 1f))
        row.addView(Space(a), LinearLayout.LayoutParams(a.dp(8), a.dp(1)))
        fun saveEnteredKey(entered: String) {
            if (!dialog.isShowing || a.isFinishing || a.isDestroyed) return
            try {
                NvidiaCore.saveKey(a, entered)
                input.text.clear()
                accepted = true
                dialog.dismiss()
                Toast.makeText(a, "Key saved — not tested yet", Toast.LENGTH_SHORT).show()
                if (onConnected != null) onConnected() else onClosed?.invoke()
            } catch (_: Exception) { badge.text = "Could not securely save the key. Check the value and try again." }
        }
        val save = a.button("Save key", accent = true) {
            val entered = input.text.toString().trim()
            if (entered.isEmpty()) {
                badge.text = if (NvidiaCore.hasKey(a)) "Paste a replacement key, or use the saved key." else "Enter your API key."
            } else if (NvidiaCore.hasKey(a)) {
                a.confirm(dialog, "Replace saved key?", "Replacing the key also clears remembered local chat to keep accounts separate.", "Replace") {
                    saveEnteredKey(entered)
                }
            } else saveEnteredKey(entered)
        }
        row.addView(save, LinearLayout.LayoutParams(0, wrap, 1f))
        body.addView(row, fill, wrap)
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { save.performClick(); true } else false
        }
        dialog.setContentView(body)
        dialog.setOnDismissListener {
            dismissConfirmation(dialog)
            input.text.clear()
            if (dialogs[a] === dialog) dialogs.remove(a)
            if (!accepted) onClosed?.invoke()
        }
        a.showSized(dialog)
        body.requestFocus()
        return dialog
    }

    fun open(a: Activity, onClosed: (() -> Unit)? = null): Dialog? {
        if (a.isFinishing || a.isDestroyed) return null
        if (a !is NvidiaOverlayActivity) NvidiaPhoneTask.clearBinding()
        if (!NvidiaCore.hasKey(a)) return settings(a, { open(a, onClosed) }, onClosed)
        val dialog = a.freshDialog()
        val body = a.shell()
        var keepOpen = false
        var phoneMode = false
        var recording = false
        var pending = false
        var confirmedPhoneAction = false
        var lastAnswer: String? = null
        var generation = 0L
        val status = a.text("Ready", 13, muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val input = EditText(a).apply {
            hint = "Message Joy"
            setTextColor(ink); setHintTextColor(muted)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = 1
            maxLines = 4
            filters = arrayOf(android.text.InputFilter.LengthFilter(8000))
            background = a.rounded(canvas, 24, outline)
            minimumHeight = a.dp(48)
            setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            filterTouchesWhenObscured = true
            contentDescription = "Message or phone command"
        }
        lateinit var mic: Button
        lateinit var send: Button
        lateinit var listen: Button
        lateinit var chatTab: Button
        lateinit var phoneTab: Button
        lateinit var clearChat: Button
        lateinit var settingsButton: Button
        lateinit var voicePill: LinearLayout
        val meter = NvidiaRmsMeter(a)
        val feed = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4))
        }
        val scroll = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            addView(feed, fill, wrap)
        }
        val summary = a.text("", 13, quiet).apply {
            background = a.rounded(canvas, 16)
            setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
        }
        fun actualActive() = dialog.isShowing && dialogs[a] === dialog && !a.isDestroyed && !a.isFinishing
        fun activeAndFocused() = actualActive() && dialog.window?.decorView?.hasWindowFocus() == true
        fun refreshControls() {
            mic.text = if (recording) "Listening" else "Mic"
            send.text = if (pending) "Stop" else if (phoneMode) "Review" else "Send"
            send.isEnabled = pending || (!requestInFlight.get() && !recording)
            mic.isEnabled = !pending && !recording
            voicePill.visibility = if (recording) View.VISIBLE else View.GONE
            if (!recording) meter.updateRms(Float.NEGATIVE_INFINITY)
            chatTab.isEnabled = !pending
            phoneTab.isEnabled = !pending
            clearChat.isEnabled = !pending && !phoneMode
            settingsButton.isEnabled = !pending
            listen.isEnabled = !pending && !recording && !phoneMode && !lastAnswer.isNullOrBlank()
            chatTab.isSelected = !phoneMode
            phoneTab.isSelected = phoneMode
            for ((b, chosen) in listOf(chatTab to !phoneMode, phoneTab to phoneMode)) {
                b.background = a.rounded(if (chosen) Color.WHITE else tile, 100)
                b.setTextColor(if (chosen) Color.BLACK else ink)
            }
            if (phoneMode) {
                summary.text = "Phone commands · one confirmed action at a time. Open an installed app, go Home/Back, scroll, or tap an exact supported navigation label. Sensitive or unsupported actions must be done manually. No screen is sent to NVIDIA in this mode."
                input.hint = "e.g. open YouTube"
            } else {
                summary.text = "NVIDIA text chat · encrypted local history. Your message and recent chat are sent to NVIDIA. Screen and microphone audio are not sent. Mic creates an editable draft on supported devices."
                input.hint = "Message Joy"
            }
        }
        fun bubble(who: String, text: String, user: Boolean, model: String? = null): View {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (user) Gravity.END else Gravity.START
                setPadding(0, a.dp(4), 0, a.dp(4))
            }
            val message = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                val width = minOf(a.dp(400), (a.resources.displayMetrics.widthPixels * .72f).toInt())
                setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
                background = a.rounded(if (user) 0xff24394e.toInt() else tile, 20)
                addView(a.text(if (model.isNullOrBlank()) who else "$who · $model", 12,
                    if (user) 0xffb8dcff.toInt() else muted, 600).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                }, fill, wrap)
                addGap(5)
                addView(a.text(text, 16, ink, 400).apply {
                    setTextIsSelectable(true)
                    maxWidth = width
                    setLineSpacing(a.dp(3).toFloat(), 1f)
                    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                }, wrap, wrap)
            }
            row.addView(message, LinearLayout.LayoutParams(wrap, wrap))
            feed.addView(row, fill, wrap)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            return row
        }
        fun showHistory() {
            feed.removeAllViews()
            lastAnswer = null
            val records = runCatching { NvidiaCore.history(a) }.getOrDefault(JSONArray())
            if (records.length() == 0) {
                val empty = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(a.dp(10), a.dp(32), a.dp(10), a.dp(24))
                    addView(ImageView(a).apply {
                        setImageResource(R.drawable.cursor)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, a.dp(64), a.dp(64))
                    addGap(12)
                    addView(a.text("What can I help with?", 20, ink, 600).apply {
                        gravity = Gravity.CENTER
                    }, fill, wrap)
                    addGap(4)
                    addView(a.text("Start a chat, or choose Phone task for a confirmed device action.", 14, muted).apply {
                        gravity = Gravity.CENTER
                    }, fill, wrap)
                }
                feed.addView(empty, fill, wrap)
                return
            }
            for (i in 0 until records.length()) {
                val item = records.optJSONObject(i) ?: continue
                val role = item.optString("role")
                val value = item.optString("content")
                if (value.isBlank() || (role != "assistant" && role != "user")) continue
                val user = role == "user"
                if (!user) lastAnswer = value
                bubble(if (user) "You" else "Joy", value, user, item.optString("model").takeIf { it.isNotBlank() })
            }
        }
        fun showPhoneHints() {
            feed.removeAllViews()
            val hints = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(a.dp(14), a.dp(14), a.dp(14), a.dp(14))
                background = a.rounded(tile, 20)
                addView(a.text("Ask Joy to do one thing", 19, ink, 600).apply { isAccessibilityHeading = true })
                addGap(6)
                addView(a.text("Type or dictate a supported command, then review its exact action. For other requests, you may ask NVIDIA for a single suggestion; nothing executes without confirmation.", 14, quiet))
                addGap(10)
                for (example in listOf("Open YouTube", "Home", "Scroll down", "Tap Search")) {
                    addView(a.button(example) { input.setText(example); input.setSelection(input.length()) }, fill, wrap)
                    addGap(6)
                }
            }
            feed.addView(hints, fill, wrap)
        }
        fun stopRequest() {
            if (!pending) return
            generation++
            pending = false
            NvidiaCore.cancel()
            status.text = "Request stopped"
            if (phoneMode) showPhoneHints() else showHistory()
            refreshControls()
        }
        val speech = NvidiaSpeech(a,
            onTranscript = { transcript ->
                a.runOnUiThread {
                    if (!actualActive()) return@runOnUiThread
                    recording = false
                    input.setText(transcript)
                    input.setSelection(input.length())
                    status.text = "Voice draft ready. Review before sending."
                    refreshControls()
                }
            },
            onStatus = { value ->
                a.runOnUiThread {
                    if (!actualActive()) return@runOnUiThread
                    status.text = value
                    recording = value.contains("starting", true) || value.contains("listening", true) ||
                        value.contains("recognizing", true)
                    refreshControls()
                }
            },
            isForeground = { dialog.isShowing && dialog.window?.decorView?.hasWindowFocus() == true },
            onRms = { rms ->
                a.runOnUiThread { if (actualActive() && recording) meter.updateRms(rms) }
            })
        fun stopVoice() {
            speech.stop()
            recording = false
            meter.updateRms(Float.NEGATIVE_INFINITY)
        }
        fun confirmCommand(command: NvidiaPhoneTask.Command, proposedBy: String? = null) {
            if (!activeAndFocused()) return
            if (SkydiveForeground.active != null) {
                status.text = "Stop the active ChatGPT session before a separate NVIDIA phone action."
                return
            }
            val explanation = (proposedBy?.let { "NVIDIA suggestion ($it):\n" } ?: "") +
                NvidiaPhoneTask.describe(command) +
                "\n\nJoyride will perform only this confirmed action. No screen data will be sent to NVIDIA."
            a.confirm(dialog, "Review phone action", explanation, "Confirm") {
                if (!actualActive() || SkydiveForeground.active != null) {
                    status.text = "Another session is active or the chat closed. No action was taken."
                    return@confirm
                }
                // Release the private window before revalidating the original target.
                stopVoice()
                input.text.clear()
                confirmedPhoneAction = true
                if (a is NvidiaOverlayActivity) a.confirmedPhoneAction = true
                dialog.dismiss()
                if (a is NvidiaOverlayActivity && !a.isFinishing) a.finish()
                main.postDelayed({
                    val result = try {
                        runCatching { NvidiaPhoneTask.execute(a.applicationContext, command) }
                            .getOrElse { "Could not perform the confirmed phone command." }
                    } finally { NvidiaPhoneTask.clearBinding() }
                    Toast.makeText(a.applicationContext, result, Toast.LENGTH_LONG).show()
                }, if (a is NvidiaOverlayActivity) 250L else 80L)
            }
        }
        fun proposeCommand(prompt: String) {
            a.confirm(dialog, "Ask NVIDIA for one step?",
                "Only the text of this request is sent to NVIDIA, not the screen or your saved chat. A suggestion never executes itself; you will review the exact action separately.", "Ask NVIDIA") {
                if (!actualActive() || !phoneMode || SkydiveForeground.active != null) return@confirm
                if (!requestInFlight.compareAndSet(false, true)) {
                    status.text = "A request is still finishing. Try again."
                    return@confirm
                }
                val reservation = NvidiaCore.reserveRequest()
                val ticket = ++generation
                pending = true
                status.text = "Waiting for a one-step suggestion…"
                refreshControls()
                thread(name = "NVIDIA command proposal") {
                    val result = runCatching { NvidiaCore.propose(a.applicationContext, prompt, reservation = reservation) }.getOrNull()
                    requestInFlight.set(false)
                    a.runOnUiThread {
                        if (!actualActive() || ticket != generation) {
                            if (actualActive()) refreshControls()
                            return@runOnUiThread
                        }
                        pending = false
                        refreshControls()
                        if (!activeAndFocused()) {
                            status.text = "Suggestion stopped because Ask AI is not focused."
                            return@runOnUiThread
                        }
                        val command = result?.takeIf { it.ok }?.text?.let(NvidiaPhoneTask::parse)
                        if (command == null) {
                            status.text = result?.takeIf { !it.ok }?.text ?: "No safe single-step action was proposed."
                        } else {
                            status.text = "Suggestion ready. Review the exact action."
                            confirmCommand(command, result.model ?: "one step")
                        }
                    }
                }
            }
        }
        fun reviewCommand(prompt: String) {
            if (SkydiveForeground.active != null) {
                status.text = "Stop the active ChatGPT session before a separate NVIDIA phone action."
                return
            }
            val command = NvidiaPhoneTask.parse(prompt)
            if (command != null) confirmCommand(command) else proposeCommand(prompt)
        }
        fun sendMessage() {
            if (pending) { stopRequest(); return }
            val prompt = input.text.toString().trim()
            if (prompt.isEmpty()) { status.text = "Enter a message first."; return }
            stopVoice()
            if (phoneMode) { reviewCommand(prompt); return }
            if (!requestInFlight.compareAndSet(false, true)) {
                status.text = "A request is still finishing. Try again."
                return
            }
            val reservation = NvidiaCore.reserveRequest()
            val ticket = ++generation
            pending = true
            input.text.clear()
            if (runCatching { NvidiaCore.history(a).length() }.getOrDefault(0) == 0) feed.removeAllViews()
            bubble("You", prompt, true)
            status.text = "Waiting for NVIDIA…"
            refreshControls()
            thread(name = "NVIDIA chat") {
                val result = runCatching { NvidiaCore.chat(a.applicationContext, prompt, reservation = reservation, remember = true) }.getOrNull()
                requestInFlight.set(false)
                a.runOnUiThread {
                    if (!actualActive() || ticket != generation) {
                        if (actualActive()) refreshControls()
                        return@runOnUiThread
                    }
                    pending = false
                    showHistory()
                    if (result == null || !result.ok) {
                        status.text = result?.text ?: "Could not get a response. Check your connection, model access and limits."
                        if (input.text.isEmpty()) input.setText(prompt)
                    } else {
                        val saved = runCatching { NvidiaCore.history(a) }.getOrDefault(JSONArray())
                        val tail = saved.optJSONObject(saved.length() - 1)
                        val previous = saved.optJSONObject(saved.length() - 2)
                        val persisted = tail?.optString("content") == result.text &&
                            previous?.optString("content") == prompt
                        if (!persisted) {
                            if (saved.length() == 0) feed.removeAllViews()
                            bubble("You", prompt, true)
                            bubble("Joy", result.text, false, result.model)
                        }
                        lastAnswer = result.text
                        status.text = (result.model?.let { "Answered by $it" } ?: "Reply received") +
                            if (persisted) "" else " · local history not saved"
                    }
                    refreshControls()
                }
            }
        }
        body.addView(a.header("Ask AI", "NVIDIA NIM · Joyride") { dialog.dismiss() }, fill, wrap)
        body.addGap(10)
        val modes = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        chatTab = a.button("Chat") {
            if (!pending) { phoneMode = false; showHistory(); status.text = "Ready"; refreshControls() }
        }
        phoneTab = a.button("Phone task") {
            if (!pending) { phoneMode = true; showPhoneHints(); status.text = "Review a phone action"; refreshControls() }
        }
        modes.addView(chatTab, LinearLayout.LayoutParams(0, wrap, 1f))
        modes.addView(Space(a), LinearLayout.LayoutParams(a.dp(6), a.dp(1)))
        modes.addView(phoneTab, LinearLayout.LayoutParams(0, wrap, 1f))
        body.addView(modes, fill, wrap)
        body.addGap(8)
        body.addView(summary, fill, wrap)
        body.addGap(8)
        body.addView(scroll, LinearLayout.LayoutParams(fill, 0, 1f))
        body.addGap(6)
        body.addView(status, fill, wrap)
        body.addGap(6)
        body.addView(input, fill, wrap)
        body.addGap(8)
        // The stock Joyride voice pill, recreated using real on-device microphone
        // RMS only. The five blue bars reflect the same real level, not invented
        // spectral bands; the red square actually stops this recognizer/TTS.
        voicePill = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = a.rounded(0xff121316.toInt(), 100, outline)
            setPadding(a.dp(16), 0, a.dp(8), 0)
            minimumHeight = a.dp(56)
            addView(meter, LinearLayout.LayoutParams(a.dp(54), a.dp(32)))
            addView(Space(a), LinearLayout.LayoutParams(a.dp(12), a.dp(1)))
            addView(View(a).apply { setBackgroundColor(0x66ffffff) }, LinearLayout.LayoutParams(a.dp(1), a.dp(24)))
            addView(FrameLayout(a).apply {
                contentDescription = "Stop local microphone"
                isFocusable = true
                isClickable = true
                filterTouchesWhenObscured = true
                addView(View(a).apply {
                    background = a.rounded(0xffff5159.toInt(), 6)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(a.dp(18), a.dp(18), Gravity.CENTER))
                setOnClickListener {
                    stopVoice()
                    status.text = "Microphone stopped"
                    refreshControls()
                }
            }, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
            visibility = View.GONE
        }
        body.addView(voicePill, LinearLayout.LayoutParams(wrap, wrap).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val compose = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        mic = a.button("Mic") {
            if (recording) { stopVoice(); status.text = "Microphone stopped"; refreshControls() }
            else if (SkydiveForeground.active != null)
                status.text = "Stop the separate ChatGPT voice session before using NVIDIA voice input."
            else if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                status.text = "Allow microphone access, then tap Mic again. Typing still works."
                a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), micPermission)
            } else {
                recording = true
                status.text = "Listening on this device…"
                refreshControls()
                speech.start()
            }
        }
        mic.contentDescription = "Voice input, on-device recognition"
        listen = a.button("Read aloud") {
            if (SkydiveForeground.active != null) status.text = "Stop the ChatGPT voice session first."
            else lastAnswer?.let { speech.speak(it) }
        }
        send = a.button("Send", accent = true, action = ::sendMessage)
        compose.addView(mic, LinearLayout.LayoutParams(0, wrap, .85f))
        compose.addView(Space(a), LinearLayout.LayoutParams(a.dp(6), a.dp(1)))
        compose.addView(listen, LinearLayout.LayoutParams(0, wrap, 1.1f))
        compose.addView(Space(a), LinearLayout.LayoutParams(a.dp(6), a.dp(1)))
        compose.addView(send, LinearLayout.LayoutParams(0, wrap, 1.1f))
        body.addView(compose, fill, wrap)
        body.addGap(8)
        val tools = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        settingsButton = a.button("Settings") {
            keepOpen = true
            dialog.dismiss()
            settings(a, onConnected = { open(a, onClosed) }, onClosed = {
                if (NvidiaCore.hasKey(a)) open(a, onClosed) else onClosed?.invoke()
            })
        }
        clearChat = a.button("Clear history") {
            a.confirm(dialog, "Clear local chat history?", "This removes the chat history saved on this device.", "Clear") {
                NvidiaCore.clearHistory(a)
                lastAnswer = null
                showHistory()
                status.text = "Local history cleared"
                refreshControls()
            }
        }
        tools.addView(settingsButton, LinearLayout.LayoutParams(0, wrap, 1f))
        tools.addView(Space(a), LinearLayout.LayoutParams(a.dp(6), a.dp(1)))
        tools.addView(clearChat, LinearLayout.LayoutParams(0, wrap, 1f))
        body.addView(tools, fill, wrap)
        showHistory()
        refreshControls()
        // If a previous cancelled request is still unwinding, the new dialog
        // remains disabled only until that real request ends.
        val awaitPrevious = object : Runnable {
            override fun run() {
                if (!actualActive() || pending) return
                refreshControls()
                if (requestInFlight.get()) main.postDelayed(this, 160L)
                else if (status.text == "Finishing previous request…") status.text = "Ready"
            }
        }
        if (requestInFlight.get()) status.text = "Finishing previous request…"
        dialog.setContentView(body)
        // Stop recognizer/TTS when the Activity truly backgrounds or closes. Permission
        // requests are user-driven; after permission the user must tap Mic again.
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(activity: Activity) {
                if (activity === a) {
                    if (phoneMode && pending) stopRequest()
                    stopVoice(); refreshControls()
                }
            }
            override fun onActivityDestroyed(activity: Activity) {
                if (activity === a) dialog.dismiss()
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        }
        a.application.registerActivityLifecycleCallbacks(callbacks)
        val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) {
                if (phoneMode && pending) stopRequest()
                stopVoice(); refreshControls()
            }
        }
        dialog.setOnDismissListener {
            dismissConfirmation(dialog)
            main.removeCallbacks(awaitPrevious)
            dialog.window?.decorView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
            if (pending) {
                generation++
                pending = false
                NvidiaCore.cancel()
            }
            speech.close()
            a.application.unregisterActivityLifecycleCallbacks(callbacks)
            if (dialogs[a] === dialog) dialogs.remove(a)
            if (!confirmedPhoneAction && !keepOpen) NvidiaPhoneTask.clearBinding()
            if (!keepOpen) onClosed?.invoke()
        }
        a.showSized(dialog, chat = true)
        dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        if (requestInFlight.get()) main.post(awaitPrevious)
        body.requestFocus()
        return dialog
    }
}

/**
 * Real level-only meter, styled like Joyride's blue voice pill. Android's local
 * recognizer supplies RMS dB, not PCM bins, so use the existing spring with
 * the same actual level in every bar. Animates only while that level moves.
 */
private class NvidiaRmsMeter(context: Context) : View(context) {
    private val spring = VoiceBars()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff459dff.toInt() }
    private var realLevel = 0f
    init { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun updateRms(db: Float) {
        realLevel = if (db.isFinite()) ((db + 5f) / 15f).coerceIn(0f, 1f) else 0f
        val now = SystemClock.uptimeMillis()
        spring.level(DoubleArray(5) { realLevel.toDouble() }, now)
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val moving = spring.advance(SystemClock.uptimeMillis())
        val animated = ValueAnimator.areAnimatorsEnabled()
        val barWidth = context.dp(4).toFloat()
        val gap = context.dp(3).toFloat()
        val total = barWidth * 5 + gap * 4
        val start = (width - total) / 2f
        for (i in 0 until 5) {
            val value = if (animated) spring.heights[i].coerceIn(0f, 1f) else realLevel
            val barHeight = context.dp(5) + value * context.dp(20)
            val left = start + i * (barWidth + gap)
            val top = (height - barHeight) / 2f
            canvas.drawRoundRect(left, top, left + barWidth, top + barHeight,
                barWidth / 2f, barWidth / 2f, paint)
        }
        if (animated && moving && isShown) postInvalidateOnAnimation()
    }
}
