package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.ThreadUtils
import org.webrtc.VideoCapturer

/** Android's screen sharing prompt can't offer a virtual display, so sessions away from the
 * phone screen use accessibility screenshots. Android allows about three per second. */
internal class DisplayCapturer(private val ax: AccessibilityService, private val display: Int,
    private val generation: () -> Long, private val failed: () -> Unit) : VideoCapturer {
    private companion object {
        // Android rejects requests up to and including 333 ms apart.
        const val INTERVAL_MS = 340L
        const val MAX_FAILURES = 5
    }
    private lateinit var helper: SurfaceTextureHelper
    private lateinit var observer: CapturerObserver
    private lateinit var handler: Handler
    // The remaining state belongs to the texture thread.
    private var surface: Surface? = null
    private val area = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var failures = 0
    private var drawn = -1L

    override fun initialize(helper: SurfaceTextureHelper, context: Context, observer: CapturerObserver) {
        this.helper = helper
        this.observer = observer
        handler = helper.handler
    }

    override fun startCapture(width: Int, height: Int, fps: Int) {
        ThreadUtils.invokeAtFrontUninterruptibly(handler) {
            resize(width, height)
            surface = Surface(helper.surfaceTexture)
        }
        helper.startListening { frame ->
            // A slow screenshot must not authorize input to a window that appeared after it.
            if (drawn == generation()) observer.onFrameCaptured(frame)
        }
        observer.onCapturerStarted(true)
        handler.post(::shoot)
    }

    private fun resize(width: Int, height: Int) {
        area.set(0, 0, width, height)
        helper.setTextureSize(width, height)
    }

    private fun shoot() {
        if (surface == null) return
        handler.postDelayed(::shoot, INTERVAL_MS)
        val epoch = generation()
        if (epoch < 0) return
        try {
            ax.takeScreenshot(display, { handler.post(it) }, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    try {
                        draw(result, epoch)
                        failures = 0
                    } catch (_: RuntimeException) { missed() }
                }
                override fun onFailure(code: Int) {
                    if (code != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) missed()
                }
            })
        } catch (_: RuntimeException) { missed() }
    }

    private fun missed() {
        if (surface != null && ++failures == MAX_FAILURES) failed()
    }

    private fun draw(result: AccessibilityService.ScreenshotResult, epoch: Long) = result.hardwareBuffer.use { buffer ->
        val target = surface ?: return@use
        val picture = checkNotNull(Bitmap.wrapHardwareBuffer(buffer, result.colorSpace))
        val canvas = target.lockHardwareCanvas()
        try {
            canvas.drawBitmap(picture, null, area, paint)
            drawn = epoch
        } finally {
            target.unlockCanvasAndPost(canvas)
            picture.recycle()
        }
    }

    override fun stopCapture() {
        helper.stopListening()
        ThreadUtils.invokeAtFrontUninterruptibly(handler) {
            surface?.release()
            surface = null
        }
        observer.onCapturerStopped()
    }

    override fun changeCaptureFormat(width: Int, height: Int, fps: Int) {
        handler.post { resize(width, height) }
    }

    override fun dispose() {}
    override fun isScreencast() = true
}
