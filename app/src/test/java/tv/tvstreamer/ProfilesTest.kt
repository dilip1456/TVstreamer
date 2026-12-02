package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilesTest {
    @Test fun hashIsSaltedAndStable() {
        assertEquals(ProfileHash.of("a", "1234"), ProfileHash.of("a", "1234"))
        assertFalse(ProfileHash.of("a", "1234") == ProfileHash.of("b", "1234"))
        assertEquals(64, ProfileHash.of("a", "1234").length)
    }

    @Test fun builtInPhraseMatchesAnyCaseAndSpaces() {
        val h = { t: String -> ProfileHash.of(ProfileHash.PHRASE_SALT, ProfileHash.norm(t)) == ProfileHash.PHRASE_DEFAULT }
        assertTrue(h("milf")); assertTrue(h("  MiLf ")); assertFalse(h("mil")); assertFalse(h(""))
    }

    @Test fun lockoutStartsAfterFiveMisses() {
        assertEquals(0L, PinLock.waitMs(4))
        assertEquals(30_000L, PinLock.waitMs(5))
        assertEquals(60_000L, PinLock.waitMs(6))
        assertEquals(600_000L, PinLock.waitMs(40))
        assertEquals(10_000L, PinLock.remainingMs(5, 0L, 20_000L))
        assertEquals(0L, PinLock.remainingMs(5, 0L, 40_000L))
    }

    @Test fun adultIsOnlyTheHiddenId() {
        assertTrue(ProfileIds.isAdult("adult")); assertFalse(ProfileIds.isAdult("main")); assertFalse(ProfileIds.isAdult("p2"))
    }

    @Test fun onlyDeviceSettingsAreShared() {
        val k = ProfilePrefs.SHARED_KEYS
        assertTrue("update_mode" in k && "keymap" in k)
        for (own in listOf("theme", "langs_live", "langs_movies", "langs_series", "resume", "recent", "fav_ch", "hidden", "live_nav_type", "bar_pos"))
            assertFalse("$own must stay per profile", own in k)
    }
}
