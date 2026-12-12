package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.data.settings.ReadingCss
import com.chmouel.liseur.reader.chrome.TypographySheet
import com.chmouel.liseur.ui.LiseurModalBottomSheet
import com.chmouel.liseur.ui.LocalEInk
import com.chmouel.liseur.ui.reading.AdvancedTypographySection
import com.chmouel.liseur.ui.reading.FineTypographyActions
import com.chmouel.liseur.ui.reading.resolveAdvancedPalette
import kotlinx.coroutines.launch

/**
 * The appearance sheet, exactly the one the EPUB reader opens.
 *
 * Reused rather than copied: size, theme, night schedule and brightness are the
 * reader's own preferences, and a setting that means one thing in an EPUB and
 * another in a Markdown book is worse than a setting that is missing. Every
 * callback writes through [repository], which is the same store the EPUB reader
 * reads, so the two readers cannot drift.
 *
 * [ReadingCss.Default] is the honest answer here: a Markdown chapter is our own
 * HTML with our own stylesheet, so it honours every rule the sheet offers — no
 * fixed-layout notice, no disabled controls.
 */
@Composable
fun MdTypographySheet(
    prefs: ReaderPrefs,
    theme: ReaderTheme,
    repository: ReaderPreferencesRepository,
    onOpenAdvanced: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    TypographySheet(
        prefs = prefs,
        readingTheme = theme,
        readingCss = ReadingCss.Default,
        onFontSelected = { scope.launch { repository.setFont(it) } },
        onFontSizeChanged = { scope.launch { repository.setFontSize(it) } },
        onThemeSelected = { scope.launch { repository.setTheme(it) } },
        onLightThemeSelected = { scope.launch { repository.setLightTheme(it) } },
        onDarkThemeSelected = { scope.launch { repository.setDarkTheme(it) } },
        onAutoNightModeChanged = { scope.launch { repository.setAutoNightMode(it) } },
        onNightScheduleChanged = { start, end ->
            scope.launch { repository.setNightSchedule(start, end) }
        },
        onCustomAccentChanged = { scope.launch { repository.setCustomAccent(it) } },
        onBrightnessChanged = { scope.launch { repository.setBrightness(it) } },
        onOpenAdvanced = onOpenAdvanced,
        onDismiss = onDismiss,
    )
}

/**
 * The part of the advanced sheet a Markdown book can actually use.
 *
 * The EPUB advanced sheet also carries page-turn effects, columns, a footer and
 * auto-scroll, none of which a single scrolling HTML document has. Rather than
 * showing them disabled, this opens the typography section alone — the same
 * composable the EPUB reader uses, so the controls look and behave identically.
 *
 * Margins are not here: they live in the layout section, which is where the
 * features this reader lacks are grouped. The page honours the margins set
 * there from the EPUB reader, and this sheet comes back for them once the
 * reader has a place to put them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MdAdvancedTypographySheet(
    prefs: ReaderPrefs,
    repository: ReaderPreferencesRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val palette = resolveAdvancedPalette(MaterialTheme.colorScheme, LocalEInk.current)
    LiseurModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            AdvancedTypographySection(
                prefs = prefs,
                readingCss = ReadingCss.Default,
                palette = palette,
                fineTypography = FineTypographyActions(
                    onTextAlignChanged = { scope.launch { repository.setTextAlign(it) } },
                    onHyphensChanged = { scope.launch { repository.setHyphens(it) } },
                    onFontWeightChanged = { scope.launch { repository.setFontWeight(it) } },
                    onLetterSpacingChanged = { scope.launch { repository.setLetterSpacing(it) } },
                    onWordSpacingChanged = { scope.launch { repository.setWordSpacing(it) } },
                    onParagraphSpacingChanged = { scope.launch { repository.setParagraphSpacing(it) } },
                ),
                onLineHeightChanged = { scope.launch { repository.setLineHeight(it) } },
            )
        }
    }
}
