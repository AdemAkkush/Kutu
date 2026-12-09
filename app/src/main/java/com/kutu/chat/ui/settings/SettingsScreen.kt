package com.kutu.chat.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kutu.chat.data.AppSettings
import com.kutu.chat.data.DEFAULT_SYSTEM_PROMPT
import com.kutu.chat.data.ModelsState
import com.kutu.chat.data.ThemeMode
import com.kutu.chat.data.VoiceProcessor
import com.kutu.chat.domain.MAGPIE_SPEAKERS
import com.kutu.chat.domain.Providers
import com.kutu.chat.domain.TtsEngine
import com.kutu.chat.domain.TtsModel
import com.kutu.chat.domain.agent.AdbBridge
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.McpServerConfig
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.ui.SettingsViewModel
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.ModelPickerSheet
import com.kutu.chat.ui.components.ProviderDot
import kotlin.math.roundToInt

private enum class PickerTarget { DEFAULT, BACKGROUND, FALLBACK, PROBE }
private typealias PS = com.kutu.chat.domain.ModelProbe.Status
private enum class SettingsCleanConfirm { UNPINNED, ALL }

private enum class SettingsPage(val title: String) {
    HUB("Ayarlar"),
    PROVIDERS("API Sağlayıcıları"),
    GENERATION("Üretim & Bağlam"),
    AGENT("Ajan Davranışı"),
    GITHUB("GitHub Bağlantısı"),
    TERMUX("Termux (Yerel Derleme)"),
    ADB("Kablosuz ADB"),
    MCP("MCP Sunucuları"),
    VOICE("Sesli Okuma (TTS)"),
    DATA("Veri & Yedekleme"),
}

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
    onOpenTerminal: () -> Unit = {},
    onChatsDeleted: (List<Long>) -> Unit = {},
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val modelsState by vm.modelsState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) { vm.refreshStorageStats() }

    var page by rememberSaveable { mutableStateOf(SettingsPage.HUB) }
    var picker by remember { mutableStateOf<PickerTarget?>(null) }
    var editingProvider by remember { mutableStateOf<String?>(null) }
    var cleanConfirm by remember { mutableStateOf<SettingsCleanConfirm?>(null) }
    val scrollState = rememberScrollState()
    LaunchedEffect(page) { scrollState.scrollTo(0) }

    BackHandler(enabled = page != SettingsPage.HUB) {
        page = SettingsPage.HUB
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importBackup(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page.title) },
                navigationIcon = {
                    IconButton(onClick = { if (page == SettingsPage.HUB) onBack() else page = SettingsPage.HUB }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri")
                    }
                },
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (page) {
                SettingsPage.HUB -> SettingsHubContent(
                    settings = settings,
                    vm = vm,
                    onNavigate = { page = it },
                    onPickDefaultModel = { picker = PickerTarget.DEFAULT },
                    onPickMemoryModel = { picker = PickerTarget.BACKGROUND },
                    onOpenMemory = onOpenMemory,
                )
                SettingsPage.PROVIDERS -> ProvidersSubPage(
                    settings = settings,
                    modelsState = modelsState,
                    onEditProvider = { editingProvider = it },
                )
                SettingsPage.GENERATION -> GenerationSubPage(settings = settings, vm = vm)
                SettingsPage.AGENT -> AgentSubPage(
                    settings = settings,
                    vm = vm,
                    onPickFallback = { picker = PickerTarget.FALLBACK },
                    onPickProbe = { picker = PickerTarget.PROBE },
                )
                SettingsPage.GITHUB -> GitHubSubPage(settings = settings, vm = vm)
                SettingsPage.TERMUX -> TermuxSubPage(settings = settings, vm = vm, onOpenTerminal = onOpenTerminal)
                SettingsPage.ADB -> AdbSubPage(settings = settings, vm = vm, onOpenTermux = { page = SettingsPage.TERMUX })
                SettingsPage.MCP -> McpSubPage(settings = settings, vm = vm)
                SettingsPage.VOICE -> VoiceSubPage(settings = settings, vm = vm)
                SettingsPage.DATA -> DataSubPage(
                    vm = vm,
                    onExport = {
                        exportLauncher.launch("kutu-yedek-" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()) + ".zip")
                    },
                    onImport = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    onConfirmClean = { cleanConfirm = it },
                )
            }
            Spacer(Modifier.size(16.dp))
        }
    }

    picker?.let { target ->
        ModelPickerSheet(
            current = when (target) {
                PickerTarget.DEFAULT -> settings.defaultRef
                PickerTarget.BACKGROUND -> settings.memoryRef
                PickerTarget.FALLBACK -> if (settings.agentFallback.isBlank() || settings.agentFallback == "off") settings.memoryRef else com.kutu.chat.domain.ModelRef.parse(settings.agentFallback)
                PickerTarget.PROBE -> vm.probeRef ?: settings.defaultRef
            },
            state = modelsState,
            settings = settings,
            title = when (target) {
                PickerTarget.DEFAULT -> "Varsayılan sohbet modeli"
                PickerTarget.BACKGROUND -> "Arka plan modeli"
                PickerTarget.FALLBACK -> "Yedek model"
                PickerTarget.PROBE -> "Sınanacak model"
            },
            session = vm.session,
            onSelect = { ref ->
                when (target) {
                    PickerTarget.DEFAULT -> vm.update { it.copy(defaultProvider = ref.provider, defaultModel = ref.model) }
                    PickerTarget.BACKGROUND -> vm.update { it.copy(memoryProvider = ref.provider, memoryModel = ref.model) }
                    PickerTarget.FALLBACK -> vm.update { it.copy(agentFallback = ref.key) }
                    PickerTarget.PROBE -> vm.probeModel(ref)
                }
                picker = null
            },
            onToggleFavorite = vm::toggleFavorite,
            onRefresh = vm::refreshModels,
            onAddProvider = { picker = null; page = SettingsPage.PROVIDERS },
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

// ---- Ana Düzenli Ayarlar Merkezi (Hub) ----

@Composable
private fun SettingsHubContent(
    settings: AppSettings,
    vm: SettingsViewModel,
    onNavigate: (SettingsPage) -> Unit,
    onPickDefaultModel: () -> Unit,
    onPickMemoryModel: () -> Unit,
    onOpenMemory: () -> Unit,
) {
    val context = LocalContext.current
    val connectedCount = settings.configuredProviders.size
    val mcpServers = remember(settings.mcpServersJson) { McpClient.parseConfigs(settings.mcpServersJson) }
    val activeMcpCount = mcpServers.count { it.enabled }
    val ctxShort = if (settings.contextTokens >= 1_000_000) "1M" else "${settings.contextTokens / 1000}K"
    val timeoutShort = if (settings.responseTimeoutSec <= 0) "Sınırsız" else "${settings.responseTimeoutSec / 60} dk"
    val stats = vm.storageStats
    val filesTotal = stats.attachmentBytes + stats.checkpointBytes

    val lifecycleOwner = LocalLifecycleOwner.current
    var resumes by remember { mutableStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumes++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val batteryUnrestricted = remember(resumes) {
        (context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)
    }

    // 1. Yapay Zeka & Modeller
    SettingsGroup("YAPAY ZEKA & MODELLER") {
        SettingsNavRow(
            icon = Icons.Default.Hub,
            title = "API Sağlayıcıları",
            subtitle = if (connectedCount > 0) "$connectedCount sağlayıcı bağlı" else "Başlamak için API anahtarı ekleyin",
            badgeText = if (connectedCount > 0) "$connectedCount bağlı" else "Gerekli",
            badgeActive = connectedCount > 0,
            onClick = { onNavigate(SettingsPage.PROVIDERS) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.SmartToy,
            title = "Varsayılan Sohbet Modeli",
            subtitle = "${Providers.name(settings.defaultProvider)} · ${settings.defaultModel.substringAfterLast('/')}",
            onClick = onPickDefaultModel,
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.AutoMirrored.Filled.Notes,
            title = "Arka Plan Modeli",
            subtitle = "Başlık & özet · ${settings.memoryModel.substringAfterLast('/')}",
            onClick = onPickMemoryModel,
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.Tune,
            title = "Üretim, Bağlam & Sistem İstemi",
            subtitle = "Sıcaklık ${"%.1f".format(settings.temperature)} · $ctxShort bağlam · $timeoutShort",
            onClick = { onNavigate(SettingsPage.GENERATION) },
        )
    }

    // 2. Kodlama Ajanı & Araçlar
    SettingsGroup("KODLAMA AJANI & ARAÇLAR") {
        val stepLabel = if (settings.agentMaxSteps <= 0) "Sınırsız adım" else "${settings.agentMaxSteps} adım"
        SettingsNavRow(
            icon = Icons.Default.SmartToy,
            title = "Ajan Davranışı & Doğrulama",
            subtitle = buildString {
                append(stepLabel)
                if (settings.repoMapEnabled) append(" · Repo Haritası")
                if (settings.autoVerifyEnabled) append(" · Oto-Doğrulama")
            },
            onClick = { onNavigate(SettingsPage.AGENT) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.Hub,
            title = "GitHub Bağlantısı",
            subtitle = if (settings.githubUser.isNotBlank() && settings.githubToken.isNotBlank()) {
                "@${settings.githubUser} bağlı"
            } else "Depo klonlama, PR ve Actions CI",
            badgeText = if (settings.githubToken.isNotBlank()) "Bağlı" else "Kapalı",
            badgeActive = settings.githubToken.isNotBlank(),
            onClick = { onNavigate(SettingsPage.GITHUB) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.Terminal,
            title = "Termux (Yerel Derleme)",
            subtitle = "Gradle, Python, Node ve SDK komutları",
            badgeText = if (settings.termuxEnabled) "Açık" else "Kapalı",
            badgeActive = settings.termuxEnabled,
            onClick = { onNavigate(SettingsPage.TERMUX) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.Adb,
            title = "ADB (Kablosuz & USB)",
            subtitle = if (settings.adbEnabled && settings.adbTarget.isNotBlank()) {
                "Son cihaz: ${settings.adbTarget}"
            } else "APK kur, canlı Logcat & ekran görüntüsü",
            badgeText = if (settings.adbEnabled && (settings.termuxEnabled || settings.adbTarget.startsWith("usb"))) "Açık" else "Kapalı",
            badgeActive = settings.adbEnabled && (settings.termuxEnabled || settings.adbTarget.startsWith("usb")),
            onClick = { onNavigate(SettingsPage.ADB) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.Extension,
            title = "MCP Sunucuları",
            subtitle = "Harici doküman ve API araçları",
            badgeText = if (activeMcpCount > 0) "$activeMcpCount aktif" else "Yok",
            badgeActive = activeMcpCount > 0,
            onClick = { onNavigate(SettingsPage.MCP) },
        )
    }

    // 3. Görünüm, Hafıza & Ses
    SettingsGroup("GÖRÜNÜM, HAFIZA & SES") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsIconBadge(Icons.Default.Palette)
                Text("Tema", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ToggleRow("Duvar kâğıdı renklerini kullan", settings.dynamicColor) { v ->
                    vm.update { it.copy(dynamicColor = v) }
                }
            }
        }
        GroupDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenMemory)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIconBadge(Icons.Default.Psychology, active = settings.memoryEnabled)
            Column(modifier = Modifier.weight(1f)) {
                Text("Uzun Süreli Hafıza", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    if (settings.memoryEnabled) "Açık · Kayıtlı bilgileri yönetmek için dokunun" else "Kapalı",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.memoryEnabled,
                onCheckedChange = { v -> vm.update { it.copy(memoryEnabled = v) } },
            )
        }
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.RecordVoiceOver,
            title = "Sesli Okuma (TTS)",
            subtitle = if (settings.ttsEngine == TtsEngine.NVIDIA) "NVIDIA · ${settings.ttsVoice}" else "Cihaz sesi",
            onClick = { onNavigate(SettingsPage.VOICE) },
        )
    }

    // 4. Veri & Sistem
    SettingsGroup("VERİ & SİSTEM") {
        SettingsNavRow(
            icon = Icons.Default.Backup,
            title = "Yedekleme & Depolama Temizliği",
            subtitle = "${stats.chatCount} sohbet · ${formatStorageSize(filesTotal)} ek ve yedek",
            onClick = { onNavigate(SettingsPage.DATA) },
        )
        GroupDivider()
        SettingsNavRow(
            icon = Icons.Default.BatterySaver,
            title = "Arka Plan Pil İzni",
            subtitle = if (batteryUnrestricted) "Kısıtlama yok — uzun görevler kesilmez" else "Uzun düşünme/ajan görevleri için muaf tutun",
            badgeText = if (batteryUnrestricted) "Hazır" else "Önerilen",
            badgeActive = batteryUnrestricted,
            onClick = {
                val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                runCatching { context.startActivity(intent) }.onFailure {
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(Uri.parse("package:" + context.packageName)),
                        )
                    }
                }
            },
        )
    }
}

// ---- Odaklı Alt Sayfalar ----

@Composable
private fun ProvidersSubPage(
    settings: AppSettings,
    modelsState: ModelsState,
    onEditProvider: (String) -> Unit,
) {
    Text(
        "Kullanmak istediğiniz sağlayıcılara API anahtarınızı ekleyin. Anahtarlar yalnızca cihazınızda Android Keystore ile şifreli saklanır.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingsGroup(null) {
        Providers.presets.forEachIndexed { idx, def ->
            if (idx > 0) GroupDivider()
            val connected = def.id in settings.configuredProviders
            val count = modelsState.modelsOf(def.id).size
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onEditProvider(def.id) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProviderDot(def.id, 12.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(def.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        if (def.free) {
                            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                Text("Ücretsiz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                            }
                        }
                    }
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
                StatusBadge(if (connected) "Düzenle" else "Ekle", active = connected)
            }
        }
    }
    if (settings.unavailableModels.isNotEmpty()) {
        Text(
            "Hata veren ${settings.unavailableModels.size} model seçicide otomatik gizlendi.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GenerationSubPage(settings: AppSettings, vm: SettingsViewModel) {
    var systemPrompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }

    SettingsCard("Yanıt & Bağlam", Icons.Default.Tune) {
        LabeledSlider("Yaratıcılık (temperature)", "%.1f".format(settings.temperature), settings.temperature, 0f..1.5f, 14) { v ->
            vm.update { it.copy(temperature = (v * 10).roundToInt() / 10f) }
        }

        val maxTokenPresets = listOf(4096 to "4K", 8192 to "8K", 16384 to "16K", 32768 to "32K", 65536 to "64K")
        Text("Maksimum yanıt uzunluğu: ${settings.maxTokens} token", style = MaterialTheme.typography.bodyMedium)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            maxTokenPresets.forEach { (value, label) ->
                FilterChip(selected = settings.maxTokens == value, onClick = { vm.update { it.copy(maxTokens = value) } }, label = { Text(label) })
            }
        }

        val ctxPresets = listOf(16_000 to "16K", 32_000 to "32K", 64_000 to "64K", 128_000 to "128K", 256_000 to "256K", 512_000 to "512K", 1_000_000 to "1M")
        val ctxLabel = if (settings.contextTokens >= 1_000_000) "1M token" else "${settings.contextTokens / 1000}K token"
        Text("Bağlam bütçesi: $ctxLabel", style = MaterialTheme.typography.bodyMedium)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ctxPresets.forEach { (value, label) ->
                FilterChip(selected = settings.contextTokens == value, onClick = { vm.update { it.copy(contextTokens = value) } }, label = { Text(label) })
            }
        }

        val timeoutPresets = listOf(120 to "2 dk", 300 to "5 dk", 600 to "10 dk", 1200 to "20 dk", 0 to "Sınırsız")
        val timeoutLabel = if (settings.responseTimeoutSec <= 0) "Sınırsız" else "${settings.responseTimeoutSec / 60} dk"
        Text("Yanıt zaman aşımı: $timeoutLabel", style = MaterialTheme.typography.bodyMedium)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            timeoutPresets.forEach { (value, label) ->
                FilterChip(selected = settings.responseTimeoutSec == value, onClick = { vm.update { it.copy(responseTimeoutSec = value) } }, label = { Text(label) })
            }
        }
    }

    SettingsCard("Genel Sistem İstemi", Icons.AutoMirrored.Filled.Notes) {
        OutlinedTextField(
            value = systemPrompt,
            onValueChange = { systemPrompt = it; vm.update { s -> s.copy(systemPrompt = it) } },
            minLines = 4,
            maxLines = 10,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.update { it.copy(systemPrompt = DEFAULT_SYSTEM_PROMPT) } }) { Text("Varsayılana döndür") }
            if (settings.unavailableModels.isNotEmpty()) {
                TextButton(onClick = { vm.update { it.copy(unavailableModels = emptySet()) } }) {
                    Text("Gizli modelleri sıfırla (${settings.unavailableModels.size})")
                }
            }
        }
    }
}

