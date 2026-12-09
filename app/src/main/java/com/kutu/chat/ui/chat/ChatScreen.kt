package com.kutu.chat.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_USER
import com.kutu.chat.data.db.STATUS_ERROR
import com.kutu.chat.domain.ATT_IMAGE
import com.kutu.chat.domain.Cap
import com.kutu.chat.domain.Capabilities
import com.kutu.chat.domain.EngineEvent
import com.kutu.chat.domain.ModelMeta
import com.kutu.chat.domain.Generation
import com.kutu.chat.domain.PersonaDef
import com.kutu.chat.ui.ChatViewModel
import com.kutu.chat.ui.components.AttachmentStrip
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.ModelPickerSheet
import com.kutu.chat.data.api.Qwen4Phase
import com.kutu.chat.ui.components.Qwen4ControlPanel
import com.kutu.chat.ui.components.Qwen4StatusChip
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import com.kutu.chat.ui.components.TextInputDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import com.kutu.chat.data.workspace.WorkspaceRef
import com.kutu.chat.domain.ModelRef
import com.kutu.chat.domain.Providers
import com.kutu.chat.ui.agent.PinnedAgentActionDock
import com.kutu.chat.ui.components.KutuLogo
import com.kutu.chat.ui.components.ProviderDot
import com.kutu.chat.ui.components.describeModel
import com.kutu.chat.ui.components.describeModels
import com.kutu.chat.ui.theme.KutuBrand
import com.kutu.chat.ui.workspace.GitHubSyncSheet
import com.kutu.chat.ui.workspace.WorkspacePickerSheet
import java.io.File
import java.util.Locale
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private data class Suggestion(val icon: ImageVector, val title: String, val prompt: String)

private val SUGGESTIONS = listOf(
    Suggestion(Icons.Default.Code, "Kod yaz", "Bana bir Kotlin coroutine örneği göster"),
    Suggestion(Icons.Default.EditNote, "Metni düzelt", "Şu e-postayı daha profesyonel hale getir:\n\n"),
    Suggestion(Icons.Default.Lightbulb, "Fikir üret", "Bu hafta için verimli bir çalışma planı hazırla"),
    Suggestion(Icons.Default.Translate, "Çevir", "Şunu İngilizceye çevir:\n\n"),
)

private val AGENT_SUGGESTIONS = listOf(
    Suggestion(Icons.Default.FolderOpen, "Projeyi incele", "Proje yapısını incele ve ana dosyaları kısaca özetle"),
    Suggestion(Icons.Default.BugReport, "Hata bul", "Projede olası hata veya iyileştirme noktalarını tara ve raporla"),
    Suggestion(Icons.Default.Code, "Özellik ekle", "Projeye yeni bir özellik ekle: "),
    Suggestion(Icons.Default.Terminal, "Derle ve dene", "Projeyi derle ve çalıştır (Android uygulamasıysa android_run ile telefona kurup dene); hata ya da çökme olursa düzelt ve tekrar dene"),
)

private enum class PickerMode { SELECT, COMPARE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    snackbar: SnackbarHostState,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenPersonas: () -> Unit,
    onOpenWorkspaceExplorer: () -> Unit = {},
    onOpenSkills: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val chat by vm.chat.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val generation by vm.generation.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelsState by vm.modelsState.collectAsStateWithLifecycle()
    val activeRef by vm.activeRef.collectAsStateWithLifecycle()
    val activeWorkspace by vm.activeWorkspace.collectAsStateWithLifecycle()
    val activeAutoApprove by vm.activeAutoApprove.collectAsStateWithLifecycle()
    val activePlanMode by vm.activePlanMode.collectAsStateWithLifecycle()
    val ready by vm.ready.collectAsStateWithLifecycle()
    val personas by vm.personas.collectAsStateWithLifecycle()
    val templates by vm.templates.collectAsStateWithLifecycle()
    val pendingPersona by vm.pendingPersona.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val speakerError by vm.speakerError.collectAsStateWithLifecycle()
    val speakerPreparing by vm.speakerPreparing.collectAsStateWithLifecycle()
    val qwen4State by vm.qwen4.collectAsStateWithLifecycle()
    val usingQwen4 = activeRef.provider == Providers.QWEN4
    var showQwen4Start by remember { mutableStateOf(false) }
    // Qwen4 seçiliyken (yalnızca ekran açıkken) ev bilgisayarındaki modelin durumunu yokla.
    LaunchedEffect(usingQwen4) { if (usingQwen4) vm.pollQwen4() }

    LaunchedEffect(activeWorkspace?.uri, vm.workspaceRefreshTick) {
        vm.refreshWorkspaceFiles()
    }

    // Resim eklenmişken seçili model görsel anlamıyorsa, aynı sağlayıcıdaki en iyi görsel modeli öner.
    val hasPendingImage = vm.pending.any { it.type == ATT_IMAGE }
    val visionSuggestion = remember(hasPendingImage, activeRef, modelsState, settings.unavailableModels, settings.visionConfirmed, settings.visionRejected) {
        if (!hasPendingImage || describeModel(activeRef, modelsState, settings).has(Cap.VISION)) null
        else Capabilities.best(
            Cap.VISION, describeModels(activeRef.provider, modelsState, settings),
            settings.unavailableModels.map { ModelRef.parse(it) }.filter { it.provider == activeRef.provider }.map { it.model }.toSet(),
        )
    }

    var pickerMode by remember { mutableStateOf<PickerMode?>(null) }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var showWorkspaceControls by remember { mutableStateOf(false) }
    var showGitHubSync by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showSystemPrompt by remember { mutableStateOf(false) }
    var showClearChat by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var deletingMessage by remember { mutableStateOf<Long?>(null) }
    var pruningAfterMessage by remember { mutableStateOf<Long?>(null) }

