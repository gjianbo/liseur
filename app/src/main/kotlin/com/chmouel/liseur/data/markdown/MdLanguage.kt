package com.chmouel.liseur.data.markdown

import java.lang.Character.UnicodeScript

/**
 * Which language a Markdown book is written in, as far as its script tells.
 *
 * A Markdown book declares no metadata languages, so the reader has to
 * infer one where the EPUB reader reads `publication.metadata.languages`:
 * translation prefills its source with it, and the dictionary picks an
 * offline pack by it. Only what a script makes certain is answered — a
 * wrong guess is worse than none, because a translator told the wrong
 * source language rewrites the text instead of translating it.
 *
 * Latin script stays unknown: English, French, German and the rest share
 * it, and no letter count tells them apart.
 */
object MdLanguage {

    /** Below this many letters a sample says nothing worth acting on. */
    const val MIN_LETTERS = 20

    /** The share of the text one script needs before it names the language, in percent. */
    private const val DOMINANT = 60

    /** The share of kana or Hangul that makes a page Japanese or Korean, in percent. */
    private const val SCRIPT_MARK = 5
    private const val MIN_SELECTION_LETTERS = 4

    /**
     * Letters only Ukrainian, Belarusian, Serbian or Macedonian writes, which
     * Russian does not: Cyrillic alone cannot tell those apart, so it answers
     * nothing rather than naming the wrong one.
     */
    private const val OTHER_CYRILLIC = "іїєґўђћљњџѓќѕ"

    private val CHAPTER_SCRIPTS = mapOf(
        "zh-Hans" to setOf(UnicodeScript.HAN),
        "ja" to setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA),
        "ko" to setOf(UnicodeScript.HAN, UnicodeScript.HANGUL),
        "ru" to setOf(UnicodeScript.CYRILLIC),
        "ar" to setOf(UnicodeScript.ARABIC),
        "he" to setOf(UnicodeScript.HEBREW),
        "th" to setOf(UnicodeScript.THAI),
    )

    /** A BCP-47 tag for [text], or null when its script cannot tell. */
    fun guess(text: String): String? = guess(text, MIN_LETTERS)

    fun translationSource(selection: String, chapterLanguage: String?): String? {
        val scripts = selection.asSequence().filter(Char::isLetter)
            .map { UnicodeScript.of(it.code) }.toSet()
        if (scripts.isEmpty()) return null
        if (scripts == setOf(UnicodeScript.HAN) && (chapterLanguage == "ja" || chapterLanguage == "ko")) {
            return chapterLanguage
        }
        val guessed = guess(selection, MIN_SELECTION_LETTERS)
        if (guessed != null) return guessed
        if (chapterLanguage == "ru" && selection.any { it.lowercaseChar() in OTHER_CYRILLIC }) return null
        return chapterLanguage?.takeIf { CHAPTER_SCRIPTS[it]?.containsAll(scripts) == true }
    }

    private fun guess(text: String, minLetters: Int): String? {
        var letters = 0
        var han = 0
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        var arabic = 0
        var hebrew = 0
        var thai = 0
        var otherCyrillic = false
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            when (Character.UnicodeScript.of(c.code)) {
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HANGUL -> hangul++
                Character.UnicodeScript.CYRILLIC -> {
                    cyrillic++
                    if (c.lowercaseChar() in OTHER_CYRILLIC) otherCyrillic = true
                }
                Character.UnicodeScript.ARABIC -> arabic++
                Character.UnicodeScript.HEBREW -> hebrew++
                Character.UnicodeScript.THAI -> thai++
                else -> Unit
            }
        }
        if (letters < minLetters) return null
        // Japanese and Korean mix another script in, so counting the dominant
        // one would file a Japanese page under Chinese and a Korean one too.
        if (share(kana, letters) >= SCRIPT_MARK) return "ja"
        if (share(hangul, letters) >= SCRIPT_MARK) return "ko"
        val (tag, count) = listOf(
            "zh-Hans" to han,
            "ru" to (cyrillic.takeUnless { otherCyrillic } ?: 0),
            "ar" to arabic,
            "he" to hebrew,
            "th" to thai,
        ).maxBy { it.second }
        return tag.takeIf { share(count, letters) >= DOMINANT }
    }

    private fun share(count: Int, total: Int): Int = if (total == 0) 0 else count * 100 / total
}
