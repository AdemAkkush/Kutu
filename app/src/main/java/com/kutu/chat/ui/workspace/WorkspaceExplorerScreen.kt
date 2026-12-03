package com.kutu.chat.ui.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kutu.chat.data.UiSessionStore
import com.kutu.chat.data.workspace.Checkpoint
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceEntry
import com.kutu.chat.data.workspace.WorkspaceManager
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.TextInputDialog
import com.kutu.chat.ui.components.highlightCode
import com.kutu.chat.ui.theme.LocalCodeColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun WorkspaceExplorerScreen(
    workspaceUri: String,
    workspaceName: String,
    chatId: Long,
    workspaces: WorkspaceManager,
    checkpoints: CheckpointStore,
    onAskAgent: (String) -> Unit,
    onBack: () -> Unit,
    session: UiSessionStore? = null,
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val backend: WorkspaceBackend? = remember(workspaceUri) {
        if (workspaceUri.isBlank()) null else runCatching { workspaces.open(workspaceUri) }.getOrNull()
    }
    val initialMem = remember(workspaceUri) { session?.getExplorerMemory(workspaceUri) }

    var tab by remember(workspaceUri) { mutableIntStateOf(initialMem?.lastTab?.coerceIn(0, 1) ?: 0) }
    var currentDir by remember(workspaceUri) { mutableStateOf(initialMem?.lastDir.orEmpty()) }
    var entries by remember { mutableStateOf<List<WorkspaceEntry>>(emptyList()) }
    var allFilesCache by remember(workspaceUri) { mutableStateOf<List<WorkspaceEntry>>(emptyList()) }
    var searchQuery by remember(workspaceUri) { mutableStateOf(initialMem?.searchQuery.orEmpty()) }
    var recentFiles by remember(workspaceUri) { mutableStateOf(initialMem?.recentFiles.orEmpty()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    // Açık dosya görüntüleme / düzenleme durumu
    var openFilePath by remember { mutableStateOf<String?>(null) }
    var fileContent by remember { mutableStateOf("") }
    var originalContent by remember { mutableStateOf("") }
    var editMode by remember { mutableStateOf(false) }
    var restoredScrollY by remember { mutableIntStateOf(0) }

    // İletişim kutuları
    var showCreateFile by remember { mutableStateOf(false) }
    var deletingEntry by remember { mutableStateOf<WorkspaceEntry?>(null) }
    var confirmDiscardClose by remember { mutableStateOf(false) }

    // Kontrol noktaları
    var cpList by remember { mutableStateOf<List<Checkpoint>>(emptyList()) }

    fun loadDir(path: String = currentDir) {
        val b = backend ?: return
        loading = true
        error = null
        scope.launch {
            val res = runCatching { b.listDir(path, maxDepth = 1, maxEntries = 300) }
            if (res.isSuccess) {
                entries = res.getOrDefault(emptyList())
                currentDir = path
                session?.updateExplorerMemory(workspaceUri) { it.copy(lastDir = path) }
            } else if (path.isNotEmpty()) {
                // Eski klasör silinmişse sessizce köke dön
                runCatching { b.listDir("", maxDepth = 1, maxEntries = 300) }
                    .onSuccess {
                        entries = it
                        currentDir = ""
                        session?.updateExplorerMemory(workspaceUri) { m -> m.copy(lastDir = "") }
                    }
                    .onFailure { error = it.message ?: "Klasör okunamadı." }
            } else {
                error = res.exceptionOrNull()?.message ?: "Klasör okunamadı."
            }
            loading = false
        }
    }

    fun loadCheckpoints() {
        scope.launch { cpList = checkpoints.list(chatId) }
    }

    fun openFile(path: String, restoreDraft: Boolean = true) {
        val b = backend ?: return
        loading = true
        error = null
        scope.launch {
            runCatching { b.readFile(path) }
                .onSuccess { text ->
                    val mem = session?.getExplorerMemory(workspaceUri)
                    val hasDraft = restoreDraft && mem != null && mem.unsavedDraftPath == path && mem.unsavedDraftContent != text
                    openFilePath = path
                    originalContent = text
                    fileContent = if (hasDraft) mem!!.unsavedDraftContent else text
                    editMode = hasDraft
                    restoredScrollY = mem?.fileScrollPositions?.get(path) ?: 0
                    session?.recordRecentFile(workspaceUri, path)
                    recentFiles = session?.getExplorerMemory(workspaceUri)?.recentFiles ?: (listOf(path) + recentFiles.filterNot { it == path }).take(8)
                    if (hasDraft) {
                        snackbar.showSnackbar("Kaydedilmemiş düzenleme taslağı geri yüklendi.")
                    }
                }
                .onFailure { snackbar.showSnackbar(it.message ?: "Dosya açılamadı.") }
            loading = false
        }
    }

    fun closeOpenFile(clearDraft: Boolean = false) {
        openFilePath = null
        editMode = false
        session?.updateExplorerMemory(workspaceUri) { m ->
            m.copy(
                lastOpenFile = "",
                unsavedDraftPath = if (clearDraft) "" else m.unsavedDraftPath,
                unsavedDraftContent = if (clearDraft) "" else m.unsavedDraftContent,
            )
        }
    }

    fun saveOpenFile() {
        val b = backend ?: return
        val path = openFilePath ?: return
        scope.launch {
            runCatching {
                checkpoints.capture(chatId, "manual_edit", "Manuel düzenleme: $path", listOf(path), b)
                b.writeFile(path, fileContent)
            }.onSuccess {
                originalContent = fileContent
                editMode = false
                session?.updateExplorerMemory(workspaceUri) {
                    if (it.unsavedDraftPath == path) it.copy(unsavedDraftPath = "", unsavedDraftContent = "") else it
                }
                loadCheckpoints()
                snackbar.showSnackbar("Kaydedildi: $path")
            }.onFailure {
                snackbar.showSnackbar("Kaydedilemedi: ${it.message}")
            }
        }
    }

    // Açılışta son klasörü, son açık dosyayı ve hızlı arama indeksini geri yükle.
    LaunchedEffect(workspaceUri) {
        val mem = session?.getExplorerMemory(workspaceUri)
        val targetDir = mem?.lastDir.orEmpty()
        loadDir(targetDir)
        loadCheckpoints()
        val b = backend
        if (b != null) {
            scope.launch {
                allFilesCache = runCatching { b.walkFiles("", maxFiles = 400).filter { !it.isDir } }.getOrDefault(emptyList())
            }
            val resumeFile = mem?.lastOpenFile.orEmpty()
            if (resumeFile.isNotBlank() && runCatching { b.exists(resumeFile) && !b.isDirectory(resumeFile) }.getOrDefault(false)) {
                openFile(resumeFile, restoreDraft = true)
            }
        }
    }

    // Düzenleme taslağını otomatik koru (geri çıkılsa bile kaybolmaz).
    LaunchedEffect(openFilePath, editMode, fileContent) {
        val path = openFilePath ?: return@LaunchedEffect
        if (editMode && fileContent != originalContent) {
            session?.updateExplorerMemory(workspaceUri) {
                it.copy(unsavedDraftPath = path, unsavedDraftContent = fileContent)
            }
        }
    }

    val openPath = openFilePath
    val isDirty = openPath != null && editMode && fileContent != originalContent

    fun handleBackAction() {
        when {
            isDirty -> confirmDiscardClose = true
            openPath != null -> closeOpenFile()
            searchQuery.isNotBlank() -> {
                searchQuery = ""
                session?.updateExplorerMemory(workspaceUri) { it.copy(searchQuery = "") }
            }
            tab == 0 && currentDir.isNotEmpty() -> {
                val parent = currentDir.substringBeforeLast('/', "")
                loadDir(parent)
            }
            else -> onBack()
        }
    }

    BackHandler(onBack = ::handleBackAction)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = ::handleBackAction) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri")
                    }
                },
                title = {
                    Column {
                        Text(
                            openPath?.substringAfterLast('/') ?: workspaceName.ifBlank { "Proje dosyaları" },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = when {
                            openPath != null -> openPath
                            currentDir.isNotEmpty() -> currentDir
                            else -> backend?.rootDisplayPath.orEmpty()
                        }
                        if (subtitle.isNotBlank()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (openPath != null) {
                        IconButton(onClick = { onAskAgent("@$openPath ") }) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = "Ajan'a sor", tint = MaterialTheme.colorScheme.primary)
                        }
                        if (editMode) {
                            IconButton(onClick = ::saveOpenFile, enabled = fileContent != originalContent) {
                                Icon(Icons.Default.Save, contentDescription = "Kaydet")
                            }
                            IconButton(onClick = {
                                editMode = false
                                fileContent = originalContent
                                session?.updateExplorerMemory(workspaceUri) {
                                    if (it.unsavedDraftPath == openPath) it.copy(unsavedDraftPath = "", unsavedDraftContent = "") else it
                                }
                            }) {
                                Icon(Icons.Default.Visibility, contentDescription = "Görüntüle")
                            }
                        } else {
                            IconButton(onClick = { editMode = true }) {
                                Icon(Icons.Default.Edit, contentDescription = "Düzenle")
                            }
                        }
                    } else {
                        IconButton(onClick = {
                            loadDir(currentDir)
                            loadCheckpoints()
                            backend?.let { b ->
                                scope.launch {
                                    allFilesCache = runCatching { b.walkFiles("", maxFiles = 400).filter { !it.isDir } }.getOrDefault(emptyList())
                                }
                            }
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Yenile")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (openPath == null && tab == 0 && backend != null) {
                FloatingActionButton(onClick = { showCreateFile = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Yeni dosya")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        Column(modifier = Modifier.fillMaxSize().padding(inner)) {
            if (openPath != null) {
                CodeViewerEditor(
                    path = openPath,
                    content = fileContent,
                    editMode = editMode,
                    dirty = fileContent != originalContent,
                    initialScrollY = restoredScrollY,
                    onScrollChanged = { y ->
                        session?.updateExplorerMemory(workspaceUri) { m ->
                            m.copy(fileScrollPositions = m.fileScrollPositions + (openPath to y))
                        }
                    },
                    onChange = { fileContent = it },
                    onSave = ::saveOpenFile,
                )
            } else {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    SegmentedButton(
                        selected = tab == 0,
                        onClick = {
                            tab = 0
                            session?.updateExplorerMemory(workspaceUri) { it.copy(lastTab = 0) }
                        },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = { Icon(Icons.Default.Folder, null, modifier = Modifier.size(16.dp)) },
                    ) { Text("Dosyalar") }
                    SegmentedButton(
                        selected = tab == 1,
                        onClick = {
                            tab = 1
                            session?.updateExplorerMemory(workspaceUri) { it.copy(lastTab = 1) }
                            loadCheckpoints()
                        },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = { Icon(Icons.Default.History, null, modifier = Modifier.size(16.dp)) },
                    ) { Text("Geri al (${cpList.count { !it.undone }})") }
                }

                if (tab == 0) {
                    // Hızlı dosya arama çubuğu
                    TextField(
                        value = searchQuery,
                        onValueChange = { q ->
                            searchQuery = q
                            session?.updateExplorerMemory(workspaceUri) { it.copy(searchQuery = q) }
                        },
                        placeholder = { Text("Dosyalarda ara…") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = {
                                    searchQuery = ""
                                    session?.updateExplorerMemory(workspaceUri) { it.copy(searchQuery = "") }
                                }) { Icon(Icons.Default.Close, contentDescription = "Temizle", modifier = Modifier.size(18.dp)) }
                            }
                        },
                        singleLine = true,
                        shape = CircleShape,
                        colors = TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )

                    // Son açılan dosyalar şeridi (kaldığın dosyaya tek dokunuşla dön!)
                    if (recentFiles.isNotEmpty() && searchQuery.isBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Son açılan:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            recentFiles.forEach { path ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { openFile(path) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                                        Text(
                                            path.substringAfterLast('/'),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (currentDir.isNotEmpty() && searchQuery.isBlank()) {
                        BreadcrumbBar(currentDir = currentDir, onNavigate = ::loadDir)
                    }

                    val displayedEntries = remember(searchQuery, entries, allFilesCache) {
                        if (searchQuery.isBlank()) entries
                        else {
                            val q = searchQuery.trim()
                            val pool = if (allFilesCache.isNotEmpty()) allFilesCache else entries
                            pool.filter { it.path.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
                                .sortedBy { !it.name.startsWith(q, ignoreCase = true) }
                                .take(80)
                        }
                    }

                    when {
                        backend == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Çalışma alanı açılamadı.", color = MaterialTheme.colorScheme.error)
                        }
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        error != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(error!!, color = MaterialTheme.colorScheme.error)
                        }
                        displayedEntries.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (searchQuery.isNotBlank()) "“$searchQuery” ile eşleşen dosya bulunamadı."
                                else "Bu klasör boş. Sağ alttaki + ile yeni dosya oluşturabilirsiniz.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(displayedEntries, key = { it.path }) { entry ->
                                EntryRow(
                                    entry = entry,
                                    showFullPath = searchQuery.isNotBlank(),
                                    onClick = { if (entry.isDir) loadDir(entry.path) else openFile(entry.path) },
                                    onDelete = { deletingEntry = entry },
                                )
                            }
                        }
                    }
                } else {
                    CheckpointsList(
                        checkpoints = cpList,
                        onUndo = { cp ->
                            val b = backend ?: return@CheckpointsList
                            scope.launch {
                                runCatching { checkpoints.undo(chatId, cp.id, b) }
                                    .onSuccess {
                                        loadCheckpoints()
                                        loadDir(currentDir)
                                        snackbar.showSnackbar("Geri alındı: ${cp.summary}")
                                    }
                                    .onFailure { snackbar.showSnackbar("Geri alınamadı: ${it.message}") }
                            }
                        },
                    )
                }
            }
        }
    }

    if (confirmDiscardClose) {
        AlertDialog(
            onDismissRequest = { confirmDiscardClose = false },
            title = { Text("Kaydedilmemiş değişiklikler") },
            text = { Text("“${openPath?.substringAfterLast('/')}” dosyasındaki değişiklikler kaydedilmedi. Ne yapmak istersiniz?") },
            confirmButton = {
                Button(onClick = {
                    confirmDiscardClose = false
                    saveOpenFile()
                    closeOpenFile(clearDraft = true)
                }) { Text("Kaydet ve çık") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        confirmDiscardClose = false
                        closeOpenFile(clearDraft = true)
                    }) { Text("Vazgeç", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { confirmDiscardClose = false }) { Text("İptal") }
                }
            },
        )
    }

    if (showCreateFile && backend != null) {
        TextInputDialog(
            title = "Yeni dosya oluştur",
            initial = if (currentDir.isEmpty()) "" else "$currentDir/",
            label = "Göreli dosya yolu (örn. src/Utils.kt)",
            confirmText = "Oluştur",
            onConfirm = { rel ->
                showCreateFile = false
                scope.launch {
                    runCatching {
                        val clean = WorkspaceBackend.normalizeRelative(rel)
                        if (clean.isEmpty()) error("Geçerli bir dosya adı girin.")
                        backend.writeFile(clean, "")
                        clean
                    }.onSuccess { created ->
                        loadDir(currentDir)
                        openFile(created, restoreDraft = false)
                        editMode = true
                    }.onFailure { snackbar.showSnackbar(it.message ?: "Dosya oluşturulamadı.") }
                }
            },
            onDismiss = { showCreateFile = false },
        )
    }

    deletingEntry?.let { entry ->
        ConfirmDialog(
            title = "Silinsin mi?",
            message = "“${entry.path}” kalıcı olarak silinecek.",
            onConfirm = {
                deletingEntry = null
                val b = backend ?: return@ConfirmDialog
                scope.launch {
                    runCatching {
                        if (!entry.isDir) checkpoints.capture(chatId, "manual_delete", "Silindi: ${entry.path}", listOf(entry.path), b)
                        b.delete(entry.path)
                    }.onSuccess {
                        session?.removeRecentFile(workspaceUri, entry.path)
                        recentFiles = recentFiles.filterNot { it == entry.path }
                        loadDir(currentDir)
                        loadCheckpoints()
                        snackbar.showSnackbar("Silindi: ${entry.name}")
                    }.onFailure { snackbar.showSnackbar(it.message ?: "Silinemedi.") }
                }
            },
            onDismiss = { deletingEntry = null },
        )
    }
}

@Composable
private fun BreadcrumbBar(currentDir: String, onNavigate: (String) -> Unit) {
    val parts = currentDir.split('/').filter { it.isNotEmpty() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { onNavigate("") }) { Text("kök") }
        parts.forEachIndexed { idx, part ->
            Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
            val target = parts.take(idx + 1).joinToString("/")
            TextButton(onClick = { onNavigate(target) }) { Text(part) }
        }
    }
    HorizontalDivider()
}

