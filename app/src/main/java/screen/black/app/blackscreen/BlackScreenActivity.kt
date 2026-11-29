package screen.black.app.blackscreen

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import screen.black.app.overlay.BlackScreenOverlay

/**
 * Fullscreen black activity shown above the app the user was in (for example YouTube).
 *
 * It lives in its own task (`singleInstance` plus a dedicated `taskAffinity`). [finish] removes
 * only that task, so the activity manager resumes the task that was in front before the launch.
 *
 * The window is translucent, so the covered app is paused but not stopped and YouTube keeps
 * playing. Its pixels are black, and immersive mode still hides the status and navigation bars.
 * This activity does not request audio focus. The launch intent sets
 * [Intent.FLAG_ACTIVITY_NO_USER_ACTION].
 *
 * The screen is kept on with [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON] only. There is no
 * wake lock. The power button can still turn the screen off.
 */
class BlackScreenActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (finishIfNotRequested()) return

        suppressSplashExitAnimation()
        suppressTransition(close = false)
        configureWindow()
        setContentView(
            BlackScreenView(this) { BlackScreenSession.requestDismiss() },
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        applyImmersiveMode()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = Unit
            },
        )
        BlackScreenSession.onActivityCreated(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (finishIfNotRequested()) return
        applyImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        if (finishIfNotRequested()) return
        applyImmersiveMode()
        BlackScreenSession.onActivityResumed(this)
        if (hasWindowFocus()) BlackScreenSession.onActivityFocused(this)
        window.decorView.post {
            if (!isFinishing && !isDestroyed && hasWindowFocus()) applyImmersiveMode()
        }
    }

    override fun onPause() {
        BlackScreenSession.onActivityPaused(this)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || isFinishing) return
        applyImmersiveMode()
        BlackScreenSession.onActivityFocused(this)
        window.decorView.post {
            if (!isFinishing && hasWindowFocus()) applyImmersiveMode()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveMode()
    }

    override fun onDestroy() {
        BlackScreenSession.onActivityDestroyed(this)
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        suppressTransition(close = true)
    }

    /** Finishes without a transition. Safe to call more than once. */
    fun finishQuietly() {
        if (isFinishing) return
        Log.i(TAG, "Finishing black screen; the previous task resumes")
        finish()
    }

    private fun finishIfNotRequested(): Boolean {
        if (BlackScreenSession.isRequested()) return false
        Log.i(TAG, "Black screen is not requested; finishing")
        finish()
        return true
    }

    private fun configureWindow() {
        title = ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val attributes = window.attributes
            attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = attributes
        }
        // Translucent format keeps the app behind started. The content view is opaque black.
        window.setFormat(PixelFormat.TRANSLUCENT)
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    /**
     * Hides the status and navigation bars and lets a swipe reveal them temporarily.
     * Called again whenever the window regains focus, because some devices (including MIUI)
     * clear immersive flags when the shade or another window takes focus.
     *
     * The legacy flags are applied as well. On Android 12, [WindowInsetsControllerCompat] is the
     * supported path, and MIUI still consults [View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY] for a
     * fullscreen activity window.
     */
    @Suppress("DEPRECATION")
    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            )
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun suppressSplashExitAnimation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        splashScreen.setOnExitAnimationListener { splashScreenView -> splashScreenView.remove() }
    }

    private fun suppressTransition(close: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                if (close) OVERRIDE_TRANSITION_CLOSE else OVERRIDE_TRANSITION_OPEN,
                0,
                0,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    /**
     * Opaque black surface. Touches are consumed so they never reach the app underneath.
     * Four quick taps are the same hidden recovery the overlay uses; nothing is drawn for them.
     */
    private class BlackScreenView(
        context: Context,
        private val onRecoveryGesture: () -> Unit,
    ) : View(context) {
        private var tapCount = 0
        private var lastTapUpTime = 0L

        init {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            isClickable = true
            isHapticFeedbackEnabled = false
            isSoundEffectsEnabled = false
            defaultFocusHighlightEnabled = false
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
                if (tapCount >= BlackScreenOverlay.RECOVERY_TAP_COUNT) {
                    tapCount = 0
                    onRecoveryGesture()
                }
            } else if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                tapCount = 0
            }
            return true
        }
    }

    private companion object {
        const val TAG = "BlackScreenActivity"
        /** Matches the overlay recovery timings in [BlackScreenOverlay]. */
        const val TAP_MAX_DURATION_MS = 250L
        const val TAP_MAX_INTERVAL_MS = 400L
    }
}
