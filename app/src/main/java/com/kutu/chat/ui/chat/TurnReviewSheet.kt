package com.kutu.chat.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kutu.chat.domain.agent.TurnFileChange
import com.kutu.chat.domain.agent.TurnReview
import com.kutu.chat.ui.agent.UnifiedDiffView

/**
 * Bir ajan turunda değişen tüm dosyaları tek sayfada gösterir: dosya başına fark,
 * hepsini tek dokunuşla geri alma ve bağlı depoya gönderme.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TurnReviewSheet(
    review: TurnReview?,
    busy: Boolean,
    error: String?,
    onUndoAll: () -> Unit,
    onPush: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmUndo by remember { mutableStateOf(false) }
    var pushing by remember { mutableStateOf(false) }
    var commitMessage by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Turun değişiklikleri", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            when {
                error != null -> Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                review == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
                review.files.isEmpty() -> Text(
                    "Bu turda değişip hâlâ duran bir dosya yok (hepsi geri alınmış ya da aynı kalmış olabilir).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    val added = review.files.sumOf { it.added }
                    val removed = review.files.sumOf { it.removed }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${review.files.size} dosya · ${review.undoableSteps} adım",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("+$added", style = MaterialTheme.typography.labelLarge, color = ADDED_GREEN)
                        Text("−$removed", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(review.files, key = { it.path }) { file -> FileChangeRow(file) }
                    }
                    if (pushing) {
                        OutlinedTextField(
                            value = commitMessage,
                            onValueChange = { commitMessage = it },
                            label = { Text("Commit mesajı") },
                            placeholder = { Text("Ne değişti?") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = !busy,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { confirmUndo = true }, enabled = !busy) {
                            Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Hepsini geri al")
                        }
                        if (review.canPush) {
                            Button(
                                onClick = {
                                    if (!pushing) pushing = true
                                    else onPush(commitMessage.ifBlank { defaultCommitMessage(review) })
                                },
                                enabled = !busy,
                            ) {
                                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(if (pushing) "Gönder" else "Onayla ve gönder")
                            }
                        }
                        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    if (review.canPush) {
                        Text(
                            "Gönderme, çalışma alanındaki diğer yerel değişiklikleri de aynı commit'e katar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    if (confirmUndo && review != null) {
        AlertDialog(
            onDismissRequest = { confirmUndo = false },
            title = { Text("Tüm değişiklikler geri alınsın mı?") },
            text = { Text("${review.files.size} dosya bu turdan önceki hâline döner. Turdan sonra elle yaptığınız değişiklikler de bu dosyalarda kaybolur.") },
            confirmButton = {
                TextButton(onClick = { confirmUndo = false; onUndoAll() }) {
                    Text("Geri al", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmUndo = false }) { Text("Vazgeç") } },
        )
    }
}

private val ADDED_GREEN = Color(0xFF22C55E)

private fun defaultCommitMessage(review: TurnReview): String {
    val names = review.files.take(3).joinToString(", ") { it.path.substringAfterLast('/') }
    val more = if (review.files.size > 3) " ve ${review.files.size - 3} dosya daha" else ""
    return "Kutu ajanı: $names$more güncellendi"
}

@Composable
private fun FileChangeRow(file: TurnFileChange) {
    var open by remember { mutableStateOf(false) }
    val (label, color) = when (file.kind) {
        TurnFileChange.Kind.ADDED -> "yeni" to ADDED_GREEN
        TurnFileChange.Kind.DELETED -> "silindi" to MaterialTheme.colorScheme.error
        TurnFileChange.Kind.MODIFIED -> "değişti" to MaterialTheme.colorScheme.primary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(color.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Text(
                file.path,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("+${file.added}", style = MaterialTheme.typography.labelSmall, color = ADDED_GREEN)
            Text("−${file.removed}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (open) "Farkı gizle" else "Farkı göster",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open && file.diff.isNotBlank()) {
            Box(Modifier.padding(horizontal = 6.dp).padding(bottom = 6.dp)) { UnifiedDiffView(file.diff) }
        }
    }
}
