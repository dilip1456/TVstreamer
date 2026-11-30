package tv.tvstreamer

/**
 * Channel / catalog loading UI (1.99.8): a blocking panel when the list is still empty,
 * or a small top-bar pill once the user can browse. Stop keeps whatever has arrived;
 * Load in Background hides the panel and lets the same gentle fetch continue.
 */
object LoadProgress {
    const val STOP = "Stop"
    const val BACKGROUND = "Load in Background"
    const val RESUME = "Resume"

    enum class Mode { AUTO, BACKGROUND, STOPPED }

    data class State(
        val panel: Boolean,
        val pill: String = "",
        val title: String = "",
        val message: String = "",
        val detail: String = "",
        val fraction: Float? = null,
        val canStop: Boolean = false,
        val canBackground: Boolean = false,
        val stopped: Boolean = false,
    )

    /**
     * @param emptyList nothing on screen yet (no saved channels / no catalog rows)
     * @param loading a channel or catalog fetch is in flight
     * @param mode the user's Stop / Load in Background choice
     */
    fun of(
        emptyList: Boolean,
        loading: Boolean,
        stopped: Boolean,
        title: String,
        message: String,
        detail: String,
        fraction: Float?,
        mode: Mode,
    ): State {
        val canStop = loading && mode != Mode.STOPPED
        val hidePanel = mode == Mode.BACKGROUND || (!emptyList && loading)
        val panel = when {
            mode == Mode.BACKGROUND -> false
            stopped && !loading && emptyList -> true
            canStop && emptyList && mode != Mode.BACKGROUND -> true
            !loading && emptyList && stopped -> true
            else -> false
        }
        val pill = when {
            !loading -> ""
            mode == Mode.BACKGROUND || hidePanel -> pillText(detail, title)
            else -> ""
        }
        return State(
            panel = panel,
            pill = pill,
            title = if (stopped && !loading) FirstLoad.TITLE_STOPPED else title,
            message = if (stopped && !loading)
                "Whatever has already loaded is kept. Press Resume to continue, or open Settings."
            else message,
            detail = detail,
            fraction = fraction,
            canStop = canStop && panel,
            canBackground = canStop && panel,
            stopped = stopped && !loading,
        )
    }

    /** Short status for the top-bar pill; empty when there is nothing to say. */
    fun pillText(detail: String, title: String): String {
        val d = detail.trim()
        if (d.isNotEmpty()) return d
        return title.trim()
    }

    /** Channel fetch or catalog fetch (or both) is running. */
    fun inFlight(liveFetching: Boolean, catalogLoading: Boolean): Boolean = liveFetching || catalogLoading
}
