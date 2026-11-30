package tv.tvstreamer

import org.junit.Assert.*
import org.junit.Test

class BigPagesTest {
    private fun make(saved: Array<String?> = arrayOf(null), portal: String = "p1") =
        BigPages({ portal }, { saved[0] }, { saved[0] = it })

    @Test fun asksOnlyForTheFirstPageOfAFreshCategory() {
        val b = make()
        assertTrue(b.ask("10", 1, fresh = true))
        assertFalse(b.ask("10", 1, fresh = false))
        assertFalse(b.ask("10", 2, fresh = false))
    }

    @Test fun honouredPortalKeepsBigPagesForThatCategoryOnly() {
        val b = make()
        b.learn("10", returned = 480, own = 14, total = 480)
        assertTrue(b.ask("10", 2, fresh = false))        // started big: continues big
        assertTrue(b.ask("11", 1, fresh = true))         // other fresh categories ask big
        assertFalse(b.ask("11", 2, fresh = false))       // a category started small is never switched
    }

    @Test fun ignoredPortalIsNeverAskedAgain() {
        val b = make()
        b.learn("10", returned = 14, own = 14, total = 300)
        assertFalse(b.ask("11", 1, fresh = true))
    }

    @Test fun smallCategoryProvesNothing() {
        val b = make()
        b.learn("10", returned = 9, own = 14, total = 9)
        assertTrue(b.ask("11", 1, fresh = true))
    }

    @Test fun refreshNeverUsesBigPages() {
        val b = make()
        b.learn("10", returned = 480, own = 14, total = 480)
        assertFalse(b.ask("10", 1, fresh = false, allowBig = false))
    }

    @Test fun rememberedPerPortal() {
        val saved = arrayOf<String?>(null)
        make(saved).learn("10", returned = 200, own = 14, total = 200)
        assertTrue(make(saved).ask("10", 2, fresh = false))          // after a restart
        assertFalse(make(saved, portal = "other").ask("10", 2, fresh = false))   // another portal starts over
    }
}
