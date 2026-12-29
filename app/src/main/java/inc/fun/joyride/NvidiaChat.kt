package inc.`fun`.joyride

import android.app.Activity

internal object NvidiaChat {
    fun settings(a: Activity, onConnected: (() -> Unit)? = null) = NvidiaChatUi.settings(a, onConnected)
    fun open(a: Activity) = NvidiaChatUi.open(a)
}
