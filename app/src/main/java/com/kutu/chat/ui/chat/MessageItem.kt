package com.kutu.chat.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.STATUS_ERROR
import com.kutu.chat.domain.Attachments
import com.kutu.chat.domain.ErrorAction
import com.kutu.chat.domain.ErrorClassifier
import com.kutu.chat.domain.ErrorKind
import com.kutu.chat.domain.Generation
import com.kutu.chat.domain.ModelRef
import com.kutu.chat.domain.Providers
import com.kutu.chat.domain.Versions
import com.kutu.chat.domain.agent.AgentToolEvents
import com.kutu.chat.domain.agent.AgentToolRecord
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.PlanDecision
import com.kutu.chat.domain.agent.ToolStatus
import com.kutu.chat.domain.splitThinking
import com.kutu.chat.ui.agent.ToolCallList
import com.kutu.chat.ui.components.AttachmentStrip
import com.kutu.chat.ui.components.KutuLogo
import com.kutu.chat.ui.components.MarkdownView
import com.kutu.chat.ui.components.TypingDots
import com.kutu.chat.ui.theme.LocalDarkTheme
import kotlinx.coroutines.delay

/** "3,2 sn" biçiminde süre. */
fun formatSeconds(ms: Long): String = "%.1f sn".format(ms / 1000.0).replace('.', ',')

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserMessage(
    message: MessageEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean,
    onPruneAfter: (() -> Unit)? = null,
) {
    val attachments = remember(message.attachments) { Attachments.parse(message.attachments) }
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)
    val brush = remember(scheme.primaryContainer, scheme.tertiaryContainer) {
        Brush.linearGradient(listOf(scheme.primaryContainer, lerp(scheme.primaryContainer, scheme.tertiaryContainer, 0.55f)))
    }
    Row(modifier = Modifier.fillMaxWidth().padding(start = 40.dp), horizontalArrangement = Arrangement.End) {
        Box {
            Box(
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .clip(shape)
                    .background(brush)
                    .combinedClickable(onClick = {}, onLongClick = { menu = true }),
            ) {
                CompositionLocalProvider(LocalContentColor provides scheme.onPrimaryContainer) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (attachments.isNotEmpty()) AttachmentStrip(attachments)
                        if (message.content.isNotBlank()) Text(text = message.content, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Kopyala") },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    onClick = { clipboard.setText(AnnotatedString(message.content)); menu = false },
                )
                if (enabled) {
                    DropdownMenuItem(
                        text = { Text("Düzenle ve yeniden gönder") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = { menu = false; onEdit() },
                    )
                    if (onPruneAfter != null) {
                        DropdownMenuItem(
                            text = { Text("Buradan sonrasını temizle") },
                            leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
                            onClick = { menu = false; onPruneAfter() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Sil") },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
fun AssistantMessage(
    message: MessageEntity,
    generation: Generation?,
    isLast: Boolean,
    speaking: Boolean,
    preparingSpeech: Boolean,
    canEdit: Boolean,
    onRegenerate: () -> Unit,
    onRegenerateWith: () -> Unit,
    onShare: (String) -> Unit,
    onPickModel: () -> Unit,
    onSpeak: (String) -> Unit,
    onDelete: () -> Unit,
    onVersion: (Int) -> Unit,
    onContinue: () -> Unit,
    onApproval: (ApprovalDecision) -> Unit = {},
    onAnswerQuestion: (String) -> Unit = {},
    onRespondPlan: (PlanDecision) -> Unit = {},
    onUndoTool: (String) -> Unit = {},
    onStopCommand: (() -> Unit)? = null,
    onReviewTurn: (() -> Unit)? = null,
    onPruneAfter: (() -> Unit)? = null,
    workspaceDir: java.io.File? = null,
    onOpenSettings: (() -> Unit)? = null,
    onCompact: (() -> Unit)? = null,
    onStartQwen4: (() -> Unit)? = null,
) {
    val versionCount = remember(message.versions) { Versions.count(message) }
    var overflow by remember { mutableStateOf(false) }
    var copiedAnswer by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val streaming = generation != null && generation.messageId == message.id
    val rawText = if (streaming) generation!!.text else message.content
    val reasoning = if (streaming) generation!!.reasoning else message.reasoning
    val toolEvents = if (streaming) generation!!.toolEvents else remember(message.toolEvents) { AgentToolEvents.parse(message.toolEvents) }
    val pendingApproval = if (streaming) generation!!.pendingApproval else null
    val pendingQuestion = if (streaming) generation!!.pendingQuestion else null
    val pendingPlan = if (streaming) generation!!.pendingPlan else null
    val split = remember(rawText, reasoning) { splitThinking(rawText, reasoning) }
    val waiting = streaming && split.answer.isBlank() && split.thinking.isBlank() && toolEvents.isEmpty() && generation!!.notice.isBlank()
    val ref = remember(message.model) { ModelRef.parse(message.model) }

    LaunchedEffect(copiedAnswer) {
        if (copiedAnswer) {
            delay(1500)
            copiedAnswer = false
        }
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Başlık: tek ince satır (logo · model · sağlayıcı · süre). Araç/token özeti adımlar bölümünde.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            KutuLogo(16.dp)
            val meta = buildList {
                if (ref.provider != Providers.NVIDIA) add(Providers.name(ref.provider))
                if (!streaming && message.durationMs > 0) add(formatSeconds(message.durationMs))
            }
            Text(
                ref.display.ifBlank { "Asistan" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (meta.isNotEmpty()) {
                Text(
                    meta.joinToString(" · ", prefix = "· "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                )
            }
        }

        // Canlı durum şeritleri (yeniden bağlanma / ajan adım ilerlemesi / ilk yanıt bekleme)
        if (streaming) {
            val notice = generation!!.notice
            val isReconnect = notice.contains("Bağlantı", ignoreCase = true) || notice.contains("yeniden deneniyor", ignoreCase = true)
            when {
                isReconnect -> ReconnectStatusBanner(notice)
                generation.agentStep > 0 -> LiveAgentStatusBar(
                    step = generation.agentStep,
                    maxSteps = generation.agentMaxSteps,
                    notice = notice,
                    toolEvents = toolEvents,
                    awaitingApproval = pendingApproval != null || pendingPlan != null,
                    awaitingAnswer = pendingQuestion != null,
                    hasAnswer = split.answer.isNotBlank(),
                    tokensUsed = generation.tokensUsed,
                )
                notice.isNotBlank() -> LiveNoticePill(notice)
                waiting -> WaitingResponsePill()
            }
        }

        if (split.thinking.isNotBlank()) {
            ThinkingBlock(split.thinking, active = streaming && split.answer.isBlank() && toolEvents.none { it.status == ToolStatus.RUNNING })
        }

        if (toolEvents.isNotEmpty()) {
            AgentStepsSection(
                events = toolEvents,
                streaming = streaming,
                tokens = message.promptTokens + message.completionTokens,
                promptTokens = message.promptTokens,
                cachedTokens = message.cachedTokens,
                cost = message.cost,
                onReview = if (canEdit && !streaming) onReviewTurn else null,
            ) { shown ->
            ToolCallList(
                events = shown,
                pendingApproval = pendingApproval,
                pendingQuestion = pendingQuestion,
                pendingPlan = pendingPlan,
                canUndo = canEdit && !streaming,
                dockHandlesInteractive = true,
                workspaceDir = workspaceDir,
                onApproval = onApproval,
                onAnswerQuestion = onAnswerQuestion,
                onRespondPlan = onRespondPlan,
                onUndo = onUndoTool,
                onStopCommand = if (streaming) onStopCommand else null,
            )
            }
        }

        if (split.answer.isNotBlank()) {
            SelectionContainer {
                MarkdownView(
                    text = split.answer,
                    workspaceDir = workspaceDir,
                    isStreaming = streaming,
                )
            }
        }

        if (message.status == STATUS_ERROR && message.error.isNotBlank()) {
            MessageErrorCard(
                error = message.error,
                hasPartialContent = message.content.isNotBlank(),
                showActions = isLast,
                onContinue = onContinue,
                onRegenerate = onRegenerate,
                onPickModel = onPickModel,
                onOpenSettings = onOpenSettings,
                onCompact = onCompact,
                onStartQwen4 = onStartQwen4,
            )
        }

        if (!streaming && split.answer.isNotBlank()) {
            Row(modifier = Modifier.offset(x = (-8).dp), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(
                    if (copiedAnswer) Icons.Default.Check else Icons.Default.ContentCopy,
                    if (copiedAnswer) "Kopyalandı" else "Kopyala",
                    tint = if (copiedAnswer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    clipboard.setText(AnnotatedString(split.answer))
                    copiedAnswer = true
                }
                // Eski mesajlarda yalnızca kopyala ve "diğer"; sesli okuma/yeniden üretme son yanıtta.
                if (speaking && preparingSpeech) {
                    Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp) }
                } else if (isLast || speaking) {
                    ActionIcon(if (speaking) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp, if (speaking) "Okumayı durdur" else "Sesli oku") { onSpeak(split.answer) }
                }
                if (isLast) ActionIcon(Icons.Default.Refresh, "Yeniden üret", onClick = onRegenerate)
                if (versionCount > 1 && canEdit) {
                    val active = message.activeVersion.coerceIn(0, versionCount - 1)
                    ActionIcon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Önceki sürüm", enabled = active > 0) { onVersion(active - 1) }
                    Text("${active + 1}/$versionCount", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ActionIcon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Sonraki sürüm", enabled = active < versionCount - 1) { onVersion(active + 1) }
                }
                if (canEdit) {
                    Box {
                        ActionIcon(Icons.Default.MoreHoriz, "Diğer") { overflow = true }
                        DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                            if (isLast) DropdownMenuItem(text = { Text("Başka modelle yanıtla") }, onClick = { overflow = false; onRegenerateWith() })
                            DropdownMenuItem(text = { Text("Paylaş") }, onClick = { overflow = false; onShare(split.answer) })
                            if (onPruneAfter != null) {
                                DropdownMenuItem(text = { Text("Buradan sonrasını temizle") }, onClick = { overflow = false; onPruneAfter() })
                            }
                            DropdownMenuItem(text = { Text("Bu yanıtı sil") }, onClick = { overflow = false; onDelete() })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentTurnSummaryPill(
    events: List<AgentToolRecord>,
    tokens: Long = 0,
    promptTokens: Long = 0,
    cachedTokens: Long = 0,
    cost: Double = 0.0,
) {
    val totalAdded = remember(events) { events.sumOf { it.addedLines } }
    val totalRemoved = remember(events) { events.sumOf { it.removedLines } }
    val label = buildString {
        append("${events.size} araç")
        if (totalAdded > 0 || totalRemoved > 0) {
            append(" · +$totalAdded -$totalRemoved")
        }
        if (tokens > 0) append(" · ${formatTokens(tokens)} token")
        if (cachedTokens > 0 && promptTokens > 0) append(" · %${cachedTokens * 100 / promptTokens} önbellek")
        if (cost > 0) append(" · $" + String.format(java.util.Locale.US, if (cost < 0.01) "%.4f" else "%.2f", cost))
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(Icons.Default.Bolt, null, modifier = Modifier.size(11.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun WaitingResponsePill() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TypingDots()
            Text(
                "Yanıt hazırlanıyor…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LiveNoticePill(notice: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            Text(
                notice,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ReconnectStatusBanner(notice: String) {
    val dark = LocalDarkTheme.current
    val warnAccent = if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)
    val warnBg = if (dark) Color(0xFF261E0F) else Color(0xFFFFFBEB)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = warnBg,
        border = BorderStroke(1.dp, warnAccent.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Default.SyncProblem, null, tint = warnAccent, modifier = Modifier.size(18.dp))
            Text(
                notice,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = warnAccent)
        }
    }
}

@Composable
private fun LiveAgentStatusBar(
    step: Int,
    maxSteps: Int,
    notice: String,
    toolEvents: List<AgentToolRecord>,
    awaitingApproval: Boolean,
    awaitingAnswer: Boolean = false,
    hasAnswer: Boolean,
    tokensUsed: Long = 0,
) {
    val dark = LocalDarkTheme.current
    val runningTool = toolEvents.lastOrNull { it.status == ToolStatus.RUNNING }
    val warnAccent = if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)
    val paused = awaitingApproval || awaitingAnswer
    val phaseText = when {
        awaitingApproval -> "Kullanıcı onayı bekleniyor"
        awaitingAnswer -> "Sorunuz yanıt bekliyor"
        runningTool != null -> "${AgentTools.displayTitle(runningTool.name)} çalışıyor…"
        notice.isNotBlank() && !notice.startsWith("Adım ") -> notice
        hasAnswer -> "Yanıt yazılıyor…"
        else -> "Planlanıyor…"
    }
    val stepLabel = (if (maxSteps > 0) "Adım $step/$maxSteps" else "Adım $step") +
        (if (tokensUsed > 0) " · ${formatTokens(tokensUsed)} token" else "")

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = when {
            awaitingApproval -> warnAccent.copy(alpha = 0.14f)
            awaitingAnswer -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            1.dp,
            when {
                awaitingApproval -> warnAccent.copy(alpha = 0.55f)
                awaitingAnswer -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    awaitingApproval -> Icon(Icons.Default.Shield, null, tint = warnAccent, modifier = Modifier.size(16.dp))
                    awaitingAnswer -> Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    else -> CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                ) {
                    Text(
                        stepLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    phaseText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!paused) {
                if (maxSteps > 0) {
                    LinearProgressIndicator(
                        progress = { (step.toFloat() / maxSteps.toFloat()).coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageErrorCard(
    error: String,
    hasPartialContent: Boolean,
    showActions: Boolean,
    onContinue: () -> Unit,
    onRegenerate: () -> Unit,
    onPickModel: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onCompact: (() -> Unit)? = null,
    onStartQwen4: (() -> Unit)? = null,
) {
    val info = remember(error, hasPartialContent) { ErrorClassifier.classify(error, hasPartialContent) }
    val dark = LocalDarkTheme.current
    val clipboard = LocalClipboardManager.current
    var showDetail by remember(error) { mutableStateOf(info.kind == ErrorKind.UNKNOWN) }
    val soft = info.isSoft
    val bg = if (soft) (if (dark) Color(0xFF261E0F) else Color(0xFFFFFBEB)) else MaterialTheme.colorScheme.errorContainer
    val fg = if (soft) (if (dark) Color(0xFFFDE68A) else Color(0xFF92400E)) else MaterialTheme.colorScheme.onErrorContainer
    val border = if (soft) {
        (if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)).copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
    }
    val icon = when (info.kind) {
        ErrorKind.INTERRUPTED -> Icons.Default.Info
        ErrorKind.OFFLINE -> Icons.Default.WifiOff
        ErrorKind.TIMEOUT -> Icons.Default.HourglassBottom
        ErrorKind.AUTH, ErrorKind.NO_KEY -> Icons.Default.Key
        ErrorKind.RATE_LIMIT -> Icons.Default.Speed
        ErrorKind.MODEL_UNAVAILABLE -> Icons.Default.CloudOff
        ErrorKind.CONTEXT_TOO_LONG -> Icons.Default.Compress
        ErrorKind.CONTENT_FILTER -> Icons.Default.Shield
        ErrorKind.TERMUX -> Icons.Default.Terminal
        ErrorKind.ADB -> Icons.Default.PhoneAndroid
        ErrorKind.TOOL_LOOP -> Icons.Default.Build
        ErrorKind.QWEN4_OFF -> Icons.Default.PowerSettingsNew
        else -> Icons.Default.ErrorOutline
    }

    // 429 için geri sayım: süre dolunca "Tekrar dene" etkinleşir.
    var waitLeft by remember(error) { mutableStateOf(if (info.primary == ErrorAction.RETRY_AFTER_WAIT) info.waitSeconds else 0) }
    LaunchedEffect(error, showActions) {
        while (showActions && waitLeft > 0) {
            delay(1000)
            waitLeft--
        }
    }

    @Composable
    fun ActionButton(action: ErrorAction, primary: Boolean) {
        val (label, handler, enabled) = when (action) {
            ErrorAction.CONTINUE -> Triple("Devam et", onContinue, true)
            ErrorAction.RETRY -> Triple(if (hasPartialContent) "Baştan üret" else "Tekrar dene", onRegenerate, true)
            ErrorAction.RETRY_AFTER_WAIT -> Triple(if (waitLeft > 0) "Tekrar dene (${waitLeft} sn)" else "Tekrar dene", onRegenerate, waitLeft <= 0)
            ErrorAction.PICK_MODEL -> Triple("Model değiştir", onPickModel, true)
            ErrorAction.OPEN_SETTINGS -> Triple("Ayarları aç", onOpenSettings ?: {}, onOpenSettings != null)
            ErrorAction.COMPACT -> Triple("Sohbeti sıkıştır", onCompact ?: {}, onCompact != null)
            ErrorAction.START_QWEN4 -> Triple("Başlat ve tekrar dene", onStartQwen4 ?: {}, onStartQwen4 != null)
        }
        if ((action == ErrorAction.OPEN_SETTINGS && onOpenSettings == null) || (action == ErrorAction.COMPACT && onCompact == null) ||
            (action == ErrorAction.START_QWEN4 && onStartQwen4 == null)) return
        val pad = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        if (primary) {
            Button(onClick = handler, enabled = enabled, contentPadding = pad) {
                if (action == ErrorAction.CONTINUE) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(label, maxLines = 1, softWrap = false)
            }
        } else {
            OutlinedButton(onClick = handler, enabled = enabled, contentPadding = pad) {
                Text(label, maxLines = 1, softWrap = false)
            }
        }
    }

    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Text(
                    info.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(error)) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Hatayı kopyala", tint = fg, modifier = Modifier.size(15.dp))
                }
            }
            if (info.hint.isNotBlank()) {
                Text(info.hint, style = MaterialTheme.typography.bodySmall, color = fg)
            }
            if (showDetail) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = fg.copy(alpha = 0.08f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = if (info.kind == ErrorKind.UNKNOWN) FontFamily.Default else FontFamily.Monospace,
                        color = fg,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            } else {
                Text(
                    "Teknik ayrıntıyı göster",
                    style = MaterialTheme.typography.labelSmall,
                    color = fg.copy(alpha = 0.8f),
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier.clickable { showDetail = true },
                )
            }
            if (showActions) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ActionButton(info.primary, primary = true)
                    info.secondary.filter { it != info.primary }.forEach { ActionButton(it, primary = false) }
                }
            }
        }
    }
}

@Composable
private fun ActionIcon(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(38.dp)) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(18.dp), tint = tint.copy(alpha = if (enabled) 1f else 0.35f))
    }
}

@Composable
private fun ThinkingBlock(text: String, active: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val wordCount = remember(text) { text.trim().split(Regex("\\s+")).count { it.isNotEmpty() } }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                Icons.Default.Psychology,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = if (active) MaterialTheme.colorScheme.tertiary else muted,
            )
            Text(
                if (active) "Düşünüyor" else "Düşündü" + if (wordCount > 0) " · $wordCount kelime" else "",
                style = MaterialTheme.typography.labelMedium,
                color = muted,
                maxLines = 1,
            )
            if (active) TypingDots(color = MaterialTheme.colorScheme.tertiary)
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Düşünceyi gizle" else "Düşünceyi göster",
                tint = muted,
                modifier = Modifier.size(16.dp),
            )
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            val line = MaterialTheme.colorScheme.outlineVariant
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, start = 8.dp)
                    .drawBehind { drawRect(color = line, size = Size(2.dp.toPx(), size.height)) }
                    .padding(start = 12.dp)
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(text.trim(), style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
    }
}

/** 1234 → "1,2K", 8_400_000 → "8,4M". */
internal fun formatTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale("tr"), "%.1fM", n / 1_000_000.0)
    n >= 1_000 -> String.format(java.util.Locale("tr"), "%.1fK", n / 1_000.0)
    else -> n.toString()
}

/**
 * Ajan adımlarını tek satırlık özet altında toplar ("6 adım · 1 hata · +24 −1 · 43K token").
 * Biten turlarda varsayılan kapalıdır; plan, ekran görüntüsü, önizleme ve onay bekleyen kartlar kapalıyken de görünür.
 * Çalışırken yalnızca son birkaç adım gösterilir, öncekiler tek satırda toplanır.
 */
@Composable
private fun AgentStepsSection(
    events: List<AgentToolRecord>,
    streaming: Boolean,
    tokens: Long,
    promptTokens: Long,
    cachedTokens: Long,
    cost: Double,
    onReview: (() -> Unit)? = null,
    list: @Composable (List<AgentToolRecord>) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val errors = remember(events) { events.count { it.status == ToolStatus.ERROR } }
    val added = remember(events) { events.sumOf { it.addedLines } }
    val removed = remember(events) { events.sumOf { it.removedLines } }
    val highlight = remember(events) {
        events.filter {
            it.name == AgentTools.SUBMIT_PLAN || it.name == AgentTools.ADB_SCREENSHOT || it.name == AgentTools.PREVIEW_WEB ||
                it.status == ToolStatus.AWAITING_APPROVAL || it.status == ToolStatus.AWAITING_ANSWER
        }
    }
    val liveKeep = 3
    val hiddenWhileLive = if (streaming && !expanded) (events.size - liveKeep).coerceAtLeast(0) else 0
    val showHeader = !streaming || hiddenWhileLive > 0 || expanded
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showHeader) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    if (streaming && !expanded) "$hiddenWhileLive önceki adım" else "${events.size} adım",
                    style = MaterialTheme.typography.labelMedium,
                    color = muted,
                )
                if (errors > 0) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
                    Text("$errors hata", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
                if (!streaming && (added > 0 || removed > 0)) {
                    Text("+$added", style = MaterialTheme.typography.labelMedium, color = Color(0xFF22C55E))
                    Text("−$removed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error.copy(alpha = 0.85f))
                }
                if (!streaming && tokens > 0) {
                    val extra = buildString {
                        append(formatTokens(tokens)).append(" token")
                        if (cachedTokens > 0 && promptTokens > 0) append(" · %").append(cachedTokens * 100 / promptTokens).append(" önbellek")
                        if (cost > 0) append(" · $").append(String.format(java.util.Locale.US, if (cost < 0.01) "%.4f" else "%.2f", cost))
                    }
                    Text(
                        "· $extra",
                        style = MaterialTheme.typography.labelSmall,
                        color = muted.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Adımları gizle" else "Adımları göster",
                    tint = muted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        when {
            expanded -> list(events)
            streaming -> list(events.takeLast(liveKeep))
            highlight.isNotEmpty() -> list(highlight)
        }
        val changeSteps = remember(events) { events.count { it.checkpointId.isNotBlank() && it.status != ToolStatus.UNDONE } }
        if (onReview != null && changeSteps > 0) {
            Surface(
                onClick = onReview,
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.semantics { contentDescription = "Turun değişikliklerini incele" },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.RateReview, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Değişiklikleri incele", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
