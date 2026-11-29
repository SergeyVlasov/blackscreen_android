package screen.black.app.overlay

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import screen.black.app.blackscreen.BlackScreenActivity
import screen.black.app.blackscreen.BlackScreenSession
import screen.black.app.state.MonitoringError
import screen.black.app.state.MonitoringStateRepository

enum class BlackScreenState {
    BLACK_SCREEN_DISABLED,
    BLACK_SCREEN_ENABLED,
}

/**
 * Shows and hides the black screen, and publishes every change to [MonitoringStateRepository].
 *
 * A shake launches [BlackScreenActivity] in its own task. That activity is the only window that
 * can hide the status bar over another app. While this app is in the background, the overlay is
 * shown first so the process has a visible window (a background-activity exemption), then removed
 * once the activity has focus. If the activity never comes forward, the overlay stays.
 *
 * Must be used from the main thread. [release] is idempotent and drops the session callback so a
 * destroyed service is not retained.
 */
class BlackScreenController(
    context: Context,
    private val onStateChanged: (BlackScreenState) -> Unit,
) : BlackScreenSession.Callbacks {
    private val appContext = context.applicationContext
    private val overlay = BlackScreenOverlay(appContext, onRecoveryGesture = { disable() })
    private val mainHandler = Handler(Looper.getMainLooper())

    private var launchInProgress = false
    private var launchGeneration = 0
    private var timeoutGeneration = 0

    var state: BlackScreenState = BlackScreenState.BLACK_SCREEN_DISABLED
        private set

    init {
        BlackScreenSession.setCallbacks(this)
    }

    fun toggle() {
        checkMainThread()
        if (launchInProgress) {
            // The detector already coalesces a shake. This ignores a second event that arrives
            // before the first launch has resumed, so it cannot start a second activity.
            Log.d(TAG, "Ignoring shake while a black screen launch is already in progress")
            return
        }
        if (isCoveringScreen()) disable() else enable()
    }

    /**
     * Shows the black screen. Returns true when it is already up or an activity launch is in
     * progress. A rejected launch falls back to the overlay on a later main-thread turn; if that
     * also fails, the error is published to [MonitoringStateRepository].
     */
    fun enable(): Boolean {
        checkMainThread()
        if (isCoveringScreen()) {
            setState(BlackScreenState.BLACK_SCREEN_ENABLED)
            return true
        }
        if (launchInProgress) return true

        BlackScreenSession.setRequested(true)
        return beginActivityLaunch()
    }

    /** Hides the activity and the overlay. Safe to call in any state. */
    fun disable() {
        checkMainThread()
        launchGeneration++
        launchInProgress = false
        cancelLaunchCallbacks()
        BlackScreenSession.setRequested(false)
        BlackScreenSession.finishActivity()
        overlay.hide()
        setState(BlackScreenState.BLACK_SCREEN_DISABLED)
    }

    /** Detaches this controller. Call when the service is going away. */
    fun release() {
        disable()
        BlackScreenSession.clearCallbacks(this)
    }

    /**
     * Drops the overlay fallback if the permission was revoked while it was showing. An activity
     * that is already visible does not need the overlay permission to stay on screen.
     */
    fun verifyPermission() {
        checkMainThread()
        if (!overlay.isShowing || Settings.canDrawOverlays(appContext)) return
        Log.w(TAG, "Overlay permission revoked while the overlay fallback was showing")
        reportError(MonitoringError.OVERLAY_PERMISSION_MISSING)
        overlay.hide()
        if (!BlackScreenSession.isVisible()) {
            BlackScreenSession.setRequested(false)
            launchInProgress = false
            setState(BlackScreenState.BLACK_SCREEN_DISABLED)
        }
    }

    override fun onActivityVisible() {
        checkMainThread()
        if (!BlackScreenSession.isRequested()) {
            BlackScreenSession.finishActivity()
            return
        }
        Log.i(TAG, "Black screen activity resumed")
    }

    override fun onActivityFocused() {
        checkMainThread()
        if (!BlackScreenSession.isRequested()) {
            BlackScreenSession.finishActivity()
            return
        }
        // Focus means this activity is the top fullscreen window, so hiding the status bar
        // applies over whatever app was underneath. The launch overlay sits above it and would
        // keep the status bar on screen.
        completeActivityTakeover()
    }

    override fun onActivityClosed() {
        checkMainThread()
        if (BlackScreenSession.isAlive() || BlackScreenSession.isVisible()) return
        launchInProgress = false
        launchGeneration++
        cancelLaunchCallbacks()
        if (overlay.isShowing) return
        if (BlackScreenSession.isRequested()) {
            // The activity died on its own. Do not immediately relaunch; the next shake tries again.
            BlackScreenSession.setRequested(false)
        }
        setState(BlackScreenState.BLACK_SCREEN_DISABLED)
    }

    override fun onDismissRequested() {
        checkMainThread()
        disable()
    }

    private fun beginActivityLaunch(): Boolean {
        launchInProgress = true
        val generation = ++launchGeneration
        timeoutGeneration = generation
        cancelLaunchCallbacks()
        // In another app, this process is a background caller. A visible overlay window is what
        // lets the following startActivity come forward on Android 12 and on MIUI.
        val bridgeWithOverlay = !isAppInForeground() && Settings.canDrawOverlays(appContext)
        if (bridgeWithOverlay && overlay.show()) {
            Log.i(TAG, "Showing overlay so BlackScreenActivity can open over the current app")
            MonitoringStateRepository.clearError()
            setState(BlackScreenState.BLACK_SCREEN_ENABLED)
        }
        Log.i(TAG, "Launching BlackScreenActivity")
        val started = tryStartActivity()
        if (!started && !overlay.isShowing && !BlackScreenSession.isVisible()) {
            if (generation == launchGeneration) {
                launchInProgress = false
            }
            return showOverlayFallback("startActivity threw")
        }
        mainHandler.postDelayed(launchTimeout, LAUNCH_TIMEOUT_MS)
        if (bridgeWithOverlay) {
            mainHandler.postDelayed(launchRetry, OVERLAY_SETTLE_MS)
        }
        return true
    }

    private val launchTimeout = Runnable { onLaunchTimeout() }
    private val launchRetry = Runnable { onLaunchRetry() }

    private fun onLaunchRetry() {
        if (!launchInProgress || timeoutGeneration != launchGeneration) return
        if (BlackScreenSession.isVisible()) return
        Log.i(TAG, "Retrying BlackScreenActivity launch after the overlay window is visible")
        tryStartActivity()
    }

    private fun onLaunchTimeout() {
        if (!launchInProgress || timeoutGeneration != launchGeneration) return
        if (BlackScreenSession.isVisible()) {
            completeActivityTakeover()
            return
        }
        launchInProgress = false
        // A blocked background start sometimes still creates the activity without bringing its
        // task forward. The overlay covers the screen in that case; a later onResume takes over.
        val reason = if (BlackScreenSession.isAlive()) {
            "activity did not come to the foreground"
        } else {
            "activity did not resume"
        }
        showOverlayFallback(reason)
    }

    /**
     * [Context.startActivity] from a service requires [Intent.FLAG_ACTIVITY_NEW_TASK].
     * On Android 10+ the call is a background activity launch. AOSP allows it when the user has
     * granted [android.Manifest.permission.SYSTEM_ALERT_WINDOW]; a blocked launch is usually
     * silent (log: "Background activity start"), so the timeout above is the failure signal.
     * MIUI/POCO can block the start even with that permission until "Display pop-up windows
     * while running in the background" is allowed.
     *
     * A full-screen intent is not used. While the screen is on, Android shows a heads-up
     * notification instead of the activity, which would not cover the current app immediately.
     */
    private fun tryStartActivity(): Boolean {
        val intent = Intent(appContext, BlackScreenActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
        }
        return try {
            appContext.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "BlackScreenActivity is not declared", e)
            false
        } catch (e: SecurityException) {
            Log.e(TAG, "Not allowed to start BlackScreenActivity", e)
            false
        } catch (e: RuntimeException) {
            Log.e(TAG, "startActivity(BlackScreenActivity) failed", e)
            false
        }
    }

    /** @return true when the overlay is showing afterwards. */
    private fun showOverlayFallback(reason: String): Boolean {
        if (!BlackScreenSession.isRequested() && !overlay.isShowing) return false
        if (BlackScreenSession.isVisible()) {
            completeActivityTakeover()
            return true
        }
        Log.w(
            TAG,
            "BlackScreenActivity was not shown ($reason). " +
                "Falling back to the overlay. On POCO/MIUI, allow Settings → Apps → " +
                "Black screens matter → Other permissions → " +
                "\"Display pop-up windows while running in the background\". " +
                "SYSTEM_ALERT_WINDOW is an AOSP exemption and does not override that switch.",
        )
        if (!Settings.canDrawOverlays(appContext)) {
            Log.e(TAG, "Cannot show the overlay fallback: Settings.canDrawOverlays() is false")
            reportError(MonitoringError.OVERLAY_PERMISSION_MISSING)
            BlackScreenSession.setRequested(false)
            setState(BlackScreenState.BLACK_SCREEN_DISABLED)
            return false
        }
        if (!overlay.show()) {
            reportError(
                if (!Settings.canDrawOverlays(appContext)) {
                    MonitoringError.OVERLAY_PERMISSION_MISSING
                } else {
                    MonitoringError.OVERLAY_FAILED
                },
            )
            BlackScreenSession.setRequested(false)
            setState(BlackScreenState.BLACK_SCREEN_DISABLED)
            return false
        }
        MonitoringStateRepository.clearError()
        setState(BlackScreenState.BLACK_SCREEN_ENABLED)
        return true
    }

    /** Activity has focus: drop the overlay that was only used to allow the launch. */
    private fun completeActivityTakeover() {
        val becameVisible = launchInProgress || overlay.isShowing ||
            state != BlackScreenState.BLACK_SCREEN_ENABLED
        launchInProgress = false
        launchGeneration++
        cancelLaunchCallbacks()
        if (overlay.isShowing) {
            overlay.hide()
            Log.i(TAG, "Removed launch overlay; activity is hiding the status bar")
        }
        MonitoringStateRepository.clearError()
        setState(BlackScreenState.BLACK_SCREEN_ENABLED)
        if (becameVisible) Log.i(TAG, "Black screen activity is visible")
    }

    private fun cancelLaunchCallbacks() {
        mainHandler.removeCallbacks(launchTimeout)
        mainHandler.removeCallbacks(launchRetry)
    }

    /** True when one of our activities is the visible UI, not only the foreground service. */
    private fun isAppInForeground(): Boolean {
        val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return false
        val mine = activityManager.runningAppProcesses
            ?.firstOrNull { it.pid == Process.myPid() }
            ?: return false
        return mine.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun isCoveringScreen(): Boolean = BlackScreenSession.isVisible() || overlay.isShowing

    private fun setState(newState: BlackScreenState) {
        val changed = newState != state
        state = newState
        MonitoringStateRepository.update { it.copy(blackScreenState = newState) }
        if (changed) onStateChanged(newState)
    }

    private fun reportError(error: MonitoringError) {
        MonitoringStateRepository.update { it.copy(lastError = error) }
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "BlackScreenController must be used on the main thread"
        }
    }

    private companion object {
        const val TAG = "BlackScreenController"

        /**
         * Long enough for a same-process activity start on a busy device, and shorter than the
         * minimum shake cooldown (1s) so a real second shake is not swallowed by this guard.
         */
        const val LAUNCH_TIMEOUT_MS = 800L

        /** Long enough for WindowManager to record the overlay before the retry. */
        const val OVERLAY_SETTLE_MS = 200L
    }
}
