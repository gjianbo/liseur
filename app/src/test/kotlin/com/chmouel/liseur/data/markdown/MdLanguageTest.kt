package com.chmouel.liseur.data.markdown

import com.chmouel.liseur.translate.TranslationStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins the one thing a Markdown book can say about its language: the
 * script of its own text. A wrong guess is worse than none, so only what a
 * script makes certain is answered.
 */
class MdLanguageTest {

    @Test
    fun hanIsChinese() {
        assertEquals("zh-Hans", MdLanguage.guess("这是一个用于测试的中文段落，用来确认章节语言判断是否可靠。"))
    }

    @Test
    fun kanaMakesItJapaneseEvenBesideHan() {
        // Japanese prose is mostly Han with kana mixed in, so counting the
        // dominant script alone would file it under Chinese.
        assertEquals("ja", MdLanguage.guess("これは日本語の文章です。漢字もたくさん含まれていますが、仮名が決め手になります。"))
    }

    @Test
    fun hangulIsKorean() {
        assertEquals("ko", MdLanguage.guess("이것은 한국어로 쓰인 문장입니다. 한자도 조금 섞여 있습니다."))
    }

    @Test
    fun cyrillicIsRussian() {
        assertEquals("ru", MdLanguage.guess("Это абзац текста на русском языке, достаточный для проверки."))
    }

    @Test
    fun otherCyrillicStaysUnknown() {
        // Ukrainian, Belarusian and Serbian write letters Russian does not, so
        // naming Russian for them would send a translator the wrong source.
        assertNull(MdLanguage.guess("Це абзац українською мовою, достатній для перевірки мови тексту."))
    }

    @Test
    fun latinScriptStaysUnknown() {
        // English, French and German share a script: no letter count tells them apart.
        assertNull(MdLanguage.guess("This is an English paragraph, long enough to be counted as a sample of the text."))
        assertNull(MdLanguage.guess("Ceci est un paragraphe en français, assez long pour être compté comme un échantillon."))
    }

    @Test
    fun latinSelectionInChineseChapterUsesServerDetectionOrAsksForSource() {
        val passage = "Direct Preference"
        val source = MdLanguage.translationSource(passage, "zh-Hans")
        assertNull(source)
        assertEquals(TranslationStep.Translate, TranslationStep.of(passage, true, true, source, "zh-Hans", null))
        assertEquals(TranslationStep.NeedsSource, TranslationStep.of(passage, true, false, source, "zh-Hans", null))
    }

    @Test
    fun aShortChineseSelectionUsesTheCompatibleChapterLanguage() {
        val passage = "中文"
        val source = MdLanguage.translationSource(passage, "zh-Hans")
        assertEquals("zh-Hans", source)
        assertEquals(TranslationStep.Same, TranslationStep.of(passage, true, true, source, "zh-Hans", null))
    }

    @Test
    fun aRecognizableSelectionOverridesTheChapterLanguage() {
        assertEquals("ja", MdLanguage.translationSource("これは日本語です", "zh-Hans"))
        assertEquals("ko", MdLanguage.translationSource("안녕하세요", "zh-Hans"))
        assertEquals("ja", MdLanguage.translationSource("漢字", "ja"))
    }

    @Test
    fun aShortSampleSaysNothing() {
        assertNull(MdLanguage.guess("中文"))
        assertNull(MdLanguage.guess(""))
    }

    @Test
    fun markupAndDigitsDoNotCount() {
        // Only letters count, so a code-heavy chapter is not judged by its symbols.
        val code = "```kotlin\nval x = 1 // " + "a".repeat(200) + "\n```"
        assertNull(MdLanguage.guess(code))
    }
}
