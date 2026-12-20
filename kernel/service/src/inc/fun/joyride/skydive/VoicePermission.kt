package inc.`fun`.joyride.skydive

import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle

/** Enter the foreground only for an explicit switch from text to voice. */
class VoicePermission : Activity() {
    private val token by lazy { intent.getStringExtra("request").orEmpty() }
    private var asked = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        asked = state?.getBoolean("asked") == true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("asked", asked)
        super.onSaveInstanceState(outState)
    }

    override fun onPostResume() {
        super.onPostResume()
        val owner = SkydiveForeground.active
        if (owner == null || !owner.requestingVoice(token)) return finish()
        val granted = checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED
        if (!granted && !asked) {
            asked = true
            requestPermissions(arrayOf(RECORD_AUDIO), 1)
            return
        }
        owner.voicePermission(token, granted)
        finish()
    }

    override fun onStop() {
        super.onStop()
        // The permission dialog pauses us. Leaving it for another app stops us.
        if (isChangingConfigurations) return
        SkydiveForeground.active?.voicePermission(token, false)
        if (!isFinishing) finish()
    }
}
