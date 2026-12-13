package com.chmouel.liseur.ui.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.chmouel.liseur.companion.MdRecap

/**
 * What one chapter said, for a reader who just read it.
 *
 * No follow-ups here: a recap is a summary to read once, where an explanation
 * is a conversation about a passage. The answer, the failures and the copy
 * button are the ones the explanation already had.
 */
@Composable
fun MdRecapSheet(
    recap: MdRecap,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
) {
    val panel by recap.panel.collectAsState()
    MdAnswerSheet(
        panel = panel,
        onRetry = recap::retry,
        onDismiss = {
            recap.close()
            onDismiss()
        },
        onCopy = onCopy,
    )
}
