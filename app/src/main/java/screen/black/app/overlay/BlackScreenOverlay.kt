package screen.black.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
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
 * Fallback for when [screen.black.app.blackscreen.BlackScreenActivity] cannot be brought to the
 * foreground. The activity path is preferred because an overlay cannot hide the status bar.
 *
 * The window is not focusable, so volume keys and the notification shade stay usable — that is
 * how the notification's "Turn Screen On" action remains reachable. [onRecoveryGesture] fires
 * after [RECOVERY_TAP_COUNT] quick taps, a last-resort way to remove the overlay without sensors
 * or notifications.
 *
 * The status bar stays visible. [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY] is
 * composited below the status bar, and Android 12 applies
 * [WindowManager.LayoutParams.FLAG_FULLSCREEN] only to application windows
 * ([WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW] through
 * [WindowManager.LayoutParams.LAST_APPLICATION_WINDOW]), not to this overlay.
 * [WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN] is set so the black view is laid out
 * across the full screen, underneath the status bar.
 * [WindowManager.LayoutParams.FLAG_LAYOUT_STABLE] does not hide system bars, so it is not set.
 * [WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS] is not used.
 *
 * The screen stays on for as long as this window is visible. [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]
 * is set on the window, and the root view also sets [View.setKeepScreenOn], which is the path an
 * activity uses. WindowManager keeps a display awake for any visible window that carries the flag,
 * but some releases do not honor it on [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY].
 * A [PowerManager.SCREEN_BRIGHT_WAKE_LOCK] is held over the same interval so the inactivity timeout
 * still cannot turn the panel off. The power button still turns the screen off; the lock does not
 * keep the CPU running afterwards, and it is released when the overlay is removed.
 */
class BlackScreenOverlay(
    context: Context,
    private val onRecoveryGesture: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val windowContext: Context = createOverlayContext(appContext)
    private val windowManager = windowContext.getSystemService(WindowManager::class.java)
    private var overlayView: View? = null
    private var screenOnLock: PowerManager.WakeLock? = null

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
                    "On MIUI also check Settings → Apps → Black screens matter → Other permissions " +
                    "and “Display pop-up windows while running in the background”.",
            )
            return false
        }

        val view = OverlayView(windowContext, onRecoveryGesture)
        val params = createLayoutParams()
        return try {
            windowManager.addView(view, params)
            overlayView = view
            acquireScreenOn()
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
        releaseScreenOn()
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Overlay was already detached", e)
        }
    }

    /**
     * Fallback for devices that ignore [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON] on an
     * application overlay. [PowerManager.SCREEN_BRIGHT_WAKE_LOCK] is what WindowManager itself
     * acquires for a window that carries the flag. No timeout: the black screen is meant to stay
     * up for a whole listening session, and [hide] always releases the lock.
     */
    @Suppress("DEPRECATION")
    private fun createScreenOnLock(): PowerManager.WakeLock? {
        val powerManager = appContext.getSystemService(PowerManager::class.java) ?: return null
        return try {
            powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                SCREEN_ON_LOCK_TAG,
            ).apply { setReferenceCounted(false) }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Failed to create screen-on wake lock", e)
            null
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireScreenOn() {
        val lock = screenOnLock ?: createScreenOnLock()?.also { screenOnLock = it } ?: return
        if (lock.isHeld) return
        try {
            lock.acquire()
        } catch (e: RuntimeException) {
            Log.e(
                TAG,
                "Failed to acquire screen-on wake lock; relying on FLAG_KEEP_SCREEN_ON",
                e,
            )
        }
    }

    private fun releaseScreenOn() {
        val lock = screenOnLock ?: return
        if (!lock.isHeld) return
        try {
            lock.release()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to release screen-on wake lock", e)
        }
    }

    private fun createLayoutParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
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
            // Same signal an activity content view sends. ViewRootImpl ORs this into the window
            // flags, covering the case where the layout-params flag is dropped for an overlay.
            keepScreenOn = true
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
        private const val SCREEN_ON_LOCK_TAG = "screen.black.app:BlackScreenOverlay"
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
