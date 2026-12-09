package com.kutu.chat.ui.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Verified
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.domain.agent.AdbScreenshotPayload
import com.kutu.chat.domain.agent.AgentToolRecord
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.PendingApproval
import com.kutu.chat.domain.agent.PendingPlan
import com.kutu.chat.domain.agent.PendingQuestion
import com.kutu.chat.domain.agent.PlanData
import com.kutu.chat.domain.agent.PlanDecision
import com.kutu.chat.domain.agent.TodoItem
import com.kutu.chat.domain.agent.ToolStatus
import com.kutu.chat.domain.agent.WebPreviewData
import com.kutu.chat.ui.theme.LocalCodeColors
import com.kutu.chat.ui.theme.LocalDarkTheme
import kotlinx.coroutines.delay

private enum class ToolCategory { EXPLORE, FILE_EDIT, TERMINAL, GITHUB, QUESTION, TODO, PREVIEW, PLAN, SUBAGENT, SKILL, MCP, ADB_SHOT }

private fun categorizeTool(name: String): ToolCategory = when {
    name == AgentTools.ASK_USER -> ToolCategory.QUESTION
    name == AgentTools.TODO_WRITE -> ToolCategory.TODO
    name == AgentTools.PREVIEW_WEB -> ToolCategory.PREVIEW
    name == AgentTools.ADB_SCREENSHOT -> ToolCategory.ADB_SHOT
    name == AgentTools.SUBMIT_PLAN -> ToolCategory.PLAN
    name == AgentTools.RUN_SUBAGENT -> ToolCategory.SUBAGENT
    name in setOf(AgentTools.LIST_SKILLS, AgentTools.LOAD_SKILL, AgentTools.FIND_SKILLS, AgentTools.INSTALL_SKILL) -> ToolCategory.SKILL
    name.startsWith("mcp__") -> ToolCategory.MCP
    name in setOf(
        AgentTools.WRITE_FILE, AgentTools.EDIT_FILE, AgentTools.MULTI_EDIT,
        AgentTools.DELETE_FILE, AgentTools.MOVE_FILE, AgentTools.PROJECT_MEMORY,
    ) -> ToolCategory.FILE_EDIT
    name in setOf(
        AgentTools.RUN_SHELL, AgentTools.TERMUX_RUN, AgentTools.VERIFY_PROJECT,
        AgentTools.TERMUX_BG_START, AgentTools.TERMUX_BG_LOGS, AgentTools.TERMUX_BG_STOP,
        AgentTools.ADB_INSTALL, AgentTools.ADB_SHELL, AgentTools.ADB_LOGCAT, AgentTools.ANDROID_RUN,
    ) -> ToolCategory.TERMINAL
    name in setOf(
        AgentTools.GITHUB_STATUS, AgentTools.GITHUB_PULL, AgentTools.GITHUB_PUSH,
        AgentTools.GITHUB_COMMITS, AgentTools.GITHUB_COMMIT_DIFF, AgentTools.GITHUB_BRANCHES,
        AgentTools.GITHUB_COMPARE, AgentTools.GITHUB_COMMENT,
        AgentTools.GITHUB_CREATE_BRANCH, AgentTools.GITHUB_CI_STATUS, AgentTools.GITHUB_CI_LOGS,
        AgentTools.GITHUB_RUN_WORKFLOW, AgentTools.GITHUB_ISSUES, AgentTools.GITHUB_CREATE_PR,
        AgentTools.GITHUB_PR_DIFF, AgentTools.GITHUB_DOWNLOAD_RELEASE,
    ) -> ToolCategory.GITHUB
    else -> ToolCategory.EXPLORE
}

private sealed interface ToolDisplayItem {
    data class Single(val record: AgentToolRecord) : ToolDisplayItem
    data class ExploreGroup(val records: List<AgentToolRecord>) : ToolDisplayItem
}

/** Art arda gelen tamamlanmış salt-okunur keşif adımlarını (2+) tek açılır özet grubunda toplar. */
private fun groupToolRecords(
    events: List<AgentToolRecord>,
    pendingApprovalId: String?,
): List<ToolDisplayItem> {
    val result = ArrayList<ToolDisplayItem>()
    val exploreBuf = ArrayList<AgentToolRecord>()

    fun flushExplore() {
        when (exploreBuf.size) {
            0 -> Unit
            1 -> result.add(ToolDisplayItem.Single(exploreBuf[0]))
            else -> result.add(ToolDisplayItem.ExploreGroup(exploreBuf.toList()))
        }
        exploreBuf.clear()
    }

    for (r in events) {
        val awaiting = r.status == ToolStatus.AWAITING_APPROVAL && r.id == pendingApprovalId
        val groupable = categorizeTool(r.name) == ToolCategory.EXPLORE &&
            r.status == ToolStatus.COMPLETED && !awaiting
        if (groupable) {
            exploreBuf.add(r)
        } else {
            flushExplore()
            result.add(ToolDisplayItem.Single(r))
        }
    }
    flushExplore()
    return result
}

private fun formatDuration(ms: Long): String =
    if (ms < 1000) "$ms ms" else "%.1f sn".format(ms / 1000.0).replace('.', ',')

