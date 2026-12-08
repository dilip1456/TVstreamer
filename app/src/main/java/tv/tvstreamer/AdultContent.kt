package tv.tvstreamer

/**
 * Sensitive / password-controlled content filter.
 *
 * [showAdult] = true  → "sensitive only" mode: lists show ONLY locked titles and channels.
 * [showAdult] = false → normal mode: locked titles and channels are hidden from lists.
 * Playing a locked item still goes through [Repo.gate].
 */
object AdultContent {
    /** Keys of titles and channels the owner moved to adult mode (device wide, set by Repo). */
    @Volatile var marks: Set<String> = emptySet()
    /** Titles the owner removed from Private mode: never private, whatever the portal or ratings say. */
    @Volatile var off: Set<String> = emptySet()

    /** What the normal lists hide: locked, flagged by the portal, or moved to adult mode (unless the owner removed it). */
    fun hard(i: Item, catLocked: Boolean): Boolean = i.key !in off && (i.isAdult || catLocked)
    /** What Private mode lists: the above, plus titles rated R / NC-17 / TV-MA and titles that sound adult. */
    fun priv(i: Item, catLocked: Boolean): Boolean = hard(i, catLocked) || (i.key !in off && (Certs.adult(i) || (suggestive(i.name) && !ratedSafe(i))))

    /** A title whose age rating is known and is not R / NC-17 / TV-MA: a sexy sounding name alone never puts it in Private. */
    private fun ratedSafe(i: Item): Boolean { val c = Certs.certOf(i); return c.isNotEmpty() && !Certs.isAdultCert(c) }

    private val CAT_WORDS = Regex("""\b(adult|adults|xxx|porn|erotic|erotica|sex|18\+|\+18)\b""", RegexOption.IGNORE_CASE)
    private val GENRE_WORDS = Regex("""\b(adult|xxx|porn|erotic|erotica|18\+)\b""", RegexOption.IGNORE_CASE)

    /** A category whose name says adult. */
    fun titleAdult(title: String): Boolean = CAT_WORDS.containsMatchIn(title)

    private val SUGGESTIVE = Regex(
        """\b(erotic\w*|sexy|sexual\w*|sex tape|sex education|nude|nudes|naked|porn\w*|xxx|seduc\w*|seduction|lust\w*|desire|desires|fetish\w*|stripper\w*|escort\w*|playboy|uncensored|uncut|kamasutra|kama sutra|18\+|adults? only|hentai|orgy|mistress|forbidden love)\b""",
        RegexOption.IGNORE_CASE)

    /** A title whose name sounds adult. Only used to list it in Private mode as well; it never hides it from the normal lists. */
    fun suggestive(title: String): Boolean = title.isNotEmpty() && SUGGESTIVE.containsMatchIn(title)

    /** Age or rating text the portal gives (R, TV-MA, NC-17, X, 18, 18+). Everything below that, PG-13 included, stays normal. */
    fun ageAdult(age: String): Boolean {
        val a = age.trim().uppercase().replace(" ", "")
        if (a.isEmpty()) return false
        if (a in setOf("R", "NC-17", "NC17", "X", "XXX", "18+", "+18", "RATEDR", "TV-MA", "TVMA", "MA", "NR-18")) return true
        return a.removeSuffix("+").removePrefix("+").toIntOrNull()?.let { it >= 18 } ?: false
    }

    /** What the portal data says about one title or channel. */
    fun portalAdult(age: String, genre: String, inAdultCategory: Boolean): Boolean =
        inAdultCategory || ageAdult(age) || GENRE_WORDS.containsMatchIn(genre)

    /** Whether an item or category may appear in lists. */
    fun listOk(locked: Boolean, showAdult: Boolean): Boolean =
        if (showAdult) locked else !locked
}

/**
 * Every portal live category must appear as a section: channels whose category id is missing from
 * the portal's category list still get a stub category so they are not dropped.
 */
object LiveCatalog {
    fun withMissingCats(cats: List<Cat>, channels: List<Item>): List<Cat> {
        val have = cats.mapTo(HashSet()) { it.id }
        val extra = LinkedHashSet<String>()
        for (ch in channels) if (ch.cat.isNotEmpty() && ch.cat !in have) extra += ch.cat
        if (extra.isEmpty()) return cats
        return cats + extra.map { id ->
            Cat(id, id, channels.any { it.cat == id && it.locked })
        }
    }
}
