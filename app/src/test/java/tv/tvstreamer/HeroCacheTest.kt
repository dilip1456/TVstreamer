package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroCacheTest {
    private fun item(id: String, name: String, img: String = "http://x/$id.jpg") =
        Item("vod", id, name, "/media/$id.mpg", "1", 0, false, img = img)

    @Test fun roundTripKeepsKeysNamesAndImages() {
        val picks = listOf(HeroPick(item("1", "One"), item("1", "One"), 0, 0), HeroPick(item("2", "Two"), item("2", "Two"), 0, 0))
        val back = HeroCache.decode(HeroCache.encode(picks))
        assertEquals(listOf("vod:1", "vod:2"), back.map { it.show.key })
        assertEquals("One", back[0].show.name)
        assertEquals("http://x/1.jpg", back[0].show.img)
    }

    @Test fun emptyAndBrokenInput() {
        assertTrue(HeroCache.decode("{}").isEmpty())
        assertTrue(HeroCache.decode("{\"items\":[]}").isEmpty())
    }
}
