package inc.`fun`.joyride

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import inc.`fun`.joyride.art.M3
import inc.`fun`.joyride.art.PermissionItem
import inc.`fun`.joyride.art.dp

/** Pixel / Material 3–styled dialog builders for Gemini API setup, Shizuku ADB control, and task prompts. */
internal object ProviderDialogs {
    private fun container(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = context.dp(20)
        setPadding(p, context.dp(12), p, context.dp(6))
    }

    private fun wrapped(context: Context, body: LinearLayout): ScrollView = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(body, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun label(context: Context, text: String, color: Int = M3.ON_SURFACE_VARIANT, size: Float = 13f) =
        TextView(context).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setLineSpacing(context.dp(2).toFloat(), 1f)
            setPadding(0, context.dp(6), 0, context.dp(4))
        }

    private fun styledInput(context: Context, hint: String, password: Boolean = false) = EditText(context).apply {
        this.hint = hint
        textSize = 14.5f
        setTextColor(M3.ON_SURFACE)
        setHintTextColor(M3.ON_SURFACE_VARIANT)
        setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
        background = M3.shape(context, M3.SURFACE_CONTAINER, 16, stroke = M3.OUTLINE)
        if (password) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
    }

    fun showProviderPicker(
        activity: Activity,
        prefs: ProviderPreferences,
        geminiStore: GeminiStore,
        onChanged: () -> Unit,
    ): AlertDialog {
        val options = arrayOf(
            activity.getString(R.string.provider_chatgpt),
            activity.getString(R.string.provider_gemini),
        )
        val current = if (prefs.provider == AiProvider.GEMINI) 1 else 0
        return AlertDialog.Builder(activity)
            .setTitle(R.string.ai_provider)
            .setSingleChoiceItems(options, current) { dialog, which ->
                dialog.dismiss()
                if (which == 0) {
                    prefs.provider = AiProvider.CHATGPT
                    onChanged()
                } else {
                    showGeminiSetup(activity, prefs, geminiStore, onChanged)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showGeminiSetup(
        activity: Activity,
        prefs: ProviderPreferences,
        geminiStore: GeminiStore,
        onChanged: () -> Unit,
    ): AlertDialog {
        val existing = geminiStore.load()
        val body = container(activity)
        val noteCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = M3.shape(activity, M3.SURFACE_CONTAINER, 18, stroke = M3.OUTLINE)
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
            addView(label(activity, activity.getString(R.string.gemini_setup_note)))
        }
        val keyInput = styledInput(
            activity,
            activity.getString(R.string.gemini_key_hint),
            password = true,
        ).apply {
            // Keep the saved API key persistent in the field until the user clears it manually.
            if (existing != null) {
                setText(existing.apiKey)
                setSelection(existing.apiKey.length)
            }
        }
        var keyVisible = false
        val hideHandler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var toggleBtn: TextView
        val autoHideRunnable = Runnable {
            if (keyVisible) {
                keyVisible = false
                keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                keyInput.setSelection(keyInput.text?.length ?: 0)
                toggleBtn.text = activity.getString(R.string.gemini_show_key)
            }
        }
        toggleBtn = M3.dialogButton(activity, activity.getString(R.string.gemini_show_key)) {
            keyVisible = !keyVisible
            hideHandler.removeCallbacks(autoHideRunnable)
            keyInput.inputType = if (keyVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            keyInput.setSelection(keyInput.text?.length ?: 0)
            toggleBtn.text = activity.getString(if (keyVisible) R.string.gemini_hide_key else R.string.gemini_show_key)
            if (keyVisible) {
                // Auto-hide revealed API key after 10 seconds for privacy.
                hideHandler.postDelayed(autoHideRunnable, 10_000L)
            }
        }
        val keyRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(keyInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
            addView(toggleBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        body.addView(noteCard, MATCH_PARENT, WRAP_CONTENT)
        body.addView(
            label(activity, activity.getString(R.string.gemini_key_label), M3.ON_SURFACE, 13.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(2), activity.dp(14), 0, context.dp(6))
            },
        )
        body.addView(keyRow, MATCH_PARENT, WRAP_CONTENT)

        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.gemini_setup_title)
            .setView(wrapped(activity, body))
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (geminiStore.configured) {
            builder.setNeutralButton(R.string.gemini_clear_key) { _, _ ->
                geminiStore.clear()
                Toast.makeText(activity, R.string.gemini_key_cleared, Toast.LENGTH_SHORT).show()
                onChanged()
            }
        }
        val dialog = builder.show()
        dialog.setOnDismissListener { hideHandler.removeCallbacks(autoHideRunnable) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val enteredKey = keyInput.text.toString().ifBlank { existing?.apiKey.orEmpty() }
            if (GeminiConfig.validateApiKey(enteredKey) == null) {
                keyInput.error = activity.getString(R.string.gemini_invalid_key)
                return@setOnClickListener
            }
            if (geminiStore.save(enteredKey)) {
                prefs.provider = AiProvider.GEMINI
                dialog.dismiss()
                onChanged()
            } else {
                Toast.makeText(activity, R.string.gemini_save_failed, Toast.LENGTH_SHORT).show()
            }
        }
        return dialog
    }

    fun showControlPicker(
        activity: Activity,
        prefs: ProviderPreferences,
        adbStore: AdbStore,
        onRequestShizukuPermission: () -> Unit,
        onRequestNotifications: () -> Unit = {},
        onBindAdbRefresher: ((() -> Unit)?) -> Unit = {},
        onChanged: () -> Unit,
    ): AlertDialog {
        val options = arrayOf(
            activity.getString(R.string.control_accessibility),
            activity.getString(R.string.control_adb),
        )
        val current = if (prefs.controlMode == ControlMode.ADB) 1 else 0
        return AlertDialog.Builder(activity)
            .setTitle(R.string.control_method)
            .setSingleChoiceItems(options, current) { dialog, which ->
                dialog.dismiss()
                if (which == 0) {
                    prefs.controlMode = ControlMode.ACCESSIBILITY
                    onChanged()
                } else {
                    showAdbSetup(
                        activity, prefs, adbStore,
                        onRequestShizukuPermission = onRequestShizukuPermission,
                        onRequestNotifications = onRequestNotifications,
                        onBindAdbRefresher = onBindAdbRefresher,
                        onChanged = onChanged,
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showAdbSetup(
        activity: Activity,
        prefs: ProviderPreferences,
        adbStore: AdbStore,
        onRequestShizukuPermission: () -> Unit,
        onRequestNotifications: () -> Unit = {},
        onBindAdbRefresher: ((() -> Unit)?) -> Unit = {},
        onChanged: () -> Unit,
    ): AlertDialog {
        val body = container(activity)
        val noteView = label(activity, activity.getString(R.string.adb_setup_note), M3.ON_SURFACE_VARIANT, 12.5f)

        val statusCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = M3.shape(activity, M3.SURFACE_CONTAINER, 20, stroke = M3.OUTLINE)
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        }
        val statusView = TextView(activity).apply {
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(M3.ON_SURFACE)
        }
        val diagView = TextView(activity).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(M3.ON_SURFACE_VARIANT)
            setPadding(0, activity.dp(4), 0, 0)
        }
        statusCard.addView(statusView, MATCH_PARENT, WRAP_CONTENT)
        statusCard.addView(diagView, MATCH_PARENT, WRAP_CONTENT)

        val permissionsList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, activity.dp(10), 0, activity.dp(4))
        }

        val approveBox = CheckBox(activity).apply {
            text = activity.getString(R.string.adb_approve_checkbox)
            textSize = 13f
            setTextColor(M3.ON_SURFACE)
            setPadding(activity.dp(6), activity.dp(8), activity.dp(4), activity.dp(8))
            isChecked = adbStore.userApproved
        }

        val primaryActions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, activity.dp(8), 0, activity.dp(4))
        }
        val openBtn = M3.dialogButton(
            activity,
            activity.getString(R.string.shizuku_open_app),
            fill = M3.SURFACE_CONTAINER_HIGHEST,
            textColor = M3.ON_SURFACE,
        )
        val checkBtn = M3.dialogButton(
            activity,
            activity.getString(R.string.adb_check_button),
            fill = M3.SURFACE_CONTAINER_HIGHEST,
            textColor = M3.ON_SURFACE,
        )
        val testBtn = M3.dialogButton(
            activity,
            activity.getString(R.string.adb_test_button),
            fill = M3.PRIMARY_CONTAINER,
            textColor = M3.ON_PRIMARY_CONTAINER,
            stroke = 0x33a8c7fa,
        )
        primaryActions.addView(openBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.2f).apply { marginEnd = activity.dp(6) })
        primaryActions.addView(checkBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 0.9f).apply { marginEnd = activity.dp(6) })
        primaryActions.addView(testBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.05f))

        fun refreshStatus() {
            val status = ShizukuAdbBridge.status(activity, approveBox.isChecked)
            val shizukuGranted = ShizukuAdbBridge.hasPermission()
            val shizukuRunning = ShizukuAdbBridge.isRunning()
            val overlayGranted = Settings.canDrawOverlays(activity)
            val notifGranted = Build.VERSION.SDK_INT < 33 ||
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

            statusView.text = formatShizukuStatus(activity, status)
            statusView.setTextColor(if (status == ShizukuStatus.READY) M3.SUCCESS else M3.ON_SURFACE)
            statusCard.background = M3.shape(
                activity,
                if (status == ShizukuStatus.READY) M3.SUCCESS_CONTAINER else M3.SURFACE_CONTAINER,
                20,
                stroke = if (status == ShizukuStatus.READY) 0x407bd99a else M3.OUTLINE,
            )
            val overlayState = if (overlayGranted) "granted" else "off"
            diagView.text = ShizukuAdbBridge.diagnostics(activity, approveBox.isChecked) +
                " · overlay=$overlayState · notif=${if (notifGranted) "on" else "off"}"

            permissionsList.removeAllViews()
            val items = mutableListOf<PermissionItem>()
            items += PermissionItem(
                id = "shizuku",
                label = activity.getString(R.string.perm_shizuku),
                badge = when {
                    shizukuGranted -> activity.getString(R.string.perm_state_granted)
                    shizukuRunning -> activity.getString(R.string.perm_state_allow)
                    else -> activity.getString(R.string.perm_state_open)
                },
                description = activity.getString(R.string.perm_shizuku_desc),
                granted = shizukuGranted,
            ) {
                if (ShizukuAdbBridge.isRunning() && !ShizukuAdbBridge.isPreV11()) {
                    onRequestShizukuPermission()
                } else {
                    ShizukuAdbBridge.openShizukuApp(activity)
                }
                refreshStatus()
            }
            items.forEachIndexed { idx, item ->
                permissionsList.addView(
                    M3.permissionButton(activity, item),
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = activity.dp(8)
                    },
                )
            }
        }

        body.addView(noteView, MATCH_PARENT, WRAP_CONTENT)
        body.addView(statusCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(8) })
        body.addView(permissionsList, MATCH_PARENT, WRAP_CONTENT)
        body.addView(primaryActions, MATCH_PARENT, WRAP_CONTENT)
        body.addView(approveBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(4) })
        refreshStatus()

        testBtn.setOnClickListener {
            statusView.text = activity.getString(R.string.adb_testing)
            statusView.setTextColor(M3.PRIMARY)
            ShizukuAdbBridge.selfTest(activity) { result ->
                statusView.text = result
                val ok = result.startsWith("OK", ignoreCase = true)
                statusView.setTextColor(if (ok) M3.SUCCESS else M3.WARNING)
                diagView.text = ShizukuAdbBridge.diagnostics(activity, approveBox.isChecked) +
                    " · overlay=${if (Settings.canDrawOverlays(activity)) "granted" else "off"}"
            }
        }
        approveBox.setOnCheckedChangeListener { _, _ -> refreshStatus() }
        openBtn.setOnClickListener {
            if (!ShizukuAdbBridge.openShizukuApp(activity)) {
                statusView.text = activity.getString(R.string.shizuku_status_not_installed)
                diagView.text = ShizukuAdbBridge.diagnostics(activity, approveBox.isChecked)
            }
        }
        checkBtn.setOnClickListener { refreshStatus() }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.adb_setup_title)
            .setView(wrapped(activity, body))
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.adb_revoke) { _, _ ->
                adbStore.clear()
                if (prefs.controlMode == ControlMode.ADB) prefs.controlMode = ControlMode.ACCESSIBILITY
                Toast.makeText(activity, R.string.adb_revoked, Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .show()
        dialog.setOnDismissListener { onBindAdbRefresher(null) }
        onBindAdbRefresher(::refreshStatus)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val approved = approveBox.isChecked
            adbStore.userApproved = approved
            if (approved && !ShizukuAdbBridge.hasPermission()) {
                refreshStatus()
                if (ShizukuAdbBridge.isRunning() && !ShizukuAdbBridge.isPreV11()) {
                    onRequestShizukuPermission()
                }
                return@setOnClickListener
            }
            prefs.controlMode = if (approved) ControlMode.ADB else ControlMode.ACCESSIBILITY
            dialog.dismiss()
            onChanged()
        }
        return dialog
    }

    fun openOverlaySettings(activity: Activity) {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", activity.packageName, null))
            )
        }.onFailure {
            Toast.makeText(activity, R.string.adb_overlay_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    fun showVoicePassphraseDialog(
        activity: Activity,
        store: VoicePassphraseStore = VoicePassphraseStore(activity),
        onChanged: () -> Unit = {},
    ): AlertDialog {
        val body = container(activity)
        val noteCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = M3.shape(activity, M3.SURFACE_CONTAINER, 18, stroke = M3.OUTLINE)
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
            addView(label(activity, activity.getString(R.string.voice_passphrase_note)))
        }
        val statusText = label(
            activity,
            activity.getString(if (store.configured) R.string.voice_passphrase_status_on else R.string.voice_passphrase_status_off),
            if (store.configured) M3.SUCCESS else M3.WARNING,
            12.5f,
        ).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(2), activity.dp(10), 0, activity.dp(6))
        }
        val passInput = styledInput(activity, activity.getString(R.string.voice_passphrase_new_hint), password = true)
        val confirmInput = styledInput(activity, activity.getString(R.string.voice_passphrase_confirm_hint), password = true)

        body.addView(noteCard, MATCH_PARENT, WRAP_CONTENT)
        body.addView(statusText, MATCH_PARENT, WRAP_CONTENT)
        body.addView(passInput, MATCH_PARENT, WRAP_CONTENT)
        body.addView(confirmInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(10) })

        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.voice_passphrase_title)
            .setView(wrapped(activity, body))
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (store.configured) {
            builder.setNeutralButton(R.string.voice_passphrase_clear) { _, _ ->
                store.clear()
                Toast.makeText(activity, R.string.voice_passphrase_cleared, Toast.LENGTH_SHORT).show()
                onChanged()
            }
        }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val entered = passInput.text.toString()
            val confirm = confirmInput.text.toString()
            if (!VoicePassphraseHasher.isValid(entered)) {
                passInput.error = activity.getString(R.string.voice_passphrase_invalid)
                return@setOnClickListener
            }
            if (VoicePassphraseHasher.normalize(entered) != VoicePassphraseHasher.normalize(confirm)) {
                confirmInput.error = activity.getString(R.string.voice_passphrase_mismatch)
                return@setOnClickListener
            }
            if (store.set(entered)) {
                Toast.makeText(activity, R.string.voice_passphrase_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onChanged()
            } else {
                Toast.makeText(activity, R.string.voice_passphrase_save_failed, Toast.LENGTH_SHORT).show()
            }
        }
        return dialog
    }

    fun showAppSettingsDialog(
        activity: Activity,
        prefs: ProviderPreferences,
        onSignOut: () -> Unit = {},
        onChanged: () -> Unit = {},
    ): AlertDialog {
        val body = container(activity)
        val memoryStore = inc.`fun`.joyride.skydive.ActionMemoryStore(activity)
        val trustedStore = TrustedActionsStore(activity)

        val perfHeader = label(activity, activity.getString(R.string.setting_perf_label), M3.ON_SURFACE, 13.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(2), activity.dp(2), 0, activity.dp(6))
        }
        var selectedPerf = if (prefs.geminiPerformanceMode == GeminiPerformanceMode.REGULAR) {
            GeminiPerformanceMode.REGULAR
        } else {
            GeminiPerformanceMode.SPEED
        }
        val perfSub = label(activity, "", M3.ON_SURFACE_VARIANT, 11.5f).apply {
            setPadding(activity.dp(2), activity.dp(6), 0, 0)
        }
        val perfRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var speedBtn: TextView
        lateinit var regularBtn: TextView
        lateinit var radioGroup: RadioGroup
        lateinit var approvalGroup: RadioGroup
        lateinit var learningSwitch: Switch

        fun stylePerfButtons() {
            val isSpeed = selectedPerf == GeminiPerformanceMode.SPEED
            speedBtn.setTextColor(if (isSpeed) M3.ON_PRIMARY_CONTAINER else M3.ON_SURFACE_VARIANT)
            speedBtn.background = M3.ripple(
                activity,
                if (isSpeed) M3.PRIMARY_CONTAINER else M3.SURFACE_CONTAINER,
                16,
                stroke = if (isSpeed) M3.PRIMARY_STROKE else M3.OUTLINE,
            )
            regularBtn.setTextColor(if (!isSpeed) M3.ON_PRIMARY_CONTAINER else M3.ON_SURFACE_VARIANT)
            regularBtn.background = M3.ripple(
                activity,
                if (!isSpeed) M3.PRIMARY_CONTAINER else M3.SURFACE_CONTAINER,
                16,
                stroke = if (!isSpeed) M3.PRIMARY_STROKE else M3.OUTLINE,
            )
            perfSub.text = activity.getString(
                if (isSpeed) R.string.setting_perf_speed_sub else R.string.setting_perf_regular_sub
            )
        }

        val axHeader = label(activity, activity.getString(R.string.setting_ax_mode_label), M3.ON_SURFACE, 13.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(2), activity.dp(12), 0, activity.dp(6))
        }
        radioGroup = RadioGroup(activity).apply {
            orientation = RadioGroup.VERTICAL
            background = M3.shape(activity, M3.SURFACE_CONTAINER, 18, stroke = M3.OUTLINE)
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
        }
        val modes = listOf(
            AccessibilityPerceptionMode.UI_TREE to R.string.setting_ax_mode_tree,
            AccessibilityPerceptionMode.AUTO to R.string.setting_ax_mode_auto,
            AccessibilityPerceptionMode.SCREENSHOT to R.string.setting_ax_mode_shot,
        )
        modes.forEachIndexed { idx, (mode, labelRes) ->
            val rb = RadioButton(activity).apply {
                id = idx + 1
                text = activity.getString(labelRes)
                textSize = 13.5f
                setTextColor(M3.ON_SURFACE)
                setPadding(activity.dp(6), activity.dp(8), activity.dp(4), activity.dp(8))
                isChecked = prefs.accessibilityPerception == mode
            }
            radioGroup.addView(rb, MATCH_PARENT, WRAP_CONTENT)
        }

        fun toggleRow(title: String, sub: String, initial: Boolean, onToggle: (Boolean) -> Unit): Pair<LinearLayout, Switch> {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = M3.shape(activity, M3.SURFACE_CONTAINER, 18, stroke = M3.OUTLINE)
                setPadding(activity.dp(14), activity.dp(12), activity.dp(12), activity.dp(12))
            }
            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = title
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(M3.ON_SURFACE)
                }, MATCH_PARENT, WRAP_CONTENT)
                addView(TextView(activity).apply {
                    text = sub
                    textSize = 11.5f
                    setTextColor(M3.ON_SURFACE_VARIANT)
                    setPadding(0, activity.dp(2), 0, 0)
                }, MATCH_PARENT, WRAP_CONTENT)
            }
            val sw = Switch(activity).apply {
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> onToggle(checked) }
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
            row.addView(sw, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            row.setOnClickListener { sw.isChecked = !sw.isChecked }
            return row to sw
        }

        var selectedMode = prefs.accessibilityPerception
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedMode = modes.getOrNull(checkedId - 1)?.first ?: AccessibilityPerceptionMode.UI_TREE
            stylePerfButtons()
        }

        val approvalHeader = label(activity, activity.getString(R.string.setting_action_approval_title), M3.ON_SURFACE, 13.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(2), activity.dp(12), 0, activity.dp(6))
        }
        approvalGroup = RadioGroup(activity).apply {
            orientation = RadioGroup.VERTICAL
            background = M3.shape(activity, M3.SURFACE_CONTAINER, 18, stroke = M3.OUTLINE)
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
        }
        val approvalModes = listOf(
            ActionApprovalMode.SENSITIVE_ONLY to R.string.setting_approval_sensitive,
            ActionApprovalMode.ALWAYS to R.string.setting_approval_always,
            ActionApprovalMode.OFF to R.string.setting_approval_off,
        )
        approvalModes.forEachIndexed { idx, (mode, labelRes) ->
            val rb = RadioButton(activity).apply {
                id = 100 + idx
                text = activity.getString(labelRes)
                textSize = 13.5f
                setTextColor(M3.ON_SURFACE)
                setPadding(activity.dp(6), activity.dp(8), activity.dp(4), activity.dp(8))
                isChecked = prefs.actionApprovalMode == mode
            }
            approvalGroup.addView(rb, MATCH_PARENT, WRAP_CONTENT)
        }
        var selectedApproval = prefs.actionApprovalMode
        approvalGroup.setOnCheckedChangeListener { _, checkedId ->
            selectedApproval = approvalModes.getOrNull(checkedId - 100)?.first ?: ActionApprovalMode.SENSITIVE_ONLY
        }

        var captionOn = prefs.captionOverlayEnabled
        val (captionRow, _) = toggleRow(
            activity.getString(R.string.setting_caption_overlay_title),
            activity.getString(R.string.setting_caption_overlay_sub),
            captionOn,
        ) { captionOn = it }

        var learningOn = prefs.learningMemoryEnabled
        val (learningRow, learnSw) = toggleRow(
            activity.getString(R.string.setting_learning_title),
            activity.getString(R.string.setting_learning_sub, memoryStore.count()),
            learningOn,
        ) { learningOn = it }
        learningSwitch = learnSw

        // Selecting Speed or Regular automatically selects the matching recommended options below.
        fun applyPreset(mode: GeminiPerformanceMode) {
            selectedPerf = mode
            if (mode == GeminiPerformanceMode.SPEED) {
                selectedMode = AccessibilityPerceptionMode.UI_TREE
                radioGroup.check(1)
                selectedApproval = ActionApprovalMode.SENSITIVE_ONLY
                approvalGroup.check(100)
                learningOn = true
                learningSwitch.isChecked = true
            } else {
                selectedMode = AccessibilityPerceptionMode.AUTO
                radioGroup.check(2)
                selectedApproval = ActionApprovalMode.SENSITIVE_ONLY
                approvalGroup.check(100)
                learningOn = true
                learningSwitch.isChecked = true
            }
            stylePerfButtons()
        }

        speedBtn = M3.dialogButton(activity, activity.getString(R.string.setting_perf_speed)) {
            applyPreset(GeminiPerformanceMode.SPEED)
        }
        regularBtn = M3.dialogButton(activity, activity.getString(R.string.setting_perf_regular)) {
            applyPreset(GeminiPerformanceMode.REGULAR)
        }
        stylePerfButtons()
        perfRow.addView(speedBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(6) })
        perfRow.addView(regularBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = activity.dp(6) })

        val promptHeader = label(activity, activity.getString(R.string.setting_custom_prompt_label), M3.ON_SURFACE, 13.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(2), activity.dp(12), 0, activity.dp(6))
        }
        val promptInput = styledInput(activity, activity.getString(R.string.setting_custom_prompt_hint)).apply {
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            setText(prefs.customPrompt)
        }

        val dataRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, activity.dp(12), 0, 0)
        }
        lateinit var clearMemBtn: TextView
        lateinit var clearTrustBtn: TextView
        clearMemBtn = M3.dialogButton(activity, activity.getString(R.string.setting_clear_memory, memoryStore.count())) {
            memoryStore.clear()
            clearMemBtn.text = activity.getString(R.string.setting_clear_memory, 0)
            Toast.makeText(activity, R.string.setting_memory_cleared, Toast.LENGTH_SHORT).show()
        }
        clearTrustBtn = M3.dialogButton(activity, activity.getString(R.string.setting_clear_trusted, trustedStore.count())) {
            trustedStore.clear()
            clearTrustBtn.text = activity.getString(R.string.setting_clear_trusted, 0)
            Toast.makeText(activity, R.string.setting_trusted_cleared, Toast.LENGTH_SHORT).show()
        }
        dataRow.addView(clearMemBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(6) })
        dataRow.addView(clearTrustBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = activity.dp(6) })

        body.addView(perfHeader, MATCH_PARENT, WRAP_CONTENT)
        body.addView(perfRow, MATCH_PARENT, WRAP_CONTENT)
        body.addView(perfSub, MATCH_PARENT, WRAP_CONTENT)
        body.addView(axHeader, MATCH_PARENT, WRAP_CONTENT)
        body.addView(radioGroup, MATCH_PARENT, WRAP_CONTENT)
        body.addView(approvalHeader, MATCH_PARENT, WRAP_CONTENT)
        body.addView(approvalGroup, MATCH_PARENT, WRAP_CONTENT)
        body.addView(captionRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(10) })
        body.addView(learningRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(10) })
        body.addView(promptHeader, MATCH_PARENT, WRAP_CONTENT)
        body.addView(promptInput, MATCH_PARENT, WRAP_CONTENT)
        body.addView(dataRow, MATCH_PARENT, WRAP_CONTENT)

        return AlertDialog.Builder(activity)
            .setTitle(R.string.app_settings_title)
            .setView(wrapped(activity, body))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.geminiPerformanceMode = selectedPerf
                prefs.accessibilityPerception = selectedMode
                prefs.actionApprovalMode = selectedApproval
                prefs.captionOverlayEnabled = captionOn
                prefs.learningMemoryEnabled = learningOn
                prefs.customPrompt = promptInput.text.toString()
                Toast.makeText(activity, R.string.setting_saved, Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.sign_out) { _, _ -> onSignOut() }
            .show()
    }

    fun formatShizukuStatus(context: Context, status: ShizukuStatus): String = when (status) {
        ShizukuStatus.NOT_INSTALLED -> context.getString(R.string.shizuku_status_not_installed)
        ShizukuStatus.NOT_RUNNING -> context.getString(R.string.shizuku_status_not_running)
        ShizukuStatus.PRE_V11 -> context.getString(R.string.shizuku_status_unsupported)
        ShizukuStatus.NEEDS_PERMISSION -> context.getString(R.string.shizuku_status_needs_permission)
        ShizukuStatus.NEEDS_CONFIRMATION -> context.getString(R.string.adb_status_not_approved)
        ShizukuStatus.READY -> context.getString(R.string.shizuku_status_ready)
    }

    fun showGeminiTaskPrompt(
        activity: Activity,
        initialText: String = "",
        onDismissed: () -> Unit = {},
        onSubmit: (String) -> Unit,
    ): AlertDialog {
        val body = container(activity)
        val input = styledInput(activity, activity.getString(R.string.gemini_task_hint)).apply {
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
            if (initialText.isNotEmpty()) {
                setText(initialText)
                setSelection(initialText.length)
            }
        }
        body.addView(input, MATCH_PARENT, WRAP_CONTENT)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.gemini_task_title)
            .setView(wrapped(activity, body))
            .setPositiveButton(R.string.start_action, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener { onDismissed() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val task = input.text.toString().trim()
            if (task.isEmpty() || task.length > GeminiProtocol.MAX_TASK_LENGTH) {
                input.error = activity.getString(R.string.gemini_task_required)
                return@setOnClickListener
            }
            dialog.dismiss()
            onSubmit(task)
        }
        return dialog
    }
}