@Composable
fun PinnedAgentActionDock(
    toolEvents: List<AgentToolRecord>,
    pendingApproval: PendingApproval?,
    pendingQuestion: PendingQuestion?,
    pendingPlan: PendingPlan?,
    onApproval: (ApprovalDecision) -> Unit,
    onAnswerQuestion: (String) -> Unit,
    onRespondPlan: (PlanDecision) -> Unit,
) {
    val activePlan = pendingPlan?.let { p ->
        val rec = toolEvents.firstOrNull { it.id == p.toolCallId }
            ?: AgentToolRecord(id = p.toolCallId, name = AgentTools.SUBMIT_PLAN, summary = p.plan.title, status = ToolStatus.AWAITING_APPROVAL)
        rec to p
    }
    val activeQuestion = pendingQuestion?.let { q ->
        val rec = toolEvents.firstOrNull { it.id == q.toolCallId }
            ?: AgentToolRecord(id = q.toolCallId, name = AgentTools.ASK_USER, summary = q.question, status = ToolStatus.AWAITING_ANSWER)
        rec to q
    }
    val activeApproval = pendingApproval?.let { a ->
        val rec = toolEvents.firstOrNull { it.id == a.toolCallId }
            ?: AgentToolRecord(id = a.toolCallId, name = a.toolName, summary = a.summary, diff = a.diff, status = ToolStatus.AWAITING_APPROVAL)
        rec to a
    }
    val hasActive = activePlan != null || activeQuestion != null || activeApproval != null

    AnimatedVisibility(
        visible = hasActive,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .padding(top = 4.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when {
                    activeQuestion != null -> AskUserCard(
                        record = activeQuestion.first,
                        question = activeQuestion.second,
                        onSubmit = onAnswerQuestion,
                    )
                    activePlan != null -> PlanApprovalCard(
                        record = activePlan.first,
                        plan = activePlan.second.plan,
                        interactive = true,
                        onRespond = onRespondPlan,
                    )
                    activeApproval != null -> ApprovalActionCard(
                        record = activeApproval.first,
                        approvalDetail = activeApproval.second.detail,
                        onApproval = onApproval,
                    )
                }
            }
        }
    }
}

@Composable
private fun DockedPendingPill(label: String, icon: ImageVector) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ToolCallList(
    events: List<AgentToolRecord>,
    pendingApproval: PendingApproval?,
    pendingQuestion: PendingQuestion? = null,
    pendingPlan: PendingPlan? = null,
    canUndo: Boolean,
    dockHandlesInteractive: Boolean = false,
    workspaceDir: java.io.File? = null,
    onApproval: (ApprovalDecision) -> Unit,
    onAnswerQuestion: (String) -> Unit = {},
    onRespondPlan: (PlanDecision) -> Unit = {},
    onUndo: (String) -> Unit,
    onStopCommand: (() -> Unit)? = null,
) {
    if (events.isEmpty()) return
    val grouped = remember(events, pendingApproval?.toolCallId, pendingQuestion?.toolCallId, pendingPlan?.toolCallId) {
        groupToolRecords(events, pendingApproval?.toolCallId)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        grouped.forEach { item ->
            when (item) {
                is ToolDisplayItem.ExploreGroup -> ExploreGroupCard(item.records)
                is ToolDisplayItem.Single -> {
                    val record = item.record
                    val awaitingApproval = record.status == ToolStatus.AWAITING_APPROVAL && pendingApproval?.toolCallId == record.id
                    val awaitingAnswer = record.status == ToolStatus.AWAITING_ANSWER && pendingQuestion?.toolCallId == record.id
                    val awaitingPlan = record.name == AgentTools.SUBMIT_PLAN && pendingPlan?.toolCallId == record.id
                    val undoable = canUndo && record.status == ToolStatus.COMPLETED && record.checkpointId.isNotBlank()
                    when {
                        awaitingPlan -> if (dockHandlesInteractive) {
                            DockedPendingPill("Plan onayınız aşağıda bekleniyor · ${pendingPlan!!.plan.title}", Icons.AutoMirrored.Filled.FactCheck)
                        } else {
                            PlanApprovalCard(
                                record = record,
                                plan = pendingPlan!!.plan,
                                interactive = true,
                                onRespond = onRespondPlan,
                            )
                        }
                        categorizeTool(record.name) == ToolCategory.PLAN -> {
                            val parsed = remember(record.output) {
                                runCatching { NvidiaApi.JSON.decodeFromString<PlanData>(record.output) }.getOrElse {
                                    PlanData(title = record.summary)
                                }
                            }
                            PlanApprovalCard(
                                record = record,
                                plan = parsed,
                                interactive = false,
                                onRespond = {},
                            )
                        }
                        awaitingAnswer -> if (dockHandlesInteractive) {
                            DockedPendingPill("Sorunuz aşağıda yanıt bekliyor · ${pendingQuestion!!.question}", Icons.AutoMirrored.Filled.HelpOutline)
                        } else {
                            AskUserCard(
                                record = record,
                                question = pendingQuestion!!,
                                onSubmit = onAnswerQuestion,
                            )
                        }
                        categorizeTool(record.name) == ToolCategory.QUESTION -> AnsweredQuestionCard(
                            record = record,
                        )
                        categorizeTool(record.name) == ToolCategory.TODO -> TodoPlanCard(
                            record = record,
                        )
                        categorizeTool(record.name) == ToolCategory.PREVIEW -> WebPreviewCard(
                            record = record,
                        )
                        categorizeTool(record.name) == ToolCategory.ADB_SHOT -> AdbScreenshotCard(
                            record = record,
                        )
                        awaitingApproval -> if (dockHandlesInteractive) {
                            DockedPendingPill("İşlem onayınız aşağıda bekleniyor · ${record.summary}", Icons.Default.Shield)
                        } else {
                            ApprovalActionCard(
                                record = record,
                                approvalDetail = pendingApproval?.detail.orEmpty(),
                                onApproval = onApproval,
                            )
                        }
                        categorizeTool(record.name) == ToolCategory.SUBAGENT -> SubagentToolCard(
                            record = record,
                        )
                        categorizeTool(record.name) == ToolCategory.TERMINAL -> TerminalToolCard(
                            record = record,
                            onStop = onStopCommand?.takeIf { record.status == ToolStatus.RUNNING && (record.name == AgentTools.TERMUX_RUN || record.name == AgentTools.ANDROID_RUN) },
                        )
                        categorizeTool(record.name) == ToolCategory.FILE_EDIT -> {
                            FileChangeToolCard(
                                record = record,
                                canUndo = undoable,
                                onUndo = { onUndo(record.id) },
                            )
                            if (workspaceDir != null && record.status == ToolStatus.COMPLETED && record.name != AgentTools.DELETE_FILE) {
                                val targetPath = record.summary.substringBefore(" (").trim()
                                if (com.kutu.chat.ui.components.VisualPreviewEngine.isImageFile(targetPath) ||
                                    com.kutu.chat.ui.components.VisualPreviewEngine.isVisualCodeFile(targetPath)
                                ) {
                                    com.kutu.chat.ui.components.WorkspaceFileVisualPreview(
                                        relativePath = targetPath,
                                        workspaceDir = workspaceDir,
                                    )
                                }
                            }
                        }
                        categorizeTool(record.name) == ToolCategory.GITHUB -> GitHubToolCard(
                            record = record,
                            canUndo = undoable,
                            onUndo = { onUndo(record.id) },
                        )
                        else -> ExploreStepCard(record = record)
                    }
                }
            }
        }
    }
}