@Composable
private fun EntryRow(
    entry: WorkspaceEntry,
    showFullPath: Boolean = false,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                if (entry.isDir) Icons.Default.Folder else if (isCodeExt(entry.name)) Icons.Default.Code else Icons.Default.Description,
                contentDescription = null,
                tint = if (entry.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = when {
                    showFullPath -> entry.path
                    !entry.isDir -> AgentToolExecutor.formatSize(entry.size)
                    else -> ""
                }
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Sil", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun CodeViewerEditor(
    path: String,
    content: String,
    editMode: Boolean,
    dirty: Boolean,
    initialScrollY: Int = 0,
    onScrollChanged: (Int) -> Unit = {},
    onChange: (String) -> Unit,
    onSave: () -> Unit,
) {
    val codeColors = LocalCodeColors.current
    val lang = remember(path) { path.substringAfterLast('.', "").lowercase() }
    val vScroll = rememberScrollState(initial = initialScrollY.coerceAtLeast(0))

    // Kaldığın satır konumunu geri yükle ve kaydırdıkça hafızaya yaz.
    LaunchedEffect(path, initialScrollY) {
        if (initialScrollY > 0 && vScroll.value == 0) {
            vScroll.scrollTo(initialScrollY)
        }
    }
    LaunchedEffect(path) {
        snapshotFlow { vScroll.value }
            .distinctUntilChanged()
            .debounce(350)
            .collect { y -> onScrollChanged(y) }
    }

    Column(modifier = Modifier.fillMaxSize().background(codeColors.background)) {
        if (editMode && dirty) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Kaydedilmemiş değişiklikler var", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onSave) {
                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Kaydet")
                    }
                }
            }
        }
        if (editMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll)
                    .horizontalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                BasicTextField(
                    value = content,
                    onValueChange = onChange,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = codeColors.text,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            val highlighted = remember(content, lang, codeColors) { highlightCode(content, lang, codeColors) }
            val lineCount = remember(content) { content.count { it == '\n' } + 1 }
            val lineNumbers = remember(lineCount) { (1..lineCount).joinToString("\n") }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll)
                    .padding(12.dp),
            ) {
                Text(
                    lineNumbers,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = codeColors.comment,
                    modifier = Modifier.padding(end = 12.dp),
                )
                Box(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            highlighted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp,
                            color = codeColors.text,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckpointsList(checkpoints: List<Checkpoint>, onUndo: (Checkpoint) -> Unit) {
    if (checkpoints.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "Henüz dosya değişikliği yedeği yok. Ajan bir dosyayı düzenlediğinde otomatik yedek burada görünür.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val fmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss · dd MMM") }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(checkpoints, key = { it.id }) { cp ->
            val time = remember(cp.createdAt) {
                Instant.ofEpochMilli(cp.createdAt).atZone(ZoneId.systemDefault()).format(fmt)
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(cp.summary, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "$time · ${cp.snapshots.joinToString { it.path }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (cp.undone) {
                        Text("Geri alındı", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                    } else {
                        OutlinedButton(onClick = { onUndo(cp) }) {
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

private fun isCodeExt(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in setOf("kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "json", "xml", "yaml", "yml", "sh", "c", "cpp", "h", "rs", "go", "sql", "gradle", "md")
}
