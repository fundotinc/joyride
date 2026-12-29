package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NVIDIA never joins the Skydive peer. These commands originate ONLY in a separately confirmed
 * foreground user interaction, not model output, chat history, a network event or a background job.
 * External screen actions are bounded, explicit and validated against the observed Android window.
 */
internal object NvidiaPhoneTask {
    enum class App(val title: String, val packages: List<String>, vararg val aliases: String) {
        YOUTUBE("YouTube", listOf("com.google.android.youtube"), "youtube", "youtub", "yt", "यूट्यूब"),
        PHOTOS("Photos", listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.samsung.android.gallery3d", "com.coloros.gallery3d",
            "com.miui.gallery", "com.oplus.gallery", "com.android.gallery3d"), "photo", "photos", "gallery", "फोटो", "गैलरी"),
        CHROME("Chrome", listOf("com.android.chrome"), "chrome", "क्रोम"),
        MAPS("Google Maps", listOf("com.google.android.apps.maps"), "maps", "google maps", "मैप्स"),
        GMAIL("Gmail", listOf("com.google.android.gm"), "gmail", "जीमेल"),
        WHATSAPP("WhatsApp", listOf("com.whatsapp"), "whatsapp", "व्हाट्सएप"),
        CALCULATOR("Calculator", listOf("com.google.android.calculator", "com.android.calculator2", "com.sec.android.app.popupcalculator"),
            "calculator", "कैलकुलेटर"),
        CLOCK("Clock", listOf("com.google.android.deskclock", "com.android.deskclock", "com.sec.android.app.clockpackage"),
            "clock", "घड़ी"),
        CALENDAR("Calendar", listOf("com.google.android.calendar", "com.android.calendar", "com.samsung.android.calendar"),
            "calendar", "कैलेंडर"),
        SETTINGS("Android Settings", listOf("com.android.settings"), "android settings", "phone settings", "फोन सेटिंग");
    }
    enum class Kind { OPEN, HOME, BACK, SCROLL_UP, SCROLL_DOWN, TAP }
    internal class Command internal constructor(val kind: Kind, val app: App? = null, val label: String? = null) {
        internal val used = AtomicBoolean()
    }
    private val names = App.entries.flatMap { a -> a.aliases.map { it to a } }.toMap()
    private val exactOpen = Regex("(?:(?:open|launch|start|खोलो) (.+)|(.+) (?:open karo|open kar do|kholo|khol do|chalao|chlao|खोलो|खोल दो|चलाओ))")
    private val prohibited = Regex("(?i)(send|submit|publish|upload|pay|payment|purchase|buy|order|delete|remove|erase|reset|install|allow|grant|accept|agree|sign.?in|log.?in|password|passcode|permission|approve|confirm|transfer|bank|checkout|subscribe|unsubscribe|share|post|call|dial|otp|पासवर्ड|भेज|खरीद|भुगतान|हटा|डिलीट|मंजूर|अनुमति|सहमति|कॉल|सब्सक्राइब)")
    // Only these bounded, public-facing utility app surfaces support node actions. Messaging,
    // banking, credential, settings, browser and personal photo surfaces are deliberately excluded.
    private val nodeApps = listOf(App.YOUTUBE, App.CALCULATOR, App.CLOCK, App.MAPS)
        .flatMap { it.packages }.toSet()

    fun parse(raw: String): Command? {
        if (raw.length !in 2..120 || raw.any { it.isISOControl() || it in listOf('`','"','\'','“','”') }) return null
        val clean = raw.trim().replace(Regex(" +"), " ").trimEnd('.', '!', '।').trimEnd()
        val lower = clean.lowercase(Locale.ROOT)
        when (lower) {
            "home", "go home", "home screen", "होम", "होम स्क्रीन" -> return Command(Kind.HOME)
            "back", "go back", "वापस", "पीछे जाओ" -> return Command(Kind.BACK)
            "scroll down", "नीचे स्क्रॉल करो" -> return Command(Kind.SCROLL_DOWN)
            "scroll up", "ऊपर स्क्रॉल करो" -> return Command(Kind.SCROLL_UP)
        }
        val match = exactOpen.matchEntire(lower)
        if (match != null) {
            val name = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.removeSuffix(" app") ?: return null
            return names[name]?.let { Command(Kind.OPEN, it) }
        }
        if (lower.startsWith("tap ") || lower.startsWith("click ")) {
            val label = clean.substringAfter(' ').trim()
            if (safeLabel(label)) return Command(Kind.TAP, label = label)
        }
        return null
    }
    /** Exact safe navigation labels, not arbitrary buttons whose captions might hide a
     * purchase, permission, external communication, or destructive action. */
    private val navigationLabels = mapOf(
        App.YOUTUBE to setOf("home", "search", "play", "pause", "shorts", "subscriptions", "library",
            "होम", "खोजें", "चलाएं", "रोकें", "शॉर्ट्स", "लाइब्रेरी"),
        App.MAPS to setOf("search", "explore", "saved", "खोजें", "एक्सप्लोर"),
        App.CLOCK to setOf("clock", "alarm", "timer", "stopwatch", "घड़ी", "अलार्म", "टाइमर", "स्टॉपवॉच"),
        App.CALCULATOR to ((0..9).map(Int::toString).toSet() + setOf("+", "-", "×", "÷", "*", "/", "=", ".", "%", "equals")),
    )
    internal fun safeLabel(label: String): Boolean {
        val normalized = label.lowercase(Locale.ROOT)
        return label.length in 1..64 && !prohibited.containsMatchIn(label) &&
            navigationLabels.values.any { normalized in it }
    }
    internal fun safeActionLabel(pkg: String, label: String): Boolean =
        safeLabel(label) && navigationLabels.entries.any { (app, allowed) ->
            pkg in app.packages && label.lowercase(Locale.ROOT) in allowed
        }

    private data class Anchor(val window: Int, val pkg: String, val bounds: Rect, val until: Long)
    @Volatile private var anchor: Anchor? = null
    private fun attended(c: Context): Boolean =
        c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            c.getSystemService(PowerManager::class.java)?.isInteractive == true && SkydiveForeground.active == null
    private fun bounds(ax: SkydiveWindows) = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    /** Called only on the person's opening of the floating UI. No contents read. */
    fun bindForeground(): Boolean {
        clearBinding()
        if (!onMain()) return false
        val ax = SkydiveWindows.instance ?: return false
        if (!attended(ax)) return false
        val target = runCatching { ax.target() }.getOrNull() ?: return false
        anchor = Anchor(target.id, target.app, Rect(bounds(ax)), SystemClock.elapsedRealtime() + 60_000)
        return true
    }
    fun clearBinding() { anchor = null }
    fun describe(command: Command): String {
        val action = when (command.kind) {
            Kind.OPEN -> "Open " + command.app?.title
            Kind.HOME -> "Go to the Android Home screen"
            Kind.BACK -> "Go back"
            Kind.SCROLL_UP -> "Scroll up"
            Kind.SCROLL_DOWN -> "Scroll down"
            Kind.TAP -> "Tap the visible label “" + command.label + "”"
        }
        return if (command.kind == Kind.OPEN || command.kind == Kind.HOME) action
        else action + " on " + (anchor?.pkg ?: "the original external app (not currently bound)")
    }

    private fun focusedRoot(ax: SkydiveWindows, target: SkydiveWindows.Target): AccessibilityNodeInfo? {
        val root = ax.windows.firstOrNull { it.id == target.id && it.isFocused && it.isActive }?.root ?: return null
        return root.takeIf { it.packageName?.toString() == target.app }
    }
    private fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val bfs = ArrayDeque<AccessibilityNodeInfo>()
        val result = mutableListOf<AccessibilityNodeInfo>()
        bfs.add(root)
        while (bfs.isNotEmpty() && result.size < 160) {
            val node = bfs.removeFirst()
            // Do not even walk protected or editable input subtrees.
            if (node.isPassword || node.isEditable || SkydiveEditor.sensitive(node.inputType)) continue
            result.add(node)
            for (i in 0 until minOf(node.childCount, 40, (160 - result.size - bfs.size).coerceAtLeast(0))) {
                node.getChild(i)?.let(bfs::addLast)
            }
        }
        return result
    }
    private fun label(n: AccessibilityNodeInfo): String =
        (n.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: n.text?.toString().orEmpty()).trim()
    private fun allowedNode(n: AccessibilityNodeInfo, ax: SkydiveWindows): Boolean {
        val r = Rect().also(n::getBoundsInScreen)
        return n.isVisibleToUser && n.isEnabled && !n.isEditable && !n.isPassword && !SkydiveEditor.sensitive(n.inputType) &&
            r.width() > 0 && r.height() > 0 && bounds(ax).contains(r)
    }
    fun execute(context: Context, command: Command): String {
        if (!onMain() || !attended(context)) return "Phone action blocked: stop the other session and unlock the device."
        val ax = SkydiveWindows.instance ?: return "Enable Joyride Controls manually in Android Accessibility, then try again."
        if (!command.used.compareAndSet(false, true)) return "This action has already been used; confirm a new command."
        try {
            if (command.kind == Kind.OPEN) {
                val app = command.app ?: return "Choose a supported app."
                for (pkg in app.packages) {
                    val launcher = ax.packageManager.getLaunchIntentForPackage(pkg) ?: continue
                    if (launcher.component?.packageName != pkg) continue
                    ax.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    clearBinding()
                    return "Opening " + app.title + " on your phone."
                }
                return app.title + " is not available in this Android profile."
            }
            if (command.kind == Kind.HOME) {
                clearBinding()
                return if (ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) "Opened Android Home."
                    else "Android did not accept Home."
            }
            val original = anchor.also { anchor = null } ?: return "Use the floating shortcut on the intended external app first."
            val target = ax.target() ?: return "The original app is no longer available."
            if (SystemClock.elapsedRealtime() > original.until || target.id != original.window ||
                target.app != original.pkg || bounds(ax) != original.bounds) return "The screen changed. Confirm a new command."
            if (command.kind == Kind.BACK) return if (ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                "Android accepted Back." else "Android did not accept Back."
            if (target.app !in nodeApps) return "This app does not allow safe label actions. Use manual controls."
            val root = focusedRoot(ax, target) ?: return "The app screen changed."
            val candidates = nodes(root).filter { allowedNode(it, ax) }
            val action = when (command.kind) {
                Kind.TAP -> {
                    if (command.label == null || !safeActionLabel(original.pkg, command.label)) return "The requested label is restricted."
                    val matches = candidates.filter { it.isClickable && label(it).equals(command.label, ignoreCase = true) }
                    val node = matches.singleOrNull() ?: return "The exact label is missing or ambiguous. Confirm another command."
                    if (!node.refresh() || node.windowId != original.window || !allowedNode(node, ax) ||
                        !node.isClickable || !safeActionLabel(original.pkg, label(node)) || !label(node).equals(command.label, ignoreCase = true))
                        return "The label changed; no action taken."
                    if (ax.target()?.let { it.id == original.window && it.app == original.pkg } != true || bounds(ax) != original.bounds)
                        return "The screen changed; no action taken."
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                Kind.SCROLL_UP, Kind.SCROLL_DOWN -> {
                    val scroll = candidates.filter { it.isScrollable }.singleOrNull() ?: return "No single unambiguous scroll area found."
                    if (!scroll.refresh() || scroll.windowId != original.window || !allowedNode(scroll, ax) || !scroll.isScrollable)
                        return "The scroll area changed."
                    if (ax.target()?.let { it.id == original.window && it.app == original.pkg } != true || bounds(ax) != original.bounds)
                        return "The screen changed; no action taken."
                    scroll.performAction(if (command.kind == Kind.SCROLL_UP) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
                else -> false
            }
            return if (action) "Android accepted the confirmed action." else "Android rejected the action. Nothing was retried."
        } catch (_: RuntimeException) {
            return "Android could not complete the confirmed action. Nothing was retried."
        }
    }
}
