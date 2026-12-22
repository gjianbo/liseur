package com.chmouel.liseur.ui.markdown

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.R
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The two notebook markers and their four reasons exist in all nine locales,
 * and each locale resolves its own words.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdSyncStringsTest {

    private val directories = listOf(
        "values", "values-fr", "values-cs", "values-es", "values-ru",
        "values-it", "values-de", "values-pt", "values-b+zh+Hans",
    )

    private val keys = listOf(
        "md_sync_unsynced",
        "md_sync_reconfirm",
        "md_sync_reason_body_too_long",
        "md_sync_reason_server_full",
        "md_sync_reason_waiting",
        "md_sync_reason_relocate",
        "md_sync_relocate_hint",
    )

    @Test
    fun `every locale file carries every sync marker string`() {
        for (dir in directories) {
            val file = File("src/main/res/$dir/strings.xml")
            assertTrue("missing $file", file.isFile)
            val text = file.readText()
            for (key in keys) {
                assertTrue("$dir is missing $key", text.contains("""<string name="$key">"""))
            }
        }
    }

    @Test
    fun `the sync marker strings resolve in their own words in every locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // One fragment per key, in the order of [keys]: each locale is checked
        // for its own translation of all seven strings.
        val locales = listOf(
            "en" to listOf(
                "Not synced", "Needs reconfirming", "The note is too long", "Server is full for now",
                "Waiting to retry", "Needs repositioning",
                "The original position has changed and needs to be confirmed again",
            ),
            "fr" to listOf(
                "Non synchronisé", "À reconfirmer", "La note est trop longue",
                "Le serveur est temporairement saturé", "En attente d’une nouvelle tentative", "À repositionner",
                "L’emplacement d’origine a changé, à reconfirmer",
            ),
            "cs" to listOf(
                "Nesynchronizováno", "Vyžaduje nové potvrzení", "Poznámka je příliš dlouhá",
                "Server je dočasně plný", "Čeká na další pokus", "Vyžaduje nové umístění",
                "Původní umístění se změnilo, nutno znovu potvrdit",
            ),
            "es" to listOf(
                "Sin sincronizar", "Requiere reconfirmación", "La nota es demasiado larga",
                "El servidor está temporalmente lleno", "Esperando para reintentar", "Requiere reubicación",
                "La posición original ha cambiado, hay que reconfirmar",
            ),
            "ru" to listOf(
                "Не синхронизировано", "Нужно подтвердить заново", "Заметка слишком длинная",
                "Сервер временно заполнен", "Ожидание повторной попытки", "Нужно новое расположение",
                "Исходное положение изменилось, нужно подтвердить заново",
            ),
            "it" to listOf(
                "Non sincronizzato", "Da riconfermare", "La nota è troppo lunga",
                "Il server è temporaneamente pieno", "In attesa di un nuovo tentativo", "Da riposizionare",
                "La posizione originale è cambiata, da riconfermare",
            ),
            "de" to listOf(
                "Nicht synchronisiert", "Muss erneut bestätigt werden", "Die Notiz ist zu lang",
                "Der Server ist vorübergehend voll", "Warte auf einen neuen Versuch", "Muss neu positioniert werden",
                "Die ursprüngliche Position hat sich geändert, bitte erneut bestätigen",
            ),
            "pt-BR" to listOf(
                "Não sincronizado", "Precisa de reconfirmação", "A nota é muito longa",
                "O servidor está temporariamente cheio", "Aguardando nova tentativa", "Precisa ser reposicionado",
                "A posição original mudou, precisa ser reconfirmada",
            ),
            "zh-Hans" to listOf(
                "未同步", "需重新确认", "正文过长", "服务器暂满", "等待重试", "需重新定位",
                "原文位置已变化，需重新确认",
            ),
        )
        val resources = listOf(
            R.string.md_sync_unsynced,
            R.string.md_sync_reconfirm,
            R.string.md_sync_reason_body_too_long,
            R.string.md_sync_reason_server_full,
            R.string.md_sync_reason_waiting,
            R.string.md_sync_reason_relocate,
            R.string.md_sync_relocate_hint,
        )
        for ((tag, expected) in locales) {
            assertEquals("expectation order should match the seven keys", keys.size, expected.size)
            val config = Configuration(context.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            val localized = context.createConfigurationContext(config)
            resources.forEachIndexed { index, id ->
                val actual = localized.resources.getString(id)
                val fragment = expected[index]
                assertTrue(
                    "$tag ${keys[index]} should contain $fragment: $actual",
                    actual.contains(fragment),
                )
                assertTrue("$tag ${keys[index]} should not echo its key name", actual != keys[index])
            }
        }
    }

    @Test
    fun `the chinese strings carry the frozen wording`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag("zh-Hans"))
        val localized = context.createConfigurationContext(config)
        val text = { id: Int -> localized.resources.getString(id) }
        assertTrue(text(R.string.md_sync_unsynced) == "未同步")
        assertTrue(text(R.string.md_sync_reconfirm) == "需重新确认")
        assertTrue(text(R.string.md_sync_reason_body_too_long) == "正文过长")
        assertTrue(text(R.string.md_sync_reason_server_full) == "服务器暂满")
        assertTrue(text(R.string.md_sync_reason_waiting) == "等待重试")
        assertTrue(text(R.string.md_sync_reason_relocate) == "需重新定位")
        assertTrue(text(R.string.md_sync_relocate_hint) == "原文位置已变化，需重新确认")
    }
}
