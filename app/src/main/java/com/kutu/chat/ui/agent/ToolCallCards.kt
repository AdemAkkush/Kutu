package com.kutu.chat.ui.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kutu.chat.domain.agent.AgentToolRecord
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.PendingApproval
import com.kutu.chat.domain.agent.ToolStatus
import com.kutu.chat.ui.theme.LocalCodeColors
import com.kutu.chat.ui.theme.LocalDarkTheme

@Composable
fun ToolCallList(
    events: List<AgentToolRecord>,
    pendingApproval: PendingApproval?,
    canUndo: Boolean,
    onApproval: (ApprovalDecision) -> Unit,
    onUndo: (String) -> Unit,
) {
    if (events.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        events.forEach { record ->
            val awaiting = record.status == ToolStatus.AWAITING_APPROVAL && pendingApproval?.toolCallId == record.id
            ToolCallCard(
                record = record,
                awaitingApproval = awaiting,
                approvalDetail = if (awaiting) pendingApproval?.detail.orEmpty() else "",
                canUndo = canUndo && record.status == ToolStatus.COMPLETED && record.checkpointId.isNotBlank(),
                onApproval = onApproval,
                onUndo = { onUndo(record.id) },
            )
        }
    }
}

@Composable
private fun ToolCallCard(
    record: AgentToolRecord,
    awaitingApproval: Boolean,
    approvalDetail: String,
    canUndo: Boolean,
    onApproval: (ApprovalDecision) -> Unit,
    onUndo: () -> Unit,
) {
    var expanded by remember(record.id, awaitingApproval) {
        mutableStateOf(awaitingApproval || record.status == ToolStatus.ERROR)
    }
    val dark = LocalDarkTheme.current
    val addColor = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val delColor = if (dark) Color(0xFFF87171) else Color(0xFFB91C1C)
    val warnColor = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309)

    val borderColor = when {
        awaitingApproval -> warnColor.copy(alpha = 0.7f)
        record.status == ToolStatus.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (record.status) {
                    ToolStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    ToolStatus.AWAITING_APPROVAL -> Icon(Icons.Default.Shield, null, tint = warnColor, modifier = Modifier.size(18.dp))
                    ToolStatus.COMPLETED -> Icon(Icons.Default.CheckCircle, null, tint = addColor, modifier = Modifier.size(17.dp))
                    ToolStatus.ERROR -> Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(17.dp))
                    ToolStatus.REJECTED -> Icon(Icons.Default.Close, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                    ToolStatus.UNDONE -> Icon(Icons.AutoMirrored.Filled.Undo, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(17.dp))
                }
                Icon(toolIcon(record.name), null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            AgentTools.displayTitle(record.name),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                        if (record.addedLines > 0 || record.removedLines > 0) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (record.addedLines > 0) {
                                    Text("+${record.addedLines}", style = MaterialTheme.typography.labelSmall, color = addColor, fontFamily = FontFamily.Monospace)
                                }
                                if (record.removedLines > 0) {
                                    Text("-${record.removedLines}", style = MaterialTheme.typography.labelSmall, color = delColor, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                        if (record.status == ToolStatus.UNDONE) {
                            Text("Geri alındı", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                    if (record.summary.isNotBlank()) {
                        Text(
                            record.summary,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (record.durationMs > 0 && record.status != ToolStatus.RUNNING) {
                    Text(
                        if (record.durationMs < 1000) "${record.durationMs} ms" else "%.1f sn".format(record.durationMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded || awaitingApproval) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (awaitingApproval && approvalDetail.isNotBlank() && record.diff.isBlank()) {
                        Surface(
                            color = LocalCodeColors.current.background,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                approvalDetail,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = LocalCodeColors.current.text,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    if (record.diff.isNotBlank()) {
                        UnifiedDiffView(record.diff)
                    }
                    if (record.output.isNotBlank()) {
                        Surface(
                            color = LocalCodeColors.current.background,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                            ) {
                                Text(
                                    record.output.take(4000),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = LocalCodeColors.current.text,
                                )
                            }
                        }
                    }
                    if (awaitingApproval) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(onClick = { onApproval(ApprovalDecision.APPROVE) }) {
                                Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Onayla")
                            }
                            OutlinedButton(onClick = { onApproval(ApprovalDecision.REJECT) }) {
                                Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Reddet")
                            }
                            FilledTonalButton(onClick = { onApproval(ApprovalDecision.APPROVE_AND_AUTO) }) {
                                Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("Otonom")
                            }
                        }
                    } else if (canUndo) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onUndo) {
                                Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Değişikliği geri al")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UnifiedDiffView(diff: String) {
    val code = LocalCodeColors.current
    val dark = LocalDarkTheme.current
    val addBg = if (dark) Color(0x3322C55E) else Color(0x2616A34A)
    val delBg = if (dark) Color(0x33EF4444) else Color(0x26DC2626)
    val addFg = if (dark) Color(0xFF86EFAC) else Color(0xFF14532D)
    val delFg = if (dark) Color(0xFFFCA5A5) else Color(0xFF7F1D1D)
    val hunkFg = if (dark) Color(0xFF93C5FD) else Color(0xFF1D4ED8)
    val lines = remember(diff) { diff.split('\n') }

    Surface(
        color = code.background,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
        ) {
            lines.forEach { line ->
                val isAdd = line.startsWith('+') && !line.startsWith("+++")
                val isDel = line.startsWith('-') && !line.startsWith("---")
                val isHunk = line.startsWith("@@") || line.startsWith("---") || line.startsWith("+++")
                val bg = when {
                    isAdd -> addBg
                    isDel -> delBg
                    else -> Color.Transparent
                }
                val fg = when {
                    isAdd -> addFg
                    isDel -> delFg
                    isHunk -> hunkFg
                    else -> code.text
                }
                Text(
                    text = line.ifEmpty { " " },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (isHunk) FontWeight.SemiBold else FontWeight.Normal,
                    color = fg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 10.dp, vertical = 1.dp),
                )
            }
        }
    }
}

private fun toolIcon(name: String): ImageVector = when (name) {
    AgentTools.LIST_DIR -> Icons.Default.FolderOpen
    AgentTools.READ_FILE -> Icons.Default.Description
    AgentTools.SEARCH_FILES -> Icons.Default.Search
    AgentTools.FIND_FILES -> Icons.Default.FindInPage
    AgentTools.CODE_OUTLINE -> Icons.Default.AccountTree
    AgentTools.WEB_FETCH -> Icons.Default.Language
    AgentTools.WRITE_FILE -> Icons.AutoMirrored.Filled.NoteAdd
    AgentTools.EDIT_FILE -> Icons.Default.Edit
    AgentTools.DELETE_FILE -> Icons.Default.DeleteOutline
    AgentTools.MOVE_FILE -> Icons.AutoMirrored.Filled.DriveFileMove
    AgentTools.RUN_SHELL -> Icons.Default.Terminal
    AgentTools.TERMUX_RUN -> Icons.Default.Build
    AgentTools.GITHUB_STATUS -> Icons.Default.CloudSync
    AgentTools.GITHUB_PULL -> Icons.Default.CloudDownload
    AgentTools.GITHUB_PUSH -> Icons.Default.CloudUpload
    AgentTools.GITHUB_CI_STATUS -> Icons.Default.Build
    AgentTools.GITHUB_CI_LOGS -> Icons.AutoMirrored.Filled.ReceiptLong
    AgentTools.GITHUB_RUN_WORKFLOW -> Icons.Default.PlayArrow
    AgentTools.GITHUB_ISSUES -> Icons.Default.BugReport
    AgentTools.GITHUB_CREATE_PR -> Icons.AutoMirrored.Filled.MergeType
    else -> Icons.Default.Description
}
