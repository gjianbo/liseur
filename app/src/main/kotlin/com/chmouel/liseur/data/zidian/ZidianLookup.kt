package com.chmouel.liseur.data.zidian

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.chmouel.liseur.reader.dictionary.StarDictEntry
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The lookup chain the reader needs for Chinese headwords.
 *
 * A StarDict index can only match a headword byte for byte, which is fine for
 * English and wrong for Chinese: a selection is usually a phrase, a headword is
 * usually two characters, and a reader who cannot spell a word needs pinyin.
 * The chain is therefore exact → alias → pinyin → longest match → prefix →
 * single character, first hit wins.
 */
internal object ZidianLookup {
    private const val MAX_ENTRIES = 5
    private const val MAX_SEGMENT = 6
    private const val MAX_SENSES = 24
    private const val MAX_SUGGESTIONS = 5
    private const val MAX_EXAMPLE = 300

    private val lock = Any()
    private var mDatabase: SQLiteDatabase? = null
    private var mPath: String? = null

    /** Returns the entries for [word], or an empty list when the pack cannot answer. */
    suspend fun lookup(
        context: Context,
        word: String,
        fallbackWords: List<String> = emptyList(),
    ): List<StarDictEntry> = withContext(Dispatchers.IO) {
        val term = word.trim()
        if (term.isEmpty()) return@withContext emptyList()
        val database = open(context) ?: return@withContext emptyList()
        for (candidate in listOf(term) + fallbackWords.map(String::trim).filter(String::isNotEmpty)) {
            val rows = search(database, candidate)
            if (rows.isNotEmpty()) return@withContext entriesFor(database, rows)
        }
        emptyList()
    }

    /** Headwords close to [word], for the "did you mean" line under a miss. */
    suspend fun suggestions(context: Context, word: String): List<String> = withContext(Dispatchers.IO) {
        val term = word.trim()
        if (term.isEmpty()) return@withContext emptyList()
        val database = open(context) ?: return@withContext emptyList()
        buildList {
            addAll(prefixMatches(database, term, MAX_SUGGESTIONS))
            // A two-character word is rarely a prefix of anything, so a miss falls
            // back to headwords that merely contain it.
            if (size < MAX_SUGGESTIONS) {
                addAll(containingMatches(database, term, MAX_SUGGESTIONS - size))
            }
        }.distinct().take(MAX_SUGGESTIONS)
    }

    /** Closes the open handle so a freshly installed database replaces the old one. */
    fun invalidate() {
        synchronized(lock) {
            mDatabase?.takeIf(SQLiteDatabase::isOpen)?.close()
            mDatabase = null
            mPath = null
        }
    }

    private fun open(context: Context): SQLiteDatabase? {
        val file = ZidianStore.databaseFile(context)
        if (!file.isFile) return null
        return synchronized(lock) {
            val current = mDatabase
            if (current != null) {
                if (current.isOpen && mPath == file.path) return@synchronized current
                current.close()
            }
            val opened = try {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            } catch (_: SQLiteException) {
                null
            }
            mDatabase = opened
            mPath = if (opened == null) null else file.path
            opened
        }
    }

    private fun search(database: SQLiteDatabase, term: String): List<Long> {
        exactEntries(database, term).takeIf(List<Long>::isNotEmpty)?.let { return it }
        aliasEntries(database, term).takeIf(List<Long>::isNotEmpty)?.let { return it }
        if (isLatin(term)) prefixEntries(database, term).takeIf(List<Long>::isNotEmpty)?.let { return it }
        longestSegment(database, term).takeIf(List<Long>::isNotEmpty)?.let { return it }
        return prefixEntries(database, term)
    }

    private fun exactEntries(database: SQLiteDatabase, term: String): List<Long> = query(
        database,
        "SELECT id FROM zd_entry WHERE word = ? ORDER BY kind, freq LIMIT $MAX_ENTRIES",
        arrayOf(term),
    )

    private fun aliasEntries(database: SQLiteDatabase, term: String): List<Long> = query(
        database,
        "SELECT e.id FROM zd_alias a JOIN zd_entry e ON e.id = a.entry_id" +
            " WHERE a.alias = ? ORDER BY e.kind, e.freq LIMIT $MAX_ENTRIES",
        arrayOf(term.lowercase(Locale.ROOT)),
    )