    val isGenerating = generation != null
    val activeInteractiveKey = generation?.pendingQuestion?.toolCallId
        ?: generation?.pendingPlan?.toolCallId
        ?: generation?.pendingApproval?.toolCallId
    LaunchedEffect(activeInteractiveKey) {
        if (activeInteractiveKey != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    // ---- Sistem seçicileri ----
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(6)) { uris ->
        uris.forEach(vm::addImage)
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach(vm::addDocument)
    }
    val pickSafFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.attachSafTree(uri)
            showWorkspacePicker = false
        }
    }
    // Kamera açıkken sistem etkinliği yeniden oluşturabilir; dosya yolu bu yüzden kalıcı durumda tutulur.
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = cameraPath?.let(::File)
        if (file != null) { if (ok) vm.addCameraPhoto(file) else file.delete() }
        cameraPath = null
    }
    val dictation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(vm::appendDictation)
        }
    }

    fun launchCamera() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File.createTempFile("foto_", ".jpg", dir)
        cameraPath = file.path
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        try {
            takePhoto.launch(uri)
        } catch (e: ActivityNotFoundException) {
            vm.attachError = "Cihazda kamera uygulaması bulunamadı."
        }
    }

    fun launchDictation() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Konuşun…")
        }
        try {
            dictation.launch(intent)
        } catch (e: ActivityNotFoundException) {
            vm.attachError = "Cihazda sesle yazma (konuşma tanıma) desteği bulunamadı."
        }
    }

    // Yanıt arka planda sürerken bildirim gösterilebilmesi için (Android 13+) ilk gönderimde bir kez izin istenir.
    // Reddedilse bile üretim ön plan servisiyle sürer; yalnızca bildirim görünmez.
    val runSendNow: () -> Unit = {
        vm.sendWithCommands(
            onFeedback = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
            onOpenSkills = onOpenSkills,
        )
    }
    val qwen4Fail: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    // Qwen4 kapalıyken gönderilirse önce başlatmayı öner; başlıyorsa hazır olunca gönder.
    val runSend: () -> Unit = {
        when {
            !usingQwen4 || vm.input.isBlank() && vm.pending.isEmpty() -> runSendNow()
            qwen4State.phase == Qwen4Phase.OFF -> showQwen4Start = true
            qwen4State.phase == Qwen4Phase.STARTING || qwen4State.phase == Qwen4Phase.STOPPING ->
                vm.startQwen4Then(onFail = qwen4Fail, then = runSendNow)
            else -> runSendNow()
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { runSend() }
    val sendMessage: () -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val needs = android.os.Build.VERSION.SDK_INT >= 33 && !vm.notificationsAsked() &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needs) {
            vm.markNotificationsAsked()
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            runSend()
        }
    }

    // Hafıza güncellemelerini kullanıcıya göster.
    LaunchedEffect(Unit) {
        vm.memoryEvents.collect { event ->
            if (event is EngineEvent.MemoryChanged) {
                val msg = when {
                    event.added.isNotEmpty() -> "Hafızaya eklendi: ${event.added.first()}"
                    else -> "Hafıza güncellendi"
                }
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(msg, actionLabel = "Hafıza", duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) onOpenMemory()
            }
        }
    }
    LaunchedEffect(speakerError) {
        speakerError?.let {
            snackbar.showSnackbar(it, duration = SnackbarDuration.Long)
            vm.clearSpeakerError()
        }
    }

    fun share(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Paylaş"))
    }

    // ---- Sohbet içi arama ----
    val matches = remember(messages, vm.searchQuery, vm.searchOpen) {
        val q = vm.searchQuery.trim()
        if (!vm.searchOpen || q.isEmpty()) emptyList()
        else messages.filter { it.content.contains(q, ignoreCase = true) }.map { it.id }
    }
    var matchIndex by remember { mutableIntStateOf(0) }
    // Yalnızca sorgu değişince en yeni eşleşmeye git; yanıt akarken (mesajlar güncellenirken) konum korunur.
    LaunchedEffect(vm.searchQuery, vm.searchOpen) { matchIndex = (matches.size - 1).coerceAtLeast(0) }
    val focusId = matches.getOrNull(matchIndex.coerceIn(0, (matches.size - 1).coerceAtLeast(0)))

    BackHandler(enabled = vm.searchOpen) { vm.closeSearch() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (vm.searchOpen) {
                SearchBar(
                    query = vm.searchQuery,
                    onQuery = { vm.searchQuery = it },
                    count = matches.size,
                    index = matchIndex.coerceIn(0, (matches.size - 1).coerceAtLeast(0)),
                    onPrev = { if (matches.isNotEmpty()) matchIndex = (matchIndex - 1 + matches.size) % matches.size },
                    onNext = { if (matches.isNotEmpty()) matchIndex = (matchIndex + 1) % matches.size },
                    onClose = vm::closeSearch,
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onOpenDrawer) { Icon(Icons.Default.Menu, contentDescription = "Menü") }
                    },
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                chat?.title ?: "Yeni sohbet",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val personaLabel = chat?.persona?.takeIf { it.isNotBlank() } ?: pendingPersona?.label
                            // Model hapı: dokununca model seçici açılır. Qwen4 seçiliyse yanında durum çipi.
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.weight(1f, fill = false).clip(CircleShape).clickable { pickerMode = PickerMode.SELECT },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ProviderDot(activeRef.provider, 7.dp)
                                    Text(
                                        (if (personaLabel != null) "$personaLabel · " else "") + activeRef.display,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Model seç", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (usingQwen4) {
                                Qwen4StatusChip(
                                    state = qwen4State,
                                    onStart = vm::startQwen4,
                                    onStop = vm::stopQwen4,
                                    onRefresh = vm::refreshQwen4,
                                    onOpenSettings = onOpenSettings,
                                )
                            }
                            }
                        }
                    },
                    actions = {
                        // Proje bağlıyken proje şeridi zaten görünür; üst çubukta tekrar etmeyelim.
                        if (activeWorkspace == null) {
                            IconButton(onClick = { showWorkspacePicker = true }) {
                                Icon(Icons.Default.Folder, contentDescription = "Çalışma alanı", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        IconButton(onClick = vm::newChat) {
                            Icon(Icons.Outlined.AddComment, contentDescription = "Yeni sohbet")
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Diğer")
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (activeWorkspace != null) "Çalışma alanını değiştir" else "Proje klasörü bağla (Ajan)") },
                                    onClick = { showMenu = false; showWorkspacePicker = true },
                                )
                                if (activeWorkspace != null) {
                                    DropdownMenuItem(
                                        text = { Text("Proje dosyalarını aç") },
                                        onClick = { showMenu = false; onOpenWorkspaceExplorer() },
                                    )
                                }
                                if (chat != null) {
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("Sohbette ara") }, onClick = { showMenu = false; vm.searchOpen = true })
                                    DropdownMenuItem(text = { Text("Yeniden adlandır") }, onClick = { showMenu = false; showRename = true })
                                    DropdownMenuItem(text = { Text("Bu sohbet için sistem istemi") }, onClick = { showMenu = false; showSystemPrompt = true })
                                    DropdownMenuItem(text = { Text("Sohbeti paylaş (Markdown)") }, onClick = { showMenu = false; share(vm.exportMarkdown()) })
                                    if (!isGenerating && messages.any { it.status == STATUS_ERROR }) {
                                        DropdownMenuItem(
                                            text = { Text("Hatalı yanıtları temizle") },
                                            onClick = {
                                                showMenu = false
                                                vm.deleteErrorMessages { count ->
                                                    if (count > 0) scope.launch { snackbar.showSnackbar("$count hatalı yanıt temizlendi.") }
                                                }
                                            },
                                        )
                                    }
                                    if (messages.isNotEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("Sohbeti temizle (mesajları sil)") },
                                            onClick = { showMenu = false; showClearChat = true },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Sohbeti sil", color = MaterialTheme.colorScheme.error) },
                                        onClick = { showMenu = false; showDelete = true },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Beceriler (Skills)") }, onClick = { showMenu = false; onOpenSkills() })
                                DropdownMenuItem(text = { Text("Kişiler ve şablonlar") }, onClick = { showMenu = false; onOpenPersonas() })
                                DropdownMenuItem(text = { Text("Hafıza") }, onClick = { showMenu = false; onOpenMemory() })
                                DropdownMenuItem(text = { Text("Ayarlar") }, onClick = { showMenu = false; onOpenSettings() })
                            }
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val online = com.kutu.chat.ui.components.rememberIsOnline()
            com.kutu.chat.ui.components.OfflineBanner(visible = !online)
            activeWorkspace?.let { ws ->
                val ghLink = remember(ws.uri, vm.workspaceRefreshTick, showGitHubSync) { vm.github.getLink(ws.uri) }
                WorkspaceStrip(
                    workspace = ws,
                    githubBranch = ghLink?.branch,
                    termuxEnabled = settings.termuxEnabled,
                    adbEnabled = settings.termuxEnabled && settings.adbEnabled,
                    autoApprove = activeAutoApprove,
                    planMode = activePlanMode,
                    onOpenExplorer = onOpenWorkspaceExplorer,
                    onOpenControls = { showWorkspaceControls = true },
                    onChangeWorkspace = { showWorkspacePicker = true },
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !ready -> Unit
                    messages.isEmpty() -> EmptyState(
                        hasKey = settings.configuredProviders.isNotEmpty(),
                        workspace = activeWorkspace,
                        onOpenSettings = onOpenSettings,
                        onOpenWorkspacePicker = { showWorkspacePicker = true },
                        onOpenExplorer = onOpenWorkspaceExplorer,
                        onSuggestion = vm::updateInput,
                        memoryOn = settings.memoryEnabled,
                        personas = personas,
                        selected = pendingPersona,
                        onPersona = { p -> if (pendingPersona == p) vm.clearPersona() else vm.pendingPersona.value = p },
                        onManagePersonas = onOpenPersonas,
                    )
                    else -> MessageList(
                        chatId = chat?.id,
                        messages = messages,
                        generation = generation,
                        isGenerating = isGenerating,
                        speaking = speaking,
                        preparingSpeech = speakerPreparing,
                        matches = matches.toSet(),
                        focusId = focusId,
                        vm = vm,
                        onEdit = { id, text -> editing = id to text },
                        onShare = ::share,
                        onPickModel = { pickerMode = PickerMode.SELECT },
                        onCompare = { pickerMode = PickerMode.COMPARE },
                        onDeleteMessage = { deletingMessage = it },
                        onPruneAfterMessage = { pruningAfterMessage = it },
                        onUndoFeedback = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        onOpenSettings = onOpenSettings,
                        onStartQwen4 = { vm.startQwen4Then(onFail = qwen4Fail, then = vm::regenerate) },
                    )
                }
            }
            // Etkileşimli anket sorusu, plan onayı veya araç izni her zaman giriş kutusunun hemen üstünde sabit kalır (asla kaçırılmaz).
            PinnedAgentActionDock(
                toolEvents = generation?.toolEvents.orEmpty(),
                pendingApproval = generation?.pendingApproval,
                pendingQuestion = generation?.pendingQuestion,
                pendingPlan = generation?.pendingPlan,
                onApproval = vm::respondApproval,
                onAnswerQuestion = vm::answerQuestion,
                onRespondPlan = vm::respondPlan,
            )
            if (activePlanMode && activeWorkspace != null && generation?.pendingPlan == null && generation?.pendingQuestion == null && generation?.pendingApproval == null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.FactCheck,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            "Plan Modu açık — ajan önce plan sunup onay ister",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { vm.setPlanMode(false) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Kapat", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            SlashAndMentionSuggestions(
                input = vm.input,
                workspaceFiles = if (activeWorkspace != null) vm.workspaceFiles else emptyList(),
                onApply = vm::updateInput,
            )
            if (vm.qwen4Waiting) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            "Qwen4 başlatılıyor… hazır olunca devam edilecek (20–60 sn).",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = vm::cancelQwen4Wait) { Text("Vazgeç") }
                    }
                }
            }
            InputBar(
                vm = vm,
                templates = templates.map { it.title to it.text },
                generating = isGenerating,
                activeModelName = activeRef.display,
                workspaceName = activeWorkspace?.name,
                visionSuggestion = visionSuggestion,
                onSwitchModel = { vm.selectModel(ModelRef(activeRef.provider, it)) },
                onGallery = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onCamera = ::launchCamera,
                onFile = { pickFiles.launch(arrayOf("*/*")) },
                onMic = ::launchDictation,
                onSend = sendMessage,
                planMode = activePlanMode,
                onSetPlanMode = vm::setPlanMode,
            )
        }
    }

    if (showWorkspaceControls && activeWorkspace != null) {
        val ws = activeWorkspace!!
        val ghLink = remember(ws.uri, vm.workspaceRefreshTick, showGitHubSync) { vm.github.getLink(ws.uri) }
        WorkspaceControlSheet(
            workspace = ws,
            githubBranch = ghLink?.branch,
            termuxEnabled = settings.termuxEnabled,
            adbEnabled = settings.termuxEnabled && settings.adbEnabled,
            autoApprove = activeAutoApprove,
            planMode = activePlanMode,
            onTogglePlanMode = vm::togglePlanMode,
            onToggleAutoApprove = vm::toggleAutoApprove,
            onOpenExplorer = { showWorkspaceControls = false; onOpenWorkspaceExplorer() },
            onOpenSkills = { showWorkspaceControls = false; onOpenSkills() },
            onOpenGitHub = { showWorkspaceControls = false; showGitHubSync = true },
            onOpenSettings = { showWorkspaceControls = false; onOpenSettings() },
            onOpenTerminal = { showWorkspaceControls = false; onOpenTerminal() },
            onBuildAndRun = if (settings.termuxEnabled && settings.adbEnabled && generation == null) {
                {
                    showWorkspaceControls = false
                    vm.input = "Projeyi android_run ile derle, telefona kur ve dene. Derleme hatası ya da çökme olursa nedenini bulup düzelt ve uygulama sorunsuz açılana kadar tekrar dene."
                    vm.send()
                }
            } else null,
            onChangeWorkspace = { showWorkspaceControls = false; showWorkspacePicker = true },
            onDismiss = { showWorkspaceControls = false },
        )
    }

    if (vm.turnReviewMessageId != null) {
        TurnReviewSheet(
            review = vm.turnReview,
            busy = vm.turnReviewBusy,
            error = vm.turnReviewError,
            onUndoAll = { vm.undoTurn { msg -> scope.launch { snackbar.showSnackbar(msg) } } },
            onPush = { m -> vm.pushTurn(m) { msg -> scope.launch { snackbar.showSnackbar(msg) } } },
            onDismiss = vm::closeTurnReview,
        )
    }

    if (showGitHubSync && activeWorkspace != null) {
        val ws = activeWorkspace!!
        GitHubSyncSheet(
            workspaceUri = ws.uri,
            workspaceName = ws.name,
            chatId = chat?.id ?: 0L,
            githubToken = settings.githubToken,
            githubUser = settings.githubUser,
            githubSync = vm.github,
            workspaces = vm.workspaces,
            checkpoints = vm.checkpoints,
            onSynced = { vm.workspaceRefreshTick++ },
            onOpenSettings = onOpenSettings,
            onDismiss = { showGitHubSync = false },
        )
    }

    if (showWorkspacePicker) {
        val internalProjects = remember(vm.workspaceRefreshTick, showWorkspacePicker) { vm.workspaces.listInternalWorkspaces() }
        val recentWorkspaces = remember(vm.workspaceRefreshTick, showWorkspacePicker) { vm.workspaces.recentWorkspaces() }
        val allFiles = remember(vm.workspaceRefreshTick, showWorkspacePicker) { vm.workspaces.hasAllFilesAccess() }
        WorkspacePickerSheet(
            currentUri = activeWorkspace?.uri.orEmpty(),
            internalProjects = internalProjects,
            recentWorkspaces = recentWorkspaces,
            hasAllFilesAccess = allFiles,
            error = vm.workspaceError,
            githubToken = settings.githubToken,
            githubUser = settings.githubUser,
            githubSync = vm.github,
            cloningGitHub = vm.cloningGitHub,
            onSelectWorkspace = vm::attachWorkspace,
            onCreateInternal = vm::createAndAttachWorkspace,
            onCloneGitHub = { owner, repo, branch ->
                vm.cloneFromGitHub(owner, repo, branch) { msg ->
                    showWorkspacePicker = false
                    scope.launch { snackbar.showSnackbar(msg) }
                }
            },
            onOpenGitHubSettings = onOpenSettings,
            onDeleteInternal = vm::deleteInternalWorkspace,
            onPickSafFolder = {
                try {
                    pickSafFolder.launch(null)
                } catch (e: ActivityNotFoundException) {
                    vm.workspaceError = "Cihazda klasör seçici bulunamadı."
                }
            },
            onOpenDirectPath = { path ->
                if (vm.attachDirectPath(path)) showWorkspacePicker = false
            },
            onRequestAllFilesAccess = {
                runCatching { context.startActivity(vm.workspaces.allFilesAccessIntent()) }
            },
            onDetach = vm::detachWorkspace,
            onDismiss = { showWorkspacePicker = false },
        )
    }

    pickerMode?.let { mode ->
        ModelPickerSheet(
            current = activeRef,
            state = modelsState,
            settings = settings,
            title = if (mode == PickerMode.COMPARE) "Hangi modelle yanıtlansın?" else "Model seç",
            session = vm.session,
            onSelect = { ref ->
                if (mode == PickerMode.COMPARE) vm.regenerateWith(ref) else vm.selectModel(ref)
                pickerMode = null
            },
            onToggleFavorite = vm::toggleFavorite,
            onRefresh = vm::refreshModels,
            onAddProvider = { pickerMode = null; onOpenSettings() },
            onDismiss = { pickerMode = null },
            qwen4Panel = {
                LaunchedEffect(Unit) { vm.pollQwen4() }
                Qwen4ControlPanel(
                    state = qwen4State,
                    onStart = vm::startQwen4,
                    onStop = vm::stopQwen4,
                    onRefresh = vm::refreshQwen4,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            },
        )
    }
    if (showQwen4Start) {
        AlertDialog(
            onDismissRequest = { showQwen4Start = false },
            icon = { Icon(Icons.Default.PowerSettingsNew, contentDescription = null) },
            title = { Text("Qwen4 kapalı") },
            text = {
                Text(
                    "Ev bilgisayarındaki model şu an kapalı. Başlatılıp hazır olunca mesajınız gönderilsin mi? " +
                        "Yükleme 20–60 sn sürer; işiniz bitince üstteki çipten durdurabilirsiniz.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    showQwen4Start = false
                    vm.startQwen4Then(onFail = qwen4Fail, then = runSendNow)
                }) { Text("Başlat ve gönder") }
            },
            dismissButton = { TextButton(onClick = { showQwen4Start = false }) { Text("Vazgeç") } },
        )
    }
    if (showRename) {
        TextInputDialog("Sohbeti yeniden adlandır", chat?.title.orEmpty(), "Başlık",
            onConfirm = { vm.rename(it); showRename = false }, onDismiss = { showRename = false })
    }
    if (showSystemPrompt) {
        TextInputDialog(
            title = "Bu sohbet için sistem istemi",
            initial = chat?.systemPrompt.orEmpty(),
            label = "Boş bırakırsanız genel sistem istemi kullanılır",
            singleLine = false,
            allowEmpty = true,
            onConfirm = { vm.setChatSystemPrompt(it); showSystemPrompt = false },
            onDismiss = { showSystemPrompt = false },
        )
    }
    if (showClearChat) {
        ConfirmDialog(
            title = "Sohbet temizlensin mi?",
            message = "Bu sohbetteki tüm mesajlar ve ekler silinecek; sohbet başlığı, model seçimi ve bağlı proje klasörü korunacak.",
            confirmText = "Temizle",
            onConfirm = {
                showClearChat = false
                vm.clearCurrentChat { count ->
                    scope.launch { snackbar.showSnackbar(if (count > 0) "$count mesaj temizlendi." else "Sohbet temizlendi.") }
                }
            },
            onDismiss = { showClearChat = false },
        )
    }
    if (showDelete) {
        ConfirmDialog("Sohbet silinsin mi?", "Bu sohbetteki tüm mesajlar ve ekler kalıcı olarak silinir.",
            onConfirm = { vm.deleteCurrent(); showDelete = false }, onDismiss = { showDelete = false })
    }
    deletingMessage?.let { id ->
        ConfirmDialog("Mesaj silinsin mi?", "Kullanıcı mesajını silerseniz hemen ardındaki yanıt da silinir.",
            onConfirm = { vm.deleteMessage(id); deletingMessage = null }, onDismiss = { deletingMessage = null })
    }
    pruningAfterMessage?.let { id ->
        val afterCount = remember(messages, id) { messages.count { it.id > id } }
        ConfirmDialog(
            title = "Buradan sonrasını temizle?",
            message = "Bu mesaj korunacak, ardından gelen $afterCount mesaj ve ekleri kalıcı olarak silinecek.",
            confirmText = "Temizle",
            onConfirm = {
                pruningAfterMessage = null
                vm.pruneAfterMessage(id) { count ->
                    if (count > 0) scope.launch { snackbar.showSnackbar("$count mesaj temizlendi.") }
                }
            },
            onDismiss = { pruningAfterMessage = null },
        )
    }
    editing?.let { (id, text) ->
        TextInputDialog(
            title = "Mesajı düzenle",
            initial = text,
            label = "Mesaj",
            confirmText = "Gönder",
            singleLine = false,
            allowEmpty = true,
            onConfirm = { vm.editAndResend(id, it); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun WorkspaceStrip(
    workspace: WorkspaceRef,
    githubBranch: String?,
    termuxEnabled: Boolean,
    adbEnabled: Boolean,
    autoApprove: Boolean,
    planMode: Boolean,
    onOpenExplorer: () -> Unit,
    onOpenControls: () -> Unit,
    onChangeWorkspace: () -> Unit,
) {
    // İnce tek satır: proje adı + etkin modlar; Dosyalar ve kontroller sağda küçük düğmeler.
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onChangeWorkspace)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                Text(
                    workspace.name,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val activeMeta = buildList {
                    if (planMode) add("Plan")
                    if (autoApprove) add("Otonom")
                    if (githubBranch != null) add(githubBranch.take(14))
                    if (adbEnabled) add("ADB") else if (termuxEnabled) add("Termux")
                }
                if (activeMeta.isNotEmpty()) {
                    Text(
                        activeMeta.joinToString(" · ", prefix = "· "),
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(
                onClick = onOpenExplorer,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.size(4.dp))
                Text("Dosyalar", style = MaterialTheme.typography.labelMedium)
            }
            IconButton(onClick = onOpenControls, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = "Proje ve ajan kontrolleri",
                    modifier = Modifier.size(17.dp),
                    tint = if (planMode || autoApprove) MaterialTheme.colorScheme.primary else muted,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceControlSheet(
    workspace: WorkspaceRef,
    githubBranch: String?,
    termuxEnabled: Boolean,
    adbEnabled: Boolean,
    autoApprove: Boolean,
    planMode: Boolean,
    onTogglePlanMode: () -> Unit,
    onToggleAutoApprove: () -> Unit,
    onOpenExplorer: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTerminal: () -> Unit = {},
    onBuildAndRun: (() -> Unit)? = null,
    onChangeWorkspace: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(workspace.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Proje ve ajan kontrolleri", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onChangeWorkspace) { Text("Değiştir") }
            }

            // Çalışma modları
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onTogglePlanMode).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Plan Modu", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("Kod yazmadan önce adım adım plan sunup onay ister", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = planMode, onCheckedChange = { onTogglePlanMode() })
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleAutoApprove).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            if (autoApprove) Icons.Default.Bolt else Icons.Default.Shield,
                            contentDescription = null,
                            tint = if (autoApprove) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Otonom Mod", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("Dosya düzenleme ve komutları onay sormadan uygular", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = autoApprove, onCheckedChange = { onToggleAutoApprove() })
                    }
                }
            }

            // Araçlar ve bağlantılar
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ControlSheetRow(Icons.Default.Code, "Proje Dosyaları", "Dosyaları incele, düzenle veya geri al", onClick = onOpenExplorer)
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ControlSheetRow(Icons.Default.School, "Beceriler (Skills)", "Projeye uygun SKILL.md rehberlerini yönet", onClick = onOpenSkills)
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ControlSheetRow(
                        Icons.Default.CloudSync,
                        "GitHub Senkronizasyonu",
                        githubBranch?.let { "Bağlı dal: $it" } ?: "Bağlı değil — bağlamak için dokunun",
                        activeBadge = githubBranch != null,
                        onClick = onOpenGitHub,
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    if (onBuildAndRun != null) {
                        ControlSheetRow(Icons.Default.PlayArrow, "Derle ve telefonda dene", "Ajan derler, kurar, açar; çökerse düzeltip tekrar dener", onClick = onBuildAndRun)
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    if (termuxEnabled) {
                        ControlSheetRow(Icons.Default.Terminal, "Terminal", "Komut çalıştır, ortam kur (Android, Node, Python), süreçleri yönet", onClick = onOpenTerminal)
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    ControlSheetRow(
                        if (adbEnabled) Icons.Default.Adb else Icons.Default.Terminal,
                        "Termux & Kablosuz ADB",
                        buildString {
                            append("Termux: ").append(if (termuxEnabled) "Açık" else "Kapalı")
                            append(" · ADB: ").append(if (adbEnabled) "Açık" else "Kapalı")
                        },
                        activeBadge = termuxEnabled || adbEnabled,
                        onClick = onOpenSettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun ControlSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    activeBadge: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (activeBadge) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    count: Int,
    index: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Aramayı kapat") } },
        title = {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Sohbette ara") },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        actions = {
            if (query.isNotBlank()) {
                Text(
                    if (count == 0) "0" else "${index + 1}/$count",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            IconButton(onClick = onPrev, enabled = count > 0) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Önceki sonuç") }
            IconButton(onClick = onNext, enabled = count > 0) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Sonraki sonuç") }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class, FlowPreview::class)
@Composable
private fun MessageList(
    chatId: Long?,
    messages: List<MessageEntity>,
    generation: Generation?,
    isGenerating: Boolean,
    speaking: Long?,
    preparingSpeech: Boolean,
    matches: Set<Long>,
    focusId: Long?,
    vm: ChatViewModel,
    onEdit: (Long, String) -> Unit,
    onShare: (String) -> Unit,
    onPickModel: () -> Unit,
    onCompare: () -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onPruneAfterMessage: (Long) -> Unit,
    onUndoFeedback: (String) -> Unit,
    onOpenSettings: () -> Unit = {},
    onStartQwen4: (() -> Unit)? = null,
) {
    val reversed = remember(messages) { messages.asReversed() }
    val listState = rememberLazyListState()
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 80 } }
    val scope = rememberCoroutineScope()
    // Son mesaj kullanıcınınsa (yanıt silinmiş ya da hiç gelmemişse) yanıt istemek için bir düğme gösterilir.
    val awaitingReply = !isGenerating && messages.lastOrNull()?.role == ROLE_USER
    var restoredChatId by remember { mutableStateOf<Long?>(null) }
    var previousSize by remember(chatId) { mutableIntStateOf(messages.size) }

    // Sohbet açıldığında kullanıcının o sohbette kaldığı kaydırma konumuna dön.
    LaunchedEffect(chatId, messages.isNotEmpty()) {
        if (chatId != null && messages.isNotEmpty() && restoredChatId != chatId) {
            val saved = vm.session.getChatScroll(chatId)
            val maxIndex = (reversed.size - 1 + if (awaitingReply) 1 else 0).coerceAtLeast(0)
            if (saved.firstVisibleItemIndex > 0 || saved.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(
                    saved.firstVisibleItemIndex.coerceAtMost(maxIndex),
                    saved.firstVisibleItemScrollOffset,
                )
            } else {
                listState.scrollToItem(0)
            }
            restoredChatId = chatId
            previousSize = messages.size
        }
    }

    // Kaydırma konumunu periyodik olarak sohbet bazında kaydet ("kaldığım yerden devam").
    LaunchedEffect(chatId, listState) {
        if (chatId == null) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .debounce(250)
            .collect { (idx, off) ->
                if (restoredChatId == chatId) {
                    vm.session.saveChatScroll(chatId, idx, off)
                }
            }
    }

    // Aynı sohbette yeni mesaj eklenince (gönderme / yanıt başlangıcı) en alta in.
    LaunchedEffect(chatId, messages.size) {
        if (messages.size > previousSize && focusId == null && restoredChatId == chatId) {
            listState.animateScrollToItem(0)
        }
        previousSize = messages.size
    }
    // Arama sonucuna git.
    LaunchedEffect(focusId) {
        val idx = reversed.indexOfFirst { it.id == focusId }
        if (idx >= 0) listState.animateScrollToItem(idx + if (awaitingReply) 1 else 0)
    }

    val activeWsForPreview by vm.activeWorkspace.collectAsStateWithLifecycle()
    val previewWorkspaceDir = remember(activeWsForPreview?.uri) {
        activeWsForPreview?.uri?.takeIf { it.isNotBlank() }?.let { uri ->
            runCatching { vm.workspaces.open(uri).nativeDir }.getOrNull()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (awaitingReply) {
                item(key = "reply") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        AssistChip(
                            onClick = vm::regenerate,
                            label = { Text("Yanıt al") },
                            leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        )
                    }
                }
            }
            items(reversed, key = { it.id }) { m ->
                val isLast = m.id == messages.last().id
                val tint = when {
                    m.id == focusId -> MaterialTheme.colorScheme.tertiaryContainer
                    m.id in matches -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f)
                    else -> Color.Transparent
                }
                Box(modifier = Modifier.fillMaxWidth().animateItem().background(tint, RoundedCornerShape(12.dp))) {
                    if (m.role == ROLE_USER) {
                        UserMessage(
                            m,
                            enabled = !isGenerating,
                            onEdit = { onEdit(m.id, m.content) },
                            onDelete = { onDeleteMessage(m.id) },
                            onPruneAfter = if (!isLast) { { onPruneAfterMessage(m.id) } } else null,
                        )
                    } else {
                        AssistantMessage(
                            message = m,
                            generation = generation,
                            isLast = isLast && !isGenerating,
                            speaking = speaking == m.id,
                            preparingSpeech = preparingSpeech,
                            canEdit = !isGenerating,
                            onRegenerate = vm::regenerate,
                            onRegenerateWith = onCompare,
                            onShare = onShare,
                            onPickModel = onPickModel,
                            onSpeak = { vm.toggleSpeak(m.id, it) },
                            onDelete = { onDeleteMessage(m.id) },
                            onVersion = { vm.switchVersion(m.id, it) },
                            onContinue = vm::continueMessage,
                            onApproval = vm::respondApproval,
                            onAnswerQuestion = vm::answerQuestion,
                            onRespondPlan = vm::respondPlan,
                            onUndoTool = { toolId -> vm.undoToolChange(m.id, toolId, onUndoFeedback) },
                            onStopCommand = vm::stopCommand,
                            onReviewTurn = { vm.openTurnReview(m.id) },
                            onPruneAfter = if (!isLast) { { onPruneAfterMessage(m.id) } } else null,
                            workspaceDir = previewWorkspaceDir,
                            onOpenSettings = onOpenSettings,
                            onCompact = { vm.compactCurrentChat(onUndoFeedback) },
                            onStartQwen4 = onStartQwen4,
                        )
                    }
                }
            }
        }
        if (!atBottom) {
            SmallFloatingActionButton(
                onClick = { scope.launch { listState.animateScrollToItem(0) } },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            ) { Icon(Icons.Default.ArrowDownward, contentDescription = "En alta git") }
        }
    }
}

private fun greeting(hour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) = when (hour) {
    in 5..11 -> "Günaydın"
    in 12..17 -> "İyi günler"
    in 18..22 -> "İyi akşamlar"
    else -> "İyi geceler"
}

@Composable
private fun EmptyState(
    hasKey: Boolean,
    workspace: WorkspaceRef?,
    memoryOn: Boolean,
    personas: List<PersonaDef>,
    selected: PersonaDef?,
    onOpenSettings: () -> Unit,
    onOpenWorkspacePicker: () -> Unit,
    onOpenExplorer: () -> Unit,
    onSuggestion: (String) -> Unit,
    onPersona: (PersonaDef) -> Unit,
    onManagePersonas: () -> Unit,
) {
    val activeSuggestions = if (workspace != null) AGENT_SUGGESTIONS else SUGGESTIONS
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        KutuLogo(60.dp)
        Spacer(Modifier.height(20.dp))
        Text(if (workspace != null) workspace.name else greeting(), style = MaterialTheme.typography.headlineLarge)
        Text(
            if (workspace != null) "Kodlama ajanı hazır — ne geliştirelim?" else "Bugün ne yapalım?",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        if (!hasKey) {
            Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Başlamak için bir sağlayıcı ekleyin", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "NVIDIA Build, OpenRouter, Groq, Gemini, OpenAI ve diğerlerinden birinin API anahtarını Ayarlar'a yapıştırın. " +
                            "Birçoğunun ücretsiz katmanı var.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onOpenSettings) { Text("Sağlayıcı ekle") }
                }
            }
        } else {
            // Kodlama Ajanı çalışma alanı kartı
            Surface(
                color = if (workspace != null) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(onClick = if (workspace != null) onOpenExplorer else onOpenWorkspacePicker),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        if (workspace != null) Icons.Default.FolderOpen else Icons.Default.Terminal,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (workspace != null) "Bağlı proje: ${workspace.name}" else "Kodlama Ajanı Modu",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            if (workspace != null) "Dosya okuma, düzenleme, diff onayı, geri alma ve shell etkin."
                            else "Telefondan bir proje klasörü bağlayın; ajan dosyalarınızı doğrudan düzenlesin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = if (workspace != null) onOpenExplorer else onOpenWorkspacePicker) {
                        Text(if (workspace != null) "Dosyalar" else "Proje aç")
                    }
                }
            }

            // Öneri kartları (2 sütun)
            activeSuggestions.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    row.forEach { s ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.large,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.weight(1f).clip(MaterialTheme.shapes.large).clickable { onSuggestion(s.prompt) },
                        ) {
                            Column(modifier = Modifier.padding(14.dp).heightIn(min = 76.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(s.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                Text(s.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    s.prompt.trim().trimEnd(':'),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Kişilik", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                personas.forEach { p ->
                    FilterChip(selected = p == selected, onClick = { onPersona(p) }, label = { Text(p.label) })
                }
                FilterChip(selected = false, onClick = onManagePersonas, label = { Text("＋ Yeni") })
            }
            if (!memoryOn) {
                Text(
                    "Hafıza kapalı. Ayarlar'dan açabilirsiniz.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun InputBar(
    vm: ChatViewModel,
    templates: List<Pair<String, String>>,
    generating: Boolean,
    activeModelName: String,
    workspaceName: String?,
    visionSuggestion: ModelMeta?,
    onSwitchModel: (String) -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
    onMic: () -> Unit,
    onSend: () -> Unit,
    planMode: Boolean = false,
    onSetPlanMode: ((Boolean) -> Unit)? = null,
) {
    var attachMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var templateMenu by remember { mutableStateOf(false) }
    val canSend = vm.input.isNotBlank() || vm.pending.isNotEmpty()

    Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        vm.attachError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 8.dp))
        }
        if (visionSuggestion != null) {
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
                Row(modifier = Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "👁 $activeModelName görselleri anlamayabilir.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onSwitchModel(visionSuggestion.id) }) { Text(visionSuggestion.display + " ile dene") }
                }
            }
        }
        // Yüzen giriş kutusu
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                if (workspaceName != null && onSetPlanMode != null) {
                    // Ajan / Plan kipi seçici (Plan: önce salt-okunur inceleme ve onaylı plan).
                    Box(Modifier.padding(start = 12.dp, top = 8.dp)) {
                        Surface(
                            shape = CircleShape,
                            color = if (planMode) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.clip(CircleShape).clickable { modeMenu = true },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    if (planMode) Icons.AutoMirrored.Filled.FactCheck else Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = if (planMode) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.primary,
                                )
                                Text(if (planMode) "Plan" else "Ajan", style = MaterialTheme.typography.labelMedium)
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Kip seç", modifier = Modifier.size(14.dp))
                            }
                        }
                        DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                            DropdownMenuItem(
                                text = { Column { Text("Ajan"); Text("Dosyaları düzenler, komut çalıştırır", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                                leadingIcon = { Icon(Icons.Default.AutoAwesome, null) },
                                onClick = { modeMenu = false; onSetPlanMode(false) },
                            )
                            DropdownMenuItem(
                                text = { Column { Text("Plan"); Text("Önce inceler, plan sunar; onaydan sonra uygular", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.FactCheck, null) },
                                onClick = { modeMenu = false; onSetPlanMode(true) },
                            )
                        }
                    }
                }
                if (vm.pending.isNotEmpty() || vm.attaching) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AttachmentStrip(vm.pending.toList(), onRemove = vm::removePending)
                        if (vm.attaching) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
                Row(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
                    Box {
                        IconButton(onClick = { attachMenu = true }) { Icon(Icons.Default.Add, contentDescription = "Ek ve şablonlar") }
                        DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                            DropdownMenuItem(text = { Text("Galeriden resim") }, leadingIcon = { Icon(Icons.Default.Image, null) },
                                onClick = { attachMenu = false; onGallery() })
                            DropdownMenuItem(text = { Text("Fotoğraf çek") }, leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                                onClick = { attachMenu = false; onCamera() })
                            DropdownMenuItem(text = { Text("Belge (PDF, Excel, Word…)") }, leadingIcon = { Icon(Icons.Default.Description, null) },
                                onClick = { attachMenu = false; onFile() })
                            if (templates.isNotEmpty()) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Hazır şablonlar") },
                                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary) },
                                    onClick = { attachMenu = false; templateMenu = true },
                                )
                            }
                        }
                        DropdownMenu(expanded = templateMenu, onDismissRequest = { templateMenu = false }) {
                            templates.forEach { (title, text) ->
                                DropdownMenuItem(text = { Text(title) }, onClick = { templateMenu = false; vm.insertTemplate(text) })
                            }
                        }
                    }
                    TextField(
                        value = vm.input,
                        onValueChange = vm::updateInput,
                        placeholder = { Text(if (workspaceName != null) "Görev yaz… (/komut, @dosya)" else "Mesaj yaz…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        maxLines = 8,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Box(modifier = Modifier.padding(end = 4.dp, bottom = 4.dp)) {
                        when {
                            generating -> RoundAction(Icons.Default.Stop, "Durdur", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, onClick = vm::stop)
                            canSend -> Box(
                                modifier = Modifier.size(44.dp).clip(CircleShape).background(KutuBrand.gradient)
                                    .clickable(enabled = !vm.attaching, onClick = onSend),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Default.ArrowUpward, contentDescription = "Gönder", tint = Color.White) }
                            else -> RoundAction(Icons.Default.Mic, "Sesle yaz", MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface, onClick = onMic)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundAction(icon: ImageVector, description: String, container: Color, content: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(44.dp).clip(CircleShape).background(container).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = content) }
}

private data class SlashCmd(val cmd: String, val desc: String, val insertTrailingSpace: Boolean = true)

private val SLASH_COMMANDS = listOf(
    SlashCmd("/plan", "Plan Modu: önce tasarla, onayla, sonra uygula", true),
    SlashCmd("/review", "Alt ajanla kod & güvenlik incelemesi yap", true),
    SlashCmd("/skill", "Projeye uygun SKILL.md becerilerini bul ve ekle", true),
    SlashCmd("/test", "Projeyi doğrula (derleme / test çalıştır)", true),
    SlashCmd("/compact", "Eski mesajları şimdi özetleyip bağlamı sıkıştır", false),
    SlashCmd("/clear", "Mevcut sohbetteki mesajları temizle", false),
)

@Composable
private fun SlashAndMentionSuggestions(
    input: String,
    workspaceFiles: List<String>,
    onApply: (String) -> Unit,
) {
    val trimmed = input.trimStart()
    // 1. `/komut` önerileri
    if (trimmed.startsWith("/") && !trimmed.contains(' ') && !trimmed.contains('\n')) {
        val matches = remember(trimmed) {
            SLASH_COMMANDS.filter { it.cmd.startsWith(trimmed, ignoreCase = true) }
        }
        if (matches.isEmpty()) return
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                matches.forEach { sc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onApply(sc.cmd + if (sc.insertTrailingSpace) " " else "") }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            sc.cmd,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            sc.desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        return
    }

    // 2. `@dosya` önerileri (bağlı çalışma alanı varken)
    if (workspaceFiles.isEmpty()) return
    val lastAt = input.lastIndexOf('@')
    if (lastAt < 0) return
    if (lastAt > 0 && !input[lastAt - 1].isWhitespace()) return
    val token = input.substring(lastAt + 1)
    if (token.contains(' ') || token.contains('\n')) return

    val fileMatches = remember(token, workspaceFiles) {
        if (token.isBlank()) workspaceFiles.take(6)
        else workspaceFiles.filter { it.contains(token, ignoreCase = true) }
            .sortedBy { !it.substringAfterLast('/').startsWith(token, ignoreCase = true) }
            .take(6)
    }
    if (fileMatches.isEmpty()) return

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            fileMatches.forEach { path ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val prefix = input.substring(0, lastAt)
                            onApply("$prefix@$path ")
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        path,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
