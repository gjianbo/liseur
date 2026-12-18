package com.chmouel.liseur.data.zidian

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ZidianLookupTest {
    @get:Rule
    val mTemporaryFolder = TemporaryFolder()

    private val mContext: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var mDatabase: SQLiteDatabase

    @Before
    fun setUp() {
        ZidianLookup.invalidate()
        val directory = ZidianStore.directory(mContext)
        directory.mkdirs()
        ZidianStore.databaseFile(mContext).delete()
        mDatabase = SQLiteDatabase.openOrCreateDatabase(ZidianStore.databaseFile(mContext), null)
        mDatabase.execSQL(
            "CREATE TABLE zd_entry (id INTEGER PRIMARY KEY, word TEXT NOT NULL, kind INTEGER NOT NULL," +
                " pinyin TEXT, pinyin_flat TEXT, pinyin_initials TEXT, radicals TEXT, strokes INTEGER," +
                " structure TEXT, traditional TEXT, variant TEXT, freq INTEGER)",
        )
        mDatabase.execSQL(
            "CREATE TABLE zd_sense (id INTEGER PRIMARY KEY, entry_id INTEGER NOT NULL, ordinal INTEGER NOT NULL," +
                " pinyin TEXT, pos TEXT, definition TEXT NOT NULL, example TEXT, source TEXT)",
        )
        mDatabase.execSQL("CREATE TABLE zd_alias (alias TEXT NOT NULL, entry_id INTEGER NOT NULL)")
        mDatabase.execSQL("CREATE UNIQUE INDEX i_word ON zd_entry(word, kind)")
        mDatabase.execSQL("CREATE INDEX i_alias ON zd_alias(alias)")
        insert(word = "检索", kind = 1, pinyin = "jiǎn suǒ", flat = "jiansuo", initials = "js", kindFreq = 1)
        insert(word = "索引", kind = 1, pinyin = "suǒ yǐn", flat = "suoyin", initials = "sy", kindFreq = 1)
        insert(word = "信息检索", kind = 1, pinyin = "xìn xī jiǎn suǒ", flat = "xinxijiansuo", initials = "xxjs", kindFreq = 2)
        insert(word = "启", kind = 0, pinyin = "qǐ", flat = "qi", initials = "q", kindFreq = 1)
        insert(word = "熵", kind = 0, pinyin = "shāng", flat = "shang", initials = "s", kindFreq = 3)
        insert(word = "T恤", kind = 1, pinyin = "t xù", flat = "txu", initials = "tx", kindFreq = 2)
        addAlias("啟", entryOf("启"))
        addAlias("jiansuo", entryOf("检索"))
        addAlias("js", entryOf("检索"))
    }

    @After
    fun tearDown() {
        ZidianLookup.invalidate()
        mDatabase.close()
    }

    @Test
    fun `answers an exact headword`() = runBlocking {
        val entries = ZidianLookup.lookup(mContext, "检索")

        assertEquals(1, entries.size)
        assertEquals("检索", entries.single().headword)
        assertEquals("jiǎn suǒ", entries.single().pronunciation)
        assertEquals(listOf("查检寻找"), entries.single().sections.single().items)
    }

    @Test
    fun `answers a traditional form through the alias table`() = runBlocking {
        val entries = ZidianLookup.lookup(mContext, "啟")

        assertEquals("启", entries.single().headword)
    }

    @Test
    fun `answers tone-stripped pinyin and its initials`() = runBlocking {
        assertEquals("检索", ZidianLookup.lookup(mContext, "jiansuo").single().headword)
        assertEquals("检索", ZidianLookup.lookup(mContext, "js").single().headword)
    }

    @Test
    fun `finds the longest headword inside a selection`() = runBlocking {
        val entries = ZidianLookup.lookup(mContext, "信息检索系统")

        assertEquals("信息检索", entries.single().headword)
    }

    @Test
    fun `falls back to a prefix when no headword matches`() = runBlocking {
        val entries = ZidianLookup.lookup(mContext, "信息")

        assertEquals("信息检索", entries.single().headword)
    }

    @Test
    fun `tries the fallback words after a miss`() = runBlocking {
        val entries = ZidianLookup.lookup(mContext, "检索系统", listOf("检索"))

        assertEquals("检索", entries.single().headword)
    }

    @Test
    fun `returns nothing when the pack cannot answer`() = runBlocking {
        assertTrue(ZidianLookup.lookup(mContext, "递归").isEmpty())
    }

    @Test
    fun `suggests headwords that start with or contain the term`() = runBlocking {
        val suggestions = ZidianLookup.suggestions(mContext, "索")

        assertTrue(suggestions.contains("索引"))
        assertTrue(suggestions.contains("检索"))
    }

    @Test
    fun `stays out of the way of a latin selection`() = runBlocking {
        // "T" would otherwise prefix-match T恤 and hide the online definition.
        assertNull(ZidianSource.lookup(mContext, "T", emptyList()))
        assertTrue(ZidianSource.suggestions(mContext, "T").isEmpty())
    }

    @Test
    fun `answers through the source wrapper for a han term`() = runBlocking {
        val hit = ZidianSource.lookup(mContext, "检索", emptyList())

        assertEquals("检索", hit?.entries?.single()?.headword)
        assertEquals(ZidianSource.PACK_ID, hit?.pack?.id)
    }

    @Test
    fun `reports nothing at all when no database is installed`() = runBlocking {
        ZidianLookup.invalidate()
        ZidianStore.databaseFile(mContext).delete()

        assertTrue(ZidianLookup.lookup(mContext, "检索").isEmpty())
    }

    private fun insert(word: String, kind: Int, pinyin: String, flat: String, initials: String, kindFreq: Int) {
        mDatabase.execSQL(
            "INSERT INTO zd_entry (word, kind, pinyin, pinyin_flat, pinyin_initials, freq)" +
                " VALUES (?,?,?,?,?,?)",
            arrayOf<Any>(word, kind, pinyin, flat, initials, kindFreq),
        )
        mDatabase.execSQL(
            "INSERT INTO zd_sense (entry_id, ordinal, pinyin, pos, definition) VALUES (?,?,?,?,?)",
            arrayOf<Any>(entryOf(word), 0, pinyin, "动词", "查检寻找"),
        )
    }

    private fun addAlias(alias: String, entry: Long) {
        mDatabase.execSQL(
            "INSERT INTO zd_alias (alias, entry_id) VALUES (?,?)",
            arrayOf<Any>(alias, entry),
        )
    }

    private fun entryOf(word: String): Long = mDatabase.rawQuery(
        "SELECT id FROM zd_entry WHERE word = ?",
        arrayOf(word),
    ).use { rows ->
        rows.moveToFirst()
        rows.getLong(0)
    }
}
