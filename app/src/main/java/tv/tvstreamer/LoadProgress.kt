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
        // Stopped: nothing in flight, or the user pressed Stop and a request is still winding down in the background
        val halted = stopped && (!loading || mode == Mode.STOPPED)
        val canStop = loading && !halted && mode != Mode.STOPPED
        // A blocking panel only while the screen has nothing to show, and never after Load in Background
        val panel = mode != Mode.BACKGROUND && emptyList && (canStop || halted)
        // Something is loading, the user can browse, and no panel is covering it: a small pill instead
        val pill = if (loading && !halted && !panel) pillText(detail, title) else ""
        return State(
            panel = panel,
            pill = pill,
            title = if (halted) FirstLoad.TITLE_STOPPED else title,
            message = if (halted) "Whatever has already loaded is kept. Press Resume to continue, or open Settings." else message,
            detail = detail,
            fraction = fraction,
            canStop = canStop && panel,
            canBackground = canStop && panel,
            stopped = halted && panel,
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
