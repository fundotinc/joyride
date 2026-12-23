package inc.`fun`.joyride.skydive

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import inc.`fun`.joyride.AccessibilityPerceptionMode
import inc.`fun`.joyride.ActionApprovalMode
import inc.`fun`.joyride.AdbApprovalGate
import inc.`fun`.joyride.AdbStore
import inc.`fun`.joyride.AiProvider
import inc.`fun`.joyride.ControlMode
import inc.`fun`.joyride.GeminiPerformanceMode
import inc.`fun`.joyride.GeminiStore
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.ProviderPreferences
import inc.`fun`.joyride.R
import inc.`fun`.joyride.ShizukuAdbBridge
import inc.`fun`.joyride.StartWidget
import inc.`fun`.joyride.TrustedActionsLogic
import inc.`fun`.joyride.TrustedActionsStore
import inc.`fun`.joyride.VoicePassphraseHasher
import inc.`fun`.joyride.VoicePassphraseStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class SkydiveForeground : android.app.Service() {
    companion object {
        private const val GEMINI_HANDSHAKE_MS = 45_000L
        private const val APPROVAL_NOTIFICATION_ID = 2
        private const val APPROVAL_CHANNEL_ID = "adb_approval"
        private const val ACTION_ADB_APPROVE = "adb_approve"
        private const val ACTION_ADB_ALWAYS_ALLOW = "adb_always_allow"
        private const val ACTION_ADB_DENY = "adb_deny"
        private val current = MutableStateFlow<SkydiveForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
    }
    private val main = Handler(Looper.getMainLooper())
    private val timing by lazy { JSONObject(assets.open("skydive/timing.json").bufferedReader()
        .use { it.readText() }) }
    private val transport get() = timing.getJSONObject("transport")
    val handshake get() = transport.getInt("skydiveHandshakeMs")
    private val deadline = Runnable { end("Connection timed out") }
    private val start = SystemClock.elapsedRealtime()
    private var backend: ControlBackend? = null
    private lateinit var screen: Rect
    private var controls: SkydiveOverlays? = null
    private var peer: SkydivePeer? = null
    private var gemini: GeminiLiveSession? = null
    private var microphone: SessionMicrophone? = null
    private val approvalGate = AdbApprovalGate()
    private val approvalOverlay by lazy { AdbApprovalOverlay(this) }
    private val captionOverlay by lazy { CaptionOverlay(this) }
    private val providerPrefs by lazy { ProviderPreferences(this) }
    private val trustedStore by lazy { TrustedActionsStore(this) }
    private val memoryStore by lazy { ActionMemoryStore(this) }
    private val passphraseStore by lazy { VoicePassphraseStore(this) }
    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceRetryRunnable: Runnable? = null
    private var voiceAttempts = 0
    private var voicePausedGeminiMic = false
    private var pendingShellCallback: ((String) -> Unit)? = null
    private var pendingActionCallback: ((Boolean) -> Unit)? = null
    private var pendingTrustKey: String? = null
    private var approvalTimeoutRunnable: Runnable? = null
    internal val muted: Boolean?
        get() = gemini?.muted ?: microphone?.muted
    internal val usesAccessibility get() = backend?.mode == ControlMode.ACCESSIBILITY
    private var target: ControlBackend.TargetInfo? = null
    private var serial = 0L
    private var w = 0
    private var h = 0
    private var count = 0
    // Use the encoder clock. Main-thread delivery can batch several callbacks.
    private var secondStart = 0L
    private var inSecond = 0
    private var peak = 0
    @Volatile var generation = -1L
        private set
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = end("Screen locked")
    }
    override fun onBind(intent: Intent?) = null

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "session").setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active))
            .setContentText(text.take(120))
            .setContentIntent(stop).setOngoing(true).setOnlyAlertOnce(true).build()
    }

    private fun updateNotification(text: String) {
        if (active !== this) return
        getSystemService(NotificationManager::class.java)?.notify(1, notification(text))
    }

    internal val geminiPerformanceMode: GeminiPerformanceMode
        get() = providerPrefs.geminiPerformanceMode

    internal fun onUiEventChanged() {
        if (active === this) gemini?.onUiEventChanged()
    }
    internal val accessibilityPerception: AccessibilityPerceptionMode
        get() = providerPrefs.accessibilityPerception

    internal val actionApprovalMode: ActionApprovalMode
        get() = providerPrefs.actionApprovalMode

    internal val actionApprovalEnabled: Boolean
        get() = providerPrefs.actionApprovalEnabled

    internal fun showCaptionTranscript(chunk: String) {
        if (active === this && providerPrefs.captionOverlayEnabled) {
            captionOverlay.appendTranscript(chunk)
        }
    }

    internal fun showCaptionStatus(label: String, text: String, accentColor: Int = 0xff7bd99a.toInt()) {
        if (active === this && providerPrefs.captionOverlayEnabled) {
            captionOverlay.showStatus(label, text, accentColor)
        }
    }

    internal val customPrompt: String
        get() = providerPrefs.customPrompt

    internal val speechLanguageTag: String
        get() = ""

    internal val learningMemoryEnabled: Boolean
        get() = providerPrefs.learningMemoryEnabled

    internal fun learnedDictionary(): String =
        if (providerPrefs.learningMemoryEnabled) memoryStore.promptDictionary() else ""

    internal fun recordLearnedAction(
        appPackage: String,
        tool: String,
        label: String,
        x: Int = -1,
        y: Int = -1,
        durationMs: Long = 0L,
        sensitiveNode: Boolean = false,
    ) {
        if (!providerPrefs.learningMemoryEnabled) return
        memoryStore.record(appPackage, tool, label, x, y, durationMs, sensitiveNode)
    }

    internal fun resolveTimingProfile(isAdbMode: Boolean): GeminiTimingProfile {
        val ramMb = runCatching {
            val am = getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            info.totalMem / (1024L * 1024L)
        }.getOrDefault(4_096L)
        val hasAec = runCatching { android.media.audiofx.AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        return GeminiTimingProfile.forMode(
            mode = providerPrefs.geminiPerformanceMode,
            perceptionMode = providerPrefs.accessibilityPerception,
            isAdbMode = isAdbMode,
            hasHardwareAec = hasAec,
            totalRamMb = ramMb,
        )
    }

    internal fun requestActionApproval(
        summary: String,
        trustKey: String? = null,
        done: (Boolean) -> Unit,
    ) {
        if (active !== this) return done(false)
        if (!providerPrefs.actionApprovalEnabled) return done(true)
        if (trustKey != null && trustedStore.isTrusted(trustKey)) return done(true)
        val canOverlay = android.provider.Settings.canDrawOverlays(this) || SkydiveWindows.instance != null
        val manager = getSystemService(NotificationManager::class.java)!!
        val canNotify = manager.areNotificationsEnabled()
        if (!canOverlay && !canNotify) {
            showCaptionStatus("APPROVAL", "Enable Overlay or Notifications to approve actions", 0xfff6c65b.toInt())
            return done(false)
        }
        val req = when (val res = approvalGate.request(summary, SystemClock.elapsedRealtime())) {
            is AdbApprovalGate.RequestResult.Rejected -> return done(false)
            is AdbApprovalGate.RequestResult.Pending -> res.request
        }
        pendingActionCallback = done
        pendingShellCallback = null
        pendingTrustKey = trustKey
        voiceAttempts = 0
        presentApprovalPrompt(
            req = req,
            heading = "Approve action?",
            subtitlePrefix = "Joyride Plus asks before sensitive actions.",
            channelTitle = "Action Approval",
            canOverlay = canOverlay,
            canNotify = canNotify,
            allowAlwaysKey = trustKey,
        )
    }

    internal fun requestShellApproval(command: String, done: (String) -> Unit) {
        if (active !== this) return done("FAILED: Session ended")
        val activeBackend = backend ?: return done("FAILED: Backend unavailable")
        if (activeBackend.mode != ControlMode.ADB) {
            return done("FAILED: Background ADB shell requires Connect with ADB (Shizuku) mode.")
        }
        val trustKey = TrustedActionsLogic.buildKey("run_shell", "", "", command)
        if (trustedStore.isTrusted(trustKey)) {
            updateNotification("Running trusted ADB command…")
            activeBackend.execApprovedShell(command) { result ->
                val prefix = if (result.startsWith("EXIT=0")) "OK: $result" else "FAILED: $result"
                done(prefix)
            }
            return
        }
        val canOverlay = android.provider.Settings.canDrawOverlays(this) || SkydiveWindows.instance != null
        val manager = getSystemService(NotificationManager::class.java)!!
        val canNotify = manager.areNotificationsEnabled()
        if (!canOverlay && !canNotify) {
            return done("FAILED: Enable Display over other apps or Notifications for Joyride Plus to approve ADB commands.")
        }
        val req = when (val res = approvalGate.request(command, SystemClock.elapsedRealtime())) {
            is AdbApprovalGate.RequestResult.Rejected -> return done("FAILED: ${res.reason}")
            is AdbApprovalGate.RequestResult.Pending -> res.request
        }
        pendingShellCallback = done
        pendingActionCallback = null
        pendingTrustKey = trustKey
        voiceAttempts = 0
        val shown = presentApprovalPrompt(
            req = req,
            heading = "Approve ADB command?",
            subtitlePrefix = "Runs via Shizuku only after verification.",
            channelTitle = "ADB Command Approval",
            canOverlay = canOverlay,
            canNotify = canNotify,
            allowAlwaysKey = trustKey,
        )
        if (!shown) done("FAILED: Could not display ADB approval popup or notification.")
    }

    private fun presentApprovalPrompt(
        req: AdbApprovalGate.Request,
        heading: String,
        subtitlePrefix: String,
        channelTitle: String,
        canOverlay: Boolean,
        canNotify: Boolean,
        allowAlwaysKey: String? = null,
    ): Boolean {
        val manager = getSystemService(NotificationManager::class.java)!!
        val timeoutSec = AdbApprovalGate.DEFAULT_TIMEOUT_MS / 1000L
        val voiceEnabled = passphraseStore.configured &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            SpeechRecognizer.isRecognitionAvailable(this)

        val voiceHint = when {
            voiceEnabled -> "Say your passphrase to allow"
            passphraseStore.configured -> "Voice unavailable on this device · Tap to allow"
            else -> "Tip: Set a Voice Pass on Home screen"
        }

        val overlayShown = if (canOverlay) {
            approvalOverlay.show(
                command = req.command,
                timeoutSeconds = timeoutSec,
                heading = heading,
                subtitlePrefix = subtitlePrefix,
                voiceHint = voiceHint,
                onRetryVoice = if (voiceEnabled) ({ startVoiceApprovalListener(req.id, req.token) }) else null,
                onAlwaysAllow = if (allowAlwaysKey != null) ({ handleApprovalDecision(approved = true, req.id, req.token, remember = true) }) else null,
                onApprove = { handleApprovalDecision(approved = true, req.id, req.token, remember = false) },
                onDeny = { handleApprovalDecision(approved = false, req.id, req.token, remember = false) },
            )
        } else false

        if (voiceEnabled) {
            // Pause Gemini Live's AudioRecord so SpeechRecognizer gets exclusive mic access
            // and the spoken passphrase stays strictly local on-device.
            if (gemini != null) {
                gemini?.pauseMicForApproval(true)
                voicePausedGeminiMic = true
            }
            main.postDelayed({
                if (approvalGate.currentPending()?.id == req.id) {
                    startVoiceApprovalListener(req.id, req.token)
                }
            }, 250L)
        }

        if (canNotify) {
            manager.createNotificationChannel(
                NotificationChannel(APPROVAL_CHANNEL_ID, channelTitle, NotificationManager.IMPORTANCE_HIGH)
            )
            val approveIntent = Intent(this, javaClass)
                .setAction(ACTION_ADB_APPROVE)
                .putExtra("req_id", req.id)
                .putExtra("req_token", req.token)
            val alwaysIntent = Intent(this, javaClass)
                .setAction(ACTION_ADB_ALWAYS_ALLOW)
                .putExtra("req_id", req.id)
                .putExtra("req_token", req.token)
            val denyIntent = Intent(this, javaClass)
                .setAction(ACTION_ADB_DENY)
                .putExtra("req_id", req.id)
                .putExtra("req_token", req.token)
            val approvePi = PendingIntent.getService(
                this, 101, approveIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val denyPi = PendingIntent.getService(
                this, 102, denyIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = Notification.Builder(this, APPROVAL_CHANNEL_ID)
                .setSmallIcon(R.drawable.notification_cursor)
                .setContentTitle(heading)
                .setContentText(req.command)
                .setStyle(Notification.BigTextStyle().bigText(req.command))
                .setOngoing(true)
                .setAutoCancel(false)
                .addAction(Notification.Action.Builder(null, "Allow", approvePi).build())
            if (allowAlwaysKey != null) {
                val alwaysPi = PendingIntent.getService(
                    this, 103, alwaysIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                builder.addAction(Notification.Action.Builder(null, "Always", alwaysPi).build())
            }
            builder.addAction(Notification.Action.Builder(null, "Deny", denyPi).build())
            manager.notify(APPROVAL_NOTIFICATION_ID, builder.build())
        } else if (!overlayShown) {
            approvalGate.cancelAll()
            pendingShellCallback = null
            pendingActionCallback = null
            pendingTrustKey = null
            return false
        }

        val expiry = Runnable {
            if (approvalGate.expireIfNeeded(SystemClock.elapsedRealtime()) != null) {
                clearApprovalPrompt()
                val shellCb = pendingShellCallback
                val actionCb = pendingActionCallback
                pendingShellCallback = null
                pendingActionCallback = null
                pendingTrustKey = null
                updateNotification("Approval timed out (denied)")
                shellCb?.invoke("DENIED: Approval timed out after ${timeoutSec} seconds.")
                actionCb?.invoke(false)
            }
        }
        approvalTimeoutRunnable = expiry
        main.postDelayed(expiry, AdbApprovalGate.DEFAULT_TIMEOUT_MS)
        return true
    }

    private fun startVoiceApprovalListener(reqId: String, reqToken: String) {
        if (active !== this || approvalGate.currentPending()?.id != reqId) return
        stopVoiceApprovalListener()
        approvalOverlay.setVoiceState("Listening… Say your passphrase", AdbApprovalOverlay.VoiceTone.LISTENING, showRetry = false)
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (approvalGate.currentPending()?.id == reqId) {
                        approvalOverlay.setVoiceState("Listening… Say your passphrase", AdbApprovalOverlay.VoiceTone.LISTENING, showRetry = false)
                    }
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (approvalGate.currentPending()?.id == reqId) {
                        approvalOverlay.setVoiceState("Checking passphrase…", AdbApprovalOverlay.VoiceTone.LISTENING, showRetry = false)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {
                    if (active !== this@SkydiveForeground || approvalGate.currentPending()?.id != reqId) return
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        approvalOverlay.setVoiceState("Heard: \"$partial\"", AdbApprovalOverlay.VoiceTone.LISTENING, showRetry = false)
                    }
                }
                override fun onError(error: Int) {
                    if (active !== this@SkydiveForeground || approvalGate.currentPending()?.id != reqId) return
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that · Tap Listen"
                        else -> "Voice paused (code $error) · Tap Listen"
                    }
                    approvalOverlay.setVoiceState(msg, AdbApprovalOverlay.VoiceTone.WARNING, showRetry = true)
                }
                override fun onResults(results: Bundle?) {
                    if (active !== this@SkydiveForeground || approvalGate.currentPending()?.id != reqId) return
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (passphraseStore.verifyCandidate(matches)) {
                        approvalOverlay.setVoiceState("Passphrase verified ✓", AdbApprovalOverlay.VoiceTone.VERIFIED, showRetry = false)
                        main.postDelayed({
                            handleApprovalDecision(approved = true, reqId, reqToken)
                        }, 250L)
                        return
                    }
                    if (matches.any { VoicePassphraseHasher.isDenyCommand(it) }) {
                        handleApprovalDecision(approved = false, reqId, reqToken)
                        return
                    }
                    voiceAttempts++
                    val remaining = VoicePassphraseHasher.MAX_ATTEMPTS - voiceAttempts
                    if (remaining <= 0) {
                        handleApprovalDecision(approved = false, reqId, reqToken)
                        updateNotification("ADB command denied (passphrase mismatch)")
                    } else {
                        approvalOverlay.setVoiceState(
                            "Passphrase didn't match ($remaining left)",
                            AdbApprovalOverlay.VoiceTone.WARNING,
                            showRetry = true,
                        )
                        val retry = Runnable { startVoiceApprovalListener(reqId, reqToken) }
                        voiceRetryRunnable = retry
                        main.postDelayed(retry, 650L)
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            recognizer.startListening(intent)
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Voice approval listener failed: ${e.javaClass.simpleName}")
            approvalOverlay.setVoiceState("Voice unavailable · Tap Approve/Deny", AdbApprovalOverlay.VoiceTone.WARNING, showRetry = false)
        }
    }

    private fun stopVoiceApprovalListener() {
        voiceRetryRunnable?.let(main::removeCallbacks)
        voiceRetryRunnable = null
        val rec = speechRecognizer
        speechRecognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    private fun clearApprovalPrompt() {
        approvalTimeoutRunnable?.let(main::removeCallbacks)
        approvalTimeoutRunnable = null
        stopVoiceApprovalListener()
        if (voicePausedGeminiMic) {
            voicePausedGeminiMic = false
            gemini?.pauseMicForApproval(false)
        }
        approvalOverlay.dismiss()
        getSystemService(NotificationManager::class.java)?.cancel(APPROVAL_NOTIFICATION_ID)
    }

    private fun handleApprovalAction(intent: Intent) {
        val approved = intent.action == ACTION_ADB_APPROVE || intent.action == ACTION_ADB_ALWAYS_ALLOW
        val remember = intent.action == ACTION_ADB_ALWAYS_ALLOW
        handleApprovalDecision(approved, intent.getStringExtra("req_id"), intent.getStringExtra("req_token"), remember)
    }

    private fun handleApprovalDecision(approved: Boolean, id: String?, token: String?, remember: Boolean = false) {
        if (!approved) {
            if (approvalGate.deny(id, token) != null) {
                clearApprovalPrompt()
                val shellCb = pendingShellCallback
                val actionCb = pendingActionCallback
                pendingShellCallback = null
                pendingActionCallback = null
                pendingTrustKey = null
                updateNotification("Denied by user")
                shellCb?.invoke("DENIED: User rejected the ADB command.")
                actionCb?.invoke(false)
            }
            return
        }
        val approvedCommand = approvalGate.approve(id, token, SystemClock.elapsedRealtime()) ?: return
        val trustKey = pendingTrustKey
        pendingTrustKey = null
        if (remember && trustKey != null) {
            trustedStore.allowAlways(trustKey)
        }
        clearApprovalPrompt()
        val actionCb = pendingActionCallback
        val shellCb = pendingShellCallback
        pendingActionCallback = null
        pendingShellCallback = null
        if (actionCb != null) {
            updateNotification(if (remember) "Always allowed: ${approvedCommand.take(50)}" else "Allowed: ${approvedCommand.take(60)}")
            actionCb.invoke(true)
            return
        }
        val activeBackend = backend
        if (active !== this || activeBackend == null) {
            shellCb?.invoke("FAILED: Session ended before command ran.")
            return
        }
        updateNotification(if (remember) "Running (always allowed)…" else "Running allowed ADB command…")
        activeBackend.execApprovedShell(approvedCommand) { result ->
            val prefix = if (result.startsWith("EXIT=0")) "OK: $result" else "FAILED: $result"
            shellCb?.invoke(prefix)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { end(); stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_ADB_APPROVE ||
            intent?.action == ACTION_ADB_ALWAYS_ALLOW ||
            intent?.action == ACTION_ADB_DENY
        ) {
            if (active === this) handleApprovalAction(intent)
            return START_NOT_STICKY
        }
        if (active != null) return START_NOT_STICKY
        val projection = intent?.getParcelableExtra("projection", Intent::class.java)
        val task = intent?.getStringExtra("task") ?: ""
        val provider = runCatching {
            AiProvider.valueOf(intent?.getStringExtra("provider") ?: AiProvider.CHATGPT.name)
        }.getOrDefault(AiProvider.CHATGPT)
        val controlMode = runCatching {
            ControlMode.valueOf(intent?.getStringExtra("control_mode") ?: ControlMode.ACCESSIBILITY.name)
        }.getOrDefault(ControlMode.ACCESSIBILITY)

        // ChatGPT Skydive and Gemini+ADB require MediaProjection; Gemini+Accessibility uses takeScreenshot()
        // unless the user supplies a MediaProjection fallback intent.
        val needsProjection = provider == AiProvider.CHATGPT || controlMode == ControlMode.ADB || projection != null
        if (needsProjection && projection == null) {
            val reason = getString(R.string.screen_capture_cancelled)
            MainActivity.update(reason)
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        val announcementMs = timing.getJSONObject("overlay").getLong("announcementMs")
        val holdLimitMs = timing.getJSONObject("input").getLong("skydiveHoldMs")
        val selectedBackend: ControlBackend = when (controlMode) {
            ControlMode.ACCESSIBILITY -> {
                val access = SkydiveWindows.instance ?: run {
                    val reason = getString(R.string.controls_timeout)
                    MainActivity.update(reason)
                    Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                access.dismissEndAlert()
                AccessibilityControlBackend(access, announcementMs, holdLimitMs)
            }
            ControlMode.ADB -> {
                val approved = AdbStore(this).userApproved
                if (!approved || !ShizukuAdbBridge.hasPermission()) {
                    val reason = getString(R.string.adb_permission_missing)
                    MainActivity.update(reason)
                    Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                val perf = resolveTimingProfile(isAdbMode = true)
                AdbControlBackend(
                    context = this,
                    userApproved = approved,
                    announcementMs = announcementMs,
                    clickGlideMs = perf.adbClickGlideMs,
                    dragGlideMs = perf.adbDragGlideMs,
                    onStatus = ::updateNotification,
                )
            }
        }
        val geminiConfig = if (provider == AiProvider.GEMINI) {
            GeminiStore(this).load() ?: run {
                selectedBackend.close()
                val reason = getString(R.string.gemini_missing_config)
                MainActivity.update(reason)
                Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                stopSelf()
                return START_NOT_STICKY
            }
        } else null

        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("session", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        val liveVoice = provider == AiProvider.GEMINI || (provider == AiProvider.CHATGPT && task.isEmpty())
        val fgType = (if (needsProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0) or
            (if (liveVoice) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        try {
            startForeground(1, notification("Tap to stop sharing and control"), fgType)
        } catch (e: RuntimeException) {
            Log.w("Joyride", "startForeground failed: ${e.javaClass.simpleName}")
            selectedBackend.close()
            val reason = "Could not start background voice service. Allow Microphone & Notifications and try again."
            MainActivity.update(reason)
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        microphone = if (provider == AiProvider.CHATGPT && task.isEmpty()) SessionMicrophone(
            record = { enabled, applied -> peer?.setRecording(enabled, applied) },
            status = { if (active === this) MainActivity.update(getString(it)) }
        ) else null
        backend = selectedBackend
        controls = selectedBackend.overlays
        current.value = this
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        try {
            screen = selectedBackend.screenBounds()
            MainActivity.update(getString(R.string.connecting))
            StartWidget.refresh(this)
            if (!selectedBackend.goHome()) {
                Log.w("Joyride", "goHome() returned false on session start; retrying once")
                main.postDelayed({ if (active === this) selectedBackend.goHome() }, 200L)
            }
            if (provider == AiProvider.GEMINI && geminiConfig != null) {
                gemini = GeminiLiveSession(this, geminiConfig, selectedBackend, projection, ::updateNotification).also {
                    it.start()
                }
                main.postDelayed(deadline, GEMINI_HANDSHAKE_MS)
            } else {
                peer = SkydivePeer(this, task, projection!!, captureSize()).also { it.start() }
                main.postDelayed(deadline, handshake.toLong())
            }
            main.postDelayed({ end(getString(R.string.pill_timeout), timedOut = true) },
                transport.getLong("skydiveCallMs"))
        } catch (_: Exception) { end("Could not start screen sharing. Check app control and try again.") }
        return START_NOT_STICKY
    }

    fun connected(voice: Boolean) {
        if (active !== this) return
        main.removeCallbacks(deadline)
        backend?.connected(voice)
        if (gemini != null) MainActivity.update(getString(R.string.listening))
        else if (voice) microphone?.connect()
        else MainActivity.update(getString(R.string.working))
        observe()
        Log.i("Joyride", "Connected in ${SystemClock.elapsedRealtime()-start} ms")
    }

    internal fun setMicrophoneMuted(value: Boolean) {
        if (active !== this) return
        gemini?.setMuted(value) ?: microphone?.mute(value)
    }

    private fun captureSize() = SkydiveVideo.captureSize(screen.width(), screen.height())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::screen.isInitialized) observe()
    }

    fun observe() {
        if (active !== this) return
        val activeBackend = backend ?: return
        val bounds = activeBackend.screenBounds()
        val resized = bounds != screen
        val next = activeBackend.currentTarget()
        if (!resized && target == next) return
        if (resized) {
            // The gesture mapper shares this Rect. Invalidate old coordinates even
            // when the same app and focused view survive rotation.
            screen.set(bounds)
            w = 0
            h = 0
            peer?.resize(captureSize())
        }
        activeBackend.targetChanged(next != null)
        target = next
        interruptInput()
    }

    fun interruptInput() {
        generation = if (target == null) -1L else ++serial
        backend?.cancelGesture()
        peer?.interrupt()
    }

    fun frame(epoch: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || epoch != generation || epoch < 0) return false
        // The encoder can still have a picture from the previous orientation queued.
        if ((width > height) != (screen.width() > screen.height())) return false
        if (w != 0 && (w != width || h != height)) {
            end("Video resolution changed")
            return false
        }
        w = width
        h = height
        if (stamp - secondStart >= 1000) {
            secondStart = stamp
            inSecond = 0
        }
        peak = maxOf(peak, ++inSecond)
        if (++count == 1) Log.i("Joyride", "First picture ${w}x$h in ${SystemClock.elapsedRealtime()-start} ms")
        return true
    }

    fun dispatch(method: String, p: JSONObject, done: (Boolean) -> Unit) {
        if (active !== this) return done(false)
        val activeBackend = backend ?: return done(false)
        if (method == "drag" && p.optString("phase") == "cancel") {
            activeBackend.cancelGesture(p.optLong("gesture_id", -1))
            return done(true)
        }
        observe()
        val window = target ?: return done(false)
        if (p.optLong("input_window", -1) != generation || w == 0) return done(false)
        activeBackend.dispatch(method, p, w, h, window, done)
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        current.value = null
        val activeBackend = backend
        backend = null
        generation = -1
        main.removeCallbacksAndMessages(null)
        approvalGate.cancelAll()
        clearApprovalPrompt()
        captionOverlay.close()
        pendingShellCallback?.invoke("DENIED: Session ended.")
        pendingShellCallback = null
        pendingActionCallback?.invoke(false)
        pendingActionCallback = null
        activeBackend?.cancelGesture()
        runCatching { unregisterReceiver(locked) }
        gemini?.close()
        gemini = null
        peer?.close()
        peer = null
        val pillShown = try {
            timedOut && reason != null && controls?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not show timeout message", e)
            false
        }
        if (!pillShown) controls?.close()
        controls = null
        activeBackend?.close()
        StartWidget.refresh(this)
        if (reason == null && count > 0) StartWidget.sessionCompleted(this)
        if (accessDenied) {
            MainActivity.skydiveDenied()
            runCatching {
                val ax = SkydiveWindows.instance
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val launcher = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
                if (ax != null && launcher != null && ax.target()?.app == launcher) {
                    ax.startActivity(Intent(ax, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure { Log.w("Joyride", "Could not return to Joyride") }
        } else MainActivity.update(reason.orEmpty())
        val message = reason ?: "Session ended"
        if (reason != null && !pillShown && !accessDenied) Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        Log.i("Joyride", "$message · $count usable frames · peak $peak in one second")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { end(); super.onDestroy() }
}
