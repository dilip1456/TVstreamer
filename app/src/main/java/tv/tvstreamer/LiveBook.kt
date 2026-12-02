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
    data class Entry(val id: String, val title: String, val kind: Kind, val count: Int)

    class Book(val entries: List<Entry>, private val byEntry: Map<String, List<Item>>) {
        fun channelsOf(id: String): List<Item> = byEntry[id].orEmpty()
        fun find(id: String?): Entry? = entries.firstOrNull { it.id == id }
    }

    fun folderId(name: String) = "fav:$name"
    fun catId(id: String) = "cat:$id"

    fun build(
        channels: List<Item>, cats: List<Cat>, catOrder: List<String>, hidden: Set<String>, showAdult: Boolean,
        langs: Set<String>?, info: Map<String, ChInfo>, folders: FolderSet, recent: List<Item>
    ): Book {
        val visible = LiveModel.visibleCats(cats, catOrder, hidden)
        val catIds = visible.mapTo(HashSet()) { it.id }
        val ok = { c: Item -> c.kind == "itv" && AdultContent.listOk(c.isAdult, showAdult) && "ch:${c.key}" !in hidden && LiveModes.langOk(c, langs, info) }
        val map = LinkedHashMap<String, List<Item>>()
        val entries = ArrayList<Entry>()
        for (n in folders.names) {
            val l = folders.channelItems(n).filter(ok).distinctBy { it.key }
            if (l.isEmpty()) continue
            val id = folderId(n); map[id] = l; entries += Entry(id, n, Kind.FOLDER, l.size)
        }
        val rec = recent.filter { it.kind == "itv" && ok(it) }.distinctBy { it.key }
        if (rec.isNotEmpty()) { map[RECENT] = rec; entries += Entry(RECENT, "Recent", Kind.RECENT, rec.size) }
        val by = HashMap<String, MutableList<Item>>()
        for (c in channels) if (c.cat in catIds && ok(c)) by.getOrPut(c.cat) { ArrayList() } += c
        for (c in visible) {
            val l = by[c.id]?.distinctBy { it.key } ?: continue
            val id = catId(c.id)
            map[id] = l.sortedWith(compareBy<Item> { if (it.num < 0) Int.MAX_VALUE else it.num }.thenBy { it.name.lowercase() })
            entries += Entry(id, c.title, Kind.CATEGORY, l.size)
        }
        return Book(entries, map)
    }

    /** Where the list opens: favourites first, else the last watched category, else the first entry. */
    fun start(book: Book, last: String?): Entry? {
        book.entries.firstOrNull { it.kind == Kind.FOLDER }?.let { return it }
        return book.find(last) ?: book.entries.firstOrNull()
    }
}
