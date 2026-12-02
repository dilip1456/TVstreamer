package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveBookTest {
    private fun ch(id: String, cat: String, num: Int, locked: Boolean = false) =
        Item("itv", id, "Ch$id", "cmd$id", cat, num, locked)

    private val cats = listOf(Cat("1", "News", false), Cat("2", "Sports", false), Cat("3", "Adult", true))
    private val all = listOf(ch("a", "1", 5), ch("b", "1", 2), ch("c", "2", 1), ch("d", "3", 1, true))

    private fun book(hidden: Set<String> = emptySet(), folders: FolderSet = FolderSet(), recent: List<Item> = emptyList(), adult: Boolean = false) =
        LiveBook.build(all, cats, emptyList(), hidden, adult, null, emptyMap(), folders, recent)

    @Test fun categoriesSortedByNumberAndAdultHidden() {
        val b = book()
        assertEquals(listOf("cat:1", "cat:2"), b.entries.map { it.id })
        assertEquals(listOf("b", "a"), b.channelsOf("cat:1").map { it.id })
    }

    @Test fun adultProfileShowsOnlyLocked() {
        assertEquals(listOf("cat:3"), book(adult = true).entries.map { it.id })
    }

    @Test fun hiddenChannelAndCategoryAreLeftOut() {
        val b = book(hidden = setOf("ch:itv:a", "itv:2"))
        assertEquals(listOf("cat:1"), b.entries.map { it.id })
        assertEquals(listOf("b"), b.channelsOf("cat:1").map { it.id })
    }

    @Test fun favouritesFirstAndStartsThere() {
        val f = FolderSet().create("Mine").add("Mine", listOf(all[2]))
        val b = book(folders = f)
        assertEquals("fav:Mine", b.entries.first().id)
        assertEquals("fav:Mine", LiveBook.start(b, "cat:1")?.id)
    }

    @Test fun startsAtLastCategoryWithoutFavourites() {
        val b = book()
        assertEquals("cat:2", LiveBook.start(b, "cat:2")?.id)
        assertEquals("cat:1", LiveBook.start(b, "gone")?.id)
    }

    @Test fun recentListedOnce() {
        val b = book(recent = listOf(all[0], all[0], all[3]))
        assertEquals(listOf("a"), b.channelsOf(LiveBook.RECENT).map { it.id })
        assertNull(b.find("nope"))
    }

    @Test fun duplicateChannelsAreListedOnce() {
        val dup = listOf(ch("a", "1", 5), ch("a", "1", 5), ch("b", "1", 2))
        val b = LiveBook.build(dup, cats, emptyList(), emptySet(), false, null, emptyMap(), FolderSet(), emptyList())
        assertEquals(listOf("b", "a"), b.channelsOf("cat:1").map { it.id })
        assertEquals(2, b.entries.first().count)
    }
}
