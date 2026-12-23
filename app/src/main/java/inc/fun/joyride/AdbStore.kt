package inc.`fun`.joyride

import android.content.Context

/** Persists only the user's explicit in-app consent to use Shizuku ADB control. */
class AdbStore(context: Context) {
    private val store = context.getSharedPreferences("adb", Context.MODE_PRIVATE)

    var userApproved: Boolean
        get() = store.getBoolean(KEY_USER_APPROVED, false)
        set(value) {
            store.edit().putBoolean(KEY_USER_APPROVED, value).apply()
        }

    fun clear() {
        store.edit().clear().apply()
    }

    companion object {
        private const val KEY_USER_APPROVED = "user_approved"
    }
}
