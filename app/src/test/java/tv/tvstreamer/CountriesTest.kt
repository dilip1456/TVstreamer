package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CountriesTest {
    @Test fun readsCodesFromCategories() {
        assertEquals("United States", Countries.of("US| News", "CNN"))
        assertEquals("United Kingdom", Countries.of("[UK] Sports", "Sky"))
        assertEquals("India", Countries.of("IN - Movies", "Zee"))
        assertEquals("", Countries.of("Sports", "ESPN"))
    }
    @Test fun filterKeepsUnknownAndEmptyMeansAll() {
        assertTrue(Countries.ok("India", null)); assertTrue(Countries.ok("India", emptySet()))
        assertTrue(Countries.ok("", setOf("Canada"))); assertTrue(Countries.ok("Canada", setOf("Canada")))
        assertFalse(Countries.ok("India", setOf("Canada")))
    }
}
