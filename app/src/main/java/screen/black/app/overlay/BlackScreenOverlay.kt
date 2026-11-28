package screen.black.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * A fullscreen, opaque, pure-black `TYPE_APPLICATION_OVERLAY` window that swallows touches.
 *
 * The window is not focusable, so volume keys and the notification shade stay usable — that is
 * how the notification's "Turn Screen On" action remains reachable. [onRecoveryGesture] fires
 * after [RECOVERY_TAP_COUNT] quick taps, a last-resort way to remove the overlay without sensors
 * or notifications.
 *
 * This overlay is drawn below the status bar. That is a platform rule for
 * [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY]; this class does not try to hide system
 * bars.
 */
class BlackScreenOverlay(
    context: Context,
    private val onRecoveryGesture: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val windowContext: Context = createOverlayContext(appContext)
    private val windowManager = windowContext.getSystemService(WindowManager::class.java)
    private var overlayView: View? = null

    val isShowing: Boolean get() = overlayView != null

    /**
     * Adds the overlay window. Returns false if the system refused it (e.g. permission revoked).
     * Checks [Settings.canDrawOverlays] immediately before [WindowManager.addView].
     */
    fun show(): Boolean {
        if (overlayView != null) return true

        if (!Settings.canDrawOverlays(appContext)) {
            Log.e(
                TAG,
                "Refusing to add overlay: Settings.canDrawOverlays() is false " +
                    "(SYSTEM_ALERT_WINDOW not granted, or revoked). " +
                    "On MIUI also check Settings → Apps → Black screens matters → Other permissions " +
                    "and “Display pop-up windows while running in the background”.",
            )
            return false
        }

        val view = OverlayView(windowContext, onRecoveryGesture)
        val params = createLayoutParams()
        return try {
            windowManager.addView(view, params)
            overlayView = view
            true
        } catch (e: WindowManager.BadTokenException) {
            Log.e(
                TAG,
                "WindowManager.addView failed: BadTokenException " +
                    "(invalid window token / type rejected). type=${params.type} " +
                    "flags=0x${Integer.toHexString(params.flags)} " +
                    "canDrawOverlays=${Settings.canDrawOverlays(appContext)}",
                e,
            )
            false
        } catch (e: SecurityException) {
            Log.e(
                TAG,
                "WindowManager.addView failed: SecurityException " +
                    "(permission denial). type=${params.type} " +
                    "canDrawOverlays=${Settings.canDrawOverlays(appContext)}. " +
                    "On MIUI, SYSTEM_ALERT_WINDOW alone may not be enough; check Other permissions.",
                e,
            )
            false
        } catch (e: IllegalStateException) {
            Log.e(
                TAG,
                "WindowManager.addView failed: IllegalStateException " +
                    "(view already attached or window manager in an invalid state). " +
                    "type=${params.type}",
                e,
            )
            false
        } catch (e: RuntimeException) {
            Log.e(
                TAG,
                "WindowManager.addView failed: ${e.javaClass.name} " +
                    "(unexpected WindowManager failure). type=${params.type} " +
                    "flags=0x${Integer.toHexString(params.flags)} " +
                    "canDrawOverlays=${Settings.canDrawOverlays(appContext)} " +
                    "message=${e.message}",
                e,
            )
            false
        }
    }

    fun hide() {
        val view = overlayView ?: return
        overlayView = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Overlay was already detached", e)
        }
    }

    private fun createLayoutParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.OPAQUE,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = WINDOW_TITLE
        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            fitInsetsTypes = 0
            fitInsetsSides = 0
        }
    }

    private class OverlayView(
        context: Context,
        private val onRecoveryGesture: () -> Unit,
    ) : View(context) {
        private var tapCount = 0
        private var lastTapUpTime = 0L

        init {
            setBackgroundColor(Color.BLACK)
            isHapticFeedbackEnabled = false
            isSoundEffectsEnabled = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val isTap = event.eventTime - event.downTime <= TAP_MAX_DURATION_MS
                tapCount = when {
                    !isTap -> 0
                    event.eventTime - lastTapUpTime <= TAP_MAX_INTERVAL_MS -> tapCount + 1
                    else -> 1
                }
                lastTapUpTime = event.eventTime
                if (tapCount >= RECOVERY_TAP_COUNT) {
                    tapCount = 0
                    onRecoveryGesture()
                }
            } else if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                tapCount = 0
            }
            return true
        }
    }

    companion object {
        const val RECOVERY_TAP_COUNT = 4
        private const val TAP_MAX_DURATION_MS = 250L
        private const val TAP_MAX_INTERVAL_MS = 400L
        private const val WINDOW_TITLE = "BlackScreenOverlay"
        private const val TAG = "BlackScreenOverlay"

        /** A window context receives display/configuration updates correctly on Android 11+. */
        private fun createOverlayContext(context: Context): Context {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return context
            val display = context.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)
            return context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }
    }
}
