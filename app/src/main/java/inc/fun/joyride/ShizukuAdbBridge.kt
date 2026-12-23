package inc.`fun`.joyride

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Official Shizuku API wrapper for the "Connect with ADB" flow.
 *
 * Always checks and requests the user's explicit Shizuku permission via
 * `Shizuku.requestPermission`. Never changes device security settings automatically.
 */
internal object ShizukuAdbBridge {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val REQUEST_PERMISSION_CODE = 4201
    private const val SERVICE_PROCESS_SUFFIX = "shizuku_adb"
    private const val SERVICE_VERSION = 4

    fun isInstalled(context: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }
        .onFailure { Log.w("Joyride", "Shizuku.pingBinder failed: ${it.javaClass.simpleName}") }
        .getOrDefault(false)

    fun isPreV11(): Boolean = runCatching { Shizuku.isPreV11() }
        .onFailure { Log.w("Joyride", "Shizuku.isPreV11 failed: ${it.javaClass.simpleName}") }
        .getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isRunning() || isPreV11()) return false
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.onFailure {
            Log.w("Joyride", "Shizuku.checkSelfPermission failed: ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    fun diagnostics(context: Context, userApproved: Boolean): String {
        val pkg = isInstalled(context)
        val binder = isRunning()
        val pre = if (binder) isPreV11() else false
        val perm = if (binder && !pre) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else false
        return "binder=${if (binder) "alive" else "none"} · pkg=${if (pkg) "found" else "missing"} · perm=${if (perm) "granted" else "no"} · approved=$userApproved"
    }

    fun shouldShowRationale(): Boolean =
        isRunning() && !isPreV11() &&
            runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    fun status(context: Context, userApproved: Boolean): ShizukuStatus =
        ShizukuStateResolver.resolve(
            installed = isInstalled(context),
            running = isRunning(),
            preV11 = isPreV11(),
            permissionGranted = hasPermission(),
            userApproved = userApproved,
        )

    fun requestPermission(requestCode: Int = REQUEST_PERMISSION_CODE): Boolean {
        if (!isRunning() || isPreV11()) return false
        if (hasPermission()) return true
        return runCatching {
            Shizuku.requestPermission(requestCode)
            true
        }.onFailure {
            Log.w("Joyride", "Shizuku.requestPermission failed: ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    fun openShizukuApp(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(launch)
            true
        }.getOrDefault(false)
    }

    fun addPermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        Shizuku.addRequestPermissionResultListener(listener)
    }

    fun removePermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        Shizuku.removeRequestPermissionResultListener(listener)
    }

    fun addBinderListeners(
        onReceived: Shizuku.OnBinderReceivedListener,
        onDead: Shizuku.OnBinderDeadListener,
    ) {
        Shizuku.addBinderReceivedListenerSticky(onReceived)
        Shizuku.addBinderDeadListener(onDead)
    }

    fun removeBinderListeners(
        onReceived: Shizuku.OnBinderReceivedListener,
        onDead: Shizuku.OnBinderDeadListener,
    ) {
        Shizuku.removeBinderReceivedListener(onReceived)
        Shizuku.removeBinderDeadListener(onDead)
    }

    fun userServiceArgs(context: Context): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(ComponentName(context.packageName, ShizukuAdbService::class.java.name))
            .daemon(false)
            .processNameSuffix(SERVICE_PROCESS_SUFFIX)
            .version(SERVICE_VERSION)

    fun bind(
        context: Context,
        onReady: (IShizukuAdbService) -> Unit,
        onDisconnected: () -> Unit,
    ): ServiceConnection? {
        if (!hasPermission()) return null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service != null && service.pingBinder()) {
                    onReady(IShizukuAdbService.Stub.asInterface(service))
                } else {
                    onDisconnected()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                onDisconnected()
            }
        }
        return try {
            Shizuku.bindUserService(userServiceArgs(context), connection)
            connection
        } catch (e: Exception) {
            Log.w("Joyride", "Shizuku.bindUserService failed: ${e.javaClass.simpleName}")
            null
        }
    }

    fun unbind(context: Context, connection: ServiceConnection?) {
        if (connection == null) return
        runCatching {
            Shizuku.unbindUserService(userServiceArgs(context), connection, true)
        }
    }

    /** Run a harmless `keyevent 0` check via Shizuku UserService to verify end-to-end input works. */
    fun selfTest(context: Context, done: (String) -> Unit) {
        if (!hasPermission()) {
            done("Shizuku permission missing or binder not running")
            return
        }
        val appContext = context.applicationContext
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var conn: ServiceConnection? = null
        fun finish(msg: String) {
            if (!finished.compareAndSet(false, true)) return
            unbind(appContext, conn)
            main.post { done(msg) }
        }
        main.postDelayed({ finish("Timed out binding Shizuku UserService (8s)") }, 8_000L)
        conn = bind(
            context = appContext,
            onReady = { svc ->
                Thread({
                    val result = try {
                        val out = svc.execInput(arrayOf("keyevent", "0"))
                        if (out == "OK") "OK — Shizuku input works!" else "FAILED: $out"
                    } catch (e: Exception) {
                        "ERROR: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(100)}"
                    }
                    finish(result)
                }, "Joyride-Shizuku-Test").start()
            },
            onDisconnected = { finish("Shizuku UserService disconnected before test ran") },
        )
        if (conn == null) finish("Shizuku.bindUserService returned null")
    }
}
