package tv.tvstreamer

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * The saved catalog of one account: every title ever loaded, with a full-text index (FTS4).
 * Memory holds only a window of it ([load]); search asks the index for the rest ([search]).
 */
class CatalogDb(file: File) {
    private val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(file, null).also {
        runCatching { it.enableWriteAheadLogging() }
        it.execSQL("CREATE TABLE IF NOT EXISTS items(k TEXT PRIMARY KEY, cat TEXT NOT NULL, added INTEGER NOT NULL, j TEXT NOT NULL)")
        it.execSQL("CREATE INDEX IF NOT EXISTS items_cat ON items(cat, added DESC)")
        it.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS ft USING fts4(w, tokenize=unicode61)")
    }

    fun count(): Long = db.rawQuery("SELECT COUNT(*) FROM items", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /** Saved titles per category. */
    fun counts(): Map<String, Int> = HashMap<String, Int>().also { m ->
        db.rawQuery("SELECT cat, COUNT(*) FROM items GROUP BY cat", null).use { c -> while (c.moveToNext()) m[c.getString(0)] = c.getInt(1) }
    }

    /** Adds titles not saved yet (one transaction); [wordsOf] gives the searchable words of a title. Returns how many were new. */
    fun insert(items: List<Item>, wordsOf: (Item) -> String): Int {
        if (items.isEmpty()) return 0
        var n = 0
        db.beginTransaction()
        try {
            val ins = db.compileStatement("INSERT OR IGNORE INTO items(k, cat, added, j) VALUES(?, ?, ?, ?)")
            val fts = db.compileStatement("INSERT INTO ft(docid, w) VALUES(?, ?)")
            for (i in items) {
                ins.clearBindings()
                ins.bindString(1, i.key); ins.bindString(2, i.cat); ins.bindLong(3, i.addedMs); ins.bindString(4, i.toJson().toString())
                val id = ins.executeInsert()
                if (id > 0) { fts.clearBindings(); fts.bindLong(1, id); fts.bindString(2, wordsOf(i)); fts.executeInsert(); n++ }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return n
    }

    /** The newest [perCat] titles of every category: what memory holds. */
    fun load(perCat: Int): List<Item> {
        val out = ArrayList<Item>()
        val cats = ArrayList<String>()
        db.rawQuery("SELECT DISTINCT cat FROM items", null).use { c -> while (c.moveToNext()) cats += c.getString(0) }
        for (cat in cats) {
            db.rawQuery("SELECT j FROM items WHERE cat = ? ORDER BY added DESC, rowid ASC LIMIT ?", arrayOf(cat, perCat.toString())).use { c ->
                while (c.moveToNext()) runCatching { out += Item.from(org.json.JSONObject(c.getString(0))) }
            }
        }
        return out
    }

    /** Every title the portal added since [ms] (the last days), whatever the category: memory holds these too. */
    fun since(ms: Long): List<Item> {
        val out = ArrayList<Item>()
        db.rawQuery("SELECT j FROM items WHERE added >= ? ORDER BY added DESC", arrayOf(ms.toString())).use { c ->
            while (c.moveToNext()) runCatching { out += Item.from(org.json.JSONObject(c.getString(0))) }
        }
        return out
    }

    /** One category's next [limit] titles after the first [offset] (same newest-first order as [load]). */
    fun page(cat: String, offset: Int, limit: Int): List<Item> {
        val out = ArrayList<Item>()
        db.rawQuery("SELECT j FROM items WHERE cat = ? ORDER BY added DESC, rowid ASC LIMIT ? OFFSET ?", arrayOf(cat, limit.toString(), offset.toString())).use { c ->
            while (c.moveToNext()) runCatching { out += Item.from(org.json.JSONObject(c.getString(0))) }
        }
        return out
    }

    /** The saved titles with these keys (e.g. the ones marked "Parental guide"), memory or not. */
    fun byKeys(keys: Collection<String>): List<Item> {
        val out = ArrayList<Item>()
        keys.toList().chunked(400).forEach { part ->
            runCatching {
                db.rawQuery("SELECT j FROM items WHERE k IN (" + part.joinToString(",") { "?" } + ")", part.toTypedArray()).use { c ->
                    while (c.moveToNext()) runCatching { out += Item.from(org.json.JSONObject(c.getString(0))) }
                }
            }
        }
        return out
    }

    /** Titles whose words start with every one of [words] (all saved titles, not only those in memory). */
    fun search(words: List<String>, limit: Int = 600): List<Item> {
        val toks = words.map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (toks.isEmpty()) return emptyList()
        val match = toks.joinToString(" ") { "$it*" }
        val out = ArrayList<Item>()
        runCatching {
            db.rawQuery("SELECT i.j FROM ft JOIN items i ON i.rowid = ft.docid WHERE ft MATCH ? LIMIT ?", arrayOf(match, limit.toString())).use { c ->
                while (c.moveToNext()) runCatching { out += Item.from(org.json.JSONObject(c.getString(0))) }
            }
        }
        return out
    }

    fun clear() { db.beginTransaction(); try { db.execSQL("DELETE FROM items"); db.execSQL("DELETE FROM ft"); db.setTransactionSuccessful() } finally { db.endTransaction() } }
    fun close() { runCatching { db.close() } }
}
