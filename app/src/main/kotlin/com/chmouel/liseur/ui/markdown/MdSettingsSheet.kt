package com.chmouel.liseur.ui.markdown

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.settings.MdFooterField
import com.chmouel.liseur.data.settings.PageTurnStyle
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.data.settings.brightnessSlotFor
import com.chmouel.liseur.data.settings.ReadingCss
import com.chmouel.liseur.ui.LiseurModalBottomSheet
import com.chmouel.liseur.ui.LocalEInk
import com.chmouel.liseur.ui.reading.AdvancedLayoutSection
import com.chmouel.liseur.ui.reading.AdvancedPalette
import com.chmouel.liseur.ui.reading.AdvancedTabStrip
import com.chmouel.liseur.ui.reading.AdvancedTypographySection
import com.chmouel.liseur.ui.reading.FineTypographyActions
import com.chmouel.liseur.ui.reading.FlatChoiceRow
import com.chmouel.liseur.ui.reading.FlatChoiceSegment
import com.chmouel.liseur.ui.reading.FlatLabeledChoiceGroup
import com.chmouel.liseur.ui.reading.FlatSwitchRow
import com.chmouel.liseur.ui.reading.ReadingBrightnessSlider
import com.chmouel.liseur.ui.reading.ReadingFontDropdown
import com.chmouel.liseur.ui.reading.ReadingFontSizeSlider
import com.chmouel.liseur.ui.reading.ReadingThemeRow
import com.chmouel.liseur.ui.reading.rememberFontLibrary
import com.chmouel.liseur.ui.reading.SectionHairline
import com.chmouel.liseur.ui.reading.detail
import com.chmouel.liseur.ui.reading.label
import com.chmouel.liseur.ui.reading.resolveAdvancedPalette
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The four things this reader can be asked to change, plus the footer's own
 * figures. [PROGRESS] is not the EPUB reader's footer slots: this footer has
 * two lines and no slots, so the reader ticks figures instead.
 */
private enum class MdSection(@StringRes val label: Int) {
    APPEARANCE(R.string.md_settings_appearance),
    TYPOGRAPHY(R.string.reader_advanced_tab_typography),
    LAYOUT(R.string.reader_advanced_tab_layout),
    PROGRESS(R.string.reader_progress),
    BEHAVIOUR(R.string.reader_advanced_tab_behaviour),
}

/**
 * The quick row's presets, each with the value it stores.
 *
 * `null` is the reader's own default rather than a number: a book that comes
 * back to the middle preset has to look like a book nobody has adjusted, and a
 * concrete value would pin it to whatever the middle notch means today.
 */
private val LINE_PRESETS: List<Pair<Int, Double?>> = listOf(
    R.string.reader_spacing_compact to 1.2,
    R.string.reader_spacing_default to null,
    R.string.reader_spacing_relaxed to 1.8,
)

private val MARGIN_PRESETS: List<Pair<Int, Double?>> = listOf(
    R.string.reader_margin_narrow to 0.75,
    R.string.reader_margin_normal to null,
    R.string.reader_margin_wide to 1.5,
)

