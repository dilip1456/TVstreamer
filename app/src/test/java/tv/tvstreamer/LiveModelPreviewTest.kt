package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModelPreviewTest {
    private fun ch(id: String, cat: String, num: Int = id.toIntOrNull() ?: 1) =
        Item("itv", id, "Ch $id", "cmd", cat, num, false)

    @Test fun showsCategoriesAndChannelsWithoutWaitingForTheFullIndex() {
        val cats = listOf(Cat("10", "News", false), Cat("20", "Sports", false))
        val channels = listOf(ch("1", "10"), ch("2", "10"), ch("3", "20"))
        val i = LiveInputs(channels, cats, emptyList(), emptySet(), false, null, emptyMap(), LiveModes.DEFAULT, FolderSet(), LiveModes.View.ALL)
        val m = LiveModel.preview(i)
        assertEquals(3, m.rows.size)
        assertTrue(m.tree.any { it.label == "News" && it.count == 2 })
        assertTrue(m.tree.any { it.label == "Sports" && it.count == 1 })
    }

    @Test fun emptyChannelsStillListCategoriesWithZeroCounts() {
        val cats = listOf(Cat("10", "News", false))
        val i = LiveInputs(emptyList(), cats, emptyList(), emptySet(), false, null, emptyMap(), LiveModes.DEFAULT, FolderSet(), LiveModes.View.ALL)
        val m = LiveModel.preview(i)
        assertEquals(0, m.rows.size)
        assertEquals(1, m.tree.size)
        assertEquals("News", m.tree[0].label)
        assertEquals(0, m.tree[0].count)
    }
}
