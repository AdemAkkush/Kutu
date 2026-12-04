package com.kutu.chat.ui.memory

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kutu.chat.data.MemoryCategory
import com.kutu.chat.data.MemoryMetaStore
import com.kutu.chat.data.db.ChatEntity
import com.kutu.chat.data.db.MemoryEntity
import com.kutu.chat.domain.MemoryLogic
import com.kutu.chat.ui.EnrichedMemory
import com.kutu.chat.ui.MemoryViewModel
import com.kutu.chat.ui.ProjectMemoryDoc
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.TextInputDialog
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private enum class ScopeFilter(val label: String) {
    ALL("Tümü"),
    PINNED("Sabit"),
    GLOBAL("Global"),
    PROJECT("Proje"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MemoryScreen(vm: MemoryViewModel, onBack: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val chatSummaries by vm.chatSummaries.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val projectDocs = vm.projectMemories
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf<MemoryCategory?>(null) }
    var scopeFilter by remember { mutableStateOf(ScopeFilter.ALL) }
    var overflowOpen by remember { mutableStateOf(false) }

    var adding by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<EnrichedMemory?>(null) }
    var deletingEntity by remember { mutableStateOf<MemoryEntity?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var editingSummaryChat by remember { mutableStateOf<ChatEntity?>(null) }
    var clearingSummaryChat by remember { mutableStateOf<ChatEntity?>(null) }
    var editingProjectDoc by remember { mutableStateOf<ProjectMemoryDoc?>(null) }

    val activeEntries = remember(entries) { entries.filter { it.entity.enabled } }
    val usedChars = remember(activeEntries) {
        activeEntries.sumOf { it.entity.content.length + 18 }
    }
    val budgetRatio = (usedChars.toFloat() / MemoryLogic.DEFAULT_MEMORY_CHAR_BUDGET).coerceIn(0f, 1f)

    val filteredEntries = remember(entries, searchQuery, categoryFilter, scopeFilter) {
        val q = searchQuery.trim().lowercase()
        entries.filter { e ->
            val catOk = categoryFilter == null || e.meta.categoryEnum == categoryFilter
            val scOk = when (scopeFilter) {
                ScopeFilter.ALL -> true
                ScopeFilter.PINNED -> e.meta.pinned
                ScopeFilter.GLOBAL -> !e.meta.isProjectScoped
                ScopeFilter.PROJECT -> e.meta.isProjectScoped
            }
            val qOk = q.isEmpty() ||
                e.entity.content.lowercase().contains(q) ||
                e.meta.tags.any { it.contains(q) } ||
                e.meta.projectName.lowercase().contains(q) ||
                e.meta.categoryEnum.label.lowercase().contains(q)
            catOk && scOk && qOk
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Hafıza Merkezi")
                        Text(
                            "${activeEntries.size} aktif · ${chatSummaries.size} özet · ${projectDocs.size} proje",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri")
                    }
                },
                actions = {
                    if (selectedTab == 2) {
                        IconButton(onClick = vm::refreshProjectMemories) {
                            Icon(Icons.Default.Refresh, contentDescription = "Yenile")
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Diğer")
                        }
                        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Tekrarları temizle") },
                                leadingIcon = { Icon(Icons.Default.AutoFixHigh, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    vm.deduplicate { removed ->
                                        scope.launch {
                                            snackbar.showSnackbar(
                                                if (removed > 0) "$removed tekrar hafıza kaydı temizlendi." else "Tekrar eden kayıt bulunmadı.",
                                            )
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Markdown olarak paylaş") },
                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "CodeMate Hafıza")
                                        putExtra(Intent.EXTRA_TEXT, vm.exportMarkdown())
                                    }
                                    runCatching { context.startActivity(Intent.createChooser(intent, "Hafızayı paylaş")) }
                                },
                            )
                            if (entries.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Tüm bilgileri sil", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = { overflowOpen = false; clearing = true },
                                )
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (selectedTab == 0) {
                FloatingActionButton(onClick = { adding = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Hafızaya ekle")
                }
            }
        },
    ) { inner ->
        Column(modifier = Modifier.fillMaxSize().padding(inner)) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Bilgiler (${entries.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Özetler (${chatSummaries.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2; vm.refreshProjectMemories() },
                    text = { Text("Projeler (${projectDocs.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }

            when (selectedTab) {
                0 -> FactsTab(
                    entries = filteredEntries,
                    totalCount = entries.size,
                    activeCount = activeEntries.size,
                    pinnedCount = entries.count { it.meta.pinned },
                    projectCount = entries.count { it.meta.isProjectScoped },
                    usedChars = usedChars,
                    budgetRatio = budgetRatio,
                    memoryEnabled = settings.memoryEnabled,
                    autoMemory = settings.autoMemory,
                    searchQuery = searchQuery,
                    categoryFilter = categoryFilter,
                    scopeFilter = scopeFilter,
                    onSearchChange = { searchQuery = it },
                    onCategoryFilter = { categoryFilter = it },
                    onScopeFilter = { scopeFilter = it },
                    onMemoryEnabled = vm::setMemoryEnabled,
                    onAutoMemory = vm::setAutoMemory,
                    onTogglePin = vm::togglePin,
                    onToggleEnabled = vm::setEnabled,
                    onEdit = { editingEntry = it },
                    onDelete = { deletingEntity = it.entity },
                )
                1 -> SummariesTab(
                    chats = chatSummaries,
                    onEdit = { editingSummaryChat = it },
                    onClear = { clearingSummaryChat = it },
                )
                else -> ProjectMemoryTab(
                    docs = projectDocs,
                    onEdit = { editingProjectDoc = it },
                )
            }
        }
    }

    if (adding) {
        MemoryEditorDialog(
            title = "Yeni hafıza kaydı",
            initialContent = "",
            initialCategory = MemoryCategory.GENERAL,
            initialImportance = 3,
            initialPinned = false,
            initialScope = "",
            initialTags = emptyList(),
            projectOptions = vm.recentProjectNames,
            onDismiss = { adding = false },
            onSave = { content, cat, imp, pin, sc, tags ->
                vm.add(content, cat, imp, pin, sc, tags)
                adding = false
            },
        )
    }

    editingEntry?.let { entry ->
        MemoryEditorDialog(
            title = "Hafızayı düzenle",
            initialContent = entry.entity.content,
            initialCategory = entry.meta.categoryEnum,
            initialImportance = entry.meta.clampedImportance,
            initialPinned = entry.meta.pinned,
            initialScope = entry.meta.scope,
            initialTags = entry.meta.tags,
            projectOptions = vm.recentProjectNames,
            onDismiss = { editingEntry = null },
            onSave = { content, cat, imp, pin, sc, tags ->
                vm.edit(entry.entity, content, cat, imp, pin, sc, tags)
                editingEntry = null
            },
        )
    }

    deletingEntity?.let { m ->
        ConfirmDialog(
            title = "Hafıza kaydı silinsin mi?",
            message = m.content,
            onConfirm = { vm.delete(m); deletingEntity = null },
            onDismiss = { deletingEntity = null },
        )
    }

    if (clearing) {
        ConfirmDialog(
            title = "Tüm uzun süreli hafıza silinsin mi?",
            message = "Kayıtlı ${entries.size} bilgi ve üst verisi kalıcı olarak silinecek.",
            confirmText = "Hepsini sil",
            onConfirm = { vm.clearAll(); clearing = false },
            onDismiss = { clearing = false },
        )
    }

    editingSummaryChat?.let { ch ->
        TextInputDialog(
            title = "Sohbet özetini düzenle",
            initial = ch.summary,
            label = "Sohbet özeti",
            singleLine = false,
            allowEmpty = true,
            onConfirm = {
                vm.updateChatSummary(ch, it)
                editingSummaryChat = null
            },
            onDismiss = { editingSummaryChat = null },
        )
    }

    clearingSummaryChat?.let { ch ->
        ConfirmDialog(
            title = "Sohbet özeti temizlensin mi?",
            message = "“${ch.title}” sohbetinin sıkıştırılmış özeti kaldırılacak (mesajlar silinmez).",
            onConfirm = { vm.clearChatSummary(ch); clearingSummaryChat = null },
            onDismiss = { clearingSummaryChat = null },
        )
    }

    editingProjectDoc?.let { doc ->
        TextInputDialog(
            title = "${doc.workspaceName} · ${doc.fileName}",
            initial = doc.content,
            label = "Proje kuralları (derleme, mimari, kısıtlar)",
            singleLine = false,
            allowEmpty = true,
            onConfirm = { text ->
                vm.saveProjectMemory(doc, text) { msg ->
                    scope.launch { snackbar.showSnackbar(msg) }
                }
                editingProjectDoc = null
            },
            onDismiss = { editingProjectDoc = null },
        )
    }
}

@Composable
private fun FactsTab(
    entries: List<EnrichedMemory>,
    totalCount: Int,
    activeCount: Int,
    pinnedCount: Int,
    projectCount: Int,
    usedChars: Int,
    budgetRatio: Float,
    memoryEnabled: Boolean,
    autoMemory: Boolean,
    searchQuery: String,
    categoryFilter: MemoryCategory?,
    scopeFilter: ScopeFilter,
    onSearchChange: (String) -> Unit,
    onCategoryFilter: (MemoryCategory?) -> Unit,
    onScopeFilter: (ScopeFilter) -> Unit,
    onMemoryEnabled: (Boolean) -> Unit,
    onAutoMemory: (Boolean) -> Unit,
    onTogglePin: (EnrichedMemory) -> Unit,
    onToggleEnabled: (MemoryEntity, Boolean) -> Unit,
    onEdit: (EnrichedMemory) -> Unit,
    onDelete: (EnrichedMemory) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Üst özet + bütçe + anahtarlar
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatBadge("Aktif", "$activeCount/$totalCount", Modifier.weight(1f))
                        StatBadge("Sabit", "$pinnedCount", Modifier.weight(1f))
                        StatBadge("Proje", "$projectCount", Modifier.weight(1f))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Bağlam hafıza bütçesi", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "$usedChars / ${MemoryLogic.DEFAULT_MEMORY_CHAR_BUDGET} krk",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (budgetRatio > 0.85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { budgetRatio },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp)),
                        )
                    }
                    SwitchRow("Hafızayı sohbetlerde kullan", memoryEnabled, onMemoryEnabled)
                    SwitchRow("Sohbetlerden otomatik öğren & kategorize et", autoMemory && memoryEnabled, onAutoMemory, enabled = memoryEnabled)
                }
            }
        }

        // Arama + filtre çipleri
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Hafızada ara (metin, etiket, proje…)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Temizle")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScopeFilter.entries.forEach { sf ->
                        FilterChip(
                            selected = scopeFilter == sf,
                            onClick = { onScopeFilter(sf) },
                            label = { Text(sf.label) },
                        )
                    }
                    MemoryCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = categoryFilter == cat,
                            onClick = { onCategoryFilter(if (categoryFilter == cat) null else cat) },
                            label = { Text(cat.label) },
                        )
                    }
                }
            }
        }

        if (entries.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Psychology, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        if (totalCount == 0) "Henüz kayıtlı hafıza yok." else "Filtreye uyan kayıt bulunamadı.",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "Sohbetlerde tercihlerini veya proje kurallarını paylaştıkça otomatik öğrenilir; + ile de ekleyebilirsin.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(entries, key = { it.entity.id }) { entry ->
            MemoryEntryCard(
                entry = entry,
                onTogglePin = { onTogglePin(entry) },
                onToggleEnabled = { onToggleEnabled(entry.entity, it) },
                onEdit = { onEdit(entry) },
                onDelete = { onDelete(entry) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEntryCard(
    entry: EnrichedMemory,
    onTogglePin: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val m = entry.entity
    val meta = entry.meta
    val scheme = MaterialTheme.colorScheme

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (m.enabled) scheme.surfaceContainerLow else scheme.surfaceContainerLowest,
        border = BorderStroke(
            width = if (meta.pinned) 1.2.dp else 1.dp,
            color = if (meta.pinned) scheme.primary.copy(alpha = 0.55f) else scheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = scheme.secondaryContainer,
                ) {
                    Text(
                        meta.categoryEnum.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                if (meta.isProjectScoped) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = scheme.primaryContainer,
                    ) {
                        Text(
                            "Proje: ${meta.projectName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                // Önem göstergesi (1..5 nokta)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(5) { idx ->
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (idx < meta.clampedImportance) scheme.primary else scheme.outlineVariant,
                                ),
                        )
                    }
                }
                IconButton(onClick = onTogglePin, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (meta.pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                        contentDescription = if (meta.pinned) "Sabitlemeyi kaldır" else "Sabitle",
                        tint = if (meta.pinned) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                m.content,
                style = MaterialTheme.typography.bodyLarge,
                color = if (m.enabled) scheme.onSurface else scheme.onSurfaceVariant,
            )

            if (meta.tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    meta.tags.forEach { tag ->
                        Surface(shape = RoundedCornerShape(6.dp), color = scheme.surfaceContainerHigh) {
                            Text(
                                "#$tag",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                val originLabel = when (meta.origin) {
                    "auto" -> "Otomatik"
                    "agent" -> "Ajan"
                    else -> "Manuel"
                }
                val hitsText = if (meta.hitCount > 0) " · ${meta.hitCount}× kullanıldı" else ""
                Text(
                    "${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(m.updatedAt))} · $originLabel$hitsText",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Switch(checked = m.enabled, onCheckedChange = onToggleEnabled)
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "Düzenle", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "Sil", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun SummariesTab(
    chats: List<ChatEntity>,
    onEdit: (ChatEntity) -> Unit,
    onClear: (ChatEntity) -> Unit,
) {
    if (chats.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Forum, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Henüz sohbet özeti yok", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Uzun sohbetler bağlam sınırına yaklaştığında eski mesajlar otomatik özetlenip burada yönetilebilir hale gelir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(chats, key = { it.id }) { ch ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ch.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (ch.workspaceName.isNotBlank()) {
                                Text("Proje: ${ch.workspaceName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        IconButton(onClick = { onEdit(ch) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Edit, contentDescription = "Düzenle", modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { onClear(ch) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Temizle", modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(
                        ch.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectMemoryTab(
    docs: List<ProjectMemoryDoc>,
    onEdit: (ProjectMemoryDoc) -> Unit,
) {
    if (docs.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Bağlı proje çalışma alanı yok", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Bir proje açtığında proje kökündeki KUTU.md / CODEMATE.md kurallarını buradan görüntüleyip düzenleyebilirsin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(docs, key = { it.workspaceUri }) { doc ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onEdit(doc) },
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(doc.workspaceName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(doc.fileName, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { onEdit(doc) }) {
                            Text(if (doc.content.isBlank()) "Oluştur" else "Düzenle")
                        }
                    }
                    Text(
                        doc.content.ifBlank { "Henüz proje kuralı yazılmamış. Dokunup mimari/derleme kuralları ekleyebilirsin." },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEditorDialog(
    title: String,
    initialContent: String,
    initialCategory: MemoryCategory,
    initialImportance: Int,
    initialPinned: Boolean,
    initialScope: String,
    initialTags: List<String>,
    projectOptions: List<String>,
    onDismiss: () -> Unit,
    onSave: (String, MemoryCategory, Int, Boolean, String, List<String>) -> Unit,
) {
    var content by remember { mutableStateOf(initialContent) }
    var category by remember { mutableStateOf(initialCategory) }
    var importance by remember { mutableIntStateOf(initialImportance.coerceIn(1, 5)) }
    var pinned by remember { mutableStateOf(initialPinned) }
    var scope by remember { mutableStateOf(initialScope) }
    var tagsText by remember { mutableStateOf(initialTags.joinToString(", ")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Hatırlanacak bilgi") },
                    placeholder = { Text("Örn. Cevapları kısa ve Türkçe ver") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Kategori", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MemoryCategory.entries.forEach { c ->
                        FilterChip(
                            selected = category == c,
                            onClick = { category = c },
                            label = { Text(c.label) },
                        )
                    }
                }
                Text("Önem derecesi ($importance / 5)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { level ->
                        FilterChip(
                            selected = importance == level,
                            onClick = { importance = level },
                            label = { Text("$level") },
                        )
                    }
                }
                Text("Kapsam", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = scope.isBlank(),
                        onClick = { scope = "" },
                        label = { Text("Global (Tüm sohbetler)") },
                    )
                    projectOptions.take(6).forEach { proj ->
                        val sc = MemoryMetaStore.projectScope(proj)
                        FilterChip(
                            selected = scope.equals(sc, ignoreCase = true),
                            onClick = { scope = sc },
                            label = { Text("Proje: $proj") },
                        )
                    }
                }
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Etiketler (virgülle)") },
                    placeholder = { Text("android, ui, github") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow("Sabitle (her zaman ilk sırada enjekte et)", pinned, { pinned = it })
            }
        },
        confirmButton = {
            TextButton(
                enabled = content.trim().length >= 3,
                onClick = {
                    val tags = tagsText.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(6)
                    onSave(content.trim(), category, importance, pinned, scope, tags)
                },
            ) { Text("Kaydet") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Vazgeç") }
        },
    )
}

@Composable
private fun StatBadge(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