/** Canlı Görev Planı Kartı (`todo_write`) — adım ilerleme çubuğu ve işaretli görev listesi. */
@Composable
private fun TodoPlanCard(record: AgentToolRecord) {
    val items = remember(record.output) {
        runCatching { NvidiaApi.JSON.decodeFromString<List<TodoItem>>(record.output) }.getOrDefault(emptyList())
    }
    var expanded by remember(record.id) { mutableStateOf(true) }
    val dark = LocalDarkTheme.current
    val doneColor = if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A)
    val doneCount = items.count { it.status == "completed" }
    val totalCount = items.size

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Checklist, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Text(
                    "Görev Planı",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (totalCount > 0) {
                    StatusChip("$doneCount/$totalCount", if (doneCount == totalCount) doneColor else MaterialTheme.colorScheme.primary)
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (totalCount > 0) {
                LinearProgressIndicator(
                    progress = { (doneCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }
            AnimatedVisibility(visible = expanded && items.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items.forEach { todo ->
                        val isDone = todo.status == "completed"
                        val isActive = todo.status == "in_progress"
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            when {
                                isDone -> Icon(Icons.Default.CheckCircle, null, tint = doneColor, modifier = Modifier.padding(top = 1.dp).size(16.dp))
                                isActive -> CircularProgressIndicator(modifier = Modifier.padding(top = 2.dp).size(14.dp), strokeWidth = 2.dp)
                                else -> Icon(Icons.Default.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 1.dp).size(16.dp))
                            }
                            Text(
                                todo.content,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None,
                                color = when {
                                    isDone -> MaterialTheme.colorScheme.onSurfaceVariant
                                    isActive -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Canlı Web Önizleme Kartı (`preview_web`) — sohbet içinde canlı gömülü WebView + tam ekran modu. */
@Composable
private fun WebPreviewCard(record: AgentToolRecord) {
    val preview = remember(record.output) {
        runCatching { NvidiaApi.JSON.decodeFromString<WebPreviewData>(record.output) }.getOrNull()
    }
    var inlineVisible by remember(record.id) { mutableStateOf(true) }
    var openDialog by remember { mutableStateOf(false) }
    val dark = LocalDarkTheme.current
    val accent = if (dark) Color(0xFF38BDF8) else Color(0xFF0284C7)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(accent.copy(alpha = 0.10f))
                    .clickable(enabled = preview != null) { inlineVisible = !inlineVisible }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(shape = CircleShape, color = accent.copy(alpha = 0.18f), modifier = Modifier.size(30.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Preview, null, tint = accent, modifier = Modifier.size(17.dp))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        preview?.title?.ifBlank { record.summary } ?: record.summary.ifBlank { "Web Önizleme" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        preview?.url?.ifBlank { "Canlı sohbet içi önizleme" } ?: record.output.take(80),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (preview != null) {
                    IconButton(onClick = { inlineVisible = !inlineVisible }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (inlineVisible) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (inlineVisible) "Daralt" else "Göster",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    FilledTonalButton(
                        onClick = { openDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Tam ekran", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (preview != null && inlineVisible) {
                com.kutu.chat.ui.components.InlineWebViewCanvas(
                    html = preview.html,
                    url = preview.url,
                    height = 290.dp,
                )
            }
        }
    }

    if (openDialog && preview != null) {
        WebPreviewDialog(preview = preview, onDismiss = { openDialog = false })
    }
}

/** 0. Etkileşimli Anket / Soru Kartı (`ask_user`) — tekli/çoklu seçenek + özel yanıt girişi. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskUserCard(
    record: AgentToolRecord,
    question: PendingQuestion,
    onSubmit: (String) -> Unit,
) {
    var selected by remember(record.id) { mutableStateOf<Set<String>>(emptySet()) }
    var customText by remember(record.id) { mutableStateOf("") }
    val accent = MaterialTheme.colorScheme.primary
    val canSubmit = selected.isNotEmpty() || customText.isNotBlank()

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.16f),
                    modifier = Modifier.size(30.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, null, tint = accent, modifier = Modifier.size(18.dp))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (question.allowMultiple) "Seçiminizi yapın (çoklu seçim)" else "Seçiminizi yapın",
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        question.question,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (question.options.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    question.options.forEach { option ->
                        val isPicked = option in selected
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isPicked) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (isPicked) accent else MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    selected = if (question.allowMultiple) {
                                        if (isPicked) selected - option else selected + option
                                    } else {
                                        if (isPicked) emptySet() else setOf(option)
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = when {
                                        question.allowMultiple && isPicked -> Icons.Default.CheckBox
                                        question.allowMultiple -> Icons.Default.CheckBoxOutlineBlank
                                        isPicked -> Icons.Default.RadioButtonChecked
                                        else -> Icons.Default.RadioButtonUnchecked
                                    },
                                    contentDescription = null,
                                    tint = if (isPicked) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp),
                                )
                                Text(
                                    option,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            if (question.allowCustom) {
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    placeholder = { Text("Veya kendi yanıtınızı yazın…", style = MaterialTheme.typography.bodySmall) },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = canSubmit,
                    onClick = {
                        val parts = buildList {
                            if (selected.isNotEmpty()) add(selected.joinToString(", "))
                            if (customText.isNotBlank()) add(customText.trim())
                        }
                        onSubmit(parts.joinToString(" — "))
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Yanıtı gönder", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { onSubmit("") },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("Atla", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun AnsweredQuestionCard(record: AgentToolRecord) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, null, tint = accent, modifier = Modifier.size(16.dp))
                Text(
                    record.summary.ifBlank { "Soru" },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            if (record.output.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = accent.copy(alpha = 0.12f),
                ) {
                    Text(
                        "✓ ${record.output}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/** 1. Onay Bekleyen İşlem Kartı — yüksek kontrastlı kehribar çerçeve + taşmayan düğme dizilimi. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovalActionCard(
    record: AgentToolRecord,
    approvalDetail: String,
    onApproval: (ApprovalDecision) -> Unit,
) {
    val dark = LocalDarkTheme.current
    val warnAccent = if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)
    val warnBg = if (dark) Color(0xFF261E0F) else Color(0xFFFFFBEB)
    val warnText = if (dark) Color(0xFFFDE68A) else Color(0xFF92400E)
    val isTerminal = categorizeTool(record.name) == ToolCategory.TERMINAL

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = warnBg,
        border = BorderStroke(1.5.dp, warnAccent.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = CircleShape,
                    color = warnAccent.copy(alpha = 0.2f),
                    modifier = Modifier.size(30.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Shield, null, tint = warnAccent, modifier = Modifier.size(17.dp))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Onayınız bekleniyor",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = warnText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        DiffStatPills(record.addedLines, record.removedLines)
                    }
                    Text(
                        AgentTools.displayTitle(record.name) + if (record.summary.isNotBlank()) " · ${record.summary}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (record.diff.isNotBlank()) {
                UnifiedDiffView(record.diff)
            } else if (approvalDetail.isNotBlank() || record.summary.isNotBlank()) {
                val preview = approvalDetail.ifBlank { record.summary }
                Surface(
                    color = if (isTerminal) Color(0xFF11141B) else LocalCodeColors.current.background,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (isTerminal && !preview.startsWith("$")) "$ $preview" else preview,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = if (isTerminal) Color(0xFFE5E7EB) else LocalCodeColors.current.text,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onApproval(ApprovalDecision.APPROVE) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Onayla", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { onApproval(ApprovalDecision.REJECT) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Reddet", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    onClick = { onApproval(ApprovalDecision.APPROVE_AND_AUTO) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = warnAccent.copy(alpha = 0.22f),
                        contentColor = warnText,
                    ),
                ) {
                    Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Otonom", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** 2. Terminal / Termux Konsol Kartı — koyu konsol penceresi, çıkış kodu rozeti, stdout/stderr ayrımı ve kopyala düğmesi. */
@Composable
private fun TerminalToolCard(record: AgentToolRecord, onStop: (() -> Unit)? = null) {
    var expanded by remember(record.id) {
        mutableStateOf(record.status == ToolStatus.ERROR || record.status == ToolStatus.RUNNING)
    }
    val termBg = Color(0xFF12161F)
    val termHeader = Color(0xFF1B212E)
    val termText = Color(0xFFE5E7EB)
    val termMuted = Color(0xFF9CA3AF)
    val okGreen = Color(0xFF4ADE80)
    val errRed = Color(0xFFF87171)
    val accentCyan = Color(0xFF38BDF8)
    val isTermux = record.name == AgentTools.TERMUX_RUN
    val borderColor = when (record.status) {
        ToolStatus.ERROR -> errRed.copy(alpha = 0.65f)
        ToolStatus.RUNNING -> accentCyan.copy(alpha = 0.65f)
        else -> Color(0xFF2D3548)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = termBg,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Terminal başlık şeridi
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(termHeader)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    if (isTermux) Icons.Default.Build else Icons.Default.Terminal,
                    contentDescription = null,
                    tint = accentCyan,
                    modifier = Modifier.size(16.dp),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = accentCyan.copy(alpha = 0.16f),
                ) {
                    Text(
                        if (isTermux) "Termux" else "Shell",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accentCyan,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = "$ ${record.summary}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = termText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when (record.status) {
                    ToolStatus.RUNNING -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = accentCyan,
                        )
                        if (onStop != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = errRed.copy(alpha = 0.16f),
                                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onStop),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, tint = errRed, modifier = Modifier.size(12.dp))
                                    Text("Durdur", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = errRed)
                                }
                            }
                        }
                    }
                    ToolStatus.COMPLETED -> StatusChip("✓", okGreen)
                    ToolStatus.ERROR -> StatusChip("Hata", errRed)
                    ToolStatus.REJECTED -> StatusChip("Red", termMuted)
                    else -> Unit
                }
                if (record.durationMs > 0 && record.status != ToolStatus.RUNNING) {
                    Text(
                        formatDuration(record.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = termMuted,
                        maxLines = 1,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = termMuted,
                    modifier = Modifier.size(18.dp),
                )
            }

            AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "$ ${record.summary}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = accentCyan,
                            modifier = Modifier.weight(1f),
                        )
                        if (record.output.isNotBlank()) {
                            CopySmallButton(record.output, tint = termMuted)
                        }
                    }
                    if (record.output.isNotBlank()) {
                        HorizontalDivider(color = Color(0xFF262E3F))
                        val running = record.status == ToolStatus.RUNNING
                        // Uzun çıktılarda sonu önemlidir (derleme hatası, test özeti): ilk satır + son kısım.
                        val lines = remember(record.output) {
                            val o = record.output
                            val text = if (o.length <= 4000) o else o.substringBefore('\n') + "\n…\n" + o.takeLast(3800).substringAfter('\n')
                            text.trimEnd().split('\n')
                        }
                        val vScroll = rememberScrollState()
                        LaunchedEffect(record.output, running) {
                            if (running) vScroll.scrollTo(vScroll.maxValue)
                        }
                        var inStderr = false
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(vScroll)
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                                lines.forEach { line ->
                                    if (line.trim() == "[stderr]") inStderr = true
                                    Text(
                                        text = line.ifEmpty { " " },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        color = when {
                                            line.trim() == "[stderr]" -> errRed
                                            inStderr -> Color(0xFFFCA5A5)
                                            line.contains("BUILD SUCCESSFUL") -> okGreen
                                            line.contains("FAILED") || line.startsWith("e: ") -> errRed
                                            else -> termText
                                        },
                                    )
                                }
                            }
                        }
                    } else if (record.status == ToolStatus.RUNNING) {
                        Text(
                            "Komut çalıştırılıyor…",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            color = termMuted,
                        )
                    }
                }
            }
        }
    }
}

