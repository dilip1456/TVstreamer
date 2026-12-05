package tv.tvstreamer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Home rows the user hid with a row's ⋮ / Menu > "Hide this category". Kept in the synced hidden set as
 * "row:<tab>|<row key>\t<title>" (the title only for the restore list), next to hidden portal categories ("vod:<id>").
 */
object HomeHide {
    const val PREFIX = "row:"

    fun entry(tab: String, rowKey: String, title: String) = "$PREFIX$tab|$rowKey\t${title.replace('\t', ' ').take(60)}"
    fun id(entry: String) = entry.substringBefore('\t')
    fun title(entry: String) = entry.substringAfter('\t', "").ifEmpty { id(entry).substringAfter('|') }
    fun tab(entry: String) = id(entry).removePrefix(PREFIX).substringBefore('|')

    /** Ids of hidden rows ("row:<tab>|<key>") from the hidden set. */
    fun ids(hidden: Set<String>): Set<String> = hidden.filter { it.startsWith(PREFIX) }.map(::id).toSet()
    fun isHidden(hidden: Set<String>, tab: String, rowKey: String) = "$PREFIX$tab|$rowKey" in ids(hidden)
    fun entries(hidden: Set<String>): List<String> = hidden.filter { it.startsWith(PREFIX) }.sortedBy { title(it).lowercase() }

    fun tabLabel(tab: String) = when (tab) { "home" -> "Home"; "movies" -> "Movies"; "series" -> "Series"; else -> tab.replaceFirstChar { it.uppercase() } }
}


