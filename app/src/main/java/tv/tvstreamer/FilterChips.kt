package tv.tvstreamer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Small All / Selected / Hidden buttons for lists with ticks (2.0). [which] is 0 = all, 1 = selected, 2 = hidden. */
object TickFilter {
    const val ALL = 0
    const val SELECTED = 1
    const val HIDDEN = 2

    /** The keys to keep for [which] (null = keep everything), decided once per click so a row you untick does not jump away. */
    fun keep(which: Int, all: Collection<String>, isOn: (String) -> Boolean): Set<String>? = when (which) {
        SELECTED -> all.filter { isOn(it) }.toSet()
        HIDDEN -> all.filter { !isOn(it) }.toSet()
        else -> null
    }
}

@Composable
fun FilterChips(which: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier, hiddenLabel: String = "Hidden") {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PillButton("All", { onPick(TickFilter.ALL) }, selected = which == TickFilter.ALL, compact = true, size = Ts.SECONDARY)
        PillButton("Selected", { onPick(TickFilter.SELECTED) }, selected = which == TickFilter.SELECTED, compact = true, size = Ts.SECONDARY)
        PillButton(hiddenLabel, { onPick(TickFilter.HIDDEN) }, selected = which == TickFilter.HIDDEN, compact = true, size = Ts.SECONDARY)
    }
}
