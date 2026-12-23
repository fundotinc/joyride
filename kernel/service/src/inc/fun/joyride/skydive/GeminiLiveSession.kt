package inc.`fun`.joyride.skydive

import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import inc.`fun`.joyride.GeminiConfig
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.R
import org.json.JSONObject

/**
 * Gemini Live WebSocket voice + screenshot + tool session (adapted from sagidsaim001-jpg/Saim-2-).
 * Works with both AccessibilityControlBackend (zero MediaProjection prompt) and AdbControlBackend
 * (uses MediaProjection for screenshots and Shizuku for actions).
 */
internal class GeminiLiveSession(
    private val owner: SkydiveForeground,
    private val config: GeminiConfig,
    private val backend: ControlBackend,
    private val permission: Intent?,
    private val onStatus: (String) -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val timing = owner.resolveTimingProfile(isAdbMode = backend.mode == inc.`fun`.joyride.ControlMode.ADB)
    private var gemini: GeminiLive? = null
    private var audio: LiveAudio? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var frameBuffer: LiveScreen.FrameBuffer? = null
    private var imageThread: HandlerThread? = null

    @Volatile private var closed = false
    @Volatile private var capturing = false
    private var connectedAt = 0L
    private enum class PerceptionMode { VISUAL_AND_TREE, TREE_ONLY }

    private var frameAt = 0L
    private var frameLandscape = false
    private var treeAt = 0L
    private var lastTreeSig = 0
    private var treeLandscape = false
    private var latestTreeNodes: List<UiTreeLogic.UiNode> = emptyList()
    private var latestTreeApp: String = ""
    private var perceptionMode = if (
        backend.mode == inc.`fun`.joyride.ControlMode.ACCESSIBILITY &&
        permission == null &&
        owner.accessibilityPerception == inc.`fun`.joyride.AccessibilityPerceptionMode.UI_TREE
    ) PerceptionMode.TREE_ONLY else PerceptionMode.VISUAL_AND_TREE
    private var shotFailures = 0
    private var lastShotProbeAt = 0L
    private var actions = 0
    private var reportedNoTarget = false
    private var lastShotError = 0

    val muted: Boolean get() = audio?.muted ?: false

    fun setMuted(value: Boolean) {
        audio?.muted = value
        MainActivity.update(owner.getString(if (value) R.string.microphone_muted else R.string.listening))
    }

    fun pauseMicForApproval(paused: Boolean) {
        audio?.setPaused(paused)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            sendFrame()
            val cadence = if (perceptionMode == PerceptionMode.TREE_ONLY) timing.frameIntervalTreeMs
                else timing.frameIntervalVisualMs
            main.postDelayed(this, cadence)
        }
    }

    private val eventPushRunnable = Runnable {
        if (!closed && connectedAt != 0L) sendFrame()
    }

    fun onUiEventChanged() {
        if (closed || !timing.eventDrivenUiPush || connectedAt == 0L) return
        if (backend.mode != inc.`fun`.joyride.ControlMode.ACCESSIBILITY) return
        main.removeCallbacks(eventPushRunnable)
        main.postDelayed(eventPushRunnable, timing.eventDebounceMs)
    }

    private val listener = object : GeminiLive.Listener {
        override fun attempting(model: String) {
            main.post { if (!closed) onStatus("Connecting Gemini: $model…") }
        }

        override fun ready() {
            main.post { connected() }
        }

        override fun audio(pcm: ByteArray) {
            audio?.enqueue(pcm)
        }

        override fun transcript(text: String) {
            main.post {
                if (!closed) {
                    onStatus("Joy: $text")
                    owner.showCaptionTranscript(text)
                }
            }
        }

        override fun interrupted() {
            audio?.interrupt()
        }

        override fun toolCall(id: String, name: String, args: JSONObject) {
            main.post {
                if (!closed) runTool(name, args) { gemini?.respond(id, name, it) }
            }
        }

        override fun ended(reason: String?) {
            main.post { if (!closed) owner.end(reason) }
        }
    }

    private val useDirectScreenshot: Boolean
        get() = backend.canTakeScreenshotDirectly &&
            permission == null &&
            owner.accessibilityPerception != inc.`fun`.joyride.AccessibilityPerceptionMode.UI_TREE

    private val useTreeModeByDefault: Boolean
        get() = backend.mode == inc.`fun`.joyride.ControlMode.ACCESSIBILITY &&
            owner.accessibilityPerception == inc.`fun`.joyride.AccessibilityPerceptionMode.UI_TREE

    fun start() {
        try {
            if (!backend.canTakeScreenshotDirectly || (permission != null && !useTreeModeByDefault)) {
                val intent = permission ?: run {
                    owner.end("Screen capture permission is required.")
                    return
                }
                val manager = owner.getSystemService(MediaProjectionManager::class.java)
                    ?: return owner.end("Screen capture unavailable")
                val mp = manager.getMediaProjection(android.app.Activity.RESULT_OK, intent)
                    ?: return owner.end("Screen capture permission denied")
                projection = mp
                mp.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (!closed) owner.end(null)
                    }
                }, main)
                val bounds = backend.screenBounds()
                val (w, h) = SkydiveVideo.captureSize(bounds.width(), bounds.height())
                val thread = HandlerThread("Joy-gemini-screen").apply { start() }
                imageThread = thread
                val imgHandler = Handler(thread.looper)
                val imgReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
                reader = imgReader
                frameBuffer = LiveScreen.FrameBuffer(imgReader, imgHandler)
                display = mp.createVirtualDisplay(
                    "Joyride-Gemini-Live",
                    w, h,
                    owner.resources.displayMetrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imgReader.surface,
                    null,
                    imgHandler,
                )
            }
            val fullInstruction = LivePromptBuilder.build(
                baseInstruction = LiveTools.instruction,
                customPrompt = owner.customPrompt,
                learnedDictionary = owner.learnedDictionary(),
                speechLanguageTag = owner.speechLanguageTag,
            )
            gemini = GeminiLive(
                key = config.apiKey,
                initialModels = config.liveModels,
                instruction = fullInstruction,
                functions = LiveTools.declarations(blocking = false, includeShell = backend.mode == inc.`fun`.joyride.ControlMode.ADB),
                silenceDurationMs = timing.silenceDurationMs,
                listener = listener,
            ).also { it.start() }
            val modeTag = if (timing.isSpeed) "Speed" else "Regular"
            onStatus("Connecting to Gemini Live ($modeTag)…")
        } catch (e: Exception) {
            Log.w("Joyride", "Gemini Live failed to start: ${e.javaClass.simpleName}")
            owner.end("Could not start Gemini Live session.")
        }
    }

    private fun connected() {
        if (closed || connectedAt != 0L) return
        connectedAt = SystemClock.elapsedRealtime()
        owner.connected(voice = true)
        val modeTag = if (timing.isSpeed) "Speed" else "Regular"
        onStatus("Connected ($modeTag): ${gemini?.model ?: "?"}")
        audio = LiveAudio(
            useHardwareAec = timing.useHardwareAec,
            echoGateAecMs = timing.echoGateAecMs,
            echoGateFallbackMs = timing.echoGateFallbackMs,
            onChunk = { chunk, n -> gemini?.sendAudio(chunk, n) },
            onFailure = { why -> main.post { if (!closed) owner.end(why) } },
        ).also { it.start() }
        main.post(ticker)
    }

    private fun sendUiTreeIfChanged(reason: String, landscape: Boolean, force: Boolean = false): Boolean {
        val snap = backend.captureUiSnapshot(reason) ?: return false
        latestTreeNodes = snap.nodes
        latestTreeApp = snap.appPackage
        val now = SystemClock.elapsedRealtime()
        if (force || snap.signature != lastTreeSig) {
            lastTreeSig = snap.signature
            gemini?.sendContextText(snap.text)
        }
        treeAt = now
        treeLandscape = landscape
        return true
    }

    private fun switchPerception(next: PerceptionMode, note: String) {
        if (perceptionMode == next) return
        perceptionMode = next
        Log.i("Joyride", "Perception mode -> $next ($note)")
        onStatus(note)
    }

    private fun sendFrame(done: (Boolean) -> Unit = {}) {
        if (closed || capturing) return done(false)
        owner.observe()
        val target = backend.currentTarget()
        if (target == null) {
            if (!reportedNoTarget) {
                reportedNoTarget = true
                onStatus("Waiting for an app window (leave Joyride Plus / unlock screen)")
            }
            return done(false)
        }
        reportedNoTarget = false
        val now = SystemClock.elapsedRealtime()
        val bounds = backend.screenBounds()
        val landscapeNow = bounds.width() > bounds.height()

        // In Accessibility TREE_ONLY mode, send the structured node hierarchy immediately.
        // Only probe screenshots periodically when user chose AUTO (or as fallback when tree is empty).
        if (backend.mode == inc.`fun`.joyride.ControlMode.ACCESSIBILITY && perceptionMode == PerceptionMode.TREE_ONLY) {
            val treeSent = sendUiTreeIfChanged("tree_only", landscapeNow)
            val wantsProbe = useDirectScreenshot &&
                owner.accessibilityPerception == inc.`fun`.joyride.AccessibilityPerceptionMode.AUTO
            if (!wantsProbe || (now - lastShotProbeAt) < SHOT_PROBE_INTERVAL_MS) return done(treeSent)
            lastShotProbeAt = now
            capturing = true
            backend.takeScreenshot(
                done = { jpeg, shotLandscape ->
                    main.post {
                        capturing = false
                        if (closed) return@post done(treeSent)
                        if (jpeg != null && backend.currentTarget() != null) {
                            shotFailures = 0
                            lastShotError = 0
                            gemini?.sendImage(jpeg)
                            frameAt = SystemClock.elapsedRealtime()
                            frameLandscape = shotLandscape
                            switchPerception(PerceptionMode.VISUAL_AND_TREE, "Mode: Screenshot + UI Tree")
                            done(true)
                        } else {
                            done(treeSent)
                        }
                    }
                },
                onError = { _ -> },
            )
            return
        }

        capturing = true
        val finishCapture: (ByteArray?, Boolean) -> Unit = { jpeg, landscape ->
            main.post {
                capturing = false
                if (closed) return@post done(false)
                owner.observe()
                if (jpeg != null && backend.currentTarget() != null && target.id >= 0) {
                    shotFailures = 0
                    lastShotError = 0
                    gemini?.sendImage(jpeg)
                    frameAt = SystemClock.elapsedRealtime()
                    frameLandscape = landscape
                    if (backend.mode == inc.`fun`.joyride.ControlMode.ACCESSIBILITY) {
                        sendUiTreeIfChanged("screenshot+tree", landscape)
                    }
                    done(true)
                } else if (useDirectScreenshot) {
                    shotFailures++
                    val treeOk = sendUiTreeIfChanged("tree_fallback", landscapeNow, force = perceptionMode != PerceptionMode.TREE_ONLY)
                    if (UiTreeLogic.shouldUseTreeOnly(shotFailures, treeOk)) {
                        lastShotProbeAt = SystemClock.elapsedRealtime()
                        switchPerception(PerceptionMode.TREE_ONLY, "Mode: UI Node Tree (auto fallback)")
                    }
                    done(treeOk)
                } else {
                    done(false)
                }
            }
        }
        val fb = frameBuffer
        if (useDirectScreenshot) {
            backend.takeScreenshot(finishCapture) { code ->
                main.post {
                    if (!closed && code != lastShotError) {
                        lastShotError = code
                        val hint = when (code) {
                            2 -> "Screenshots blocked — switching to UI Node Tree"
                            3 -> "Screenshot rate-limited — using UI Node Tree"
                            else -> "Screenshot failed (code=$code) — using UI Node Tree"
                        }
                        onStatus(hint)
                    }
                }
            }
        } else if (fb != null) fb.awaitLatest(1_500L, finishCapture)
        else {
            capturing = false
            done(false)
        }
    }

    private fun describeAction(name: String, args: JSONObject): String {
        val raw = when (name) {
            "open_app" -> "Open app: ${args.optString("name")}"
            "tap" -> "Tap screen at (${args.optInt("x", -1)}, ${args.optInt("y", -1)})"
            "long_press" -> "Long-press at (${args.optInt("x", -1)}, ${args.optInt("y", -1)})"
            "swipe" -> "Swipe (${args.optInt("from_x")},${args.optInt("from_y")}) -> (${args.optInt("to_x")},${args.optInt("to_y")})"
            "scroll" -> "Scroll ${args.optString("direction")}"
            "type_text" -> "Type text: ${args.optString("text").take(80)}"
            "press_key" -> "Press key: ${args.optString("key")}"
            else -> "$name ${args.toString().take(80)}"
        }
        return raw.replace(Regex("[\\p{Cntrl}]+"), " ").trim().ifEmpty { name }.take(180)
    }

    private fun runTool(name: String, args: JSONObject, send: (String) -> Unit) {
        owner.observe()
        onStatus("Gemini asked: $name ${args.toString().take(60)}")
        val reply: (String) -> Unit = { text ->
            onStatus("$name: $text")
            send(text)
        }
        if (++actions > MAX_ACTIONS) return reply("FAILED: Action limit for one session reached. Tell the user.")

        val approvalMode = owner.actionApprovalMode
        if (name != "wait" && name != "run_shell" && approvalMode != inc.`fun`.joyride.ActionApprovalMode.OFF) {
            val targetApp = backend.currentTarget()?.app.orEmpty().ifEmpty { latestTreeApp }
            val hitNode = if (name == "tap" || name == "long_press") {
                UiTreeLogic.findNodeAt(latestTreeNodes, args.optInt("x", -1), args.optInt("y", -1))
            } else if (name == "type_text") {
                latestTreeNodes.firstOrNull { it.focused && it.editable }
                    ?: latestTreeNodes.firstOrNull { it.focused }
            } else null

            val risk = ActionRiskPolicy.evaluate(
                toolName = name,
                appPackage = targetApp,
                textArg = args.optString("text"),
                openAppArg = args.optString("name"),
                keyArg = args.optString("key"),
                targetNodeLabel = hitNode?.label.orEmpty(),
                targetNodeSensitive = hitNode?.sensitive == true,
            )

            val shouldAsk = when (approvalMode) {
                inc.`fun`.joyride.ActionApprovalMode.ALWAYS -> true
                inc.`fun`.joyride.ActionApprovalMode.SENSITIVE_ONLY -> risk.requiresApproval
                inc.`fun`.joyride.ActionApprovalMode.OFF -> false
            }

            if (shouldAsk) {
                val canAlways = inc.`fun`.joyride.TrustedActionsLogic.canTrustPermanently(
                    kind = "action",
                    toolName = name,
                    targetNodeSensitive = hitNode?.sensitive == true,
                    reason = risk.reason,
                )
                val trustKey = if (canAlways) {
                    inc.`fun`.joyride.TrustedActionsLogic.buildKey(
                        toolName = name,
                        appPackage = targetApp,
                        targetLabel = hitNode?.label.orEmpty(),
                        commandOrArg = args.optString("name").ifBlank { args.optString("key") },
                    )
                } else null
                val baseSummary = describeAction(name, args)
                val summary = if (risk.reason.isNotEmpty()) "$baseSummary · ${risk.reason}" else baseSummary
                owner.showCaptionStatus("APPROVAL", summary, 0xfff6c65b.toInt())
                owner.requestActionApproval(summary.take(180), trustKey = trustKey) { approved ->
                    if (closed) return@requestActionApproval
                    if (!approved) {
                        reply("DENIED: User rejected \"$baseSummary\". Ask what they would like instead.")
                    } else {
                        executeApprovedTool(name, args, targetApp, hitNode, reply)
                    }
                }
                return
            }
        }
        val targetApp = backend.currentTarget()?.app.orEmpty().ifEmpty { latestTreeApp }
        val hitNode = if (name == "tap" || name == "long_press") {
            UiTreeLogic.findNodeAt(latestTreeNodes, args.optInt("x", -1), args.optInt("y", -1))
        } else null
        executeApprovedTool(name, args, targetApp, hitNode, reply)
    }

    private fun executeApprovedTool(
        name: String,
        args: JSONObject,
        targetApp: String,
        hitNode: UiTreeLogic.UiNode?,
        reply: (String) -> Unit,
    ) {
        val startedAtMs = SystemClock.elapsedRealtime()

        fun finish(ok: Boolean, what: String) {
            if (ok) {
                val elapsed = (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)
                val label = when (name) {
                    "open_app" -> args.optString("name")
                    "press_key" -> args.optString("key")
                    "scroll" -> args.optString("direction")
                    else -> hitNode?.label.orEmpty()
                }
                val rx = if (name == "tap" || name == "long_press") args.optInt("x", -1) else -1
                val ry = if (name == "tap" || name == "long_press") args.optInt("y", -1) else -1
                owner.recordLearnedAction(
                    appPackage = targetApp,
                    tool = name,
                    label = label,
                    x = rx,
                    y = ry,
                    durationMs = elapsed,
                    sensitiveNode = hitNode?.sensitive == true,
                )
            }
            main.postDelayed({
                sendFrame { sent ->
                    val shot = if (sent) "Updated screen observation (screenshot and/or UI_TREE) was sent. Check it, then continue or briefly say it is done."
                    else "No new screen observation could be sent; wait a moment and look again."
                    reply(if (ok) "OK: $what. $shot" else "FAILED: $what. $shot")
                }
            }, timing.postActionDelayMs)
        }

        fun frameProblem(): String? {
            val bounds = backend.screenBounds()
            val now = SystemClock.elapsedRealtime()
            val landscapeNow = bounds.width() > bounds.height()
            if (!UiTreeLogic.canActWithObservation(frameAt, treeAt, now, MAX_FRAME_AGE_MS)) {
                return "No recent screenshot or UI_TREE yet. Wait a moment and look again."
            }
            val frameFresh = frameAt > 0L && (now - frameAt) <= MAX_FRAME_AGE_MS
            val treeFresh = treeAt > 0L && (now - treeAt) <= MAX_FRAME_AGE_MS
            val matchesOrientation = (frameFresh && frameLandscape == landscapeNow) ||
                (treeFresh && treeLandscape == landscapeNow)
            if (!matchesOrientation) {
                return "The screen rotated since the last observation. Wait for a new one."
            }
            return null
        }

        try {
            when (name) {
                "open_app" -> {
                    val app = LiveLogic.bestApp(args.optString("name"), LiveTools.launchable(owner))
                    val intent = app?.let { owner.packageManager.getLaunchIntentForPackage(it.second) }
                    if (app == null || intent == null) {
                        return finish(false, "No installed app matches \"${args.optString("name")}\"")
                    }
                    finish(backend.openApp(intent), "Opened ${app.first}")
                }
                "press_key" -> {
                    val key = args.optString("key").trim().lowercase()
                    if (!LiveLogic.allowedKey(key)) return reply("FAILED: Unknown key \"$key\".")
                    if (key in GLOBAL_KEYS) {
                        return finish(backend.globalAction(key), "Pressed $key")
                    }
                    val target = backend.currentTarget() ?: return reply(blocked())
                    dispatchNormalized("press_key", JSONObject().put("key", key), target) { ok ->
                        finish(ok, "Pressed $key")
                    }
                }
                "type_text" -> {
                    val target = backend.currentTarget() ?: return reply(blocked())
                    val text = args.optString("text")
                    val replaceAll = args.optBoolean("replace_all")
                    val insert = {
                        dispatchNormalized("type_text", JSONObject().put("text", text), target) { ok ->
                            finish(ok, "Typed ${text.length} characters into the focused field")
                        }
                    }
                    if (replaceAll) {
                        dispatchNormalized("press_key", JSONObject().put("key", "ctrl+a"), target) {
                            insert()
                        }
                    } else insert()
                }
                "tap", "long_press" -> {
                    val target = backend.currentTarget() ?: return reply(blocked())
                    frameProblem()?.let { return reply("FAILED: $it") }
                    val rawX = args.optInt("x", -1)
                    val rawY = args.optInt("y", -1)
                    if (rawX !in 0..1000 || rawY !in 0..1000) {
                        return reply("FAILED: x and y must be 0 to 1000.")
                    }
                    val x = LiveLogic.clamp(rawX)
                    val y = LiveLogic.clamp(rawY)
                    val params = JSONObject().put("x", x).put("y", y)
                    if (name == "long_press") params.put("mouse_button", "right")
                    glide(x, y) {
                        val fresh = backend.currentTarget() ?: return@glide reply(blocked())
                        dispatchNormalized("click", params, fresh) { ok ->
                            finish(ok, "${if (name == "tap") "Tapped" else "Long-pressed"} at ($x, $y)")
                        }
                    }
                }
                "swipe", "scroll" -> {
                    if (backend.currentTarget() == null) return reply(blocked())
                    frameProblem()?.let { return reply("FAILED: $it") }
                    val path = if (name == "scroll") LiveLogic.scrollPath(args.optString("direction"))
                    else intArrayOf(
                        args.optInt("from_x", -1), args.optInt("from_y", -1),
                        args.optInt("to_x", -1), args.optInt("to_y", -1),
                    )
                    if (path == null || path.any { it !in 0..1000 }) {
                        return reply("FAILED: Invalid swipe or scroll arguments.")
                    }
                    val fx = LiveLogic.clamp(path[0])
                    val fy = LiveLogic.clamp(path[1])
                    val tx = LiveLogic.clamp(path[2])
                    val ty = LiveLogic.clamp(path[3])
                    val params = JSONObject()
                        .put("from_x", fx).put("from_y", fy)
                        .put("to_x", tx).put("to_y", ty)
                    glide(fx, fy) {
                        val fresh = backend.currentTarget() ?: return@glide reply(blocked())
                        dispatchNormalized("drag", params, fresh) { ok ->
                            finish(ok, if (name == "scroll") "Scrolled ${args.optString("direction")}" else "Swiped")
                        }
                    }
                }
                "wait" -> {
                    val seconds = args.optInt("seconds", 1).coerceIn(1, 10)
                    main.postDelayed({ finish(true, "Waited $seconds seconds") }, seconds * 1000L)
                }
                "run_shell" -> {
                    val cmd = args.optString("command", "")
                    if (backend.mode != inc.`fun`.joyride.ControlMode.ADB) {
                        return reply("FAILED: Background ADB shell requires Connect with ADB (Shizuku) mode.")
                    }
                    onStatus("Waiting for approval: ${cmd.take(60)}")
                    owner.requestShellApproval(cmd) { outcome ->
                        if (!closed) reply(outcome)
                    }
                }
                else -> reply("FAILED: Unknown tool $name.")
            }
        } catch (e: Exception) {
            Log.w("Joyride", "Tool $name failed: ${e.javaClass.simpleName}")
            reply("FAILED: Android could not run $name.")
        }
    }

    private fun dispatchNormalized(
        method: String,
        params: JSONObject,
        target: ControlBackend.TargetInfo,
        done: (Boolean) -> Unit,
    ) {
        backend.dispatch(method, params, 1000, 1000, target) { ok ->
            main.post { done(ok) }
        }
    }

    /** Glide the visible pointer to the target; Speed mode animates concurrently with touch. */
    private fun glide(x: Int, y: Int, then: () -> Unit) {
        if (timing.glideSettleMs <= 0L) {
            if (backend.mode != inc.`fun`.joyride.ControlMode.ADB) {
                val bounds = backend.screenBounds()
                backend.point(x * bounds.width() / 1000f, y * bounds.height() / 1000f, press = false, travelMs = timing.glideTravelMs)
            }
            if (!closed) {
                owner.observe()
                then()
            }
            return
        }
        val bounds = backend.screenBounds()
        backend.point(x * bounds.width() / 1000f, y * bounds.height() / 1000f, press = false, travelMs = timing.glideTravelMs)
        main.postDelayed({
            if (!closed) {
                owner.observe()
                then()
            }
        }, timing.glideSettleMs)
    }

    private fun blocked() =
        "FAILED: No controllable window. The screen may be locked, a password field or Android permission dialog is showing, or Joyride is in front. Ask the user to handle it."

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        audio?.close()
        audio = null
        gemini?.close()
        gemini = null
        runCatching { display?.release() }
        display = null
        runCatching { frameBuffer?.close() }
        frameBuffer = null
        runCatching { reader?.close() }
        reader = null
        runCatching { projection?.stop() }
        projection = null
        imageThread?.quitSafely()
        imageThread = null
    }

    companion object {
        private const val SHOT_PROBE_INTERVAL_MS = 6_000L
        private const val MAX_FRAME_AGE_MS = 10_000L
        private const val MAX_ACTIONS = 200
        private val GLOBAL_KEYS = setOf("back", "esc", "escape", "home", "recents", "notifications")
    }
}
