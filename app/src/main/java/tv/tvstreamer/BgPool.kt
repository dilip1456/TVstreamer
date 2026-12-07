package tv.tvstreamer

import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Catalog and channel loading runs on low-priority threads, so the screen and the remote always come first. */
object BgPool {
    val dispatcher = Executors.newFixedThreadPool(8) { r ->
        Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }; r.run() }, "bluey-load").also { it.isDaemon = true }
    }.asCoroutineDispatcher()
}

/** Always-on counts for the top bar: movies, shows and channels loaded so far; a spinner mark while loading. */
@Composable
fun rememberLoadStatus(repo: Repo): String {
    val lib = repo.lib
    val kinds by produceState(0 to 0, lib.size, lib.version) { value = withContext(Dispatchers.Default) { lib.kindCounts() } }
    val busy = lib.loading || repo.liveFetching || lib.counting.isNotEmpty()
    val st = remember(lib.size, lib.totalsVer, lib.version) { lib.status() }
    fun part(name: String, have: Int, all: Int) = "$name %,d".format(have) + if (all > have) " / %,d".format(all) else ""
    return (if (busy) "⟳ " else "") + part("Movies", kinds.first, st.moviesTotal) + "  ·  " + part("Shows", kinds.second, st.seriesTotal) + "  ·  Channels %,d".format(repo.channels.size)
}
