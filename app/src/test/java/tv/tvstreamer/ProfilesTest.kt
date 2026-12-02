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

    @Test fun everyPreferenceIsPerProfile() {
        val k = ProfilePrefs.SHARED_KEYS
        assertTrue("adult_marks" in k)
        for (own in listOf("theme", "update_mode", "keymap", "langs_live", "langs_movies", "langs_series", "resume", "recent", "fav_ch", "hidden", "live_nav_type", "bar_pos", "refresh_policy"))
            assertFalse("$own must stay per profile", own in k)
    }

    @Test fun portalAdultRules() {
        assertTrue(AdultContent.ageAdult("R")); assertTrue(AdultContent.ageAdult("NC-17")); assertTrue(AdultContent.ageAdult("18+")); assertTrue(AdultContent.ageAdult("18"))
        assertFalse(AdultContent.ageAdult("PG-13")); assertTrue(AdultContent.ageAdult("TV-MA")); assertFalse(AdultContent.ageAdult("TV-14")); assertFalse(AdultContent.ageAdult(""))
        assertTrue(AdultContent.titleAdult("Adult Movies")); assertTrue(AdultContent.titleAdult("XXX 18+")); assertFalse(AdultContent.titleAdult("Sports"))
        assertTrue(AdultContent.portalAdult("", "Drama, Erotic", false)); assertTrue(AdultContent.portalAdult("", "", true)); assertFalse(AdultContent.portalAdult("PG", "Drama", false))
    }

    @Test fun markedTitlesAreAdult() {
        val i = Item("vod", "9", "Dark Desire", "c", "1", 0, false)
        assertFalse(i.isAdult)
        AdultContent.marks = setOf("vod:9"); assertTrue(i.isAdult); AdultContent.marks = emptySet()
        assertTrue(i.copy(adult = true).isAdult); assertTrue(i.copy(locked = true).isAdult)
    }

    @Test fun profilesRideTheSyncJournal() {
        val l = SyncLocal(profiles = mapOf("main" to "{\"id\":\"main\"}", "p2" to "{\"id\":\"p2\"}"))
        val flat = SyncCodec.flatten(l)
        assertTrue(flat.containsKey("profile/p2"))
        val back = SyncCodec.unflatten(flat.mapValues { SyncEntry(1L, it.value) })
        assertEquals(l.profiles, back.profiles)
    }
}
