package screen.black.app.blackscreen

import android.os.Looper

/**
 * Same-process link between [screen.black.app.service.MotionDetectionService] and [BlackScreenActivity].
 *
 * Both run in the app's default process (the manifest sets no `android:process`). A direct reference
 * is reliable here: there is no broadcast queue, no background-broadcast restriction, and the service
 * can finish the activity on the same main-thread turn as the shake. All methods must be called on
 * the main thread.
 */
internal object BlackScreenSession {

    interface Callbacks {
        /** [BlackScreenActivity] is resumed and covering the screen. */
        fun onActivityVisible()

        /** The activity's window has focus, so it can hide the status and navigation bars. */
        fun onActivityFocused()

        /** The activity instance finished. */
        fun onActivityClosed()

        /** The hidden multi-tap recovery, or another in-activity request to remove the black screen. */
        fun onDismissRequested()
    }

    private var callbacks: Callbacks? = null
    private var requested = false
    private var activity: BlackScreenActivity? = null
    private var resumed: BlackScreenActivity? = null

    fun setCallbacks(callbacks: Callbacks?) {
        checkMainThread()
        this.callbacks = callbacks
    }

    fun clearCallbacks(callbacks: Callbacks) {
        checkMainThread()
        if (this.callbacks === callbacks) this.callbacks = null
    }

    fun setRequested(requested: Boolean) {
        checkMainThread()
        this.requested = requested
    }

    fun isRequested(): Boolean {
        checkMainThread()
        return requested
    }

    fun onActivityCreated(activity: BlackScreenActivity) {
        checkMainThread()
        this.activity = activity
    }

    fun onActivityResumed(activity: BlackScreenActivity) {
        checkMainThread()
        this.activity = activity
        resumed = activity
        callbacks?.onActivityVisible()
    }

    fun onActivityFocused(activity: BlackScreenActivity) {
        checkMainThread()
        if (!isUsable(activity) || resumed !== activity) return
        callbacks?.onActivityFocused()
    }

    fun onActivityPaused(activity: BlackScreenActivity) {
        checkMainThread()
        if (resumed === activity) resumed = null
    }

    fun onActivityDestroyed(activity: BlackScreenActivity) {
        checkMainThread()
        if (resumed === activity) resumed = null
        if (this.activity !== activity) return
        this.activity = null
        if (activity.isFinishing) callbacks?.onActivityClosed()
    }

    /** True while the activity is resumed. A stopped instance left behind by Home is not visible. */
    fun isVisible(): Boolean = isUsable(resumed)

    /** True once [onCreate] has run and the instance has not finished. */
    fun isAlive(): Boolean = isUsable(activity)

    fun finishActivity() {
        checkMainThread()
        activity?.finishQuietly()
    }

    fun requestDismiss() {
        checkMainThread()
        val listener = callbacks
        if (listener == null) {
            finishActivity()
        } else {
            listener.onDismissRequested()
        }
    }

    private fun isUsable(candidate: BlackScreenActivity?): Boolean {
        checkMainThread()
        return candidate != null && !candidate.isFinishing && !candidate.isDestroyed
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "BlackScreenSession must be used on the main thread"
        }
    }
}
