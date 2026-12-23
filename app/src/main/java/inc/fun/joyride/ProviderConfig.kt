package inc.`fun`.joyride

import android.content.Context

enum class AiProvider { CHATGPT, GEMINI }

enum class ControlMode { ACCESSIBILITY, ADB }

/** How Gemini Live perceives the screen in Accessibility mode. Default is UI_TREE. */
enum class AccessibilityPerceptionMode { UI_TREE, AUTO, SCREENSHOT }

/** When Joyride shows the Approve / Deny pop-up for Gemini UI actions. */
enum class ActionApprovalMode { SENSITIVE_ONLY, ALWAYS, OFF }

/** Speed tuning preset for Gemini Live sessions (AUTO selects best automatically). */
enum class GeminiPerformanceMode { AUTO, REGULAR, SPEED }

/** Persists user-selected provider, control backend, and overlay/approval preferences. */
class ProviderPreferences(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var provider: AiProvider
        get() = runCatching {
            AiProvider.valueOf(store.getString(KEY_PROVIDER, AiProvider.CHATGPT.name) ?: AiProvider.CHATGPT.name)
        }.getOrDefault(AiProvider.CHATGPT)
        set(value) {
            store.edit().putString(KEY_PROVIDER, value.name).apply()
        }

    var controlMode: ControlMode
        get() = runCatching {
            ControlMode.valueOf(store.getString(KEY_CONTROL_MODE, ControlMode.ACCESSIBILITY.name) ?: ControlMode.ACCESSIBILITY.name)
        }.getOrDefault(ControlMode.ACCESSIBILITY)
        set(value) {
            store.edit().putString(KEY_CONTROL_MODE, value.name).apply()
        }

    var accessibilityPerception: AccessibilityPerceptionMode
        get() = runCatching {
            AccessibilityPerceptionMode.valueOf(
                store.getString(KEY_AX_PERCEPTION, AccessibilityPerceptionMode.UI_TREE.name)
                    ?: AccessibilityPerceptionMode.UI_TREE.name
            )
        }.getOrDefault(AccessibilityPerceptionMode.UI_TREE)
        set(value) {
            store.edit().putString(KEY_AX_PERCEPTION, value.name).apply()
        }

    var actionApprovalMode: ActionApprovalMode
        get() {
            val saved = store.getString(KEY_ACTION_APPROVAL_MODE, null)
            if (saved != null) {
                return runCatching { ActionApprovalMode.valueOf(saved) }
                    .getOrDefault(ActionApprovalMode.SENSITIVE_ONLY)
            }
            return ActionApprovalMode.SENSITIVE_ONLY
        }
        set(value) {
            store.edit()
                .putString(KEY_ACTION_APPROVAL_MODE, value.name)
                .putBoolean(KEY_ACTION_APPROVAL, value != ActionApprovalMode.OFF)
                .apply()
        }

    var actionApprovalEnabled: Boolean
        get() = actionApprovalMode != ActionApprovalMode.OFF
        set(value) {
            actionApprovalMode = if (value) ActionApprovalMode.SENSITIVE_ONLY else ActionApprovalMode.OFF
        }

    var captionOverlayEnabled: Boolean
        get() = store.getBoolean(KEY_CAPTION_OVERLAY, true)
        set(value) {
            store.edit().putBoolean(KEY_CAPTION_OVERLAY, value).apply()
        }

    var geminiPerformanceMode: GeminiPerformanceMode
        get() = runCatching {
            GeminiPerformanceMode.valueOf(
                store.getString(KEY_GEMINI_PERF, GeminiPerformanceMode.AUTO.name)
                    ?: GeminiPerformanceMode.AUTO.name
            )
        }.getOrDefault(GeminiPerformanceMode.AUTO)
        set(value) {
            store.edit().putString(KEY_GEMINI_PERF, value.name).apply()
        }

    var learningMemoryEnabled: Boolean
        get() = store.getBoolean(KEY_LEARNING_MEMORY, true)
        set(value) {
            store.edit().putBoolean(KEY_LEARNING_MEMORY, value).apply()
        }

    var customPrompt: String
        get() = store.getString(KEY_CUSTOM_PROMPT, "").orEmpty()
        set(value) {
            store.edit().putString(KEY_CUSTOM_PROMPT, value.trim().take(1_500)).apply()
        }

    /** BCP-47 tag (e.g. "en-IN", "hi-IN", "ur-PK") or "" for system default. Anti-drift enforced in STT. */
    var speechLanguageTag: String
        get() = store.getString(KEY_SPEECH_LANG, "").orEmpty()
        set(value) {
            store.edit().putString(KEY_SPEECH_LANG, value.trim()).apply()
        }

    var preferOfflineSpeech: Boolean
        get() = store.getBoolean(KEY_OFFLINE_SPEECH, false)
        set(value) {
            store.edit().putBoolean(KEY_OFFLINE_SPEECH, value).apply()
        }

    companion object {
        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_CONTROL_MODE = "control_mode"
        private const val KEY_AX_PERCEPTION = "ax_perception_mode"
        private const val KEY_ACTION_APPROVAL = "action_approval_enabled"
        private const val KEY_ACTION_APPROVAL_MODE = "action_approval_mode"
        private const val KEY_CAPTION_OVERLAY = "caption_overlay_enabled"
        private const val KEY_GEMINI_PERF = "gemini_performance_mode"
        private const val KEY_LEARNING_MEMORY = "learning_memory_enabled"
        private const val KEY_CUSTOM_PROMPT = "custom_ai_prompt"
        private const val KEY_SPEECH_LANG = "speech_language_tag"
        private const val KEY_OFFLINE_SPEECH = "prefer_offline_speech"
    }
}
