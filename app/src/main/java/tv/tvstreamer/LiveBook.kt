package tv.tvstreamer

/**
 * The Live TV browse list worked out locally and cheaply: one entry per rail row (favourite folders, Recent,
 * then portal categories) with channel KEYS only. Channels of a category are sorted lazily by [channelsOf],
 * so opening the screen never sorts or classifies the whole list.
 */
object LiveBook {
    const val RECENT = "recent"

    enum class Kind { FOLDER, RECENT, CATEGORY }

    /** [id] is the stable key used to remember the last category: "fav:<name>", "recent" or "cat:<id>". */
    data class Entry(val id: String, val title: String, val kind: Kind, val count: Int, val off: Boolean = false)

    class Book(val entries: List<Entry>, private val byEntry: Map<String, List<Item>>) {
        fun channelsOf(id: String): List<Item> = byEntry[id].orEmpty()
        fun find(id: String?): Entry? = entries.firstOrNull { it.id == id }
    }

    fun catId(id: String) = "cat:$id"
    fun typeId(t: String) = "type:$t"
    /** Real categories, in the order they are listed on the left. */
    val TYPE_ORDER = listOf(LiveKind.NEWS, LiveKind.SPORTS, LiveKind.ENT, LiveKind.MOVIES, LiveKind.KIDS, LiveKind.MUSIC,
        LiveKind.DOCS, LiveKind.RELIGIOUS, LiveKind.REGIONAL, LiveKind.OTHER, LiveKind.ADULT)

    fun build(
        channels: List<Item>, cats: List<Cat>, catOrder: List<String>, hidden: Set<String>, showAdult: Boolean,
        langs: Set<String>?, info: Map<String, ChInfo>, folders: FolderSet, recent: List<Item>,
        typeOrder: List<String> = emptyList(), showHiddenTypes: Boolean = false
    ): Book {
        val visible = LiveModel.visibleCats(cats, catOrder, hidden)
        val catIds = visible.mapTo(HashSet()) { it.id }
        val titles = cats.associate { it.id to it.title }
        val ok = { c: Item -> c.kind == "itv" && AdultContent.listOk(c.isAdult, showAdult) && "ch:${c.key}" !in hidden && LiveModes.langOk(c, langs, info) }
        val map = LinkedHashMap<String, List<Item>>()
        val entries = ArrayList<Entry>()
        // No folders or modes: Recent first, then the real types. What is on or off is kept per profile.
        val rec = recent.filter { it.kind == "itv" && ok(it) }.distinctBy { it.key }
        if (rec.isNotEmpty()) { map[RECENT] = rec; entries += Entry(RECENT, "Recent", Kind.RECENT, rec.size) }
        val byType = HashMap<String, MutableList<Item>>()
        for (c in channels) if (c.cat in catIds && ok(c)) {
            val t = LiveModes.groups(c, titles[c.cat].orEmpty(), info).first
            byType.getOrPut(t) { ArrayList() } += c
        }
        val base = TYPE_ORDER + byType.keys.filter { it !in TYPE_ORDER }.sorted()
        val order = typeOrder.filter { it in base } + base.filter { it !in typeOrder }
        for (t in order) {
            val l = byType[t]?.distinctBy { it.key } ?: continue
            val off = "ltype:$t" in hidden
            if (off && !showHiddenTypes) continue
            val id = typeId(t)
            map[id] = l.sortedBy { it.name.lowercase() }
            entries += Entry(id, t, Kind.CATEGORY, l.size, off)
        }
        return Book(entries, map)
    }

    /** Where the list opens: favourites first, else the last watched category, else the first entry. */
    fun start(book: Book, last: String?): Entry? {
        book.entries.firstOrNull { it.kind == Kind.FOLDER }?.let { return it }
        return book.find(last) ?: book.entries.firstOrNull()
    }
}
