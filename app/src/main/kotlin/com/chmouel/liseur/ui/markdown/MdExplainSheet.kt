package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
    onSaveNote: ((String) -> Unit)? = null,
    onAskQuestion: (String) -> Unit,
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
        onAskQuestion = onAskQuestion,
    )
}

/**
 * One answer to read, and whatever can be done with it.
 *
 * The passage sits on top as the reader picked it, quiet and in italics, and
 * the answer below it in the reading type. Rewrites replace the latest block.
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
    onAskQuestion: ((String) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // A question keeps its place before the answer starts arriving: dropping the
    // empty block would hide what the reader just asked until the first token.
    val blocks = panel?.blocks.orEmpty().filter { it.text.isNotBlank() || it.question.isNotBlank() }
    val answer = blocks.map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n")
    val idle = panel != null && !panel.busy && panel.view != MdExplainView.Setup
    // The chips and the field stay in place while an answer streams, greyed out:
    // removing them would move the sheet under the reader's thumb mid-answer.
    val canAsk = panel != null && panel.view != MdExplainView.Setup && blocks.isNotEmpty()
    val canKeep = idle && answer.isNotBlank()
    val scroll = rememberScrollState()
    // A chip or a question appends below what the reader was reading, so the new
    // answer is off screen until it is scrolled to: asking and reading nothing
    // would look like the tap did not take.
    LaunchedEffect(blocks.size) {
        withFrameNanos { }
        scroll.animateScrollTo(scroll.maxValue)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 560.dp)
                .verticalScroll(scroll)
                // The field is at the bottom of the sheet, which is where the
                // keyboard arrives: without this it opens over the question.
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            panel?.selection?.takeIf { it.isNotBlank() }?.let { Selection(it) }
            if (blocks.isEmpty()) {
                when (val view = panel?.view) {
                    null, MdExplainView.Working -> Loading(skeleton = true)
                    MdExplainView.Setup -> Message(stringResource(R.string.md_explain_setup))
                    is MdExplainView.Failed -> Failed(view, onRetry = onRetry)
                    MdExplainView.Idle -> Unit
                }
            } else {
                blocks.forEach { block ->
                    if (block.question.isNotBlank()) Question(block.question)
                    if (block.text.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = block.text,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.2f,
                                ),
                            )
                        }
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
                            enabled = idle,
                            label = { Text(stringResource(kind.label())) },
                        )
                    }
                }
                // The chips are the questions nearly every reader has; this is
                // the one they actually have, in their own words.
                onAskQuestion?.let { AskRow(onSend = it, enabled = idle) }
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

/** What the reader asked in their own words, above the answer it produced. */
@Composable
private fun Question(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary,
    )
}

/** One line to type a question on, sent by the keyboard or the button. */
@Composable
private fun AskRow(onSend: (String) -> Unit, enabled: Boolean) {
    var draft by remember { mutableStateOf("") }
    val send = {
        val text = draft.trim()
        if (enabled && text.isNotEmpty()) {
            onSend(text)
            draft = ""
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            placeholder = { Text(stringResource(R.string.md_explain_ask_hint)) },
            textStyle = MaterialTheme.typography.bodyMedium,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        FilledIconButton(onClick = send, enabled = enabled && draft.isNotBlank()) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Send,
                contentDescription = stringResource(R.string.md_explain_ask_send),
            )
        }
    }
}

@Composable
private fun Loading(skeleton: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Say what is happening, not what is being read: the chapter is context,
        // not what goes to the model, and "reading this chapter" read as if the
        // whole chapter were being handed over.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
                text = stringResource(R.string.md_explain_generating),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (skeleton) {
            SkeletonLine(1f)
            SkeletonLine(0.96f)
            SkeletonLine(0.88f)
            SkeletonLine(0.55f)
        }
    }
}

/** One grey bar where a line of the answer will be. */
@Composable
private fun SkeletonLine(fraction: Float) {
    Box(
        Modifier
            .fillMaxWidth(fraction)
            .height(14.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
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
