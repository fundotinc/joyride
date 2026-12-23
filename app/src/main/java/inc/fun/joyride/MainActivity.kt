package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import inc.`fun`.joyride.art.*
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import rikka.shizuku.Shizuku
import java.net.UnknownHostException

class MainActivity : ComponentActivity() {
    // Only the state-checked loopback request can authenticate the user.
    private val authTab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        if (result.resultCode == AuthTabIntent.RESULT_CANCELED) cancelCallback?.invoke()
    }
    private enum class Page { WELCOME, SIGN_IN, ACCESS, HOME }
    private val login by lazy { ChatLogin(applicationContext) }
    private val providerPrefs by lazy { ProviderPreferences(applicationContext) }
    private val geminiStore by lazy { GeminiStore(applicationContext) }
    private val adbStore by lazy { AdbStore(applicationContext) }
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val live get() = SkydiveForeground.active != null
    private val connected get() = SkydiveWindows.instance != null
    private val controls by lazy { ComponentName(this, SkydiveWindows::class.java) }
    private val accessGuide = AccessGuide.current()
    private val usingGemini get() = providerPrefs.provider == AiProvider.GEMINI
    private val usingAdb get() = providerPrefs.controlMode == ControlMode.ADB
    private val accountReady get() = if (usingGemini) geminiStore.configured else login.signedIn
    private val adbApproved get() = adbStore.userApproved && ShizukuAdbBridge.hasPermission()
    private val controlsReady get() = if (usingAdb) adbApproved else controlsEnabled
    private var adbDialogRefresher: (() -> Unit)? = null
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code != ShizukuAdbBridge.REQUEST_PERMISSION_CODE) return@OnRequestPermissionResultListener
        main.post {
            adbDialogRefresher?.invoke()
            if (result == PackageManager.PERMISSION_GRANTED) {
                if (adbStore.userApproved) providerPrefs.controlMode = ControlMode.ADB
                if (pendingStart && usingAdb && !live) {
                    message = ""
                    requestVoicePermissions()
                } else {
                    refresh()
                }
            } else {
                pendingStart = false
                message = getString(R.string.shizuku_status_denied)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }
    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener {
        main.post {
            adbDialogRefresher?.invoke()
            refresh()
        }
    }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener {
        main.post {
            adbDialogRefresher?.invoke()
            if (pendingStart && usingAdb) {
                pendingStart = false
                message = getString(R.string.shizuku_status_not_running)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            refresh()
        }
    }
    // A service can still be enabled while Android is rebinding it after an update.
    private val controlsEnabled get() = connected || isServiceEnabled(contentResolver, controls)
    private val controlsWait = ControlsWait()
    private val main = Handler(Looper.getMainLooper())
    private val reconnectTimeout = Runnable { refresh() }
    private val back = OnBackInvokedCallback { goBack() }
    private lateinit var container: ScrollView
    private lateinit var pages: FrameLayout
    private val current get() = pages.getChildAt(pages.childCount - 1)
    private lateinit var page: Page
    private var unwrapped = false
    private var awaitingLogin = false
    private enum class AccessStep { INTRO, GUIDE, RETRY }
    private var accessStep = AccessStep.INTRO
    private var accessDenied = false
    private var widgetStart = false
    private var offerWidget = false
    private var pendingStart = false
    private var pendingTask = ""
    private var lastGeminiTask = ""
    private var popup: PopupMenu? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ShizukuAdbBridge.addPermissionListener(shizukuPermissionListener)
        ShizukuAdbBridge.addBinderListeners(shizukuBinderReceived, shizukuBinderDead)
        container = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                val pad = ((windowManager.currentWindowMetrics.bounds.width() - safe.left - safe.right - dp(520)) / 2).coerceAtLeast(0)
                v.setPadding(safe.left + pad, safe.top, safe.right + pad, safe.bottom)
                insets
            }
        }
        pages = FrameLayout(this)
        container.addView(pages, MATCH_PARENT, MATCH_PARENT)
        setContentView(container)
        unwrapped = state?.getBoolean("unwrapped") == true
        awaitingLogin = state?.getBoolean("awaitingLogin") ?: signing
        accessStep = state?.getString("accessStep")?.let(AccessStep::valueOf) ?: AccessStep.INTRO
        pendingStart = state?.getBoolean("pendingStart") == true
        controlsWait.deadline = state?.getLong("controlsDeadline") ?: 0L
        accessDenied = state?.getBoolean("accessDenied") == true
        widgetStart = state?.getBoolean("widgetStart") ?: isWidgetStart(intent)
        pendingTask = state?.getString("pendingTask").orEmpty()
        val saved = state?.getString("page")?.let(Page::valueOf)
        show(when {
            live -> Page.HOME
            saved != null -> saved
            !setup.getBoolean("welcomed", false) -> Page.WELCOME
            !accountReady -> Page.SIGN_IN
            !setup.getBoolean("finished", false) -> Page.ACCESS
            else -> Page.HOME
        })
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putBoolean("unwrapped", (current as? WelcomeView)?.unwrapped ?: unwrapped)
        out.putBoolean("awaitingLogin", awaitingLogin)
        out.putString("accessStep", accessStep.name)
        out.putBoolean("accessDenied", accessDenied)
        out.putBoolean("widgetStart", widgetStart)
        out.putBoolean("pendingStart", pendingStart)
        out.putString("pendingTask", pendingTask)
        out.putLong("controlsDeadline", controlsWait.deadline)
    }

    private fun show(next: Page, rebuild: Boolean = false) {
        if (::page.isInitialized && page == next && !rebuild) return
        offerWidget = false
        page = next
        val intro = (current as? WelcomeView)?.takeIf {
            next == Page.SIGN_IN && it.width > 0 && ValueAnimator.areAnimatorsEnabled()
        }
        if (intro == null) pages.removeAllViews()
        val screen = when (next) {
            Page.WELCOME -> WelcomeView(this, unwrapped) {
                unwrapped = true
                setup.edit().putBoolean("welcomed", true).apply()
                show(Page.SIGN_IN)
            }
            Page.SIGN_IN -> SetupView(this, false, ::goBack, ::signIn) {}
            Page.ACCESS -> SetupView(this, true, ::goBack, ::enableAccess, ::skip)
            Page.HOME -> HomeView(this, {
                if (live) SkydiveForeground.active?.end() else startVoice()
            }, ::options) { browse(Uri.parse("https://discord.gg/qYBbGmwBhr")) }
        }
        pages.addView(screen, MATCH_PARENT, MATCH_PARENT)
        if (intro != null) {
            // Cover the greeting in place. Joy stays at his final pose until the new page passes.
            intro.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            screen.setBackgroundColor(Color.BLACK)
            screen.translationX = intro.width.toFloat()
            screen.animate().translationX(0f).setDuration(300).setInterpolator(DecelerateInterpolator())
                .withEndAction { pages.removeView(intro) }.start()
        }
        container.scrollTo(0, 0)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        if (next == Page.SIGN_IN || next == Page.ACCESS)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        refresh()
    }

    private fun goBack() {
        when (page) {
            Page.SIGN_IN -> { unwrapped = true; show(Page.WELCOME) }
            Page.ACCESS -> {
                if (accessStep != AccessStep.INTRO && controlsEnabled) return finishSetup()
                when (accessStep) {
                    AccessStep.RETRY -> showAccessGuide()
                    AccessStep.GUIDE -> {
                        accessStep = AccessStep.INTRO
                        show(Page.ACCESS, rebuild = true)
                    }
                    AccessStep.INTRO -> if (pendingStart) skip() else show(Page.SIGN_IN)
                }
            }
            else -> Unit
        }
    }

    private fun refresh() {
        // Never carry over ChatGPT access-denial or OAuth state once the user chooses Gemini API.
        if (usingGemini) {
            denialPending = false
            accessDenied = false
            awaitingLogin = false
            signInError = null
        }
        if (page == Page.HOME && denialPending && !live) {
            denialPending = false
            accessDenied = true
            widgetStart = false
            pendingStart = false
            controlsWait.deadline = 0L
            awaitingLogin = false
            signInError = null
            offerWidget = false
        }
        if (page == Page.SIGN_IN && !usingGemini && awaitingLogin && login.signedIn) {
            awaitingLogin = false
            return show(Page.ACCESS)
        }
        if (page == Page.SIGN_IN && usingGemini && geminiStore.configured) {
            return show(Page.ACCESS)
        }
        if ((page == Page.ACCESS || page == Page.HOME) && !accountReady && !live) {
            pendingStart = false
            controlsWait.deadline = 0L
            return show(Page.SIGN_IN)
        }
        if (page == Page.ACCESS && (accessStep != AccessStep.INTRO || pendingStart) && controlsReady) return finishSetup()
        when (val view = current) {
            is SetupView -> if (page == Page.SIGN_IN) {
                view.setAlternateAction(
                    if (usingGemini) getString(R.string.provider_chatgpt)
                    else getString(R.string.use_gemini_instead)
                ) {
                    if (usingGemini) {
                        providerPrefs.provider = AiProvider.CHATGPT
                        refresh()
                    } else {
                        dialog = ProviderDialogs.showGeminiSetup(this, providerPrefs, geminiStore) {
                            accessDenied = false
                            awaitingLogin = false
                            denialPending = false
                            if (geminiStore.configured && providerPrefs.provider == AiProvider.GEMINI) show(Page.ACCESS)
                            else refresh()
                        }
                    }
                }
                if (usingGemini) {
                    view.show(
                        "I'm powered by Gemini",
                        getString(
                            if (geminiStore.configured) R.string.gemini_configured_notice
                            else R.string.gemini_missing_config
                        ),
                        if (geminiStore.configured) "Continue" else getString(R.string.gemini_setup_title),
                    )
                } else {
                    val title = "I'm powered by ChatGPT"
                    if (finishingLogin) view.show(title, getString(R.string.sharing_notice), "Finishing sign-in…", busy = true)
                    else if (signing) view.show(title, "Finish sign-in in your browser, then return here.",
                        if (browserUrl == null) "Opening sign-in…" else "Continue sign-in", busy = browserUrl == null)
                    else view.show(title,
                        signInError ?: getString(R.string.sharing_notice),
                        if (login.signedIn) "Continue" else "Sign in with ChatGPT")
                }
            } else {
                view.setAlternateAction(getString(R.string.use_adb_instead)) {
                    dialog = ProviderDialogs.showAdbSetup(
                        this, providerPrefs, adbStore,
                        onRequestShizukuPermission = { requestShizukuPermission() },
                        onRequestNotifications = { requestNotificationPermission() },
                        onBindAdbRefresher = { adbDialogRefresher = it },
                    ) {
                        if (usingAdb && adbApproved) finishSetup()
                        else refresh()
                    }
                }
                val title = "I can use any app you ask me to"
                val controls = getString(R.string.controls_name)
                if (usingAdb && adbApproved) view.show(title, getString(R.string.adb_configured_notice), "Continue")
                else if (controlsEnabled) view.show(title, "You can turn off $controls in Accessibility at any time.", "Continue")
                else if (accessStep != AccessStep.INTRO)
                    view.showAccessHelp(accessStep == AccessStep.RETRY, ::openAppInfo, ::showAccessGuide, accessGuide)
                else view.show(title, getString(R.string.enable_controls, controls),
                    "Enable app access", canSkip = true)
            }
            is HomeView -> {
                if (!usingGemini && (accessDenied || awaitingLogin) && !live) {
                    if (signing || (accessDenied && (!awaitingLogin || signInError != null))) {
                        return view.showAccount(signing, finishingLogin, browserUrl != null, signInError, ::signIn)
                    }
                    message = signInError.orEmpty()
                    awaitingLogin = false
                    accessDenied = false
                }
                if (!usingAdb && controlsWait.deadline != 0L && visible.value === this) {
                    main.removeCallbacks(reconnectTimeout)
                    when (controlsWait.advance(SystemClock.uptimeMillis(), connected, controlsEnabled)) {
                        ControlsWait.Result.ENABLE -> return show(Page.ACCESS)
                        ControlsWait.Result.WAIT -> main.postAtTime(reconnectTimeout, controlsWait.deadline)
                        ControlsWait.Result.READY -> requestVoicePermissions()
                        ControlsWait.Result.TIMEOUT -> {
                            pendingStart = false
                            message = getString(R.string.controls_timeout)
                        }
                        ControlsWait.Result.IDLE -> Unit
                    }
                }
                if (!widgetStart && !live && !pendingStart && message.isEmpty() && visible.value === this) {
                    offerWidget = offerWidget || StartWidget.takeOffer(this, setup)
                }
                val homeStatus = buildHomeStatus()
                val speedLabel = if (usingGemini) {
                    when (providerPrefs.geminiPerformanceMode) {
                        GeminiPerformanceMode.REGULAR -> " · Regular"
                        GeminiPerformanceMode.SPEED, GeminiPerformanceMode.AUTO -> " · Speed"
                    }
                } else ""
                val idleHint = when {
                    !homeStatus.allReady -> getString(R.string.home_missing_perms_hint)
                    usingAdb -> getString(R.string.home_ready_adb_short) + speedLabel
                    else -> getString(R.string.home_ready_short) + speedLabel
                }
                val status = when {
                    controlsWait.deadline != 0L -> getString(R.string.controls_wait)
                    message.isNotEmpty() -> message
                    !live && !pendingStart && !offerWidget -> idleHint
                    else -> ""
                }
                view.show(live, pendingStart, status, if (offerWidget) ::addWidget else null)
                view.bindStatus(homeStatus, showControls = !live && !pendingStart)
            }
        }
    }

    private fun browse(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openSignIn(uri: Uri): Boolean {
        val browser = CustomTabsClient.getPackageName(this, null)
        if (browser != null && CustomTabsClient.isAuthTabSupported(this, browser)) {
            val tab = AuthTabIntent.Builder().build()
            tab.intent.setPackage(browser)
            try {
                tab.launch(authTab, uri, ChatLogin.RETURN_SCHEME)
                return true
            } catch (_: ActivityNotFoundException) {
                // The browser may have changed since the capability check.
            }
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri))
        return false
    }

    private fun signIn() {
        val switching = page == Page.HOME
        if (usingGemini) {
            if (geminiStore.configured && !switching) return show(Page.ACCESS)
            dialog = ProviderDialogs.showGeminiSetup(this, providerPrefs, geminiStore) {
                accessDenied = false
                awaitingLogin = false
                denialPending = false
                if (geminiStore.configured && providerPrefs.provider == AiProvider.GEMINI) show(Page.ACCESS)
                else refresh()
            }
            return
        }
        if (!switching && accountReady) return show(Page.ACCESS)
        awaitingLogin = true
        if (signing) {
            try {
                browserUrl?.let { openSignIn(it) }
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
            }
            return
        }
        signing = true
        signInError = null
        refresh()
        val auth = login
        val app = applicationContext
        val service = Intent(app, SignInService::class.java)
        fun finishCallback() {
            if (cancelCallback == null) return
            cancelCallback = null
            browserUrl = null
            app.stopService(service)
        }
        loginScope.launch {
            val failure = runCatching {
                auth.login(switching = switching, openBrowser = { uri, cancel ->
                    withContext(Dispatchers.Main) {
                        val activity = awaitActivity()
                        activity.startForegroundService(service)
                        cancelCallback = cancel
                        browserUrl = uri
                        activity.openSignIn(uri)
                    }
                }, awaitReturn = {
                    withContext(Dispatchers.Main) {
                        finishCallback()
                        finishingLogin = true
                        visible.value?.refresh()
                        awaitActivity()
                        Unit
                    }
                })
            }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                finishCallback()
                signing = false
                finishingLogin = false
                signInError = when (failure) {
                    null -> null
                    is ActivityNotFoundException -> "A web browser is required."
                    is ChatLogin.Denied -> "Sign-in didn’t complete. Try again."
                    is UnknownHostException -> "Couldn’t reach OpenAI. Check your connection and try again."
                    is TimeoutCancellationException, is java.net.SocketTimeoutException -> "Sign-in timed out. Try again."
                    is ChatLogin.ExchangeFailed -> "OpenAI couldn’t complete sign-in (HTTP ${failure.status}). Try again."
                    else -> "Sign-in didn’t finish. Check your browser and try again."
                }
                if (failure != null) android.util.Log.w("Joyride", "Sign-in failed: " + failure.javaClass.simpleName)
                visible.value?.refresh()
            }
        }
    }

    private fun showAccessGuide() {
        accessStep = AccessStep.GUIDE
        refresh()
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            accessStep = AccessStep.RETRY
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Touch and hold Joyride, then tap App info.", Toast.LENGTH_LONG).show()
        }
    }

    private fun enableAccess() {
        if (controlsReady) return finishSetup()
        try {
            // Stock Settings scrolls to and highlights this preference. Other Settings apps can ignore it.
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", controls.flattenToString()))
            accessStep = AccessStep.GUIDE
            val hint = if (accessGuide == AccessGuide.ANDROID) R.string.controls_hint else R.string.galaxy_hint
            Toast.makeText(this, getString(hint, getString(R.string.controls_name)),
                Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun skip() {
        pendingStart = false
        finishSetup()
    }

    private fun finishSetup() {
        accessStep = AccessStep.INTRO
        setup.edit().putBoolean("finished", true).apply()
        val resumeStart = pendingStart
        pendingStart = false
        show(Page.HOME)
        if (resumeStart) startVoice()
    }

    private fun addWidget() {
        offerWidget = false
        refresh()
        if (!StartWidget.requestPin(this, setup)) {
            dialog = AlertDialog.Builder(this).setTitle(R.string.add_widget).setMessage(R.string.manual_widget)
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun addTile() {
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, StartTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.notification_cursor),
            mainExecutor
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun options(anchor: View) {
        if (pendingStart || signing || popup != null) return
        val session = SkydiveForeground.active
        if (session != null) {
            val current = session.muted ?: return
            val options = PopupMenu(ContextThemeWrapper(this, R.style.PopupMenuTheme), anchor, Gravity.END, 0, R.style.InstantPopupMenu)
            options.menu.add(if (current) R.string.unmute_microphone else R.string.mute_microphone).setOnMenuItemClickListener {
                session.setMicrophoneMuted(!current)
                true
            }
            options.setOnDismissListener { popup = null }
            popup = options
            return options.show()
        }
        // Open App settings directly — Home already holds Widget, Quick Settings, Replay Setup,
        // AI Provider, Control Method, Voice Pass, and Permissions (no duplicate popup entries).
        dialog = ProviderDialogs.showAppSettingsDialog(
            activity = this,
            prefs = providerPrefs,
            onSignOut = ::signOut,
            onChanged = { refresh() },
        )
    }

    private fun signOut() {
        accessDenied = false
        awaitingLogin = false
        denialPending = false
        if (usingGemini) {
            geminiStore.clear()
            // Stay on Gemini mode so clearing the key asks for a Gemini key rather than OpenAI sign-in.
        } else {
            login.signOut()
        }
        setup.edit().remove("finished").apply()
        message = ""
        show(Page.SIGN_IN)
    }

    private fun buildHomeStatus(): HomeStatusModel {
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlayGranted = Settings.canDrawOverlays(this)
        val notifGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val items = mutableListOf<PermissionItem>()

        if (usingAdb) {
            val shizukuGranted = ShizukuAdbBridge.hasPermission()
            val shizukuRunning = ShizukuAdbBridge.isRunning()
            val shizukuReady = shizukuGranted && adbStore.userApproved
            items += PermissionItem(
                id = "shizuku",
                label = getString(R.string.perm_shizuku),
                badge = when {
                    shizukuReady -> getString(R.string.perm_state_granted)
                    shizukuGranted -> getString(R.string.perm_state_confirm)
                    shizukuRunning -> getString(R.string.perm_state_allow)
                    else -> getString(R.string.perm_state_open)
                },
                description = getString(R.string.perm_shizuku_desc),
                granted = shizukuReady,
            ) {
                when {
                    shizukuGranted && !adbStore.userApproved -> openAdbSetupDialog()
                    shizukuRunning && !ShizukuAdbBridge.isPreV11() -> requestShizukuPermission()
                    else -> openAdbSetupDialog()
                }
            }
            items += PermissionItem(
                id = "overlay",
                label = getString(R.string.perm_overlay),
                badge = getString(if (overlayGranted) R.string.perm_state_granted else R.string.perm_state_allow),
                description = getString(R.string.perm_overlay_desc),
                granted = overlayGranted,
            ) {
                ProviderDialogs.openOverlaySettings(this)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                items += PermissionItem(
                    id = "notifications",
                    label = getString(R.string.perm_notifications),
                    badge = getString(if (notifGranted) R.string.perm_state_granted else R.string.perm_state_allow),
                    description = getString(R.string.perm_notifications_desc),
                    granted = notifGranted,
                ) {
                    requestNotificationPermission()
                }
            }
        } else {
            items += PermissionItem(
                id = "accessibility",
                label = getString(R.string.perm_accessibility),
                badge = getString(if (controlsEnabled) R.string.perm_state_granted else R.string.perm_state_allow),
                description = getString(R.string.perm_accessibility_desc),
                granted = controlsEnabled,
            ) {
                enableAccess()
            }
        }

        items += PermissionItem(
            id = "microphone",
            label = getString(R.string.perm_microphone),
            badge = getString(if (micGranted) R.string.perm_state_granted else R.string.perm_state_allow),
            description = getString(R.string.perm_microphone_desc),
            granted = micGranted,
        ) {
            requestMicrophonePermission()
        }

        val quickActions = mutableListOf(
            QuickActionItem(
                iconRes = R.drawable.ic_home_widget,
                title = getString(R.string.qa_widget_title),
                subtitle = getString(R.string.qa_widget_sub),
                onClick = ::addWidget,
            ),
            QuickActionItem(
                iconRes = R.drawable.ic_tune,
                title = getString(R.string.qa_tile_title),
                subtitle = getString(R.string.qa_tile_sub),
                onClick = ::addTile,
            ),
        )
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            quickActions += QuickActionItem(
                iconRes = R.drawable.ic_replay,
                title = getString(R.string.qa_replay_title),
                subtitle = getString(R.string.qa_replay_sub),
                onClick = {
                    unwrapped = false
                    show(Page.WELCOME)
                },
            )
        } else if (!accessDenied && !usingGemini) {
            quickActions += QuickActionItem(
                iconRes = R.drawable.ic_switch_account,
                title = getString(R.string.qa_switch_title),
                subtitle = getString(R.string.qa_switch_sub),
                onClick = ::signIn,
            )
        }
        quickActions += QuickActionItem(
            iconRes = R.drawable.ic_mic_key,
            title = getString(R.string.qa_voice_pass_title),
            subtitle = getString(R.string.qa_voice_pass_sub),
            onClick = {
                dialog = ProviderDialogs.showVoicePassphraseDialog(this) {
                    refresh()
                }
            },
        )

        val readyCount = items.count { it.granted }
        val allReady = readyCount == items.size
        val controlReady = if (usingAdb) adbApproved else controlsEnabled
        return HomeStatusModel(
            headerTitle = getString(if (usingGemini) R.string.header_gemini_title else R.string.header_chatgpt_title),
            headerIconRes = R.drawable.ic_sparkle,
            headerIconTint = if (usingGemini) null else 0xff7bd99a.toInt(),
            providerLabel = getString(if (usingGemini) R.string.chip_gemini else R.string.chip_chatgpt),
            providerSub = getString(R.string.mode_sub_provider),
            providerIconRes = R.drawable.ic_sparkle,
            providerIconTint = if (usingGemini) null else 0xff7bd99a.toInt(),
            controlLabel = getString(if (usingAdb) R.string.chip_shizuku else R.string.chip_accessibility),
            controlSub = getString(R.string.mode_sub_control),
            controlIconRes = if (usingAdb) R.drawable.ic_android_head else R.drawable.ic_accessibility_person,
            controlIconTint = if (controlReady) M3.SUCCESS else M3.WARNING,
            controlReady = controlReady,
            quickActions = quickActions,
            quickActionsSummary = getString(R.string.quick_actions_count, quickActions.size),
            permissions = items,
            permissionsSummary = if (allReady) getString(R.string.permissions_all_ready)
                else getString(R.string.permissions_count, readyCount, items.size),
            allReady = allReady,
            onProviderTap = {
                dialog = ProviderDialogs.showProviderPicker(this, providerPrefs, geminiStore) {
                    accessDenied = false
                    message = ""
                    refresh()
                }
            },
            onControlTap = {
                dialog = ProviderDialogs.showControlPicker(
                    this, providerPrefs, adbStore,
                    onRequestShizukuPermission = { requestShizukuPermission() },
                    onRequestNotifications = { requestNotificationPermission() },
                    onBindAdbRefresher = { adbDialogRefresher = it },
                ) {
                    message = ""
                    refresh()
                }
            },
            onSignOutTap = ::signOut,
        )
    }

    private fun openAdbSetupDialog() {
        dialog = ProviderDialogs.showAdbSetup(
            this, providerPrefs, adbStore,
            onRequestShizukuPermission = { requestShizukuPermission() },
            onRequestNotifications = { requestNotificationPermission() },
            onBindAdbRefresher = { adbDialogRefresher = it },
        ) {
            message = ""
            refresh()
        }
    }

    private fun requestMicrophonePermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            refresh()
            return
        }
        val askedBefore = setup.getBoolean("asked_mic", false)
        if (askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            openAppInfo()
        } else {
            setup.edit().putBoolean("asked_mic", true).apply()
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_ONLY)
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            adbDialogRefresher?.invoke()
            refresh()
            return
        }
        val askedBefore = setup.getBoolean("asked_notif", false)
        if (askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }.onFailure {
                Toast.makeText(this, R.string.perm_notifications_unavailable, Toast.LENGTH_LONG).show()
            }
        } else {
            setup.edit().putBoolean("asked_notif", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
        }
    }

    private fun startVoice() {
        if (page != Page.HOME || accessDenied || signing || live || pendingStart) return
        offerWidget = false
        message = ""
        if (!accountReady) return show(Page.SIGN_IN)
        pendingTask = ""
        beginControlCheck()
    }

    private fun requestShizukuPermission() {
        if (!ShizukuAdbBridge.requestPermission()) {
            val status = ShizukuAdbBridge.status(this, adbStore.userApproved)
            message = ProviderDialogs.formatShizukuStatus(this, status)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    private fun beginControlCheck() {
        if (usingAdb) {
            val status = ShizukuAdbBridge.status(this, adbStore.userApproved)
            android.util.Log.i("Joyride", "ADB start check: $status · ${ShizukuAdbBridge.diagnostics(this, adbStore.userApproved)}")
            when (status) {
                ShizukuStatus.READY -> {
                    pendingStart = true
                    message = ""
                    requestVoicePermissions()
                }
                ShizukuStatus.NEEDS_PERMISSION -> {
                    pendingStart = true
                    message = getString(R.string.shizuku_status_needs_permission)
                    refresh()
                    requestShizukuPermission()
                }
                else -> {
                    pendingStart = false
                    message = ProviderDialogs.formatShizukuStatus(this, status)
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
            return
        }
        pendingStart = true
        controlsWait.begin(SystemClock.uptimeMillis())
        refresh()
    }

    private fun requestVoicePermissions() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (usingAdb && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), MICROPHONE)
        } else if (usingGemini && !usingAdb) {
            val axMode = providerPrefs.accessibilityPerception
            val canAxShot = SkydiveWindows.instance?.canTakeScreenshot() == true
            if (axMode == AccessibilityPerceptionMode.UI_TREE || canAxShot) {
                // Default UI_TREE mode (or active canTakeScreenshot) skips MediaProjection prompt completely.
                startSessionService(null)
            } else {
                // Accessibility service hasn't picked up canTakeScreenshot yet — use MediaProjection fallback
                // and remind the user they can toggle Accessibility OFF/ON later to skip the prompt.
                Toast.makeText(
                    this,
                    "Toggle Joyride Plus Controls OFF & ON in Accessibility to skip screen-capture prompt.",
                    Toast.LENGTH_LONG,
                ).show()
                share()
            }
        } else {
            share()
        }
    }

    private fun startSessionService(projection: Intent?) {
        pendingStart = false
        val readyToControl = if (usingAdb) adbApproved else connected
        if (accountReady && !live) {
            if (!readyToControl) {
                message = if (usingAdb) getString(R.string.adb_permission_missing)
                    else getString(R.string.controls_timeout)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            } else {
                val intent = Intent(this, SkydiveForeground::class.java)
                    .putExtra("task", "")
                    .putExtra("provider", providerPrefs.provider.name)
                    .putExtra("control_mode", providerPrefs.controlMode.name)
                if (projection != null) intent.putExtra("projection", projection)
                startForegroundService(intent)
            }
        }
        pendingTask = ""
        refresh()
    }

    private fun share() {
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val prompt = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        startActivityForResult(prompt, SCREEN)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code == MIC_ONLY || code == NOTIFICATIONS) {
            adbDialogRefresher?.invoke()
            refresh()
            return
        }
        if (code != MICROPHONE || !pendingStart) return
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            if (usingGemini && !usingAdb &&
                (providerPrefs.accessibilityPerception == AccessibilityPerceptionMode.UI_TREE ||
                    SkydiveWindows.instance?.canTakeScreenshot() == true)
            ) startSessionService(null)
            else share()
        } else {
            pendingStart = false
            message = "Allow microphone access to start a voice session."
            refresh()
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SCREEN || !pendingStart) return
        if (result == RESULT_OK && data != null) {
            startSessionService(data)
        } else {
            pendingStart = false
            pendingTask = ""
            if (usingGemini) {
                message = getString(R.string.screen_capture_cancelled)
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
            refresh()
        }
    }

    // Only the private widget alias may request Start. Recents and ordinary launches just open the UI.
    private fun isWidgetStart(source: Intent) = source.component?.className == "$packageName.WidgetStart" &&
        source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        widgetStart = isWidgetStart(intent)
    }

    override fun onResume() {
        super.onResume()
        visible.value = this
        refresh()
        if (widgetStart) {
            widgetStart = false
            if (page == Page.HOME && !live && !pendingStart) {
                dialog?.dismiss()
                startVoice()
            }
        }
    }

    override fun onPause() {
        main.removeCallbacks(reconnectTimeout)
        popup?.dismiss()
        offerWidget = false
        visible.compareAndSet(this, null)
        super.onPause()
    }

    override fun onDestroy() {
        ShizukuAdbBridge.removePermissionListener(shizukuPermissionListener)
        ShizukuAdbBridge.removeBinderListeners(shizukuBinderReceived, shizukuBinderDead)
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        internal fun isServiceEnabled(resolver: ContentResolver, service: ComponentName): Boolean {
            val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        }

        private const val MICROPHONE = 1
        private const val SCREEN = 2
        private const val MIC_ONLY = 3
        private const val NOTIFICATIONS = 4
        private val visible = MutableStateFlow<MainActivity?>(null)
        private val loginScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("ChatGPT sign-in"))
        private const val RETURN_TIMEOUT_MS = 180_000L
        private suspend fun awaitActivity() = withTimeout(RETURN_TIMEOUT_MS) { visible.filterNotNull().first() }

        private var finishingLogin = false
        private var signing = false
        private var browserUrl: Uri? = null
        private var cancelCallback: (() -> Unit)? = null
        private var signInError: String? = null
        private var message = ""
        private var denialPending = false

        internal fun skydiveDenied() {
            denialPending = true
            update("")
        }

        fun update(text: String? = null) {
            if (text != null) message = text
            visible.value?.refresh()
        }
    }
}