@Composable
private fun SpendCard(settings: AppSettings, vm: SettingsViewModel) {
    LaunchedEffect(Unit) { vm.loadSpend() }
    val summary = vm.spendSummary
    val G = com.kutu.chat.data.SpendGuard
    fun line(s: com.kutu.chat.data.Spend) = G.fmt(s.tokens) + " token" + if (s.cost > 0) " · $" + G.usd(s.cost) else ""
    SettingsCard("Harcama", Icons.Default.Speed) {
        if (summary != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                listOf("Bugün" to summary.today, "7 gün" to summary.week, "30 gün" to summary.month).forEach { (label, s) ->
                    Column {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(G.fmt(s.tokens), style = MaterialTheme.typography.titleMedium)
                        if (s.cost > 0) Text("$" + G.usd(s.cost), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val peak = summary.days.maxOfOrNull { it.second.tokens }?.coerceAtLeast(1) ?: 1
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                summary.days.reversed().forEach { (day, s) ->
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height((30f * s.tokens / peak).coerceAtLeast(2f).dp)
                                .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = if (s.tokens > 0) 0.85f else 0.2f)),
                        )
                        Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (summary.topChats.isNotEmpty()) {
                Text("En çok harcayan sohbetler", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                summary.topChats.forEach { (title, s) ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(line(s), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Text(
            "Sınıra yaklaşınca (%80) ajan uyarır, aşılınca görevi durdurur. Dolar tutarı yalnızca maliyet bildiren sağlayıcılarda (ör. OpenRouter) izlenir.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Günlük token sınırı", style = MaterialTheme.typography.labelLarge)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0L to "Kapalı", 1_000_000L to "1M", 5_000_000L to "5M", 20_000_000L to "20M", 50_000_000L to "50M").forEach { (v, label) ->
                FilterChip(selected = settings.spendDailyTokens == v, onClick = { vm.update { it.copy(spendDailyTokens = v) } }, label = { Text(label) })
            }
        }
        Text("Sohbet başına token sınırı", style = MaterialTheme.typography.labelLarge)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0L to "Kapalı", 500_000L to "500K", 2_000_000L to "2M", 10_000_000L to "10M").forEach { (v, label) ->
                FilterChip(selected = settings.spendChatTokens == v, onClick = { vm.update { it.copy(spendChatTokens = v) } }, label = { Text(label) })
            }
        }
        Text("Günlük dolar sınırı", style = MaterialTheme.typography.labelLarge)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.0 to "Kapalı", 0.5 to "$0.50", 2.0 to "$2", 10.0 to "$10").forEach { (v, label) ->
                FilterChip(selected = settings.spendDailyUsd == v, onClick = { vm.update { it.copy(spendDailyUsd = v) } }, label = { Text(label) })
            }
        }
    }
}