    private fun prefixEntries(database: SQLiteDatabase, term: String): List<Long> = query(
        database,
        "SELECT id FROM zd_entry WHERE word LIKE ? ESCAPE '\\'" +
            " ORDER BY length(word), freq LIMIT $MAX_ENTRIES",
        arrayOf(escapeLike(term) + "%"),
    )

    private fun prefixMatches(database: SQLiteDatabase, term: String, limit: Int): List<String> = buildList {
        val cursor = database.rawQuery(
            "SELECT word FROM zd_entry WHERE word LIKE ? ESCAPE '\\'" +
                " ORDER BY length(word), freq LIMIT $limit",
            arrayOf(escapeLike(term) + "%"),
        )
        cursor.use { rows ->
            while (rows.moveToNext()) add(rows.getString(0))
        }
    }

    /** Headwords that contain [term], shortest first; a scan, so bounded by [limit]. */
    private fun containingMatches(database: SQLiteDatabase, term: String, limit: Int): List<String> =
        buildList {
            val cursor = database.rawQuery(
                "SELECT word FROM zd_entry WHERE word LIKE ? ESCAPE '\\'" +
                    " ORDER BY length(word), freq LIMIT $limit",
                arrayOf("%" + escapeLike(term) + "%"),
            )
            cursor.use { rows ->
                while (rows.moveToNext()) add(rows.getString(0))
            }
        }

    /** Longest headword inside [term], from [MAX_SEGMENT] characters down to two. */
    private fun longestSegment(database: SQLiteDatabase, term: String): List<Long> {
        if (term.length < 2) return emptyList()
        val longest = minOf(MAX_SEGMENT, term.length)
        for (size in longest downTo 2) {
            for (start in 0..term.length - size) {
                val slice = term.substring(start, start + size)
                val found = exactEntries(database, slice)
                if (found.isNotEmpty()) return found
            }
        }
        return emptyList()
    }

    private fun entriesFor(database: SQLiteDatabase, ids: List<Long>): List<StarDictEntry> =
        ids.mapNotNull { entryFor(database, it) }

    private fun entryFor(database: SQLiteDatabase, id: Long): StarDictEntry? {
        var headword: String? = null
        var pinyin: String? = null
        database.rawQuery("SELECT word, pinyin FROM zd_entry WHERE id = ?", arrayOf(id.toString()))
            .use { rows ->
                if (rows.moveToFirst()) {
                    headword = rows.getString(0)
                    pinyin = if (rows.isNull(1)) null else rows.getString(1)
                }
            }
        val word = headword ?: return null
        val senses = senses(database, id)
        return StarDictEntry(
            headword = word,
            pronunciation = pinyin,
            sections = senses,
        )
    }

    private fun senses(database: SQLiteDatabase, id: Long): List<StarDictEntry.Section> {
        val grouped = linkedMapOf<String, MutableList<String>>()
        database.rawQuery(
            "SELECT pinyin, pos, definition, example FROM zd_sense WHERE entry_id = ?" +
                " ORDER BY ordinal LIMIT $MAX_SENSES",
            arrayOf(id.toString()),
        ).use { rows ->
            while (rows.moveToNext()) {
                val pinyin = if (rows.isNull(0)) "" else rows.getString(0).orEmpty()
                val pos = if (rows.isNull(1)) "" else rows.getString(1).orEmpty()
                val definition = rows.getString(2).orEmpty()
                val example = if (rows.isNull(3)) null else rows.getString(3)?.take(MAX_EXAMPLE)
                if (definition.isBlank()) continue
                val heading = listOf(pinyin, pos).filter(String::isNotBlank).joinToString(" · ")
                val item = if (example.isNullOrBlank()) definition else "$definition\n例：$example"
                grouped.getOrPut(heading) { mutableListOf() }.add(item)
            }
        }
        return grouped.map { (heading, items) -> StarDictEntry.Section(heading, items) }
    }

    private fun query(database: SQLiteDatabase, sql: String, args: Array<String>): List<Long> = buildList {
        val cursor: Cursor = database.rawQuery(sql, args)
        cursor.use { rows ->
            while (rows.moveToNext()) add(rows.getLong(0))
        }
    }

    private fun isLatin(term: String): Boolean = term.all { it.isLetter() && it.code < 0x2E80 }

    private fun escapeLike(term: String): String =
        term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
