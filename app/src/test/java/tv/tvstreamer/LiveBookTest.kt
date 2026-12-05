package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveBookTest {
    private fun ch(id: String, cat: String, num: Int, locked: Boolean = false) =
        Item("itv", id, "Ch$id", "cmd$id", cat, num, locked)

    private val cats = listOf(Cat("1", "News", false), Cat("2", "Sports", false), Cat("3", "Adult", true))
    private val all = listOf(ch("a", "1", 5), ch("b", "1", 2), ch("c", "2", 1), ch("d", "3", 1, true))
    private val info = mapOf(all[0].key to ChInfo(LiveKind.NEWS, "English"), all[1].key to ChInfo(LiveKind.NEWS, "English"),
        all[2].key to ChInfo(LiveKind.SPORTS, "English"), all[3].key to ChInfo(LiveKind.ADULT, "English"))

    private fun book(hidden: Set<String> = emptySet(), folders: FolderSet = FolderSet(), adult: Boolean = false) =
        LiveBook.build(all, cats, emptyList(), hidden, adult, null, info, folders)

    @Test fun listedByRealTypeAndAdultHidden() {
        val b = book()
        assertEquals(listOf("type:News", "type:Sports"), b.entries.map { it.id })
        assertEquals(setOf("a", "b"), b.channelsOf("type:News").map { it.id }.toSet())
    }

    @Test fun adultProfileShowsOnlyLocked() {
        assertEquals(listOf("type:Adult"), book(adult = true).entries.map { it.id })
    }

    @Test fun hiddenChannelAndCategoryAreLeftOut() {
        val b = book(hidden = setOf("ch:itv:a", "itv:2"))
        assertEquals(listOf("type:News"), b.entries.map { it.id })
        assertEquals(listOf("b"), b.channelsOf("type:News").map { it.id })
    }

    @Test fun startsAtLastCategory() {
        val b = book()
        assertEquals("type:Sports", LiveBook.start(b, "type:Sports")?.id)
        assertEquals("type:News", LiveBook.start(b, "gone")?.id)
    }

    @Test fun favouritesListedOnceAndFirst() {
        val b = book(folders = FolderSet().add("My", listOf(all[0], all[0], all[3])))
        assertEquals("fav", b.entries.first().id)
        assertEquals(listOf("a"), b.channelsOf(LiveBook.FAV).map { it.id })
        assertNull(b.find("nope"))
    }

    @Test fun duplicateChannelsAreListedOnce() {
        val dup = listOf(ch("a", "1", 5), ch("a", "1", 5), ch("b", "1", 2))
        val b = LiveBook.build(dup, cats, emptyList(), emptySet(), false, null, info, FolderSet())
        assertEquals(2, b.channelsOf("type:News").size)
        assertEquals(2, b.entries.first().count)
    }
}
