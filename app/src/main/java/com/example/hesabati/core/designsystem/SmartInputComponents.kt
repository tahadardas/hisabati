package com.example.hesabati.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Drafts
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.hesabati.core.smart.LearnedSuggestion
import com.example.hesabati.core.smart.TransactionEntryDraft

/**
 * Keyboard-safe inline learned autocomplete panel.
 * Renders directly inside scrollable sheets (never clipped by IME, never steals focus).
 * - When query is non-blank: shows ranked matching suggestions with frequency & context badges.
 * - When query is blank: shows a compact horizontal bar of most frequent learned entries.
 */
@Composable
fun SmartLearnedSuggestionsPanel(
    query: String,
    suggestions: List<LearnedSuggestion>,
    onSelect: (LearnedSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    emptyQueryLabel: String = "من قيودك المتكررة:",
    subtitleResolver: ((LearnedSuggestion) -> String)? = null,
    testTagPrefix: String = "smart_suggestion"
) {
    val semantic = LocalHesabatiColors.current
    val borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val panelBorder = remember(borderColor) { BorderStroke(1.dp, borderColor) }

    if (suggestions.isNotEmpty()) {
        if (query.isNotBlank()) {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_dropdown"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = panelBorder,
                tonalElevation = 2.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "اقتراحات تلقائية من إدخالاتك السابقة (${suggestions.size})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    HorizontalDivider(color = semantic.cardBorder)
                    suggestions.forEachIndexed { idx, item ->
                        val subtitle = subtitleResolver?.invoke(item).orEmpty().ifBlank { item.secondaryInfo }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable { onSelect(item) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("${testTagPrefix}_item_$idx"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Filled.History,
                                    contentDescription = null,
                                    tint = semantic.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (subtitle.isNotBlank()) {
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = semantic.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (item.usageCount > 1) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "×${item.usageCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        if (idx < suggestions.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                color = semantic.cardBorder.copy(alpha = 0.5f)
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Filled.History,
                        contentDescription = null,
                        tint = semantic.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = emptyQueryLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.textSecondary
                    )
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(
                        items = suggestions.take(6),
                        key = { _, item -> item.text }
                    ) { idx, item ->
                        AssistChip(
                            onClick = { onSelect(item) },
                            label = {
                                Text(
                                    text = if (item.usageCount > 1) "${item.text} (×${item.usageCount})" else item.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.testTag("${testTagPrefix}_quick_$idx")
                        )
                    }
                }
            }
        }
    }
}

/**
 * Overload accepting just summary text (V3 FIX 54: keeps Dashboard / AppShell independent of full draft serialization).
 */
@Composable
fun SavedDraftResumeCard(
    draftSummary: String,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalHesabatiColors.current
    val border = remember(semantic.warning) { BorderStroke(1.dp, semantic.warning.copy(alpha = 0.45f)) }

    Surface(
        onClick = onResume,
        modifier = modifier
            .fillMaxWidth()
            .testTag("saved_draft_resume_card"),
        shape = RoundedCornerShape(16.dp),
        color = semantic.warning.copy(alpha = 0.11f),
        border = border
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(semantic.warning.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Drafts,
                    contentDescription = "مسودة قيد محفوظة",
                    tint = semantic.warning,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "مسودة قيد محفوظة بانتظار الإكمال",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = draftSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(
                onClick = onResume,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("resume_draft_button")
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(2.dp))
                Text("إكمال", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
            IconButton(
                onClick = onDiscard,
                modifier = Modifier.testTag("discard_saved_draft_button")
            ) {
                Icon(
                    Icons.Filled.DeleteOutline,
                    contentDescription = "حذف المسودة",
                    tint = semantic.expense,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * Prominent banner card shown on Dashboard & Transactions when a saved draft exists.
 */
@Composable
fun SavedDraftResumeCard(
    draft: TransactionEntryDraft,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier
) {
    SavedDraftResumeCard(
        draftSummary = draft.summaryArabic(),
        onResume = onResume,
        onDiscard = onDiscard,
        modifier = modifier
    )
}

/**
 * Confirmation dialog shown when pressing Back or dismissing an entry sheet with unsaved data.
 */
@Composable
fun UnsavedEntryExitDialog(
    title: String,
    message: String,
    canSaveAsDraft: Boolean,
    onSaveAsDraft: (() -> Unit)? = null,
    onContinueEditing: () -> Unit,
    onDiscardAndExit: () -> Unit
) {
    val semantic = LocalHesabatiColors.current
    AlertDialog(
        onDismissRequest = onContinueEditing,
        icon = {
            Icon(
                imageVector = if (canSaveAsDraft) Icons.Filled.SaveAs else Icons.Filled.Close,
                contentDescription = null,
                tint = if (canSaveAsDraft) MaterialTheme.colorScheme.primary else semantic.warning
            )
        },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if (canSaveAsDraft && onSaveAsDraft != null) {
                    Button(
                        onClick = onSaveAsDraft,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("exit_dialog_save_draft_button")
                    ) {
                        Icon(Icons.Filled.Drafts, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("حفظ كمسودة والخروج", fontWeight = FontWeight.Bold)
                    }
                }
                FilledTonalButton(
                    onClick = onContinueEditing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("exit_dialog_continue_button")
                ) {
                    Text("متابعة الإدخال", fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = onDiscardAndExit,
                    colors = ButtonDefaults.textButtonColors(contentColor = semantic.expense),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("exit_dialog_discard_button")
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تجاهل ومسح البيانات")
                }
            }
        },
        confirmButton = {},
        dismissButton = {}
    )
}
