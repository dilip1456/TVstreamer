package tv.tvstreamer

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CertsTest {
    @Test fun adultCertifications() {
        for (c in listOf("R", "NC-17", "TV-MA", "X", "18")) assertTrue(c, Certs.isAdultCert(c))
        for (c in listOf("PG-13", "PG", "G", "TV-14", "TV-PG", "", "NR")) assertFalse(c, Certs.isAdultCert(c))
    }
    @Test fun picksUsCertification() {
        val movie = JSONArray("""[{"iso_3166_1":"GB","release_dates":[{"certification":"18"}]},{"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"R"}]}]""")
        assertEquals("R", Certs.pickMovie(movie))
        val tv = JSONArray("""[{"iso_3166_1":"DE","rating":"16"},{"iso_3166_1":"US","rating":"TV-MA"}]""")
        assertEquals("TV-MA", Certs.pickTv(tv))
        assertEquals("", Certs.pickTv(JSONArray("[]")))
    }
    @Test fun suggestiveTitles() {
        assertTrue(AdultContent.suggestive("Dark Desire S02"))
        assertTrue(AdultContent.suggestive("Erotic Tales"))
        assertFalse(AdultContent.suggestive("Finding Nemo"))
        assertFalse(AdultContent.suggestive("Desirable Homes"))
    }
}

class PrivateCurationTest {
    @org.junit.Test fun removedTitleLeavesPrivateAndComesBack() {
        val i = Item("vod", "k1", "Dark Desire S02", "cmd", "c", -1, false)
        AdultContent.off = emptySet(); AdultContent.marks = emptySet()
        org.junit.Assert.assertTrue(AdultContent.priv(i, false))
        AdultContent.off = setOf(i.key)
        org.junit.Assert.assertFalse(AdultContent.priv(i, false))
        org.junit.Assert.assertFalse(AdultContent.hard(i, false))
        AdultContent.off = emptySet()
    }
}
