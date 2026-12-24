package inc.`fun`.joyride

import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.SkydiveWindows
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Drives a session already running on a second display. Start one there, then run with
 * `am instrument --no-restart` so the session and Joyride Controls survive. */
class DisplaySessionTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        driver.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, match) }?.let { return it }
        return null
    }

    @Test fun appsTouchAndBackStayOnTheSharedDisplay() {
        val session = SkydiveForeground.active
        assumeTrue(session != null && session.display != Display.DEFAULT_DISPLAY)
        session!!
        val access = SkydiveWindows.instance!!
        fun app() = onMain { access.target(session.display)?.app }
        fun send(method: String, params: JSONObject) {
            repeat(3) {
                // Wait for a picture of the current window, as the peer does.
                SystemClock.sleep(1000)
                val done = CountDownLatch(1)
                var ok = false
                val epoch = onMain {
                    val now = session.generation
                    session.dispatch(method, params.put("input_window", now)) { ok = it; done.countDown() }
                    now
                }
                assertTrue("$method $params never finished", done.await(3, TimeUnit.SECONDS))
                if (ok) return
                // Input for an older window must be refused. Anything else is a real failure.
                assertNotEquals("$method $params was refused for the current window", epoch, session.generation)
            }
            fail("$method $params kept meeting a new window")
        }
        fun expect(what: String, check: (String?) -> Boolean) {
            var last: String? = null
            repeat(50) {
                last = app()
                if (check(last)) return
                SystemClock.sleep(100)
            }
            fail("$what, but the target was $last")
        }
        val own = driver.targetContext.packageName
        send("press_key", JSONObject().put("key", "spotlight"))
        expect("Expected the app list") { it == own }

        val at = Rect()
        val bounds = Rect()
        // Settings handles Back predictably. Other apps may intercept it.
        val settings = driver.targetContext.packageManager.run {
            getApplicationLabel(getApplicationInfo("com.android.settings", 0)).toString()
        }
        var tile: AccessibilityNodeInfo? = null
        for (page in 0 until 40) {
            val window = onMain { access.windowsOnAllDisplays[session.display].first { it.root?.packageName == own } }
            window.getBoundsInScreen(bounds)
            tile = find(window.root) { it.text?.toString() == settings }
            if (tile != null) break
            find(window.root) { it.isScrollable }!!.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            SystemClock.sleep(400)
        }
        SystemClock.sleep(500)
        assertTrue("Settings isn't in the app list", tile != null && tile.refresh())
        tile!!.getBoundsInScreen(at)
        val short = 540f / minOf(bounds.width(), bounds.height())
        send("click", JSONObject().put("x", (at.centerX() * short).toInt()).put("y", (at.centerY() * short).toInt()))
        expect("Expected the tapped app") { it == "com.android.settings" }

        send("press_key", JSONObject().put("key", "back"))
        expect("Expected Back to return to the app list") { it == own }
        // The list is this display's Home, so leaving it must not strand the session.
        send("press_key", JSONObject().put("key", "back"))
        expect("Expected something to control after the last app closed") { it != null }
    }

    /** Focus a text field on the shared display first. */
    @Test fun typingReachesTheFocusedEditor() {
        val session = SkydiveForeground.active
        assumeTrue(session != null && session.display != Display.DEFAULT_DISPLAY)
        session!!
        val access = SkydiveWindows.instance!!
        assumeTrue(onMain { access.target(session.display)?.editor } != null)
        SystemClock.sleep(1000)
        val done = CountDownLatch(1)
        var ok = false
        onMain {
            session.dispatch("type_text", JSONObject().put("text", "display")
                .put("input_window", session.generation)) { ok = it; done.countDown() }
        }
        assertTrue(done.await(3, TimeUnit.SECONDS) && ok)
        SystemClock.sleep(500)
        assertTrue(onMain { access.target(session.display)?.editor?.text }?.contains("display") == true)
    }
}
