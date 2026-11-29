package screen.black.app.permissions

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log

/**
 * MIUI/POCO blocks activity launches from a background service unless the user allows
 * "Display pop-up windows while running in the background" (AppOps op 10021).
 * [android.Manifest.permission.SYSTEM_ALERT_WINDOW] does not grant that switch.
 * Stock Android has no such op; [isAllowed] then returns null.
 */
object MiuiBackgroundPopup {
    private const val OP_BACKGROUND_START_ACTIVITY = 10021
    private const val TAG = "MiuiBackgroundPopup"

    /** `true` allowed, `false` blocked by MIUI, `null` when this device has no such restriction. */
    fun isAllowed(context: Context): Boolean? = try {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return null
        // The public checkOpNoThrow takes an op name. MIUI's background-popup switch is a
        // numeric op (10021) that is not in the SDK, so the int overload is called directly.
        val checkOpNoThrow = AppOpsManager::class.java.getMethod(
            "checkOpNoThrow",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
        )
        val mode = checkOpNoThrow.invoke(
            appOps,
            OP_BACKGROUND_START_ACTIVITY,
            Process.myUid(),
            context.packageName,
        ) as Int
        when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_ERRORED -> null
            else -> false
        }
    } catch (e: Exception) {
        Log.d(TAG, "Background-popup op is not available", e)
        null
    }

    /** Opens MIUI's per-app permission editor. Returns false when that screen is not installed. */
    fun openSettings(context: Context): Boolean {
        val intents = listOf(
            editorIntent(
                context,
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity",
            ),
            editorIntent(
                context,
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
            ),
        )
        return intents.any { intent ->
            try {
                context.startActivity(intent)
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    private fun editorIntent(context: Context, packageName: String, className: String) =
        Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(packageName, className)
            putExtra("extra_pkgname", context.packageName)
        }
}
