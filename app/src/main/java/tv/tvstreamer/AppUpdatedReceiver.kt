package tv.tvstreamer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After an update the system closes the app. This opens it again where the system lets a background app do that. */
class AppUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching {
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ctx.startActivity(launch)
        }
    }
}

/** The last crash is kept in a file so Settings can show it (there is no other way to see it on a TV). */
object CrashNote {
    fun install(ctx: Context) {
        val file = java.io.File(ctx.filesDir, "last_crash.txt")
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { file.writeText(java.util.Date().toString() + "\n" + android.util.Log.getStackTraceString(e).take(4000)) }
            old?.uncaughtException(t, e)
        }
    }
    fun last(ctx: Context): String = runCatching { java.io.File(ctx.filesDir, "last_crash.txt").takeIf { it.exists() }?.readText() }.getOrNull().orEmpty()
}