/**
 * The reader's settings, as one sheet.
 *
 * The EPUB reader needs two — its appearance sheet, then the advanced one
 * behind it — because the two carry different things for a fixed-layout book
 * and a reflowable one. A Markdown book has no fixed layout and no columns: it
 * has one column of our own HTML, so everything a reader can change about it
 * fits in five sections, and sending them through two sheets to reach a line
 * height was the wrong shape.
 *
 * Most of what is here is not new: the type, the theme and the margins are the
 * EPUB sheet's own controls, writing through the same
 * [ReaderPreferencesRepository], so the two readers still cannot disagree about
 * what a font size means. What is new is the Markdown reader's own three — an
 * indent, a wrapped code block and a chapter heading it can stop drawing —
 * which an EPUB book settles in its stylesheet and this one has no stylesheet
 * but ours to settle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MdSettingsSheet(
    prefs: ReaderPrefs,
    theme: ReaderTheme,
    repository: ReaderPreferencesRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var section by rememberSaveable { mutableStateOf(MdSection.APPEARANCE) }
    val palette = resolveAdvancedPalette(MaterialTheme.colorScheme, LocalEInk.current)

    LiseurModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // The three a reader touches while reading stay above the tabs and
            // out of the scroll, so adjusting the size of the text never means
            // scrolling back up or finding the tab that happens to hold it.
            // Size gets a row of its own because that is the control the app
            // already has; the two presets share one, or the strip would eat
            // half the sheet before any tab began.
            Column(
                modifier = Modifier.padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReadingFontSizeSlider(value = prefs.fontSize, enabled = true) {
                    scope.launch { repository.setFontSize(it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PresetColumn(
                        label = R.string.reader_line_spacing,
                        options = LINE_PRESETS,
                        selected = prefs.lineHeight,
                        palette = palette,
                        modifier = Modifier.weight(1f),
                        onPick = { scope.launch { repository.setLineHeight(it) } },
                    )
                    PresetColumn(
                        label = R.string.reader_side_margins,
                        options = MARGIN_PRESETS,
                        selected = prefs.pageMargins,
                        palette = palette,
                        modifier = Modifier.weight(1f),
                        onPick = { scope.launch { repository.setPageMargins(it) } },
                    )
                }
            }

            AdvancedTabStrip(
                tabs = MdSection.entries,
                selectedTab = section,
                palette = palette,
                labelRes = { it.label },
                hasOverrides = { false },
                onSelectTab = { section = it },
            )

            Column(
                modifier = Modifier
                    // Only the section scrolls: the strip above is the one thing
                    // that has to stay put. fill = false so a short section does
                    // not stretch the sheet to the whole screen.
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (section) {
                    MdSection.APPEARANCE -> AppearanceSection(prefs, theme, palette, repository)
                    MdSection.TYPOGRAPHY -> TypographySection(prefs, palette, repository)
                    MdSection.LAYOUT -> LayoutSection(prefs, palette, repository)
                    MdSection.PROGRESS -> ProgressSection(prefs, palette, repository)
                    MdSection.BEHAVIOUR -> BehaviourSection(prefs, palette, repository)
                }
            }
        }
    }
}

@Composable
private fun AppearanceSection(
    prefs: ReaderPrefs,
    theme: ReaderTheme,
    palette: AdvancedPalette,
    repository: ReaderPreferencesRepository,
) {
    val scope = rememberCoroutineScope()
    val eInk = LocalEInk.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ReadingThemeRow(
            prefs = prefs,
            resolved = theme,
            onSelected = { scope.launch { repository.setTheme(it) } },
            onLightThemeSelected = { scope.launch { repository.setLightTheme(it) } },
            onDarkThemeSelected = { scope.launch { repository.setDarkTheme(it) } },
            onAutoNightModeChanged = { scope.launch { repository.setAutoNightMode(it) } },
            onNightScheduleChanged = { start, end ->
                scope.launch { repository.setNightSchedule(start, end) }
            },
            onCustomAccentChanged = { scope.launch { repository.setCustomAccent(it) } },
            onDimImagesInDarkChanged = { scope.launch { repository.setDimImagesInDark(it) } },
        )
        val brightnessSlot = brightnessSlotFor(theme)
        ReadingBrightnessSlider(
            value = prefs.effectiveBrightness(theme, eInk),
            slot = brightnessSlot,
            onChanged = { scope.launch { repository.setBrightness(brightnessSlot, it) } },
        )
        SectionNote(stringResource(R.string.md_settings_size_hint), palette)
    }
}

@Composable
private fun TypographySection(
    prefs: ReaderPrefs,
    palette: AdvancedPalette,
    repository: ReaderPreferencesRepository,
) {
    val scope = rememberCoroutineScope()
    val fontLibrary = rememberFontLibrary(onSelected = { scope.launch { repository.setFont(it) } })
    ReadingFontDropdown(
        selected = prefs.font,
        imported = fontLibrary.fonts,
        enabled = true,
        onSelected = { scope.launch { repository.setFont(it) } },
        onImport = fontLibrary.pick,
        onRemove = fontLibrary.remove,
    )
    // The three that only a Markdown page has come first: they are the ones a
    // reader of these books came for, and burying them under the inherited
    // controls would leave them below the fold.
    FlatLabeledChoiceGroup(
        label = stringResource(R.string.md_paragraph_indent),
        palette = palette,
    ) {
        FlatChoiceRow(palette = palette) {
            listOf(
                R.string.md_indent_on to true,
                R.string.md_indent_off to false,
            ).forEach { (label, value) ->
                FlatChoiceSegment(
                    text = stringResource(label),
                    selected = prefs.mdParagraphIndent == value,
                    enabled = true,
                    palette = palette,
                    onClick = { scope.launch { repository.setMdParagraphIndent(value) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    FlatLabeledChoiceGroup(
        label = stringResource(R.string.md_code_block),
        palette = palette,
    ) {
        FlatChoiceRow(palette = palette) {
            listOf(
                R.string.md_code_scroll to false,
                R.string.md_code_wrap to true,
            ).forEach { (label, value) ->
                FlatChoiceSegment(
                    text = stringResource(label),
                    selected = prefs.mdWrapCode == value,
                    enabled = true,
                    palette = palette,
                    onClick = { scope.launch { repository.setMdWrapCode(value) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    FlatLabeledChoiceGroup(
        label = stringResource(R.string.md_chapter_title),
        palette = palette,
    ) {
        FlatChoiceRow(palette = palette) {
            listOf(
                R.string.md_title_show to false,
                R.string.md_title_hide to true,
            ).forEach { (label, value) ->
                FlatChoiceSegment(
                    text = stringResource(label),
                    selected = prefs.mdHideChapterTitle == value,
                    enabled = true,
                    palette = palette,
                    onClick = { scope.launch { repository.setMdHideChapterTitle(value) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    SectionHairline(palette)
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
        // This page has no publisher: our own stylesheet is the only type
        // there is, so the preview does not pretend otherwise.
        showsPublisherDefault = false,
    )
}

@Composable
private fun LayoutSection(
    prefs: ReaderPrefs,
    palette: AdvancedPalette,
    repository: ReaderPreferencesRepository,
) {
    val scope = rememberCoroutineScope()
    AdvancedLayoutSection(
        prefs = prefs,
        // A Markdown chapter is one scrolling column whatever the reader asked
        // for elsewhere, so the section is told it is scrolled: that is what
        // keeps columns and the vertical-margin switches off the screen
        // instead of offering a reader something this reader cannot do.
        scrolling = true,
        enabled = true,
        showColumns = false,
        palette = palette,
        onPageMarginsChanged = { scope.launch { repository.setPageMargins(it) } },
        onTopMarginChanged = { scope.launch { repository.setTopMargin(it) } },
        onBottomMarginChanged = { scope.launch { repository.setBottomMargin(it) } },
        onVerticalMarginsChanged = { scope.launch { repository.setVerticalMargins(it) } },
        onSyncVerticalMarginsChanged = { scope.launch { repository.setSyncVerticalMargins(it) } },
        // Never shown with `showColumns = false`, but the section still asks.
        onColumnModeChanged = { scope.launch { repository.setColumnMode(it) } },
    )
}

@Composable
private fun BehaviourSection(
    prefs: ReaderPrefs,
    palette: AdvancedPalette,
    repository: ReaderPreferencesRepository,
) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // The one thing this reader decides itself: a chapter is what it turns,
        // not a page, so the row is offered where the EPUB reader offers it for
        // pages and means the same motion.
        FlatLabeledChoiceGroup(
            label = stringResource(R.string.reader_page_turn_style),
            palette = palette,
            note = stringResource(prefs.pageTurnStyle.detail),
        ) {
            FlatChoiceRow(palette = palette) {
                PageTurnStyle.entries.forEach { style ->
                    FlatChoiceSegment(
                        text = stringResource(style.label),
                        selected = prefs.pageTurnStyle == style,
                        enabled = true,
                        palette = palette,
                        onClick = { scope.launch { repository.setPageTurnStyle(style) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProgressSection(
    prefs: ReaderPrefs,
    palette: AdvancedPalette,
    repository: ReaderPreferencesRepository,
) {
    val scope = rememberCoroutineScope()
    // Four switches rather than the EPUB reader's three footer slots: this
    // footer has two lines and no slots to fill, so the reader picks figures.
    val rows = listOf(
        MdFooterField.TITLE to R.string.md_chapter_title,
        MdFooterField.COUNT to R.string.md_footer_count,
        MdFooterField.BOOK_PERCENT to R.string.md_footer_book,
        MdFooterField.SLIDER to R.string.md_footer_slider,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { (field, labelRes) ->
            val checked = field in prefs.mdFooterFields
            FlatSwitchRow(
                title = stringResource(labelRes),
                subtitle = null,
                checked = checked,
                enabled = true,
                onCheckedChange = { on ->
                    val next = if (on) {
                        prefs.mdFooterFields + field
                    } else {
                        prefs.mdFooterFields - field
                    }
                    scope.launch { repository.setMdFooterFields(next) }
                },
            )
        }
        SectionNote(stringResource(R.string.md_settings_footer_hint), palette)
    }
}

@Composable
private fun PresetColumn(
    @StringRes label: Int,
    options: List<Pair<Int, Double?>>,
    selected: Double?,
    palette: AdvancedPalette,
    modifier: Modifier = Modifier,
    onPick: (Double?) -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.labelSmall,
            color = palette.mutedText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        FlatChoiceRow(palette = palette) {
            options.forEach { (textRes, value) ->
                FlatChoiceSegment(
                    text = stringResource(textRes),
                    selected = sameValue(selected, value),
                    enabled = true,
                    palette = palette,
                    onClick = { onPick(value) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Whether two optional multipliers mean the same notch of a preset row. */
private fun sameValue(one: Double?, other: Double?): Boolean =
    if (one == null || other == null) one == other else abs(one - other) < 0.01

@Composable
private fun SectionNote(text: String, palette: AdvancedPalette) {
    Text(text = text, color = palette.mutedText, style = MaterialTheme.typography.bodySmall)
}
