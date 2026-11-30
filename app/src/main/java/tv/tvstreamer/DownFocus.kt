package tv.tvstreamer

/**
 * Where Down from the top bar should land, and when focus may move onto real content
 * after a placeholder (1.99.8). Pure logic, so it can be unit-tested without Compose.
 *
 * Down must always have a target, even while the hero and rows are still loading: a
 * focusable placeholder. When real content appears, focus moves to it only if it is
 * still on that placeholder — never if the user has gone back to the top bar or elsewhere.
 */
object DownFocus {
    enum class Target { HERO, FIRST_ROW, PLACEHOLDER }

    /** Prefer the hero, then the first row, otherwise the loading placeholder. */
    fun target(hasHero: Boolean, hasRows: Boolean): Target = when {
        hasHero -> Target.HERO
        hasRows -> Target.FIRST_ROW
        else -> Target.PLACEHOLDER
    }

    /**
     * After real content is composed, request focus on it only when the placeholder
     * still holds focus. Leave the user alone if they are on the top bar or another item.
     */
    fun shouldMoveToContent(placeholderFocused: Boolean, topBarFocused: Boolean): Boolean =
        placeholderFocused && !topBarFocused
}
