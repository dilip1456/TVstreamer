package tv.tvstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadProgressTest {
    private fun s(
        emptyList: Boolean = true,
        loading: Boolean = true,
        stopped: Boolean = false,
        title: String = FirstLoad.TITLE_CHANNELS,
        message: String = FirstLoad.FIRST_LOAD_HINT,
        detail: String = "Reading the channel list",
        fraction: Float? = null,
        mode: LoadProgress.Mode = LoadProgress.Mode.AUTO,
    ) = LoadProgress.of(emptyList, loading, stopped, title, message, detail, fraction, mode)

    @Test fun emptyListWhileLoadingShowsAPanelWithStopAndBackground() {
        val st = s()
        assertTrue(st.panel)
        assertTrue(st.canStop)
        assertTrue(st.canBackground)
        assertEquals("", st.pill)
        assertEquals("Stop", LoadProgress.STOP)
        assertEquals("Load in Background", LoadProgress.BACKGROUND)
    }

    @Test fun loadInBackgroundHidesThePanelAndShowsAPill() {
        val st = s(mode = LoadProgress.Mode.BACKGROUND)
        assertFalse(st.panel)
        assertFalse(st.canStop)
        assertEquals("Reading the channel list", st.pill)
    }

    @Test fun alreadyHasContentShowsAPillNotAPanel() {
        val st = s(emptyList = false, detail = "Page 3 of 12 · 840 titles")
        assertFalse(st.panel)
        assertEquals("Page 3 of 12 · 840 titles", st.pill)
    }

    @Test fun stopOnAnEmptyListKeepsWhatLoadedAndOffersResume() {
        val st = s(loading = false, stopped = true)
        assertTrue(st.panel)
        assertTrue(st.stopped)
        assertFalse(st.canStop)
        assertEquals(FirstLoad.TITLE_STOPPED, st.title)
        assertTrue(st.message.contains("already loaded"))
    }

    @Test fun stopWhileARequestWindsDownStillShowsResume() {
        val st = s(loading = true, stopped = true, mode = LoadProgress.Mode.STOPPED)
        assertTrue(st.panel)
        assertTrue(st.stopped)
        assertFalse(st.canStop)
        assertEquals("", st.pill)
    }

    @Test fun stopWithContentOnScreenShowsNoPanelAndNoPill() {
        val st = s(emptyList = false, loading = true, stopped = true, mode = LoadProgress.Mode.STOPPED)
        assertFalse(st.panel)
        assertEquals("", st.pill)
    }

    @Test fun neverBlankWhileLoadingOnAnEmptyList() {
        for (m in LoadProgress.Mode.values()) {
            val st = s(loading = true, stopped = m == LoadProgress.Mode.STOPPED, mode = m)
            assertTrue("$m shows a panel or a pill", st.panel || st.pill.isNotEmpty())
        }
    }

    @Test fun nothingInFlightHidesBoth() {
        val st = s(emptyList = false, loading = false)
        assertFalse(st.panel)
        assertEquals("", st.pill)
    }

    @Test fun labelsHaveNoBrackets() {
        for (n in listOf(LoadProgress.STOP, LoadProgress.BACKGROUND, LoadProgress.RESUME)) {
            assertFalse(n.any { it in "()[]{}" })
        }
    }
}
