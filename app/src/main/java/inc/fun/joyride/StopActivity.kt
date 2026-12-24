package inc.`fun`.joyride

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import inc.`fun`.joyride.skydive.SkydiveForeground

/** Launcher shortcuts can only open activities. This one ends the session without showing anything. */
class StopActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val session = SkydiveForeground.active
        if (session != null) session.end()
        else Toast.makeText(this, R.string.no_session, Toast.LENGTH_SHORT).show()
        finish()
    }
}
