package com.kutu.chat.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.kutu.chat.domain.Providers
import com.kutu.chat.domain.agent.AdbBridge
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.McpServerConfig
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.ProviderDot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kutu.chat.data.DEFAULT_BASE_URL
import com.kutu.chat.data.DEFAULT_SYSTEM_PROMPT
import com.kutu.chat.data.ThemeMode
import com.kutu.chat.data.VoiceProcessor
import com.kutu.chat.domain.Capabilities
import com.kutu.chat.domain.MAGPIE_SPEAKERS
import com.kutu.chat.domain.TtsEngine
import com.kutu.chat.domain.TtsModel
import com.kutu.chat.ui.SettingsViewModel
import com.kutu.chat.ui.components.ModelPickerSheet
import kotlin.math.roundToInt

private enum class PickerTarget { DEFAULT, BACKGROUND }
private enum class SettingsCleanConfirm { UNPINNED, ALL }

private fun formatStorageSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    onOpenMemory: () -> Unit,
    onChatsDeleted: (List<Long>) -> Unit = {},
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelsState by vm.modelsState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) { vm.refreshStorageStats() }

    var picker by remember { mutableStateOf<PickerTarget?>(null) }
    var systemPrompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var editingProvider by remember { mutableStateOf<String?>(null) }
    var cleanConfirm by remember { mutableStateOf<SettingsCleanConfirm?>(null) }
    var selectedTab by remember { mutableStateOf(vm.session.settingsTab) }
    val scrollState = rememberScrollState()
    LaunchedEffect(selectedTab) { scrollState.scrollTo(0) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importBackup(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ayarlar") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri") } },
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
        ) {
            val tabLabels = listOf("Genel", "Ajan", "Ses", "Veri")
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                tabLabels.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            vm.session.settingsTab = idx
                        },
                        shape = SegmentedButtonDefaults.itemShape(idx, tabLabels.size),
                    ) { Text(label, maxLines = 1) }
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            if (selectedTab == 0) {
            SettingsCard("Sağlayıcılar", Icons.Default.Hub) {
                Text(
                    "Kutu, sohbet API'si OpenAI biçimiyle uyumlu sağlayıcılarla çalışır. Kullanmak istediklerinize API anahtarı ekleyin; " +
                        "model seçicide sağlayıcılar arasında geçiş yapabilirsiniz. Anahtarlar cihazda şifreli saklanır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Providers.presets.forEach { def ->
                    val connected = def.id in settings.configuredProviders
                    val count = modelsState.modelsOf(def.id).size
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { editingProvider = def.id }.padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ProviderDot(def.id, 12.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(def.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                when {
                                    def.id in modelsState.loadingProviders -> "Bağlanıyor…"
                                    modelsState.errors[def.id] != null && connected -> "Hata: bağlantıyı sınayın"
                                    connected && count > 0 -> "Bağlı · $count model"
                                    connected -> "Anahtar girildi"
                                    else -> def.note
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (connected && modelsState.errors[def.id] == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                        Text(if (connected) "Düzenle" else "Ekle", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            SettingsCard("Modeller", Icons.Default.SmartToy) {
                ModelField("Varsayılan sohbet modeli", Providers.name(settings.defaultProvider) + " · " + settings.defaultModel) { picker = PickerTarget.DEFAULT }
                ModelField("Arka plan modeli (başlık, özet, hafıza)", Providers.name(settings.memoryProvider) + " · " + settings.memoryModel) { picker = PickerTarget.BACKGROUND }
                Text(
                    "Çalışmayan modeller (kaldırılmış ya da hata veren) model seçicide gösterilmez.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (settings.unavailableModels.isNotEmpty()) {
                    OutlinedButton(onClick = { vm.update { it.copy(unavailableModels = emptySet()) } }) {
                        Text("Hata nedeniyle gizlenen ${settings.unavailableModels.size} modeli yeniden göster")
                    }
                }
                Text(
                    "Arka plan işleri için küçük ve hızlı bir model seçmek hem hızlı hem ucuzdur. Bu model kullanılamazsa sohbetin kendi modeli kullanılır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            }
            if (selectedTab == 1) {
            SettingsCard("Kodlama Ajanı", Icons.Default.SmartToy) {
                ToggleRow(
                    "Yeni projelerde otonom mod (onay sormadan uygula)",
                    settings.agentAutoApproveDefault,
                ) { v -> vm.update { it.copy(agentAutoApproveDefault = v) } }
                val stepPresets = listOf(20 to "20", 50 to "50", 100 to "100", 200 to "200", 0 to "Sınırsız")
                Text(
                    "Maksimum ajan adımı: " + if (settings.agentMaxSteps <= 0) "Sınırsız (koruma: 500)" else "${settings.agentMaxSteps} adım",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stepPresets.forEach { (value, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = settings.agentMaxSteps == value,
                            onClick = { vm.update { it.copy(agentMaxSteps = value) } },
                            label = { Text(label) },
                        )
                    }
                }
                if (settings.agentMaxSteps > 0) {
                    LabeledSlider(
                        "Özel adım sınırı",
                        "${settings.agentMaxSteps} adım",
                        settings.agentMaxSteps.coerceIn(10, 300).toFloat(),
                        10f..300f,
                        28,
                    ) { v -> vm.update { it.copy(agentMaxSteps = ((v / 10f).roundToInt() * 10).coerceIn(10, 300)) } }
                }
                ToggleRow("Otomatik Repo Haritası (proje dosya & sembol indeksi)", settings.repoMapEnabled) { v ->
                    vm.update { it.copy(repoMapEnabled = v) }
                }
                ToggleRow("Otomatik Doğrulama & Düzeltme (Auto-Verify)", settings.autoVerifyEnabled) { v ->
                    vm.update { it.copy(autoVerifyEnabled = v) }
                }
                if (settings.autoVerifyEnabled) {
                    var verifyCmdInput by remember(settings.autoVerifyCommand) { mutableStateOf(settings.autoVerifyCommand) }
                    OutlinedTextField(
                        value = verifyCmdInput,
                        onValueChange = {
                            verifyCmdInput = it
                            vm.update { s -> s.copy(autoVerifyCommand = it.trim()) }
                        },
                        label = { Text("Doğrulama komutu (opsiyonel)") },
                        placeholder = { Text("Boşsa otomatik algılanır: Gradle / npm / pytest / cargo / go") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Ajan kod dosyalarını düzenledikten sonra derleme/test komutu otomatik çalışır; hata çıkarsa ajan kendini düzeltir (en fazla 2 tur).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val allFilesGranted = remember(settings) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)
                    } else true
                }
                Text(
                    if (allFilesGranted) "Tüm Dosyalara Erişim açık: harici klasörlerde doğrudan dosya yolu ve shell desteklenir."
                    else "Tüm Dosyalara Erişim kapalı: uygulama içi projeler ve SAF klasörleri izinsiz çalışır; harici klasörlerde shell için bu izni açabilirsiniz.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && !allFilesGranted) {
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        }
                    }) { Text("Tüm Dosyalara Erişim iznini aç") }
                }
            }
            SettingsCard("MCP Sunucuları (Harici Araçlar)", Icons.Default.Extension) {
                val servers = remember(settings.mcpServersJson) { McpClient.parseConfigs(settings.mcpServersJson) }
                var showAddMcp by remember { mutableStateOf(false) }

                Text(
                    "Model Context Protocol (HTTP/SSE) sunucularını ekleyerek kodlama ajanına güncel dokümanlar (Context7), veritabanı veya özel API araçları kazandırabilirsiniz.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (servers.isEmpty()) {
                    Text(
                        "Henüz MCP sunucusu eklenmedi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    servers.forEach { srv ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(srv.name, style = MaterialTheme.typography.labelLarge)
                                        Text(srv.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                                    Switch(
                                        checked = srv.enabled,
                                        onCheckedChange = { on ->
                                            vm.saveMcpServers(servers.map { if (it.id == srv.id) it.copy(enabled = on) else it })
                                        },
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton(
                                        enabled = vm.mcpTestingId == null,
                                        onClick = { vm.testMcpServer(srv) },
                                    ) { Text(if (vm.mcpTestingId == srv.id) "Sınanıyor…" else "Araçları sına") }
                                    IconButton(onClick = { vm.saveMcpServers(servers.filterNot { it.id == srv.id }) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Sil", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { showAddMcp = true }) { Text("MCP sunucusu ekle") }
                    val hasContext7 = servers.any { it.url.contains("context7", ignoreCase = true) }
                    if (!hasContext7) {
                        TextButton(onClick = {
                            vm.saveMcpServers(servers + McpClient.PRESETS.first())
                        }) { Text("+ Context7 Doküman MCP") }
                    }
                }
                vm.mcpStatus?.let { st ->
                    Text(
                        st,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (st.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (showAddMcp) {
                    var nameInput by remember { mutableStateOf("") }
                    var urlInput by remember { mutableStateOf("") }
                    var keyInput by remember { mutableStateOf("") }
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { showAddMcp = false },
                        title = { Text("MCP Sunucusu Ekle") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = nameInput,
                                    onValueChange = { nameInput = it },
                                    label = { Text("Sunucu adı") },
                                    placeholder = { Text("örn. Context7 veya Figma") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = urlInput,
                                    onValueChange = { urlInput = it },
                                    label = { Text("MCP HTTP/SSE adresi") },
                                    placeholder = { Text("https://mcp.context7.com/mcp") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = keyInput,
                                    onValueChange = { keyInput = it },
                                    label = { Text("API Anahtarı / Bearer Token (opsiyonel)") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = nameInput.isNotBlank() && (urlInput.trim().startsWith("http://") || urlInput.trim().startsWith("https://")),
                                onClick = {
                                    val cfg = McpServerConfig(
                                        id = java.util.UUID.randomUUID().toString().take(8),
                                        name = nameInput.trim(),
                                        url = urlInput.trim(),
                                        apiKey = keyInput.trim(),
                                        enabled = true,
                                    )
                                    vm.saveMcpServers(servers + cfg)
                                    showAddMcp = false
                                },
                            ) { Text("Ekle") }
                        },
                        dismissButton = { TextButton(onClick = { showAddMcp = false }) { Text("İptal") } },
                    )
                }
            }
            SettingsCard("GitHub Bağlantısı", Icons.Default.Hub) {
                var tokenInput by remember(settings.githubToken) { mutableStateOf(settings.githubToken) }
                var showGhToken by remember { mutableStateOf(false) }
                Text(
                    "GitHub hesabınıza bağlanıp hem herkese açık hem de özel (private) depolarınızı klonlamak, çekmek ve push yapmak için " +
                        "aşağıdan 'repo' izinli token oluşturup yapıştırın. Token Android Keystore'da şifreli saklanır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = {
                        tokenInput = it
                        vm.update { s -> s.copy(githubToken = it.trim()) }
                    },
                    label = { Text("GitHub Personal Access Token") },
                    placeholder = { Text("ghp_… veya github_pat_…") },
                    singleLine = true,
                    visualTransformation = if (showGhToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showGhToken = !showGhToken }) {
                            Icon(if (showGhToken) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = !vm.githubTesting && tokenInput.isNotBlank(),
                        onClick = { vm.testGitHubConnection(tokenInput.trim()) },
                    ) { Text(if (vm.githubTesting) "Sınanıyor…" else "Bağlantıyı sına") }
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/settings/tokens/new?scopes=repo,workflow&description=Kutu+Android"),
                                ),
                            )
                        }
                    }) { Text("Token oluştur (repo + CI)") }
                    if (settings.githubToken.isNotBlank()) {
                        TextButton(onClick = { tokenInput = ""; vm.disconnectGitHub() }) { Text("Çıkış") }
                    }
                }
                val ghStatus = vm.githubStatus
                when {
                    !ghStatus.isNullOrBlank() -> Text(
                        ghStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ghStatus.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    settings.githubUser.isNotBlank() && settings.githubToken.isNotBlank() -> Text(
                        "Bağlı hesap: @${settings.githubUser} (özel + açık depolar)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            SettingsCard("Termux & Yerel Derleme (SDK)", Icons.Default.Terminal) {
                val clipboard = LocalClipboardManager.current
                var termuxUrlInput by remember(settings.termuxUrl) { mutableStateOf(settings.termuxUrl) }
                var showTermuxToken by remember { mutableStateOf(false) }
                var copiedStep by remember { mutableStateOf<String?>(null) }
                var runCmdGranted by remember { mutableStateOf(TermuxBridge.hasRunCommandPermission(context)) }
                val termuxInstalled = remember { TermuxBridge.isTermuxInstalled(context) }
                val termuxPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    runCmdGranted = granted || TermuxBridge.hasRunCommandPermission(context)
                }

                Text(
                    "Telefonda doğrudan Gradle/APK derlemek, Python/Node/Git veya Android SDK çalıştırmak için Termux köprüsünü etkinleştirin. " +
                        "Otomatik başlatma izni verildiğinde ajan ihtiyaç duyarsa Termux köprüsünü kendisi uyandırır ve eksik paketleri (pkg/pip/npm/sdkmanager) kurabilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToggleRow("Termux yerel derleme köprüsünü etkinleştir", settings.termuxEnabled) { v ->
                    vm.update { it.copy(termuxEnabled = v) }
                }
                if (termuxInstalled) {
                    Text(
                        if (runCmdGranted) "Otomatik uyandırma izni: açık (ajan gerektiğinde köprüyü kendisi başlatır)."
                        else "Otomatik uyandırma izni: kapalı (köprü kapalıyken ajanın kendisinin başlatabilmesi için aşağıdan izin verin).",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (runCmdGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!runCmdGranted) {
                        OutlinedButton(onClick = { termuxPermLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND) }) {
                            Text("Otomatik başlatma izni ver")
                        }
                    }
                }
                OutlinedTextField(
                    value = termuxUrlInput,
                    onValueChange = {
                        termuxUrlInput = it
                        vm.update { s -> s.copy(termuxUrl = it.trim()) }
                    },
                    label = { Text("Köprü adresi") },
                    placeholder = { Text(TermuxBridge.DEFAULT_URL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = settings.termuxToken,
                    onValueChange = { v -> vm.update { it.copy(termuxToken = v.trim()) } },
                    label = { Text("Güvenlik anahtarı (X-Kutu-Token)") },
                    singleLine = true,
                    visualTransformation = if (showTermuxToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = { showTermuxToken = !showTermuxToken }) {
                                Icon(if (showTermuxToken) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Göster/gizle")
                            }
                            IconButton(onClick = { vm.regenerateTermuxToken() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Yeni anahtar oluştur")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = !vm.termuxTesting && termuxUrlInput.isNotBlank(),
                        onClick = { vm.testTermuxBridge(termuxUrlInput.trim(), settings.termuxToken) },
                    ) { Text(if (vm.termuxTesting) "Sınanıyor…" else "Bağlantıyı sına") }
                    TextButton(onClick = {
                        val launch = context.packageManager.getLaunchIntentForPackage("com.termux")
                        if (launch != null) {
                            runCatching { context.startActivity(launch) }
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")),
                                )
                            }
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                        Text("Termux'u aç")
                    }
                }
                vm.termuxStatus?.let { status ->
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (status.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalDivider()
                Text("Termux tek dokunuşla kurulum komutları", style = MaterialTheme.typography.labelLarge)
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(TermuxBridge.bridgeSetupCommand(settings.termuxToken)))
                        copiedStep = "1. Köprü + otomatik uyandırma kurulum komutu kopyalandı. Termux'a yapıştırıp Enter'a basın."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text("1. Köprüyü & otomatik uyandırmayı kur", modifier = Modifier.weight(1f))
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(TermuxBridge.toolchainInstallCommand))
                        copiedStep = "2. JDK 17 + Gradle + Python + Node + Git kurulum komutu kopyalandı."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text("2. JDK 17 + Gradle + Python + Node kur", modifier = Modifier.weight(1f))
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(TermuxBridge.androidSdkInstallCommand))
                        copiedStep = "3. ARM64 Android SDK (Platform 35 + aapt2) kurulum komutu kopyalandı."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text("3. Android SDK (Platform 35 + ARM64 aapt2) kur", modifier = Modifier.weight(1f))
                }
                copiedStep?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            SettingsCard("Kablosuz ADB (Cihazda Kur & Test Et)", Icons.Default.Adb) {
                var adbTargetInput by remember(settings.adbTarget) { mutableStateOf(settings.adbTarget) }
                var pairingHostPort by remember { mutableStateOf("") }
                var pairingCode by remember { mutableStateOf("") }
                var showPairingSection by remember { mutableStateOf(false) }

                Text(
                    "Termux android-tools ve otomatik mDNS port bulma ile bilgisayar olmadan telefona doğrudan APK kurun, " +
                        "canlı Logcat/crash okuyun, ekran görüntüsü alın ve UI testi yaptırın.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToggleRow(
                    "Kablosuz ADB araçlarını etkinleştir",
                    settings.adbEnabled,
                    enabled = settings.termuxEnabled,
                ) { v ->
                    vm.update { it.copy(adbEnabled = v) }
                }
                if (!settings.termuxEnabled) {
                    Text(
                        "Önce yukarıdan Termux yerel derleme köprüsünü etkinleştirin.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = adbTargetInput,
                    onValueChange = {
                        adbTargetInput = it
                        vm.update { s -> s.copy(adbTarget = it.trim()) }
                    },
                    label = { Text("ADB adresi (opsiyonel — boşsa mDNS otomatik bulur)") },
                    placeholder = { Text("127.0.0.1:41235 veya sadece port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { vm.autoConnectAdb() },
                        enabled = !vm.adbBusy && settings.termuxEnabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (vm.adbBusy) "Bağlanıyor…" else "Otomatik bul & bağlan")
                    }
                    OutlinedButton(
                        onClick = { vm.connectAdb(adbTargetInput) },
                        enabled = !vm.adbBusy && settings.termuxEnabled && adbTargetInput.isNotBlank(),
                    ) {
                        Text("Bağlan")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            runCatching { context.startActivity(AdbBridge.developerOptionsIntent()) }
                                .onFailure { vm.adbStatus = "Geliştirici Seçenekleri açılamadı; Ayarlar'dan manuel açın." }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                        Text("Geliştirici Seçenekleri")
                    }
                    OutlinedButton(
                        onClick = { showPairingSection = !showPairingSection },
                    ) {
                        Text(if (showPairingSection) "Eşleştirmeyi gizle" else "İlk eşleştirme")
                    }
                }
                if (showPairingSection) {
                    HorizontalDivider()
                    Text(
                        "Android 11+ ilk eşleştirme (tek seferlik): Geliştirici Seçenekleri → Kablosuz Hata Ayıklama → " +
                            "'Eşleştirme kodu ile cihaz eşle' ekranını bölünmüş ekranda açın; portu otomatik tarayıp 6 haneli kodu girin.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = pairingHostPort,
                            onValueChange = { pairingHostPort = it },
                            label = { Text("Eşleştirme portu") },
                            placeholder = { Text("127.0.0.1:37421") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { vm.scanAdbPairingPorts { found -> pairingHostPort = found } },
                            enabled = !vm.adbBusy,
                            modifier = Modifier.padding(top = 6.dp),
                        ) {
                            Text("Tara")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = pairingCode,
                            onValueChange = { pairingCode = it.filter { ch -> ch.isDigit() }.take(8) },
                            label = { Text("6 haneli kod") },
                            placeholder = { Text("123456") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { vm.pairAdb(pairingHostPort, pairingCode) },
                            enabled = !vm.adbBusy && settings.termuxEnabled && pairingHostPort.isNotBlank() && pairingCode.length >= 4,
                            modifier = Modifier.padding(top = 6.dp),
                        ) {
                            Text("Eşleştir")
                        }
                    }
                }
                vm.adbStatus?.let { status ->
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (status.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
            }
            if (selectedTab == 2) {
            SettingsCard("Hafıza", Icons.Default.Psychology) {
                ToggleRow("Hafızayı sohbetlerde kullan", settings.memoryEnabled) { v -> vm.update { it.copy(memoryEnabled = v) } }
                ToggleRow("Sohbetlerden otomatik öğren", settings.autoMemory, enabled = settings.memoryEnabled) { v -> vm.update { it.copy(autoMemory = v) } }
                OutlinedButton(onClick = onOpenMemory) { Text("Kayıtlı hafızayı yönet") }
            }
            SettingsCard("Üretim", Icons.Default.Tune) {
                LabeledSlider("Yaratıcılık (temperature)", "%.1f".format(settings.temperature), settings.temperature, 0f..1.5f, 14) { v ->
                    vm.update { it.copy(temperature = (v * 10).roundToInt() / 10f) }
                }

                val maxTokenPresets = listOf(4096 to "4K", 8192 to "8K", 16384 to "16K", 32768 to "32K", 65536 to "64K")
                Text(
                    "Maksimum yanıt uzunluğu: ${settings.maxTokens} token",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    maxTokenPresets.forEach { (value, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = settings.maxTokens == value,
                            onClick = { vm.update { it.copy(maxTokens = value) } },
                            label = { Text(label) },
                        )
                    }
                }
                LabeledSlider(
                    "Özel yanıt uzunluğu",
                    "${settings.maxTokens} token",
                    settings.maxTokens.coerceIn(1024, 65536).toFloat(),
                    1024f..65536f,
                    62,
                ) { v ->
                    vm.update { it.copy(maxTokens = ((v / 1024f).roundToInt() * 1024).coerceIn(1024, 65536)) }
                }

                val ctxPresets = listOf(
                    16_000 to "16K",
                    32_000 to "32K",
                    64_000 to "64K",
                    128_000 to "128K",
                    256_000 to "256K",
                    512_000 to "512K",
                    1_000_000 to "1M",
                )
                val ctxLabel = if (settings.contextTokens >= 1_000_000) "1M token"
                else if (settings.contextTokens >= 1000) "${settings.contextTokens / 1000}K token"
                else "${settings.contextTokens} token"
                Text("Bağlam bütçesi: $ctxLabel", style = MaterialTheme.typography.bodyMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ctxPresets.forEach { (value, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = settings.contextTokens == value,
                            onClick = { vm.update { it.copy(contextTokens = value) } },
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    "Sohbet bu bütçeyi aşınca eski mesajlar otomatik özetlenir; yüksek bağlamlı modellerde 256K–1M seçebilirsiniz.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val timeoutPresets = listOf(
                    120 to "2 dk",
                    300 to "5 dk",
                    600 to "10 dk",
                    1200 to "20 dk",
                    0 to "Sınırsız",
                )
                val timeoutLabel = if (settings.responseTimeoutSec <= 0) "Sınırsız"
                else "${settings.responseTimeoutSec / 60} dk (${settings.responseTimeoutSec} sn)"
                Text("Yanıt zaman aşımı: $timeoutLabel", style = MaterialTheme.typography.bodyMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    timeoutPresets.forEach { (value, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = settings.responseTimeoutSec == value,
                            onClick = { vm.update { it.copy(responseTimeoutSec = value) } },
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    "Uzun düşünme sürecine sahip modeller (DeepSeek R1, QwQ, Nemotron vb.) için 10 dk, 20 dk veya Sınırsız önerilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            }
            if (selectedTab == 0) {
            SettingsCard("Sistem istemi", Icons.AutoMirrored.Filled.Notes) {
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it; vm.update { s -> s.copy(systemPrompt = it) } },
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { vm.update { it.copy(systemPrompt = DEFAULT_SYSTEM_PROMPT) } }) { Text("Varsayılana döndür") }
            }
            }
            if (selectedTab == 2) {
            SettingsCard("Seslendirme", Icons.Default.RecordVoiceOver) {
                Text(
                    "Yanıtların altındaki hoparlör düğmesi yanıtı sesli okur. NVIDIA'nın yapay zekâ sesleri (Chatterbox, Magpie) " +
                        "cihaz sesinden çok daha doğaldır. Hata olursa otomatik olarak cihaz sesine geçilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val engines = listOf(TtsEngine.NVIDIA to "NVIDIA yapay zekâ", TtsEngine.DEVICE to "Cihaz sesi")
                    engines.forEachIndexed { index, (engine, label) ->
                        SegmentedButton(
                            selected = settings.ttsEngine == engine,
                            onClick = { vm.update { it.copy(ttsEngine = engine) } },
                            shape = SegmentedButtonDefaults.itemShape(index, engines.size),
                        ) { Text(label) }
                    }
                }
                if (settings.ttsEngine == TtsEngine.NVIDIA) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val models = TtsModel.entries
                        models.forEachIndexed { index, model ->
                            SegmentedButton(
                                selected = settings.ttsModel == model,
                                onClick = { vm.update { it.copy(ttsModel = model) } },
                                shape = SegmentedButtonDefaults.itemShape(index, models.size),
                            ) { Text(model.label) }
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Hangi dilde kaç ses var?", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "• Türkçe (Chatterbox): tek erkek ses; konuşmacı seçilemez, ses klonlama da kapalı.\n" +
                                    "• İngilizce, İspanyolca, Fransızca, Almanca, İtalyanca, Portekizce, Çince, Japonca, Korece, Arapça, Hintçe, Vietnamca (Magpie): " +
                                    "10 konuşmacı arasından seçilir.\n" +
                                    "• Türkçede farklı ses (örn. kadın sesi) istiyorsanız aşağıdaki “Türkçeyi cihaz sesiyle oku” seçeneğini açın.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    ToggleRow("Türkçeyi cihaz sesiyle oku (daha çok ses seçeneği)", settings.ttsTurkishOnDevice) { v -> vm.update { it.copy(ttsTurkishOnDevice = v) } }
                    if (settings.ttsModel != TtsModel.CHATTERBOX) {
                        Text("Magpie konuşmacısı (Türkçe dışındaki diller için)", style = MaterialTheme.typography.labelLarge)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MAGPIE_SPEAKERS.forEach { name ->
                                androidx.compose.material3.FilterChip(
                                    selected = settings.ttsVoice == name,
                                    onClick = { vm.update { it.copy(ttsVoice = name) } },
                                    label = { Text(name) },
                                )
                            }
                        }
                    }
                }

                LabeledSlider("Konuşma hızı", "%.2fx".format(settings.ttsSpeed), settings.ttsSpeed, VoiceProcessor.MIN_SPEED..VoiceProcessor.MAX_SPEED, 29) { v ->
                    vm.update { it.copy(ttsSpeed = (Math.round(v * 20) / 20f)) }
                }
                LabeledSlider("Ses tonu", if (settings.ttsPitch < 0.995f) "daha kalın" else if (settings.ttsPitch > 1.005f) "daha ince" else "normal", settings.ttsPitch, VoiceProcessor.MIN_PITCH..VoiceProcessor.MAX_PITCH, 13) { v ->
                    vm.update { it.copy(ttsPitch = (Math.round(v * 20) / 20f)) }
                }
                if (settings.ttsSpeed != 1f || settings.ttsPitch != 1f) {
                    TextButton(onClick = { vm.update { it.copy(ttsSpeed = 1f, ttsPitch = 1f) } }) { Text("Hız ve tonu sıfırla") }
                }
                Text(
                    "Hız ve ton, hangi motor seçili olursa olsun uygulanır. Hız değişince sesin tonu bozulmaz.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val usesDeviceVoice = settings.ttsEngine == TtsEngine.DEVICE || settings.ttsTurkishOnDevice
                var showDeviceVoices by remember { mutableStateOf(false) }
                if (usesDeviceVoice) {
                    OutlinedButton(onClick = { vm.loadDeviceVoices(); showDeviceVoices = true }, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text("Cihaz sesi", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(settings.ttsDeviceVoice.ifBlank { "Varsayılan (değiştirmek için dokunun)" }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (showDeviceVoices) {
                    DeviceVoiceDialog(vm, settings.ttsDeviceVoice, onSelect = { name -> vm.update { it.copy(ttsDeviceVoice = name) } }, onDismiss = { vm.stopSpeaking(); showDeviceVoices = false })
                }

                val speaking by vm.speaking.collectAsStateWithLifecycle()
                val preparing by vm.speakerPreparing.collectAsStateWithLifecycle()
                val speakerError by vm.speakerError.collectAsStateWithLifecycle()
                val canSpeak = settings.ttsEngine == TtsEngine.DEVICE || settings.apiKey.isNotBlank()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = canSpeak, onClick = { vm.speakSample(-1, "Merhaba, ben Kutu. Bugün sana yardımcı olmak için buradayım.") }) {
                        Text(if (speaking == -1L) (if (preparing) "Hazırlanıyor…" else "Durdur") else "Türkçe dene")
                    }
                    OutlinedButton(enabled = canSpeak, onClick = { vm.speakSample(-2, "Hello, I am Kutu. I am here to help you today.") }) {
                        Text(if (speaking == -2L) (if (preparing) "Hazırlanıyor…" else "Durdur") else "İngilizce dene")
                    }
                }
                speakerError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            }
            if (selectedTab == 3) {
            SettingsCard("Arka planda çalışma", Icons.Default.BatterySaver) {
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                var resumes by remember { mutableStateOf(0) }
                androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event -> if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumes++ }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val unrestricted = remember(resumes) {
                    (context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(context.packageName)
                }
                Text(
                    "Yanıt hazırlanırken başka uygulamaya geçseniz de üretim bildirimli bir servisle sürer ve bağlantı koparsa otomatik yeniden denenir. " +
                        "Bazı telefonlar (Xiaomi, Samsung, Huawei…) pil tasarrufu için uygulamayı yine de durdurabilir; öyleyse Kutu'yu pil kısıtlamasından muaf tutun.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (unrestricted) "Pil kısıtlaması: yok (önerilen)" else "Pil kısıtlaması: açık",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (unrestricted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (!unrestricted) {
                    OutlinedButton(onClick = {
                        val intent = android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        runCatching { context.startActivity(intent) }.onFailure {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                    .setData(Uri.parse("package:" + context.packageName)),
                            )
                        }
                    }) { Text("Pil ayarlarını aç") }
                }
            }
            SettingsCard("Yedekleme", Icons.Default.Backup) {
                Text(
                    "Tüm sohbetleri, eklerini, hafızayı, kişilikleri ve şablonları tek bir ZIP dosyasına aktarın; " +
                        "yeni telefonda içe aktarın. API anahtarı yedeğe dahil edilmez.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !vm.backupBusy, onClick = {
                        exportLauncher.launch("kutu-yedek-" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()) + ".zip")
                    }) { Text("Dışa aktar") }
                    OutlinedButton(enabled = !vm.backupBusy, onClick = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) {
                        Text("İçe aktar")
                    }
                }
                if (vm.backupBusy) Text("İşleniyor…", style = MaterialTheme.typography.bodySmall)
                vm.backupStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (it.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
            }
            SettingsCard("Depolama ve temizlik", Icons.Default.CleaningServices) {
                val stats = vm.storageStats
                val filesTotal = stats.attachmentBytes + stats.checkpointBytes
                Text(
                    "${stats.chatCount} sohbet · ${stats.messageCount} mesaj · ${formatStorageSize(filesTotal)} ek ve yedek",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Sohbetleri toplu temizleyebilir veya sahipsiz ek dosyaları ile geçici önbelleği silebilirsiniz. Sabitlenen sohbetler korunabilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !vm.cleanupBusy && stats.chatCount > 0,
                        onClick = { cleanConfirm = SettingsCleanConfirm.UNPINNED },
                    ) { Text("Sabitlenmemişleri temizle") }
                    OutlinedButton(
                        enabled = !vm.cleanupBusy,
                        onClick = { vm.cleanCacheAndOrphans() },
                    ) { Text("Önbellek & sahipsizler") }
                }
                OutlinedButton(
                    enabled = !vm.cleanupBusy && stats.chatCount > 0,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = { cleanConfirm = SettingsCleanConfirm.ALL },
                ) { Text("Tüm sohbetleri sil") }
                if (vm.cleanupBusy) Text("Temizleniyor…", style = MaterialTheme.typography.bodySmall)
                vm.cleanupStatus?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (it.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
            }
            if (selectedTab == 0) {
            SettingsCard("Görünüm", Icons.Default.Palette) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val items = listOf(ThemeMode.SYSTEM to "Sistem", ThemeMode.LIGHT to "Açık", ThemeMode.DARK to "Koyu")
                    items.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = settings.theme == mode,
                            onClick = { vm.update { it.copy(theme = mode) } },
                            shape = SegmentedButtonDefaults.itemShape(index, items.size),
                        ) { Text(label) }
                    }
                }
                ToggleRow("Renkleri duvar kâğıdından al (Android 12+)", settings.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
                Text(
                    "API anahtarlarınız cihazda Android Keystore ile şifrelenerek saklanır ve yalnızca ilgili sağlayıcıya gönderilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                )
            }
            }
            }
        }
    }

    picker?.let { target ->
        ModelPickerSheet(
            current = if (target == PickerTarget.DEFAULT) settings.defaultRef else settings.memoryRef,
            state = modelsState,
            settings = settings,
            title = if (target == PickerTarget.DEFAULT) "Varsayılan sohbet modeli" else "Arka plan modeli",
            session = vm.session,
            onSelect = { ref ->
                vm.update {
                    if (target == PickerTarget.DEFAULT) it.copy(defaultProvider = ref.provider, defaultModel = ref.model)
                    else it.copy(memoryProvider = ref.provider, memoryModel = ref.model)
                }
                picker = null
            },
            onToggleFavorite = vm::toggleFavorite,
            onRefresh = vm::refreshModels,
            onAddProvider = { picker = null },
            onDismiss = { picker = null },
        )
    }
    editingProvider?.let { id -> ProviderDialog(id, vm, onDismiss = { editingProvider = null }) }
    cleanConfirm?.let { mode ->
        ConfirmDialog(
            title = if (mode == SettingsCleanConfirm.UNPINNED) "Sabitlenmemiş sohbetler silinsin mi?" else "Tüm sohbetler silinsin mi?",
            message = if (mode == SettingsCleanConfirm.UNPINNED) {
                "Sabitlenmemiş tüm sohbetler, mesajları ve ekleri kalıcı olarak silinecek. Sabitlenen sohbetler korunacak."
            } else {
                "Sabitlenenler dahil tüm sohbetler (${vm.storageStats.chatCount} adet), mesajları ve ekleri kalıcı olarak silinecek."
            },
            confirmText = if (mode == SettingsCleanConfirm.UNPINNED) "Temizle" else "Tümünü sil",
            onConfirm = {
                cleanConfirm = null
                if (mode == SettingsCleanConfirm.UNPINNED) vm.clearUnpinnedChats(onChatsDeleted)
                else vm.clearAllChats(onChatsDeleted)
            },
            onDismiss = { cleanConfirm = null },
        )
    }
}

/** Bir sağlayıcının anahtarını (ve özel sunucu için adresini) düzenler; bağlantıyı sınar. */
@Composable
private fun ProviderDialog(id: String, vm: SettingsViewModel, onDismiss: () -> Unit) {
    val def = Providers.byId(id) ?: return
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelsState by vm.modelsState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showKey by remember { mutableStateOf(false) }
    var tested by remember { mutableStateOf(false) }
    val key = settings.keyFor(id)
    fun setKey(v: String) = vm.update {
        if (id == Providers.NVIDIA) it.copy(apiKey = v) else it.copy(providerKeys = if (v.isBlank()) it.providerKeys - id else it.providerKeys + (id to v))
    }
    val loading = id in modelsState.loadingProviders
    val canTest = if (id == Providers.CUSTOM) settings.customBaseUrl.isNotBlank() else key.isNotBlank()

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { ProviderDot(id, 12.dp); Text(def.name) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(def.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (id == Providers.CUSTOM) {
                    OutlinedTextField(
                        value = settings.customBaseUrl,
                        onValueChange = { v -> vm.update { it.copy(customBaseUrl = v.trim()) } },
                        label = { Text("Sunucu adresi") },
                        placeholder = { Text("http://192.168.1.10:11434/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (settings.customBaseUrl.startsWith("http://")) {
                        Text(
                            "Bu adres şifresiz (http). Yalnızca kendi yerel ağınızdaki sunucular için kullanın; mesajlarınız ağda açık gider.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = { v -> setKey(v.trim()) },
                    label = { Text(if (id == Providers.CUSTOM) "API anahtarı (isteğe bağlı)" else "API anahtarı (${def.keyHint})") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Göster/gizle")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (def.keyUrl.isNotBlank()) {
                        OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(def.keyUrl))) } }) { Text("Anahtar al") }
                    }
                    Button(onClick = { tested = true; vm.refreshModels(id) }, enabled = canTest && !loading) {
                        Text(if (loading) "Sınanıyor…" else "Bağlantıyı sına")
                    }
                }
                if (tested && !loading) {
                    val error = modelsState.errors[id]
                    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    else Text("Bağlantı başarılı: ${modelsState.modelsOf(id).size} model bulundu.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tamam") } },
        dismissButton = {
            if (key.isNotBlank() || (id == Providers.CUSTOM && settings.customBaseUrl.isNotBlank())) {
                TextButton(onClick = { setKey(""); if (id == Providers.CUSTOM) vm.update { it.copy(customBaseUrl = "") }; onDismiss() }) { Text("Kaldır") }
            }
        },
    )
}

/** Ayarlar ekranındaki bir bölüm: simgeli başlık + kart. */
@Composable
private fun SettingsCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ModelField(label: String, value: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value.ifBlank { "Seçilmedi" }, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked && enabled, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun DeviceVoiceDialog(vm: SettingsViewModel, selected: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val voices by vm.deviceVoices.collectAsStateWithLifecycle()
    var onlyTurkish by remember { mutableStateOf(true) }
    val shown = voices.filter { !onlyTurkish || it.language.startsWith("tr") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cihaz sesi seç") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilterChip(selected = onlyTurkish, onClick = { onlyTurkish = true }, label = { Text("Türkçe") })
                    androidx.compose.material3.FilterChip(selected = !onlyTurkish, onClick = { onlyTurkish = false }, label = { Text("Tüm diller") })
                }
                if (shown.isEmpty()) {
                    Text(
                        if (voices.isEmpty()) "Sesler yükleniyor… Cihazda metin okuma motoru yoksa Ayarlar > Metin okuma bölümünden kurun."
                        else "Bu dil için cihazda ses yok. Ayarlar > Metin okuma > Ses verisi bölümünden Türkçe sesleri indirin.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(shown, key = { _, v -> v.name }) { index, v ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(selected = v.name == selected, onClick = { onSelect(v.name) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Ses ${index + 1} · " + java.util.Locale.forLanguageTag(v.language).displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    v.name + if (v.network) " · internet gerekir" else " · çevrimdışı",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = {
                                vm.previewDeviceVoice(v.name, if (v.language.startsWith("tr")) "Merhaba, ben Kutu. Bugün sana yardımcı olmak için buradayım." else "Hello, I am Kutu. I am here to help you today.")
                            }) { Text("Dinle") }
                        }
                    }
                }
                TextButton(onClick = { onSelect("") }) { Text("Varsayılan sesi kullan") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tamam") } },
    )
}
