package tv.tvstreamer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Filter for a list of titles: picture quality, language and release years ("" = any). */
data class TitleFilter(val quality: String = "", val lang: String = "", val years: String = "") {
    val active: Boolean get() = quality.isNotEmpty() || lang.isNotEmpty() || years.isNotEmpty()
    fun label(): String = listOf(quality, lang, years).filter { it.isNotEmpty() }.joinToString(" · ")
}

object TitleFilters {
    val qualities = listOf("4K", "HD", "SD")
    val yearChoices = listOf("This year", "Last 3 years", "Last 5 years", "2020s", "2010s", "2000s", "Before 2000")

    fun qualityOf(i: Item): String = when { i.parsed.rank >= 6 -> "4K"; i.parsed.rank >= 4 -> "HD"; else -> "SD" }

    /** The release year range of a choice, for the current [year]. */
    private fun range(choice: String, year: Int): IntRange = when (choice) {
        "This year" -> year..year + 1
        "Last 3 years" -> (year - 2)..year + 1
        "Last 5 years" -> (year - 4)..year + 1
        "2020s" -> 2020..2029
        "2010s" -> 2010..2019
        "2000s" -> 2000..2009
        "Before 2000" -> 1..1999
        else -> 0..Int.MAX_VALUE
    }

    fun keep(lib: Library, g: Group, f: TitleFilter): Boolean {
        if (!f.active) return true
        if (f.quality.isNotEmpty() && g.items.none { qualityOf(it) == f.quality }) return false
        if (f.lang.isNotEmpty() && lib.itemLang(g.best) != f.lang) return false
        if (f.years.isNotEmpty()) {
            val y = lib.releaseOf(g.best) / 10000
            if (y <= 0 || y !in range(f.years, java.util.Calendar.getInstance().get(java.util.Calendar.YEAR))) return false
        }
        return true
    }
}

/** "Filter by": its own popup. Pick what to filter on, then the value; Clear filters resets all three. */
@Composable
fun FilterDialog(cards: List<Group>, lib: Library, cur: TitleFilter, onChange: (TitleFilter) -> Unit, onClose: () -> Unit) {
    var step by remember { mutableStateOf("") }
    fun mark(on: Boolean) = if (on) "✓  " else ""
    when (step) {
        "q" -> {
            val n = TitleFilters.qualities.associateWith { q -> cards.count { g -> g.items.any { TitleFilters.qualityOf(it) == q } } }
            ChoiceDialog("Picture quality", buildList {
                add((mark(cur.quality.isEmpty()) + "Any") to { onChange(cur.copy(quality = "")); onClose() })
                TitleFilters.qualities.forEach { q -> add((mark(cur.quality == q) + "$q  (${n[q]})") to { onChange(cur.copy(quality = q)); onClose() }) }
            }, focusKey = "filter-q", onClose = { step = "" })
        }
        "l" -> {
            val langs = cards.groupingBy { lib.itemLang(it.best) }.eachCount().toList().sortedByDescending { it.second }
            ChoiceDialog("Language", buildList {
                add((mark(cur.lang.isEmpty()) + "Any") to { onChange(cur.copy(lang = "")); onClose() })
                langs.forEach { (l, c) -> add((mark(cur.lang == l) + "$l  ($c)") to { onChange(cur.copy(lang = l)); onClose() }) }
            }, focusKey = "filter-l", onClose = { step = "" })
        }
        "y" -> ChoiceDialog("Release year", buildList {
            add((mark(cur.years.isEmpty()) + "Any") to { onChange(cur.copy(years = "")); onClose() })
            TitleFilters.yearChoices.forEach { y -> add((mark(cur.years == y) + y) to { onChange(cur.copy(years = y)); onClose() }) }
        }, focusKey = "filter-y", onClose = { step = "" })
        else -> ChoiceDialog("Filter by", buildList {
            add("Picture quality: ${cur.quality.ifEmpty { "Any" }}" to { step = "q" })
            add("Language: ${cur.lang.ifEmpty { "Any" }}" to { step = "l" })
            add("Release year: ${cur.years.ifEmpty { "Any" }}" to { step = "y" })
            if (cur.active) add("Clear filters" to { onChange(TitleFilter()); onClose() })
        }, focusKey = "filter", onClose = onClose)
    }
}
