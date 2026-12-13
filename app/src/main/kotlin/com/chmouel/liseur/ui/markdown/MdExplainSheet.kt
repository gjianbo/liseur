package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.companion.CompanionFailure
import com.chmouel.liseur.companion.MdExplainPanel
import com.chmouel.liseur.companion.MdExplainView
import com.chmouel.liseur.companion.MdExplainer
import com.chmouel.liseur.companion.MdFollowUp

/**
 * The explanation of a selected passage of a Markdown book.
 *
 * Under the answer are the three follow-ups: the question a reader has about
 * an explanation is nearly always "plainer", "for example" or "shorter", and
 * asking it again from the passage would cost a second request. They are held
 * while an answer streams, so they cannot race the answer they refine.
 */
@Composable
fun MdExplainSheet(
    explainer: MdExplainer,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onSaveNote: (String) -> Unit,
) {
    val panel by explainer.panel.collectAsState()
    MdAnswerSheet(
        panel = panel,
        onRetry = explainer::retry,
        onDismiss = {
            explainer.close()
            onDismiss()
        },
        onCopy = onCopy,
        onSaveNote = onSaveNote,
        onFollowUp = explainer::followUp,
    )
}

/**
 * One answer to read, and whatever can be done with it.
 *
 * The passage sits on top as the reader picked it, quiet and in italics, and
 * the answer below it in the reading type — the same shape the translation
 * sheet uses, so a passage can be read, translated, explained and recapped
 * without the reader learning four layouts.
 *
 * The answer is a list of blocks: "plainer" and "shorter" replace the first,
 * "example" appends one, and a recap is the first block on its own.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MdAnswerSheet(
    panel: MdExplainPanel?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onSaveNote: ((String) -> Unit)? = null,
    onFollowUp: ((MdFollowUp) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val blocks = panel?.blocks.orEmpty().filter { it.isNotBlank() }
    val answer = blocks.joinToString("\n\n")
    val idle = panel != null && !panel.busy && panel.view != MdExplainView.Setup
    val canAsk = idle && onFollowUp != null && blocks.isNotEmpty()
    val canKeep = idle && answer.isNotBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            panel?.selection?.takeIf { it.isNotBlank() }?.let { Selection(it) }
            if (blocks.isEmpty()) {
                when (val view = panel?.view) {
                    null, MdExplainView.Working -> Loading()
                    MdExplainView.Setup -> Message(stringResource(R.string.md_explain_setup))
                    is MdExplainView.Failed -> Failed(view, onRetry = onRetry)
                    MdExplainView.Idle -> Unit
                }
            } else {
                blocks.forEach { block ->
                    SelectionContainer {
                        Text(
                            text = block,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.2f,
                            ),
                        )
                    }
                }
                (panel?.view as? MdExplainView.Failed)?.let { Failed(it, onRetry = onRetry) }
                if (panel?.busy == true) Loading()
            }
            if (canAsk) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MdFollowUp.entries.forEach { kind ->
                        AssistChip(
                            onClick = { onFollowUp?.invoke(kind) },
                            label = { Text(stringResource(kind.label())) },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canKeep) {
                    TextButton(onClick = { onCopy(answer) }) { Text(stringResource(R.string.md_explain_copy)) }
                    onSaveNote?.let { save ->
                        TextButton(onClick = { save(answer) }) { Text(stringResource(R.string.companion_save_note)) }
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
        }
    }
}

/** The three follow-ups, as the reader sees them. */
private fun MdFollowUp.label(): Int = when (this) {
    MdFollowUp.PLAINER -> R.string.md_explain_plainer
    MdFollowUp.EXAMPLE -> R.string.md_explain_example
    MdFollowUp.SHORTER -> R.string.md_explain_shorter
}

/** The passage as selected, or the chapter's title: quiet, in italics, held to two lines. */
@Composable
private fun Selection(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Loading() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource(R.string.md_explain_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Failed(failed: MdExplainView.Failed, onRetry: () -> Unit) {
    Message(failureText(failed.failure))
    if (failed.failure != CompanionFailure.CANCELLED) {
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.companion_retry)) }
    }
}

/**
 * What went wrong, in the companion's own words: the same resources the
 * EPUB panel uses, so one failure reads the same wherever it happens.
 */
@Composable
private fun failureText(failure: CompanionFailure): String = stringResource(
    when (failure) {
        CompanionFailure.CANCELLED -> R.string.companion_failed_cancelled
        CompanionFailure.KEY -> R.string.companion_failed_key
        CompanionFailure.RATE_LIMITED -> R.string.companion_failed_rate_limited
        CompanionFailure.LOCAL_NETWORK -> R.string.companion_failed_local_network
        CompanionFailure.NETWORK -> R.string.companion_failed_network
        CompanionFailure.MODEL_MISSING -> R.string.companion_failed_model_missing
        CompanionFailure.SERVER -> R.string.companion_failed_server
        CompanionFailure.MALFORMED -> R.string.companion_failed_malformed
        CompanionFailure.REFUSED -> R.string.companion_failed_refused
        CompanionFailure.LIMIT -> R.string.companion_failed_limit
        CompanionFailure.TOO_LONG -> R.string.companion_failed_too_long
        CompanionFailure.UNREADABLE -> R.string.companion_failed_unreadable
    },
)
