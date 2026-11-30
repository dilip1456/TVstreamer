package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Test

class HeroArtTest {
    @Test fun shrinksLargeTmdbPaths() {
        assertEquals("https://image.tmdb.org/t/p/w780/x.jpg", HeroArt.quickUrl("https://image.tmdb.org/t/p/w1280/x.jpg"))
        assertEquals("https://image.tmdb.org/t/p/w780/x.jpg", HeroArt.quickUrl("https://image.tmdb.org/t/p/original/x.jpg"))
        assertEquals("https://cdn.example/p.jpg", HeroArt.quickUrl("https://cdn.example/p.jpg"))
    }

    @Test fun firstUrlPrefersCachedBackdropThenPoster() {
        assertEquals("https://x/w780/a.jpg", HeroArt.firstUrl("https://x/w1280/a.jpg", "https://x/p.jpg"))
        assertEquals("https://x/p.jpg", HeroArt.firstUrl("", "https://x/p.jpg"))
        assertEquals("", HeroArt.firstUrl(null, ""))
    }
}
