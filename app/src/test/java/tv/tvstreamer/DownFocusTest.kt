package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownFocusTest {
    @Test fun prefersHeroThenRowsThenPlaceholder() {
        assertEquals(DownFocus.Target.HERO, DownFocus.target(hasHero = true, hasRows = true))
        assertEquals(DownFocus.Target.HERO, DownFocus.target(hasHero = true, hasRows = false))
        assertEquals(DownFocus.Target.FIRST_ROW, DownFocus.target(hasHero = false, hasRows = true))
        assertEquals(DownFocus.Target.PLACEHOLDER, DownFocus.target(hasHero = false, hasRows = false))
    }

    @Test fun movesToContentOnlyFromThePlaceholder() {
        assertTrue(DownFocus.shouldMoveToContent(placeholderFocused = true, topBarFocused = false))
        assertFalse(DownFocus.shouldMoveToContent(placeholderFocused = true, topBarFocused = true))
        assertFalse(DownFocus.shouldMoveToContent(placeholderFocused = false, topBarFocused = false))
        assertFalse(DownFocus.shouldMoveToContent(placeholderFocused = false, topBarFocused = true))
    }
}