/** 3. Kod / Dosya Değişikliği Kartı — sol renkli şerit, +N/-M hapları, tam genişlikli diff ve Geri Al düğmesi. */
@Composable
private fun FileChangeToolCard(
    record: AgentToolRecord,
    canUndo: Boolean,
    onUndo: () -> Unit,
) {
    var expanded by remember(record.id) {
        mutableStateOf(record.status == ToolStatus.ERROR)
    }
    val dark = LocalDarkTheme.current
    val accent = when {
        record.status == ToolStatus.ERROR -> MaterialTheme.colorScheme.error
        record.status == ToolStatus.UNDONE -> MaterialTheme.colorScheme.tertiary
        record.status == ToolStatus.REJECTED -> MaterialTheme.colorScheme.outline
        record.name == AgentTools.DELETE_FILE -> if (dark) Color(0xFFF87171) else Color(0xFFDC2626)
        record.name == AgentTools.MOVE_FILE -> if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)
        else -> if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawRect(color = accent, size = Size(4.dp.toPx(), size.height))
                }
                .padding(start = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusLeadingIcon(record.status, accent)
                Icon(toolIcon(record.name), null, tint = accent, modifier = Modifier.size(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            AgentTools.displayTitle(record.name),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        DiffStatPills(record.addedLines, record.removedLines)
                        if (record.status == ToolStatus.UNDONE) {
                            StatusChip("Geri alındı", MaterialTheme.colorScheme.tertiary)
                        } else if (record.status == ToolStatus.REJECTED) {
                            StatusChip("Reddedildi", MaterialTheme.colorScheme.onSurfaceVariant)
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
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (record.diff.isNotBlank()) {
                        UnifiedDiffView(record.diff)
                    }
                    if (record.output.isNotBlank() && (record.diff.isBlank() || record.status == ToolStatus.ERROR)) {
                        CodeOutputBox(record.output, isError = record.status == ToolStatus.ERROR)
                    }
                    if (canUndo) {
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

/** 4. GitHub & CI/CD İşlem Kartı — mor vurgulu, kategori etiketli (Sync / CI / PR / Issues) kart. */
@Composable
private fun GitHubToolCard(
    record: AgentToolRecord,
    canUndo: Boolean,
    onUndo: () -> Unit,
) {
    var expanded by remember(record.id) {
        mutableStateOf(
            record.status == ToolStatus.ERROR ||
                record.name in setOf(AgentTools.GITHUB_CI_STATUS, AgentTools.GITHUB_CREATE_PR, AgentTools.GITHUB_PUSH),
        )
    }
    val dark = LocalDarkTheme.current
    val ghAccent = if (dark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
    val okColor = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val errColor = MaterialTheme.colorScheme.error
    val badgeLabel = when (record.name) {
        AgentTools.GITHUB_CI_STATUS, AgentTools.GITHUB_CI_LOGS, AgentTools.GITHUB_RUN_WORKFLOW -> "Actions CI"
        AgentTools.GITHUB_ISSUES -> "Issues"
        AgentTools.GITHUB_CREATE_PR -> "Pull Request"
        else -> "GitHub Sync"
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if (record.status == ToolStatus.ERROR) errColor.copy(alpha = 0.55f) else ghAccent.copy(alpha = 0.45f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusLeadingIcon(record.status, okColor)
                Icon(toolIcon(record.name), null, tint = ghAccent, modifier = Modifier.size(17.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            AgentTools.displayTitle(record.name),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        StatusChip(badgeLabel, ghAccent)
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
                        formatDuration(record.durationMs),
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

            AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (record.output.isNotBlank()) {
                        CodeOutputBox(record.output, isError = record.status == ToolStatus.ERROR)
                    }
                    if (canUndo) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onUndo) {
                                Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Geri al")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 5a. Gruplanmış Keşif / İnceleme Kartı — birden çok dosya okuma/arama adımını temiz tek satırda özetler. */
@Composable
private fun ExploreGroupCard(records: List<AgentToolRecord>) {
    var expanded by remember(records.firstOrNull()?.id) { mutableStateOf(false) }
    val totalMs = remember(records) { records.sumOf { it.durationMs } }
    val previewSummary = remember(records) {
        records.mapNotNull { it.summary.takeIf { s -> s.isNotBlank() } }.distinct().take(3).joinToString(" · ")
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${records.size} inceleme adımı tamamlandı",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (previewSummary.isNotBlank()) {
                        Text(
                            previewSummary,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (totalMs > 0) {
                    Text(
                        formatDuration(totalMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    records.forEach { rec ->
                        ExploreStepCard(record = rec, compact = true)
                    }
                }
            }
        }
    }
}

/** 5b. Tekil Okuma / Arama / Outline / Web Satırı — kompakt ve sade görünüm. */
@Composable
private fun ExploreStepCard(record: AgentToolRecord, compact: Boolean = false) {
    var expanded by remember(record.id) { mutableStateOf(record.status == ToolStatus.ERROR) }
    val dark = LocalDarkTheme.current
    val okColor = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val errColor = MaterialTheme.colorScheme.error

    Surface(
        shape = RoundedCornerShape(if (compact) 10.dp else 12.dp),
        color = if (compact) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(
            1.dp,
            when (record.status) {
                ToolStatus.ERROR -> errColor.copy(alpha = 0.5f)
                ToolStatus.RUNNING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 11.dp, vertical = if (compact) 7.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusLeadingIcon(record.status, okColor)
                Icon(toolIcon(record.name), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        AgentTools.displayTitle(record.name),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                        formatDuration(record.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (record.output.isNotBlank()) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            AnimatedVisibility(visible = expanded && record.output.isNotBlank(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Box(modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                    CodeOutputBox(record.output, isError = record.status == ToolStatus.ERROR)
                }
            }
        }
    }
}

@Composable
private fun StatusLeadingIcon(status: ToolStatus, okColor: Color) {
    when (status) {
        ToolStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        ToolStatus.COMPLETED -> Icon(Icons.Default.CheckCircle, null, tint = okColor, modifier = Modifier.size(16.dp))
        ToolStatus.ERROR -> Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
        ToolStatus.REJECTED -> Icon(Icons.Default.Close, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        ToolStatus.UNDONE -> Icon(Icons.AutoMirrored.Filled.Undo, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(16.dp))
        ToolStatus.AWAITING_APPROVAL -> Icon(Icons.Default.Shield, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(16.dp))
        ToolStatus.AWAITING_ANSWER -> Icon(Icons.AutoMirrored.Filled.HelpOutline, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun StatusChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun DiffStatPills(added: Int, removed: Int) {
    if (added <= 0 && removed <= 0) return
    val dark = LocalDarkTheme.current
    val addColor = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val delColor = if (dark) Color(0xFFF87171) else Color(0xFFB91C1C)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (added > 0) {
            Surface(shape = RoundedCornerShape(5.dp), color = addColor.copy(alpha = 0.16f)) {
                Text(
                    "+$added",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = addColor,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        if (removed > 0) {
            Surface(shape = RoundedCornerShape(5.dp), color = delColor.copy(alpha = 0.16f)) {
                Text(
                    "-$removed",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = delColor,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun CopySmallButton(text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }
    IconButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
        modifier = Modifier.size(26.dp),
    ) {
        Icon(
            if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
            contentDescription = "Kopyala",
            tint = if (copied) Color(0xFF4ADE80) else tint,
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
private fun CodeOutputBox(output: String, isError: Boolean = false) {
    val code = LocalCodeColors.current
    Surface(
        color = if (isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f) else code.background,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 34.dp),
            ) {
                Text(
                    output.take(4000),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = if (isError) MaterialTheme.colorScheme.onErrorContainer else code.text,
                )
            }
            Box(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                CopySmallButton(output)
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
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
        ) {
            // IntrinsicSize.Max sayesinde yeşil/kırmızı satır vurgusu yatay kaydırmada tüm satır boyunca uzanır.
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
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
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 10.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanApprovalCard(
    record: AgentToolRecord,
    plan: PlanData,
    interactive: Boolean,
    onRespond: (PlanDecision) -> Unit,
) {
    var reviseMode by remember(record.id) { mutableStateOf(false) }
    var feedback by remember(record.id) { mutableStateOf("") }
    val statusLabel = when {
        interactive -> "Onay bekleniyor"
        record.status == ToolStatus.COMPLETED -> "Onaylandı"
        record.status == ToolStatus.REJECTED -> "Revize istendi"
        else -> "Plan"
    }
    val borderColor = if (interactive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(if (interactive) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.AutoMirrored.Filled.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(plan.title.ifBlank { "Uygulama Planı" }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(statusLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (plan.summary.isNotBlank()) {
                Text(plan.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (plan.files.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    plan.files.take(10).forEach { file ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        ) {
                            Text(
                                file,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
            if (plan.steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    plan.steps.forEachIndexed { idx, stepText ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(20.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("${idx + 1}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                            Text(stepText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            if (interactive) {
                if (reviseMode) {
                    OutlinedTextField(
                        value = feedback,
                        onValueChange = { feedback = it },
                        label = { Text("Revizyon notunuz") },
                        placeholder = { Text("Örn. Önce testleri ekle, şu dosyaya dokunma…") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onRespond(PlanDecision(approved = false, feedback = feedback.trim())) },
                        ) { Text("Revizyon gönder") }
                        TextButton(onClick = { reviseMode = false }) { Text("Geri") }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onRespond(PlanDecision(approved = true)) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Planı Onayla ve Uygula")
                        }
                        OutlinedButton(onClick = { reviseMode = true }) {
                            Text("Revize İste")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentToolCard(record: AgentToolRecord) {
    var expanded by remember(record.id) { mutableStateOf(record.status == ToolStatus.ERROR) }
    val running = record.status == ToolStatus.RUNNING
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = record.output.isNotBlank()) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.tertiary)
                } else {
                    Icon(Icons.Default.SmartToy, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Alt Ajan · ${record.summary}",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!running && record.durationMs > 0) {
                        Text(
                            if (record.status == ToolStatus.COMPLETED) "Rapor hazır · ${formatDuration(record.durationMs)}" else "Hata · ${formatDuration(record.durationMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (record.status == ToolStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (record.output.isNotBlank()) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            AnimatedVisibility(visible = expanded && record.output.isNotBlank(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                CodeOutputBox(record.output, isError = record.status == ToolStatus.ERROR)
            }
        }
    }
}

@Composable
private fun AdbScreenshotCard(record: AgentToolRecord) {
    val payload = remember(record.output) {
        runCatching { NvidiaApi.JSON.decodeFromString<AdbScreenshotPayload>(record.output) }.getOrNull()
    }
    val bitmap = remember(payload?.filePath) {
        payload?.filePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }
    var fullScreen by remember { mutableStateOf(false) }
    val running = record.status == ToolStatus.RUNNING

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Screenshot, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("ADB Ekran Görüntüsü", style = MaterialTheme.typography.labelLarge)
                    val subtitle = when {
                        running -> "Cihaz ekranı yakalanıyor…"
                        payload != null && payload.width > 0 -> "${payload.serial} · ${payload.width}×${payload.height} (${payload.sizeKb} KB)"
                        record.status == ToolStatus.ERROR -> record.output.take(120)
                        else -> record.summary
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (record.status == ToolStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "ADB ekran görüntüsü",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { fullScreen = true },
                )
            } else if (record.status == ToolStatus.ERROR && record.output.isNotBlank()) {
                CodeOutputBox(record.output, isError = true)
            }
        }
    }

    if (fullScreen && bitmap != null) {
        Dialog(onDismissRequest = { fullScreen = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("ADB Ekran Görüntüsü", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { fullScreen = false }) {
                            Icon(Icons.Default.Close, contentDescription = "Kapat")
                        }
                    }
                    Image(
                        bitmap = bitmap,
                        contentDescription = "ADB ekran görüntüsü tam ekran",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedCornerShape(10.dp)),
                    )
                }
            }
        }
    }
}

private fun toolIcon(name: String): ImageVector = when {
    name == AgentTools.LIST_DIR -> Icons.Default.FolderOpen
    name == AgentTools.READ_FILE -> Icons.Default.Description
    name == AgentTools.SEARCH_FILES -> Icons.Default.Search
    name == AgentTools.FIND_FILES -> Icons.Default.FindInPage
    name == AgentTools.CODE_OUTLINE -> Icons.Default.AccountTree
    name == AgentTools.WEB_FETCH -> Icons.Default.Language
    name == AgentTools.WEB_SEARCH -> Icons.Default.TravelExplore
    name == AgentTools.ASK_USER -> Icons.AutoMirrored.Filled.HelpOutline
    name == AgentTools.TODO_WRITE -> Icons.Default.Checklist
    name == AgentTools.PROJECT_MEMORY -> Icons.AutoMirrored.Filled.MenuBook
    name == AgentTools.MEMORY_MANAGE -> Icons.Default.Psychology
    name == AgentTools.WORKSPACE_DIFF -> Icons.Default.Difference
    name == AgentTools.PREVIEW_WEB -> Icons.Default.Preview
    name == AgentTools.LIST_SKILLS || name == AgentTools.LOAD_SKILL || name == AgentTools.FIND_SKILLS || name == AgentTools.INSTALL_SKILL -> Icons.Default.School
    name == AgentTools.SUBMIT_PLAN -> Icons.AutoMirrored.Filled.FactCheck
    name == AgentTools.RUN_SUBAGENT -> Icons.Default.SmartToy
    name == AgentTools.VERIFY_PROJECT -> Icons.Default.Verified
    name == AgentTools.ADB_STATUS -> Icons.Default.Adb
    name == AgentTools.ADB_INSTALL -> Icons.Default.SystemUpdate
    name == AgentTools.ADB_LOGCAT -> Icons.Default.BugReport
    name == AgentTools.ADB_SCREENSHOT -> Icons.Default.Screenshot
    name == AgentTools.ADB_UI_TREE -> Icons.Default.PhoneAndroid
    name == AgentTools.ADB_SHELL -> Icons.Default.Adb
    name == AgentTools.WRITE_FILE -> Icons.AutoMirrored.Filled.NoteAdd
    name == AgentTools.EDIT_FILE || name == AgentTools.MULTI_EDIT -> Icons.Default.Edit
    name == AgentTools.DELETE_FILE -> Icons.Default.DeleteOutline
    name == AgentTools.MOVE_FILE -> Icons.AutoMirrored.Filled.DriveFileMove
    name == AgentTools.RUN_SHELL -> Icons.Default.Terminal
    name == AgentTools.TERMUX_RUN -> Icons.Default.Build
    name == AgentTools.TERMUX_BG_START -> Icons.Default.PlayArrow
    name == AgentTools.TERMUX_BG_LOGS -> Icons.AutoMirrored.Filled.ReceiptLong
    name == AgentTools.TERMUX_BG_STOP -> Icons.Default.Stop
    name == AgentTools.GITHUB_STATUS -> Icons.Default.Hub
    name == AgentTools.GITHUB_PULL -> Icons.Default.CloudDownload
    name == AgentTools.GITHUB_PUSH -> Icons.Default.CloudUpload
    name == AgentTools.GITHUB_COMMITS -> Icons.AutoMirrored.Filled.ReceiptLong
    name == AgentTools.GITHUB_COMMIT_DIFF || name == AgentTools.GITHUB_COMPARE -> Icons.Default.Difference
    name == AgentTools.GITHUB_CREATE_BRANCH || name == AgentTools.GITHUB_BRANCHES -> Icons.Default.AccountTree
    name == AgentTools.GITHUB_COMMENT -> Icons.AutoMirrored.Filled.Send
    name == AgentTools.GITHUB_CI_STATUS -> Icons.Default.CloudSync
    name == AgentTools.GITHUB_CI_LOGS -> Icons.AutoMirrored.Filled.ReceiptLong
    name == AgentTools.GITHUB_RUN_WORKFLOW -> Icons.Default.PlayArrow
    name == AgentTools.GITHUB_ISSUES -> Icons.Default.BugReport
    name == AgentTools.GITHUB_CREATE_PR || name == AgentTools.GITHUB_PR_DIFF -> Icons.AutoMirrored.Filled.MergeType
    name == AgentTools.GITHUB_DOWNLOAD_RELEASE -> Icons.Default.CloudDownload
    name.startsWith("mcp__") -> Icons.Default.Extension
    else -> Icons.Default.Description
}
