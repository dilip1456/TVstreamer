package tv.tvstreamer

/**
 * Hero image helpers (1.99.8): show a smaller backdrop first (or the poster) so the banner
 * paints from cache without waiting for a full-size or TMDB download.
 */
object HeroArt {
    /** Prefer a mid-size TMDB / similar URL so the first decode is cheap. */
    fun quickUrl(url: String): String {
        if (url.isEmpty()) return url
        return url
            .replace("/w1280", "/w780")
            .replace("/w1920", "/w780")
            .replace("/original", "/w780")
    }

    /** Full-size backdrop for the big banner: a stored TMDB w780 / w500 URL is upgraded to w1280 so it stays sharp. */
    fun sharpUrl(url: String): String = url.trim()
        .replace("/w780/", "/w1280/").replace("/w500/", "/w1280/").replace("/w300/", "/w1280/")

    /** Backdrop if we already have one; otherwise the poster, so the hero is never a blank box. */
    fun firstUrl(backdrop: String?, poster: String): String {
        val b = backdrop?.trim().orEmpty()
        if (b.isNotEmpty()) return quickUrl(b)
        return quickUrl(poster)
    }
}