@Composable
private fun AgentSubPage(settings: AppSettings, vm: SettingsViewModel, onPickFallback: () -> Unit = {}, onPickProbe: () -> Unit = {}) {
    val context = LocalContext.current

    SpendCard(settings, vm)

    SettingsCard("Model Dayanıklılığı", Icons.Default.Tune) {
        Text(
            "Görev ortasında model hata verirse (kota dolması, sunucu hatası, model kaldırılmış…) ajan yedek modelle kaldığı yerden devam eder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val fbLabel = when (settings.agentFallback) {
            "off" -> "Kapalı"
            "" -> "Arka plan modeli" + settings.memoryRef.model.takeIf { it.isNotBlank() }?.let { " (${settings.memoryRef.display})" }.orEmpty()
            else -> com.kutu.chat.domain.ModelRef.parse(settings.agentFallback).let { "${it.display} · ${com.kutu.chat.domain.Providers.name(it.provider)}" }
        }
        Text("Yedek model: $fbLabel", style = MaterialTheme.typography.bodyMedium)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = settings.agentFallback == "", onClick = { vm.update { it.copy(agentFallback = "") } }, label = { Text("Arka plan modeli") })
            FilterChip(selected = settings.agentFallback !in setOf("", "off"), onClick = onPickFallback, label = { Text("Model seç…") })
            FilterChip(selected = settings.agentFallback == "off", onClick = { vm.update { it.copy(agentFallback = "off") } }, label = { Text("Kapalı") })
        }
        HorizontalDivider()
        Text(
            "Modeli sına: akışlı yanıt, araç çağırma (sonucun geri gönderilmesi dahil) ve görsel desteğini gerçek isteklerle dener.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onPickProbe, enabled = !vm.probing, modifier = Modifier.fillMaxWidth()) {
            Text(if (vm.probing) "Sınanıyor: ${vm.probeRef?.display.orEmpty()}…" else "Bir modeli sına")
        }
        vm.probeResults?.let { results ->
            Text("${vm.probeRef?.display} · ${com.kutu.chat.domain.Providers.name(vm.probeRef?.provider.orEmpty())}", style = MaterialTheme.typography.labelLarge)
            results.forEach { r ->
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (r.status) { PS.OK -> "✓"; PS.UNSUPPORTED -> "–"; PS.FAIL -> "✗" },
                        color = when (r.status) {
                            PS.OK -> MaterialTheme.colorScheme.primary
                            PS.UNSUPPORTED -> MaterialTheme.colorScheme.onSurfaceVariant
                            PS.FAIL -> MaterialTheme.colorScheme.error
                        },
                        fontWeight = FontWeight.Bold,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(r.name + " · " + String.format(java.util.Locale("tr"), "%.1f sn", r.ms / 1000.0), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val toolsOk = results.getOrNull(1)?.status == PS.OK
            Text(
                if (toolsOk) "Bu model ajan için uygun." else "Araç çağırmada sorun var; ajan için başka model önerilir.",
                style = MaterialTheme.typography.bodySmall,
                color = if (toolsOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
    }

    SettingsCard("Çalışma Kuralları", Icons.Default.SmartToy) {
        ToggleRow("Yeni projelerde otonom mod (onay sormadan uygula)", settings.agentAutoApproveDefault) { v ->
            vm.update { it.copy(agentAutoApproveDefault = v) }
        }
        ToggleRow("Arka planda bildir (görev bitince, onay beklerken)", settings.taskNotifications) { v ->
            vm.update { it.copy(taskNotifications = v) }
        }
        ToggleRow("Otomatik Repo Haritası (dosya & sembol indeksi)", settings.repoMapEnabled) { v ->
            vm.update { it.copy(repoMapEnabled = v) }
        }
        ToggleRow("Sohbetlerden otomatik hafıza öğren", settings.autoMemory, enabled = settings.memoryEnabled) { v ->
            vm.update { it.copy(autoMemory = v) }
        }
        val stepPresets = listOf(20 to "20", 50 to "50", 100 to "100", 200 to "200", 0 to "Sınırsız")
        Text(
            "Maksimum ajan adımı: " + if (settings.agentMaxSteps <= 0) "Sınırsız (koruma: 500)" else "${settings.agentMaxSteps} adım",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            stepPresets.forEach { (value, label) ->
                FilterChip(selected = settings.agentMaxSteps == value, onClick = { vm.update { it.copy(agentMaxSteps = value) } }, label = { Text(label) })
            }
        }
        val budgetPresets = listOf(16_000 to "16K", 32_000 to "32K", 64_000 to "64K", 128_000 to "128K", 0 to "Sınırsız")
        Text(
            "Ajan bağlam bütçesi (istek başına): " +
                if (settings.agentContextTokens <= 0) "Sınırsız" else "${settings.agentContextTokens / 1000}K token",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "Ajan her adımda konuşmanın tamamını yeniden gönderir. Bütçe aşılınca eski araç çıktıları ve dosya içerikleri " +
                "kısaltılır, en eski adımlar özetlenir. Düşük değer çok daha az token harcar.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            budgetPresets.forEach { (value, label) ->
                FilterChip(selected = settings.agentContextTokens == value, onClick = { vm.update { it.copy(agentContextTokens = value) } }, label = { Text(label) })
            }
        }
        ToggleRow("Ek araçları gerektikçe yükle (GitHub, ADB, web, MCP…)", settings.agentLazyTools) { v ->
            vm.update { it.copy(agentLazyTools = v) }
        }
        ToggleRow(
            "Alt ajanlarda arka plan modelini kullan" + if (settings.memoryRef.model.isBlank()) " (arka plan modeli seçilmedi)" else "",
            settings.subagentUseBackgroundModel,
        ) { v -> vm.update { it.copy(subagentUseBackgroundModel = v) } }
    }

    SettingsCard("Otomatik Doğrulama (Auto-Verify)", Icons.Default.Tune) {
        ToggleRow("Kod düzenleyince test/derlemeyi otomatik çalıştır", settings.autoVerifyEnabled) { v ->
            vm.update { it.copy(autoVerifyEnabled = v) }
        }
        if (settings.autoVerifyEnabled) {
            var verifyCmdInput by remember(settings.autoVerifyCommand) { mutableStateOf(settings.autoVerifyCommand) }
            OutlinedTextField(
                value = verifyCmdInput,
                onValueChange = { verifyCmdInput = it; vm.update { s -> s.copy(autoVerifyCommand = it.trim()) } },
                label = { Text("Özel doğrulama komutu (opsiyonel)") },
                placeholder = { Text("Boşsa otomatik: Gradle / npm / pytest / cargo / go") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Hata çıkarsa ajan derleme çıktısını okuyup kendini en fazla 2 tur otomatik düzeltir.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val allFilesGranted = remember(settings) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)
        } else true
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        SettingsCard("Depolama Erişimi", Icons.Default.Hub) {
            Text(
                if (allFilesGranted) "Tüm Dosyalara Erişim açık — harici proje klasörlerinde doğrudan yol ve shell desteklenir."
                else "Harici klasörlerde doğrudan dosya yolu ve shell çalıştırmak için Tüm Dosyalara Erişim iznini açabilirsiniz.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!allFilesGranted) {
                OutlinedButton(onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
                        )
                    }
                }) { Text("Tüm Dosyalara Erişim iznini aç") }
            }
        }
    }
}

