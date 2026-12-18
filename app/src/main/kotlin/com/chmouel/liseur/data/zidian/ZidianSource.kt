package com.chmouel.liseur.data.zidian

import android.content.Context
import com.chmouel.liseur.reader.dictionary.OfflineDictionary
import com.chmouel.liseur.reader.dictionary.StarDictEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Presents the downloaded Chinese–Chinese dictionary to the reader as one more
 * offline pack, so the definition card, its "did you mean" line and its
 * offline-vs-online decision all keep working without a second code path.
 */
internal object ZidianSource {
    const val PACK_ID = "zidian-zh"

    /** The pack this source stands for, shaped like a StarDict one. */
    fun pack(context: Context): OfflineDictionary.Pack? {
        if (!ZidianStore.isInstalled(context)) return null
        return OfflineDictionary.Pack(
            id = PACK_ID,
            name = "汉语词典",
            language = "zh-Hans",
            enabled = true,
            sizeBytes = ZidianStore.installedBytes(context),
            wordCount = 0,
            isReaderDict = false,
        )
    }

    /** Entries for [term], or null when the pack cannot answer it. */
    suspend fun lookup(context: Context, term: String, fallbackWords: List<String>): OfflineDictionary.Lookup? =
        withContext(Dispatchers.IO) {
            if (!hasHan(term)) return@withContext null
            val pack = pack(context) ?: return@withContext null
            val entries: List<StarDictEntry> = ZidianLookup.lookup(context, term, fallbackWords)
            if (entries.isEmpty()) null else OfflineDictionary.Lookup(pack, entries)
        }

    suspend fun suggestions(context: Context, term: String): List<String> =
        if (hasHan(term) && ZidianStore.isInstalled(context)) {
            ZidianLookup.suggestions(context, term)
        } else {
            emptyList()
        }

    /**
     * Whether [term] is written in Han characters. A Latin word belongs to the
     * StarDict packs and the network; asking this one would let a prefix match
     * on T恤 answer a selection of "T".
     */
    private fun hasHan(term: String): Boolean =
        term.any { it.code in 0x3400..0x9FFF || it.code in 0xF900..0xFAFF }
}
