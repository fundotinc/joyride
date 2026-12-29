package inc.`fun`.joyride

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import inc.`fun`.joyride.art.dp
import inc.`fun`.joyride.skydive.NvidiaPhoneTask
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.SkydiveWindows

/**
 * Separate optional local shortcut, NOT the moving Skydive pointer. Only its
 * visible 48dp square can receive touches; outside it touches pass through.
 * It never exists during ChatGPT remote-control/screen-sharing sessions.
 */
internal object NvidiaFloatingShortcut {
    private val main = Handler(Looper.getMainLooper())
    private var owner: SkydiveWindows? = null
    private var handle: View? = null
    private fun preferences(context: Context) =
        context.getSharedPreferences("nvidia_ui", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = preferences(context).getBoolean("floating_shortcut_opt_in", false)

    fun setEnabled(context: Context, value: Boolean) {
        // Saving a key and enabling the visible shortcut are deliberately separate choices.
        val permitted = value && NvidiaCore.hasKey(context.applicationContext)
        preferences(context).edit().putBoolean("floating_shortcut_opt_in", permitted).apply()
        SkydiveWindows.instance?.let { ax -> if (permitted) update(ax) else remove(ax) }
    }

    private fun allowed(ax: SkydiveWindows): Boolean {
        if (SkydiveWindows.instance !== ax || !enabled(ax) || SkydiveForeground.active != null ||
            ax.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false ||
            ax.getSystemService(PowerManager::class.java)?.isInteractive != true) return false
        // Existing target policy rejects Joyride itself, locked/password/permission dialogs
        // and protected Windows. Keep this shortcut off SystemUI panels as well.
        val target = runCatching { ax.target() }.getOrNull() ?: return false
        return target.app != "com.android.systemui"
    }

    /** Service invokes this from existing Accessibility event lifecycle. */
    fun update(ax: SkydiveWindows) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { update(ax) }
            return
        }
        if (!allowed(ax)) {
            remove(ax)
            return
        }
        if (owner === ax && handle?.isAttachedToWindow == true) return
        owner?.let(::remove)
        if (!NvidiaCore.hasKey(ax)) return
        val wm = ax.getSystemService(WindowManager::class.java) ?: return
        val marker = ImageButton(ax).apply {
            setImageResource(R.drawable.cursor)
            contentDescription = "Open NVIDIA Ask AI"
            tooltipText = "Ask AI — touch and hold or tap"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ax.dp(9), ax.dp(9), ax.dp(9), ax.dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ax.dp(24).toFloat()
                setColor(0xff222225.toInt())
                setStroke(ax.dp(1).coerceAtLeast(1), 0x66ffffff)
            }
            elevation = ax.dp(3).toFloat()
            isFocusable = true
            filterTouchesWhenObscured = true
            setOnClickListener { launch(ax) }
            setOnLongClickListener { launch(ax); true }
        }
        val params = WindowManager.LayoutParams(ax.dp(48), ax.dp(48),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = ax.dp(8)
            title = "Joyride local Ask AI shortcut"
        }
        try {
            wm.addView(marker, params)
            owner = ax
            handle = marker
        } catch (_: RuntimeException) {
            owner = null
            handle = null
        }
    }

    private fun launch(ax: SkydiveWindows) {
        if (!allowed(ax)) return remove(ax)
        if (!NvidiaCore.hasKey(ax)) {
            setEnabled(ax, false)
            Toast.makeText(ax, "Add a NVIDIA key in Joyride first.", Toast.LENGTH_SHORT).show()
            return
        }
        // Captures only the external package/window identity for post-confirmation
        // revalidation; no screen labels, photos, or input data are captured here.
        runCatching { NvidiaPhoneTask.bindForeground() }
        remove(ax)
        val intent = Intent(ax, NvidiaOverlayActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try { ax.startActivity(intent) }
        catch (_: RuntimeException) {
            NvidiaPhoneTask.clearBinding()
            Toast.makeText(ax, "Could not open the local Ask AI shortcut.", Toast.LENGTH_SHORT).show()
        }
    }

    fun remove(ax: SkydiveWindows) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { remove(ax) }
            return
        }
        if (owner !== ax) return
        val view = handle
        handle = null
        owner = null
        if (view?.parent != null) runCatching {
            ax.getSystemService(WindowManager::class.java)?.removeViewImmediate(view)
        }
    }
}

/** Manifest is private/nonexported. Presents only a secure local provider dialog. */
internal class NvidiaOverlayActivity : Activity() {
    internal var confirmedPhoneAction = false
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!NvidiaFloatingShortcut.enabled(this) || !NvidiaCore.hasKey(this) ||
            SkydiveForeground.active != null ||
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false ||
            getSystemService(PowerManager::class.java)?.isInteractive != true) {
            finish()
            return
        }
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) })
        NvidiaChatUi.open(this) { if (!isFinishing) finish() }
    }

    override fun onStop() {
        // Permission prompts can pause but don't force a new command. If the user
        // leaves the floating activity, dismiss it and retire microphone/request.
        if (!isFinishing && !isChangingConfigurations) {
            NvidiaChatUi.close(this)
            finish()
        }
        super.onStop()
    }

    override fun onDestroy() {
        NvidiaChatUi.close(this)
        if (!confirmedPhoneAction) NvidiaPhoneTask.clearBinding()
        super.onDestroy()
        SkydiveWindows.instance?.let { ax -> window.decorView.post { NvidiaFloatingShortcut.update(ax) } }
    }
}