@Composable
private fun GitHubSubPage(settings: AppSettings, vm: SettingsViewModel) {
    val context = LocalContext.current
    var tokenInput by remember(settings.githubToken) { mutableStateOf(settings.githubToken) }
    var showGhToken by remember { mutableStateOf(false) }

    SettingsCard("GitHub Hesabı", Icons.Default.Hub) {
        Text(
            "Özel ve açık depoları klonlamak, push/PR açmak ve GitHub Actions CI loglarını okumak için 'repo' + 'workflow' izinli token girin.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = tokenInput,
            onValueChange = { tokenInput = it; vm.update { s -> s.copy(githubToken = it.trim()) } },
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
            Button(
                enabled = !vm.githubTesting && tokenInput.isNotBlank(),
                onClick = { vm.testGitHubConnection(tokenInput.trim()) },
            ) { Text(if (vm.githubTesting) "Sınanıyor…" else "Bağlantıyı sına") }
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/tokens/new?scopes=repo,workflow&description=CodeMate+Android")),
                    )
                }
            }) { Text("Token oluştur") }
        }
        if (settings.githubToken.isNotBlank()) {
            TextButton(onClick = { tokenInput = ""; vm.disconnectGitHub() }) { Text("Hesaptan çıkış yap", color = MaterialTheme.colorScheme.error) }
        }
        val ghStatus = vm.githubStatus
        when {
            !ghStatus.isNullOrBlank() -> Text(
                ghStatus,
                style = MaterialTheme.typography.bodySmall,
                color = if (ghStatus.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            settings.githubUser.isNotBlank() && settings.githubToken.isNotBlank() -> Text(
                "✓ Bağlı hesap: @${settings.githubUser}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun TermuxSubPage(settings: AppSettings, vm: SettingsViewModel, onOpenTerminal: () -> Unit = {}) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var termuxUrlInput by remember(settings.termuxUrl) { mutableStateOf(settings.termuxUrl) }
    var showTermuxToken by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var copiedStep by remember { mutableStateOf<String?>(null) }
    var runCmdGranted by remember { mutableStateOf(TermuxBridge.hasRunCommandPermission(context)) }
    val termuxInstalled = remember { TermuxBridge.isTermuxInstalled(context) }
    val termuxPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        runCmdGranted = granted || TermuxBridge.hasRunCommandPermission(context)
        if (!runCmdGranted) {
            // İzin penceresi çıkmadıysa (ör. Termux, Kutu'dan sonra kurulduysa) uygulama izin sayfasını aç.
            vm.termuxStatus = "Hata: İzin verilmedi. Açılan sayfada İzinler → Ek izinler → 'Termux komutu çalıştır' iznini açın. " +
                "Seçenek görünmüyorsa Kutu'yu Termux'tan sonra yeniden kurmanız gerekir."
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(android.net.Uri.fromParts("package", context.packageName, null))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    SettingsCard("Bağlantı & Durum", Icons.Default.Terminal) {
        ToggleRow("Termux yerel derleme köprüsünü etkinleştir", settings.termuxEnabled) { v ->
            vm.update { it.copy(termuxEnabled = v) }
        }
        if (!termuxInstalled) {
            Text(
                "Bu cihazda Termux bulunamadı. F-Droid veya GitHub Releases üzerinden Termux kurabilirsiniz.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (!runCmdGranted) {
            OutlinedButton(onClick = { termuxPermLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND) }, modifier = Modifier.fillMaxWidth()) {
                Text("Otomatik başlatma izni ver (RUN_COMMAND)")
            }
        } else {
            Text(
                "✓ Otomatik uyandırma izni aktif — ajan ihtiyaç duyduğunda köprüyü kendisi başlatır.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !vm.termuxTesting && termuxUrlInput.isNotBlank(),
                onClick = {
                    runCmdGranted = TermuxBridge.hasRunCommandPermission(context)
                    vm.testTermuxBridge(termuxUrlInput.trim(), settings.termuxToken, termuxInstalled, runCmdGranted)
                },
                modifier = Modifier.weight(1f),
            ) { Text(if (vm.termuxTesting) "Sınanıyor…" else "Bağlantıyı sına") }
            OutlinedButton(onClick = {
                val launch = context.packageManager.getLaunchIntentForPackage(TermuxBridge.TERMUX_PACKAGE)
                if (launch != null) runCatching { context.startActivity(launch) }
                else vm.termuxStatus = "Hata: Termux uygulaması bulunamadı."
            }) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Termux")
            }
        }
        vm.termuxDiagnosis?.let { diag ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                diag.steps.forEach { step ->
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (step.ok) Icons.Default.CheckCircle else Icons.Default.Cancel,
                            contentDescription = null,
                            tint = if (step.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp).padding(top = 1.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(step.label, style = MaterialTheme.typography.bodySmall)
                            if (!step.ok && step.hint.isNotBlank()) {
                                Text(step.hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val fix = step.fix
                            if (!step.ok && fix != null && runCmdGranted) {
                                FilledTonalButton(
                                    onClick = { vm.applyTermuxFix(fix, termuxUrlInput.trim(), settings.termuxToken) },
                                    enabled = vm.termuxFixing == null,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                    modifier = Modifier.padding(top = 4.dp).height(32.dp),
                                ) {
                                    if (vm.termuxFixing == fix) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.size(6.dp))
                                        Text("Bekleniyor…", style = MaterialTheme.typography.labelMedium)
                                    } else {
                                        Text(fix.label, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        vm.termuxStatus?.let { st ->
            Text(
                st,
                style = MaterialTheme.typography.bodySmall,
                color = if (st.startsWith("Hata") || st.contains("güncellenmeli")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        ToggleRow("Projeyi Termux klasöründe çalıştır (önerilir)", settings.termuxMirror) { v ->
            vm.update { it.copy(termuxMirror = v) }
        }
        Text(
            "Proje ~/kutu-projects altına eşitlenir; komutlar orada çalışır, değişen dosyalar projeye geri yazılır. " +
                "./gradlew gibi komutlar telefon depolamasında çalışmaz; ayrıca Termux'a depolama izni gerekmez.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { showAdvanced = !showAdvanced }) {
            Text(if (showAdvanced) "Adres ve token ayarlarını gizle" else "Adres ve token ayarları")
        }
        if (showAdvanced) {
            OutlinedTextField(
                value = termuxUrlInput,
                onValueChange = { termuxUrlInput = it; vm.update { s -> s.copy(termuxUrl = it.trim()) } },
                label = { Text("Köprü adresi") },
                placeholder = { Text(TermuxBridge.DEFAULT_URL) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = settings.termuxToken,
                onValueChange = {},
                readOnly = true,
                label = { Text("Güvenlik anahtarı") },
                singleLine = true,
                visualTransformation = if (showTermuxToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Row {
                        IconButton(onClick = { showTermuxToken = !showTermuxToken }) {
                            Icon(if (showTermuxToken) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                        IconButton(onClick = { vm.regenerateTermuxToken() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Yenile")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (settings.termuxEnabled) {
        SettingsCard("Terminal ve Hazır Ortamlar", Icons.Default.Terminal) {
            Text(
                "Uygulama içinden Termux komutu çalıştır, tek dokunuşla Android (JDK + Gradle + SDK), Node.js veya Python ortamı kur, arka plan süreçlerini izle.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenTerminal, modifier = Modifier.fillMaxWidth()) { Text("Terminali aç") }
        }
    }

    SettingsCard("Tek Dokunuşla Kurulum Komutları", Icons.Default.ContentCopy) {
        Text(
            if (runCmdGranted) "İlk kurulumda komutu kopyalayıp Termux'a yapıştırın. Sonraki güncellemeler 'Bağlantıyı sına' altındaki düğmelerle tek dokunuşla yapılır."
            else "Aşağıdaki komutu kopyalayıp Termux'a yapıştırın; 1. adım köprüyü kurmak için yeterlidir.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (runCmdGranted) {
            Button(
                onClick = { vm.applyTermuxFix(com.kutu.chat.domain.agent.TermuxFix.INSTALL_BRIDGE, termuxUrlInput.trim(), settings.termuxToken) },
                enabled = vm.termuxFixing == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (vm.termuxFixing != null) "Termux'ta çalışıyor…" else "Köprüyü Termux'ta kur / güncelle") }
        }
        OutlinedButton(
            onClick = {
                clipboard.setText(AnnotatedString(TermuxBridge.bridgeSetupCommand(settings.termuxToken)))
                copiedStep = "1. Köprü kurulum komutu kopyalandı. Termux'a yapıştırıp Enter'a basın."
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(8.dp))
            Text("1. Köprüyü & otomatik uyandırmayı kur", modifier = Modifier.weight(1f))
        }
        OutlinedButton(
            onClick = {
                clipboard.setText(AnnotatedString(TermuxBridge.toolchainInstallCommand))
                copiedStep = "2. JDK 17 + Gradle + Python + Node + Git komutu kopyalandı."
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(8.dp))
            Text("2. JDK 17 + Gradle + Python + Node kur", modifier = Modifier.weight(1f))
        }
        OutlinedButton(
            onClick = {
                clipboard.setText(AnnotatedString(TermuxBridge.androidSdkInstallCommand))
                copiedStep = "3. ARM64 Android SDK (Platform 35) komutu kopyalandı."
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(8.dp))
            Text("3. Android SDK (Platform 35 + aapt2) kur", modifier = Modifier.weight(1f))
        }
        copiedStep?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun AdbSubPage(settings: AppSettings, vm: SettingsViewModel, onOpenTermux: () -> Unit) {
    val context = LocalContext.current
    var adbTargetInput by remember(settings.adbTarget) { mutableStateOf(settings.adbTarget) }

    if (!settings.termuxEnabled) {
        SettingsCard("Kablosuz ADB için Termux Gerekli", Icons.Default.Terminal) {
            Text(
                "Kablosuz ADB, Termux içindeki resmi `android-tools` paketini kullanır. Önce Termux köprüsünü etkinleştirin. (USB kablo bağlantısı Termux olmadan da çalışır.)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenTermux) { Text("Termux ayarlarına git") }
        }
    }

    SettingsCard("Kablosuz ADB Bağlantısı", Icons.Default.Adb) {
        ToggleRow("ADB araçlarını etkinleştir", settings.adbEnabled) { v ->
            vm.update { it.copy(adbEnabled = v) }
        }
        Button(
            onClick = { vm.autoConnectAdb() },
            enabled = !vm.adbBusy && settings.termuxEnabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (vm.adbBusy) "Bağlanıyor…" else "Otomatik bul & bağlan (mDNS)")
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = adbTargetInput,
                onValueChange = { adbTargetInput = it; vm.update { s -> s.copy(adbTarget = it.trim()) } },
                label = { Text("Cihaz adresi (IP:port)") },
                placeholder = { Text("192.168.1.42:37115") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { vm.connectAdb(adbTargetInput) },
                enabled = !vm.adbBusy && settings.termuxEnabled && adbTargetInput.isNotBlank(),
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("Bağlan") }
        }
        Text(
            "Başka bir cihaz için: o cihazda Kablosuz Hata Ayıklama ekranındaki 'IP adresi ve bağlantı noktası'nı yazın. " +
                "Eski cihazlar/TV'ler için yalnızca IP yeterli (5555).",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        vm.adbStatus?.let { status ->
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = if (status.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }

    SettingsCard("USB (OTG Kablo)", Icons.Default.Usb) {
        LaunchedEffect(Unit) { vm.refreshUsbDevices() }
        Text(
            "Başka bir telefon/tableti OTG kabloyla bağlayın. Termux gerekmez; Kutu'nun kendi ADB istemcisi kullanılır. " +
                "Hedef cihazda Geliştirici Seçenekleri → USB hata ayıklama açık olmalı.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!vm.usbSupported) {
            Text("Bu telefon USB Host (OTG) desteklemiyor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else {
            OutlinedButton(onClick = { vm.refreshUsbDevices() }, enabled = !vm.usbBusy, modifier = Modifier.fillMaxWidth()) {
                Text("USB cihazlarını yenile")
            }
            vm.usbDevices.forEach { d ->
                val active = settings.adbTarget == d.target
                AdbDeviceRow(
                    title = d.label,
                    subtitle = if (d.serial.isNotBlank()) "Seri: ${d.serial}" else if (d.hasPermission) d.deviceName else "İzin gerekli",
                    badge = if (active) "Etkin" else null,
                    actionLabel = when {
                        vm.usbBusy -> null
                        active -> "Yeniden bağlan"
                        d.hasPermission -> "Bağlan"
                        else -> "İzin ver & bağlan"
                    },
                    onAction = { vm.connectUsb(d) },
                )
            }
        }
        vm.usbStatus?.let { st ->
            Text(
                st,
                style = MaterialTheme.typography.bodySmall,
                color = if (st.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }

    SettingsCard("Cihazlar", Icons.Default.Devices) {
        OutlinedButton(
            onClick = { vm.scanAdbDevices() },
            enabled = !vm.adbBusy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (vm.adbBusy) "Taranıyor…" else "Ağdaki cihazları tara") }

        val connected = vm.adbDevices
        if (connected.isNotEmpty()) {
            Text("Bağlı cihazlar", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            connected.forEach { d ->
                val active = d.serial == settings.adbTarget
                AdbDeviceRow(
                    title = d.model.ifBlank { d.serial }.replace('_', ' '),
                    subtitle = buildString {
                        append(d.serial)
                        append(" · ")
                        append(
                            when (d.state) {
                                "device" -> "hazır"
                                "unauthorized" -> "izin bekliyor (hedef cihazda onaylayın)"
                                "offline" -> "çevrimdışı"
                                else -> d.state
                            },
                        )
                    },
                    badge = if (active) "Etkin" else null,
                    actionLabel = if (!active && d.isReady) "Seç" else null,
                    onAction = { vm.selectAdbDevice(d.serial) },
                )
            }
        }

        val endpoints = vm.adbDiscoveredConnect
        if (endpoints.isNotEmpty()) {
            Text("Ağda bulunanlar", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            endpoints.forEach { ep ->
                val addr = if (ep.isLocal) "127.0.0.1:${ep.port}" else ep.hostPort
                val already = connected.any { it.isReady && it.serial == addr }
                AdbDeviceRow(
                    title = if (ep.isLocal) "Bu telefon" else AdbBridge.deviceLabel(ep.serviceName).ifBlank { ep.host },
                    subtitle = ep.hostPort,
                    badge = if (already) "Bağlı" else null,
                    actionLabel = if (already) null else "Bağlan",
                    onAction = { vm.connectAdb(addr) },
                )
            }
        }
        if (connected.isEmpty() && endpoints.isEmpty()) {
            Text(
                "Tarama, aynı Wi-Fi ağında Kablosuz Hata Ayıklaması açık telefon/tabletleri bulur. Misafir ağlarında ve 'AP izolasyonu' açık modemlerde cihazlar birbirini göremez.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    SettingsCard("İlk Eşleştirme (Tek Seferlik)", Icons.AutoMirrored.Filled.OpenInNew) {
        Text(
            "1) Hedef cihazda Geliştirici Seçenekleri → Kablosuz Hata Ayıklama → 'Eşleştirme kodu ile cihaz eşle' penceresini açın " +
                "(hedef bu telefonsa bölünmüş ekranda).\n" +
                "2) 'Tara'ya basın ya da pencerede yazan IP:port'u girin, 6 haneli kodu yazıp 'Eşleştir'e dokunun.\n" +
                "Kod ve port, pencere her açıldığında değişir.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = {
                runCatching { context.startActivity(AdbBridge.developerOptionsIntent()) }
                    .onFailure { vm.adbStatus = "Geliştirici Seçenekleri açılamadı; Ayarlar'dan manuel açın." }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
            Text("Geliştirici Seçeneklerini aç")
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = vm.adbPairingHostPort,
                onValueChange = { vm.adbPairingHostPort = it },
                label = { Text("Eşleştirme adresi (IP:port)") },
                placeholder = { Text("192.168.1.42:38725") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { vm.scanAdbPairingPorts() },
                enabled = !vm.adbBusy,
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("Tara") }
        }
        if (vm.adbDiscoveredPairing.size > 1) {
            vm.adbDiscoveredPairing.forEach { ep ->
                val addr = vm.pairingAddress(ep)
                AdbDeviceRow(
                    title = if (ep.isLocal) "Bu telefon" else AdbBridge.deviceLabel(ep.serviceName).ifBlank { ep.host },
                    subtitle = ep.hostPort,
                    badge = if (vm.adbPairingHostPort == addr) "Seçili" else null,
                    actionLabel = if (vm.adbPairingHostPort == addr) null else "Seç",
                    onAction = { vm.adbPairingHostPort = addr },
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = vm.adbPairingCode,
                onValueChange = { vm.adbPairingCode = it.filter { ch -> ch.isDigit() }.take(8) },
                label = { Text("6 haneli kod") },
                placeholder = { Text("123456") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { vm.pairAdb(vm.adbPairingHostPort, vm.adbPairingCode) },
                enabled = !vm.adbBusy && settings.termuxEnabled && vm.adbPairingHostPort.isNotBlank() && vm.adbPairingCode.length >= 4,
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("Eşleştir") }
        }
    }
}

@Composable
private fun AdbDeviceRow(
    title: String,
    subtitle: String,
    badge: String?,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Default.PhoneAndroid, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            if (badge != null) {
                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (actionLabel != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun McpSubPage(settings: AppSettings, vm: SettingsViewModel) {
    val servers = remember(settings.mcpServersJson) { McpClient.parseConfigs(settings.mcpServersJson) }
    var showAddMcp by remember { mutableStateOf(false) }

    SettingsCard("Harici MCP Sunucuları", Icons.Default.Extension) {
        Text(
            "HTTP/SSE tabanlı MCP sunucularını ekleyerek ajana güncel kütüphane dokümanları (Context7) veya özel API araçları kazandırabilirsiniz.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (servers.isEmpty()) {
            Text("Henüz MCP sunucusu eklenmedi.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            servers.forEach { srv ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(srv.name, style = MaterialTheme.typography.labelLarge)
                                Text(srv.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(
                                checked = srv.enabled,
                                onCheckedChange = { on -> vm.saveMcpServers(servers.map { if (it.id == srv.id) it.copy(enabled = on) else it }) },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(enabled = vm.mcpTestingId == null, onClick = { vm.testMcpServer(srv) }) {
                                Text(if (vm.mcpTestingId == srv.id) "Sınanıyor…" else "Araçları sına")
                            }
                            IconButton(onClick = { vm.saveMcpServers(servers.filterNot { it.id == srv.id }) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Sil", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showAddMcp = true }) { Text("Sunucu ekle") }
            if (servers.none { it.url.contains("context7", ignoreCase = true) }) {
                OutlinedButton(onClick = { vm.saveMcpServers(servers + McpClient.PRESETS.first()) }) { Text("+ Context7 Ekle") }
            }
        }
        vm.mcpStatus?.let { st ->
            Text(st, style = MaterialTheme.typography.bodySmall, color = if (st.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }

    if (showAddMcp) {
        var nameInput by remember { mutableStateOf("") }
        var urlInput by remember { mutableStateOf("") }
        var keyInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddMcp = false },
            title = { Text("MCP Sunucusu Ekle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, label = { Text("Sunucu adı") }, placeholder = { Text("örn. Context7") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = urlInput, onValueChange = { urlInput = it }, label = { Text("MCP HTTP/SSE adresi") }, placeholder = { Text("https://mcp.context7.com/mcp") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("API Anahtarı / Bearer (opsiyonel)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = nameInput.isNotBlank() && (urlInput.trim().startsWith("http://") || urlInput.trim().startsWith("https://")),
                    onClick = {
                        val cfg = McpServerConfig(id = java.util.UUID.randomUUID().toString().take(8), name = nameInput.trim(), url = urlInput.trim(), apiKey = keyInput.trim(), enabled = true)
                        vm.saveMcpServers(servers + cfg)
                        showAddMcp = false
                    },
                ) { Text("Ekle") }
            },
            dismissButton = { TextButton(onClick = { showAddMcp = false }) { Text("İptal") } },
        )
    }
}

@Composable
private fun VoiceSubPage(settings: AppSettings, vm: SettingsViewModel) {
    SettingsCard("Sesli Okuma Motoru", Icons.Default.RecordVoiceOver) {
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
            ToggleRow("Türkçeyi cihaz sesiyle oku (daha çok ses)", settings.ttsTurkishOnDevice) { v ->
                vm.update { it.copy(ttsTurkishOnDevice = v) }
            }
            if (settings.ttsModel != TtsModel.CHATTERBOX) {
                Text("Magpie konuşmacısı", style = MaterialTheme.typography.labelLarge)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MAGPIE_SPEAKERS.forEach { name ->
                        FilterChip(selected = settings.ttsVoice == name, onClick = { vm.update { it.copy(ttsVoice = name) } }, label = { Text(name) })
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

        val usesDeviceVoice = settings.ttsEngine == TtsEngine.DEVICE || settings.ttsTurkishOnDevice
        var showDeviceVoices by remember { mutableStateOf(false) }
        if (usesDeviceVoice) {
            OutlinedButton(onClick = { vm.loadDeviceVoices(); showDeviceVoices = true }, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Cihaz sesi", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(settings.ttsDeviceVoice.ifBlank { "Varsayılan (seçmek için dokunun)" }, style = MaterialTheme.typography.bodyMedium)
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = canSpeak, onClick = { vm.speakSample(-1, "Merhaba, ben CodeMate. Bugün sana yardımcı olmak için buradayım.") }) {
                Text(if (speaking == -1L) (if (preparing) "Hazırlanıyor…" else "Durdur") else "Türkçe dene")
            }
            OutlinedButton(enabled = canSpeak, onClick = { vm.speakSample(-2, "Hello, I am CodeMate. I am here to help you today.") }) {
                Text(if (speaking == -2L) (if (preparing) "Hazırlanıyor…" else "Durdur") else "İngilizce dene")
            }
        }
        speakerError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun DataSubPage(
    vm: SettingsViewModel,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onConfirmClean: (SettingsCleanConfirm) -> Unit,
) {
    val stats = vm.storageStats
    val filesTotal = stats.attachmentBytes + stats.checkpointBytes

    SettingsCard("Yedekleme (ZIP)", Icons.Default.Backup) {
        Text(
            "Sohbetler, ekler, hafıza, kişilikler ve şablonlar tek bir ZIP dosyasına aktarılır (API anahtarları dahil edilmez).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !vm.backupBusy, onClick = onExport) { Text("Dışa aktar") }
            OutlinedButton(enabled = !vm.backupBusy, onClick = onImport) { Text("İçe aktar") }
        }
        if (vm.backupBusy) Text("İşleniyor…", style = MaterialTheme.typography.bodySmall)
        vm.backupStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
    }

    SettingsCard("Depolama & Temizlik", Icons.Default.CleaningServices) {
        Text(
            "${stats.chatCount} sohbet · ${stats.messageCount} mesaj · ${formatStorageSize(filesTotal)} ek ve yedek",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !vm.cleanupBusy && stats.chatCount > 0, onClick = { onConfirmClean(SettingsCleanConfirm.UNPINNED) }) {
                Text("Sabitlenmemişleri temizle")
            }
            OutlinedButton(enabled = !vm.cleanupBusy, onClick = { vm.cleanCacheAndOrphans() }) {
                Text("Önbellek & sahipsizler")
            }
        }
        OutlinedButton(
            enabled = !vm.cleanupBusy && stats.chatCount > 0,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            onClick = { onConfirmClean(SettingsCleanConfirm.ALL) },
        ) { Text("Tüm sohbetleri sil") }
        if (vm.cleanupBusy) Text("Temizleniyor…", style = MaterialTheme.typography.bodySmall)
        vm.cleanupStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("Hata")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }
}

// ---- Ortak Modern Ayarlar Bileşenleri ----

@Composable
private fun SettingsGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!title.isNullOrBlank()) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 58.dp, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
    )
}

@Composable
private fun SettingsIconBadge(icon: ImageVector, active: Boolean = true) {
    Surface(
        shape = CircleShape,
        color = if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.size(34.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun StatusBadge(text: String, active: Boolean) {
    Surface(
        shape = CircleShape,
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    badgeActive: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsIconBadge(icon, active = badgeText == null || badgeActive)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (badgeText != null) {
            StatusBadge(badgeText, active = badgeActive)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

/** Bir sağlayıcının anahtarını (ve özel sunucu için adresini) düzenler; bağlantıyı sınar. */
@Composable
private fun ProviderDialog(id: String, vm: SettingsViewModel, onDismiss: () -> Unit) {
    if (id == Providers.QWEN4) {
        Qwen4ProviderDialog(vm, onDismiss)
        return
    }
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
    val canTest = when {
        id == Providers.CUSTOM -> settings.customBaseUrl.isNotBlank()
        def.needsAccountId -> key.isNotBlank() && settings.cloudflareAccountId.isNotBlank()
        else -> key.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { ProviderDot(id, 12.dp); Text(def.name) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(def.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (def.needsAccountId) {
                    OutlinedTextField(
                        value = settings.cloudflareAccountId,
                        onValueChange = { v -> vm.update { it.copy(cloudflareAccountId = v.trim()) } },
                        label = { Text("Hesap kimliği (Account ID)") },
                        placeholder = { Text("Cloudflare panelinin sağ tarafında") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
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
                            "Bu adres şifresiz (http). Yalnızca yerel ağdaki sunucular için kullanın.",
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

/** Qwen4 (ev bilgisayarı): adres + anahtar, adım adım bağlantı sınaması, başlat/durdur ve otomatik kapanma. */
@Composable
private fun Qwen4ProviderDialog(vm: SettingsViewModel, onDismiss: () -> Unit) {
    val def = Providers.byId(Providers.QWEN4) ?: return
    val settings by vm.settings.collectAsStateWithLifecycle()
    val qwen4 by vm.qwen4.collectAsStateWithLifecycle()
    var showKey by remember { mutableStateOf(false) }
    val key = settings.keyFor(Providers.QWEN4)
    val configured = Providers.QWEN4 in settings.configuredProviders
    val root = remember(settings.qwen4Url) { runCatching { com.kutu.chat.data.api.Qwen4Control.root(settings.qwen4Url) }.getOrNull() }
    LaunchedEffect(configured, settings.qwen4Url, key) { if (configured) vm.pollQwen4() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { ProviderDot(def.id, 12.dp); Text(def.name) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(def.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "Bilgisayarda 'qwen4 ag' komutu adresleri ve anahtarı yazar. Dışarıdayken Tailscale adresini (100.x.x.x), " +
                        "evdeyken Wi-Fi adresini de kullanabilirsiniz. Port yazılmazsa 8091 kabul edilir.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = settings.qwen4Url,
                    onValueChange = { v -> vm.qwen4Diag = null; vm.update { it.copy(qwen4Url = v.trim()) } },
                    label = { Text("Bilgisayarın adresi") },
                    placeholder = { Text("100.64.0.5") },
                    supportingText = { if (root != null && root != settings.qwen4Url) Text("→ $root") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { v ->
                        vm.qwen4Diag = null
                        vm.update { val t = v.trim(); it.copy(providerKeys = if (t.isBlank()) it.providerKeys - Providers.QWEN4 else it.providerKeys + (Providers.QWEN4 to t)) }
                    },
                    label = { Text("API anahtarı (qwen4 ag anahtar)") },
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
                Button(onClick = vm::testQwen4, enabled = settings.qwen4Url.isNotBlank() && !vm.qwen4Testing) {
                    Text(if (vm.qwen4Testing) "Sınanıyor…" else "Bağlantıyı sına")
                }
                vm.qwen4Diag?.let { steps ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        steps.forEach { step ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    when (step.ok) { true -> "✓"; false -> "✗"; null -> "–" },
                                    color = when (step.ok) {
                                        true -> MaterialTheme.colorScheme.primary
                                        false -> MaterialTheme.colorScheme.error
                                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    fontWeight = FontWeight.Bold,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(step.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                                        color = if (step.ok == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
                                    if (step.detail.isNotBlank()) {
                                        Text(step.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                if (configured) {
                    com.kutu.chat.ui.components.Qwen4ControlPanel(
                        state = qwen4,
                        onStart = vm::startQwen4,
                        onStop = vm::stopQwen4,
                        onRefresh = vm::refreshQwen4,
                        onSetIdle = vm::setQwen4Idle,
                    )
                    Text(
                        "Sohbette model olarak 'qwen4' seçin. Model kapalıyken mesaj gönderirseniz başlatmanız önerilir.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tamam") } },
        dismissButton = {
            if (key.isNotBlank() || settings.qwen4Url.isNotBlank()) {
                TextButton(onClick = {
                    vm.qwen4Diag = null
                    vm.update { it.copy(qwen4Url = "", providerKeys = it.providerKeys - Providers.QWEN4) }
                    onDismiss()
                }) { Text("Kaldır") }
            }
        },
    )
}

@Composable
private fun SettingsCard(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsIconBadge(icon)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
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
            Text(valueText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun DeviceVoiceDialog(vm: SettingsViewModel, selected: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val voices by vm.deviceVoices.collectAsStateWithLifecycle()
    var onlyTurkish by remember { mutableStateOf(true) }
    val shown = voices.filter { !onlyTurkish || it.language.startsWith("tr") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cihaz sesi seç") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = onlyTurkish, onClick = { onlyTurkish = true }, label = { Text("Türkçe") })
                    FilterChip(selected = !onlyTurkish, onClick = { onlyTurkish = false }, label = { Text("Tüm diller") })
                }
                if (shown.isEmpty()) {
                    Text(
                        if (voices.isEmpty()) "Sesler yükleniyor… Cihazda metin okuma motoru yoksa Ayarlar > Metin okuma bölümünden kurun."
                        else "Bu dil için cihazda ses yok. Ayarlar > Metin okuma > Ses verisi bölümünden Türkçe sesleri indirin.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(shown, key = { _, v -> v.name }) { index, v ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = v.name == selected, onClick = { onSelect(v.name) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Ses ${index + 1} · " + java.util.Locale.forLanguageTag(v.language).displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    v.name + if (v.network) " · internet gerekir" else " · çevrimdışı",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = {
                                vm.previewDeviceVoice(v.name, if (v.language.startsWith("tr")) "Merhaba, ben CodeMate. Bugün sana yardımcı olmak için buradayım." else "Hello, I am CodeMate. I am here to help you today.")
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
