package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Captures small JPEG screenshots (max edge 768px) for Gemini Live.
 *
 * - Accessibility mode: uses `AccessibilityService.takeScreenshot` (retries once on rate-limit).
 * - Shizuku ADB mode: uses [FrameBuffer] attached via `ImageReader.setOnImageAvailableListener`
 *   so the latest frame is cached even when the screen is static (no `acquireLatestImage` stall).
 */
internal object LiveScreen {
    const val MAX_EDGE = 768
    private const val RETRY_DELAY_MS = 450L
    private const val SCREENSHOT_TOO_SOON = 3 // AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Joy-frame") }
    private val main = Handler(Looper.getMainLooper())

    /** Cached frame holder for MediaProjection + VirtualDisplay. Thread-safe. */
    class FrameBuffer(private val reader: ImageReader, handler: Handler) : AutoCloseable {
        data class Frame(val jpeg: ByteArray, val landscape: Boolean, val capturedAtMs: Long)

        private val latest = AtomicReference<Frame?>(null)
        @Volatile private var closed = false

        init {
            reader.setOnImageAvailableListener({ r ->
                if (closed) return@setOnImageAvailableListener
                val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val bitmap = toBitmap(image)
                    if (bitmap != null) {
                        val landscape = bitmap.width > bitmap.height
                        val jpeg = runCatching { encode(bitmap) }.getOrNull()
                        bitmap.recycle()
                        if (jpeg != null) {
                            latest.set(Frame(jpeg, landscape, SystemClock.elapsedRealtime()))
                        }
                    }
                } catch (e: Exception) {
                    Log.w("Joyride", "FrameBuffer capture error: ${e.javaClass.simpleName}")
                } finally {
                    runCatching { image.close() }
                }
            }, handler)
        }

        fun getLatest(): Frame? = latest.get()

        fun awaitLatest(timeoutMs: Long = 1_500L, done: (ByteArray?, Boolean) -> Unit) {
            worker.execute {
                val deadline = SystemClock.elapsedRealtime() + timeoutMs
                while (!closed) {
                    val frame = latest.get()
                    if (frame != null) {
                        done(frame.jpeg, frame.landscape)
                        return@execute
                    }
                    // Also try one direct pull in case the listener callback hasn't fired yet.
                    val direct = runCatching { reader.acquireLatestImage() }.getOrNull()
                    if (direct != null) {
                        try {
                            val bitmap = toBitmap(direct)
                            if (bitmap != null) {
                                val landscape = bitmap.width > bitmap.height
                                val jpeg = runCatching { encode(bitmap) }.getOrNull()
                                bitmap.recycle()
                                if (jpeg != null) {
                                    latest.set(Frame(jpeg, landscape, SystemClock.elapsedRealtime()))
                                    done(jpeg, landscape)
                                    return@execute
                                }
                            }
                        } catch (e: Exception) {
                            Log.w("Joyride", "Direct frame capture error: ${e.javaClass.simpleName}")
                        } finally {
                            runCatching { direct.close() }
                        }
                    }
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    try { Thread.sleep(60) } catch (_: InterruptedException) { break }
                }
                done(null, false)
            }
        }

        override fun close() {
            closed = true
            runCatching { reader.setOnImageAvailableListener(null, null) }
            latest.set(null)
        }
    }

    fun capture(
        ax: AccessibilityService,
        done: (ByteArray?, Boolean) -> Unit,
        onError: ((Int) -> Unit)? = null,
    ) {
        captureWithRetry(ax, retriesLeft = 2, done = done, onError = onError)
    }

    private fun captureWithRetry(
        ax: AccessibilityService,
        retriesLeft: Int,
        done: (ByteArray?, Boolean) -> Unit,
        onError: ((Int) -> Unit)?,
    ) {
        try {
            ax.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ax.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(shot: AccessibilityService.ScreenshotResult) {
                        val buffer = shot.hardwareBuffer
                        val soft = try {
                            val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.colorSpace)
                            try {
                                hardware?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hardware?.recycle()
                            }
                        } catch (e: RuntimeException) {
                            Log.w("Joyride", "HardwareBuffer wrap failed: ${e.javaClass.simpleName}")
                            null
                        } finally {
                            runCatching { buffer.close() }
                        }
                        worker.execute {
                            if (soft == null) {
                                onError?.invoke(-2)
                                return@execute done(null, false)
                            }
                            val landscape = soft.width > soft.height
                            val jpeg = try { encode(soft) } catch (_: Exception) { null }
                            soft.recycle()
                            if (jpeg == null) onError?.invoke(-3)
                            done(jpeg, landscape)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w("Joyride", "Accessibility takeScreenshot failed: code=$errorCode retriesLeft=$retriesLeft")
                        if (retriesLeft > 0 && errorCode == SCREENSHOT_TOO_SOON) {
                            val delay = if (retriesLeft == 2) RETRY_DELAY_MS else 750L
                            main.postDelayed({ captureWithRetry(ax, retriesLeft - 1, done, onError) }, delay)
                        } else {
                            onError?.invoke(errorCode)
                            worker.execute { done(null, false) }
                        }
                    }
                },
            )
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Accessibility takeScreenshot error: ${e.javaClass.simpleName}")
            onError?.invoke(-1)
            worker.execute { done(null, false) }
        }
    }

    /** Safely convert an RGBA_8888 [Image] to an ARGB_8888 [Bitmap], handling any row stride/padding. */
    private fun toBitmap(image: Image): Bitmap? {
        val plane = image.planes.getOrNull(0) ?: return null
        val buffer = plane.buffer
        buffer.rewind()
        val width = image.width
        val height = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (width <= 0 || height <= 0 || pixelStride <= 0) return null
        val rowBytes = width * pixelStride
        if (rowStride == rowBytes) {
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(buffer)
            }
        }
        // Copy row-by-row when GPU adds padding bytes so rowPadding % pixelStride != 0 never crashes.
        val packed = java.nio.ByteBuffer.allocateDirect(width * height * pixelStride)
        val row = ByteArray(rowBytes)
        for (y in 0 until height) {
            buffer.position(y * rowStride)
            val remaining = buffer.remaining()
            if (remaining < rowBytes) break
            buffer.get(row, 0, rowBytes)
            packed.put(row, 0, rowBytes)
        }
        packed.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(packed)
        }
    }

    private fun encode(bitmap: Bitmap): ByteArray? {
        val edge = maxOf(bitmap.width, bitmap.height)
        val scaled = if (edge <= MAX_EDGE) bitmap else {
            val ratio = MAX_EDGE.toFloat() / edge
            Bitmap.createScaledBitmap(
                bitmap,
                maxOf(1, Math.round(bitmap.width * ratio)),
                maxOf(1, Math.round(bitmap.height * ratio)),
                true,
            )
        }
        try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)) return null
            return out.toByteArray().takeIf { it.isNotEmpty() && it.size <= 2_000_000 }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
