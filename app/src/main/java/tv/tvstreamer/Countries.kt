package tv.tvstreamer

/** Country of a live channel, read from the portal category ("US| News", "[UK] Sports") or the channel name. "" = unknown. */
object Countries {
    private val CODES = mapOf(
        "US" to "United States", "USA" to "United States", "UK" to "United Kingdom", "GB" to "United Kingdom", "CA" to "Canada", "IN" to "India",
        "PK" to "Pakistan", "AU" to "Australia", "NZ" to "New Zealand", "AE" to "UAE", "SA" to "Saudi Arabia", "FR" to "France", "DE" to "Germany",
        "ES" to "Spain", "IT" to "Italy", "PT" to "Portugal", "BR" to "Brazil", "MX" to "Mexico", "TR" to "Turkey", "NL" to "Netherlands",
        "BD" to "Bangladesh", "LK" to "Sri Lanka", "NP" to "Nepal", "PH" to "Philippines", "AR" to "Argentina", "IE" to "Ireland", "PL" to "Poland",
        "RU" to "Russia", "GR" to "Greece", "SE" to "Sweden", "NO" to "Norway", "DK" to "Denmark", "EG" to "Egypt", "IR" to "Iran", "AF" to "Afghanistan"
    )
    private val NAMES = CODES.values.toSet().associateBy { it.lowercase() } + mapOf("usa" to "United States", "america" to "United States", "britain" to "United Kingdom")
    private val LEAD = Regex("^[\\s\\[(]*([A-Za-z]{2,3})[\\s\\])]*[|:\\-–/]")
    private val BRACKET = Regex("[\\[(]([A-Za-z]{2,3})[\\])]")

    fun of(category: String, name: String): String {
        for (s in listOf(category, name)) {
            LEAD.find(s)?.groupValues?.get(1)?.uppercase()?.let { c -> CODES[c]?.let { return it } }
            BRACKET.find(s)?.groupValues?.get(1)?.uppercase()?.let { c -> CODES[c]?.let { return it } }
        }
        val low = " " + category.lowercase() + " "
        NAMES.entries.firstOrNull { low.contains(" ${it.key} ") }?.let { return it.value }
        return ""
    }

    /** Empty selection = every country; unknown-country channels are always kept. */
    fun ok(country: String, selected: Set<String>?): Boolean = selected.isNullOrEmpty() || country.isEmpty() || country in selected
}
