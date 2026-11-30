package tv.tvstreamer

import android.os.SystemClock

/**
 * Cold-start marks (1.99.8). Times are milliseconds since [markStart]. Logs only; no portal access.
 */
object StartupTiming {
    @Volatile var t0 = 0L
        private set

    fun markStart() { t0 = SystemClock.elapsedRealtime() }

    fun ms(): Long = if (t0 == 0L) 0L else SystemClock.elapsedRealtime() - t0

    fun log(step: String, extra: String = "") {
        val msg = if (extra.isEmpty()) "startup $step ${ms()}ms" else "startup $step ${ms()}ms $extra"
        android.util.Log.i("TVstreamer", msg)
    }
}
