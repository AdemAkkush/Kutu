package com.kutu.chat.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kutu.chat.AppContainer
import com.kutu.chat.data.workspace.WorkspaceRef
import com.kutu.chat.domain.agent.TermuxBgProcess
import com.kutu.chat.domain.agent.TermuxHealth
import com.kutu.chat.domain.agent.TermuxLiveCommand
import com.kutu.chat.domain.agent.TermuxPreset
import com.kutu.chat.domain.agent.TermuxPresetProgress
import com.kutu.chat.domain.agent.TermuxPresets
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Uygulama içi Termux terminali: komut çalıştırma, hazır ortam kurulumu ve arka plan süreçleri. */
class TerminalViewModel(private val c: AppContainer) : ViewModel() {
    class Entry(val id: Long, val command: String, val where: String) {
        var output by mutableStateOf("")
        var running by mutableStateOf(true)
        var exitCode by mutableStateOf<Int?>(null)
        var note by mutableStateOf("")
        var durationMs by mutableStateOf(0L)
    }

    class PresetRun {
        var running by mutableStateOf(true)
        var progress by mutableStateOf<TermuxPresetProgress?>(null)
        var exitCode by mutableStateOf<Int?>(null)
        var logs by mutableStateOf("")
    }

    val entries = mutableStateListOf<Entry>()
    val presetRuns = mutableStateMapOf<String, PresetRun>()
    var health by mutableStateOf<TermuxHealth?>(null)
        private set
    var connectionError by mutableStateOf<String?>(null)
        private set
    var processes by mutableStateOf<List<TermuxBgProcess>>(emptyList())
        private set
    var refreshing by mutableStateOf(false)
        private set
    val history = mutableStateListOf<String>()

    private var live: TermuxLiveCommand? = null
    private var runJob: Job? = null
    private val pollers = HashMap<String, Job>()

    private val url get() = c.settings.settings.value.termuxUrl
    private val token get() = c.settings.settings.value.termuxToken
    val enabled get() = c.settings.settings.value.termuxEnabled
    val mirrorEnabled get() = c.settings.settings.value.termuxMirror

    val busy get() = entries.lastOrNull()?.running == true

    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                health = c.termux.health(url, token, autoWake = true)
                connectionError = null
                processes = runCatching { c.termux.bgList(url, token, autoWake = false) }.getOrDefault(processes)
                // Uygulama kapanıp açıldıysa süren kurulumları yeniden izle.
                for (p in TermuxPresets.ALL) {
                    val id = TermuxPresets.processId(p)
                    if (processes.any { it.id == id && it.running } && id !in pollers) {
                        presetRuns.getOrPut(p.id) { PresetRun() }
                        poll(p)
                    }
                }
            } catch (e: Exception) {
                connectionError = e.message ?: "Termux köprüsüne bağlanılamadı."
            } finally {
                refreshing = false
            }
        }
    }

    fun run(command: String, workspace: WorkspaceRef?) {
        val cmd = command.trim()
        if (cmd.isEmpty() || busy) return
        if (cmd == "clear" || cmd == "temizle") { entries.clear(); return }
        history.remove(cmd); history.add(cmd)
        if (history.size > 50) history.removeAt(0)
        val useMirror = workspace != null && mirrorEnabled
        val entry = Entry(System.nanoTime(), cmd, if (useMirror) workspace!!.name else "~")
        entries.add(entry)
        if (entries.size > 60) entries.removeAt(0)
        val handle = TermuxLiveCommand()
        live = handle
        runJob = viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            val buf = StringBuilder()
            val sink: (String) -> Unit = { chunk ->
                synchronized(buf) {
                    buf.append(chunk)
                    if (buf.length > 40_000) buf.delete(0, buf.length - 30_000)
                    entry.output = buf.toString()
                }
            }
            try {
                val res = if (useMirror) {
                    val ws = workspace!!
                    val (r, report) = c.termuxMirror.runSynced(c.workspaces.open(ws.uri), ws.uri, ws.name, url, token) { root ->
                        c.termux.exec(url, token, cmd, root, 600, onOutput = sink, live = handle)
                    }
                    val s = report.summary()
                    if (report.pulled.isNotEmpty() || report.deletedInProject.isNotEmpty() || report.warnings.isNotEmpty()) entry.note = s
                    r
                } else {
                    c.termux.exec(url, token, cmd, "", 600, onOutput = sink, live = handle)
                }
                // Akış dışı (eski köprü) yanıtta çıktı yalnızca sonda gelir.
                if (buf.isEmpty()) entry.output = (res.stdout + if (res.stderr.isNotBlank()) "\n" + res.stderr else "").trimEnd()
                else if (res.stderr.contains("durduruldu")) entry.output = entry.output.trimEnd() + "\n^C"
                entry.exitCode = res.exitCode
            } catch (e: Exception) {
                entry.output = (entry.output + "\n" + (e.message ?: e.javaClass.simpleName)).trim()
                entry.exitCode = -1
                connectionError = e.message
            } finally {
                entry.durationMs = System.currentTimeMillis() - t0
                entry.running = false
                if (live === handle) live = null
            }
        }
    }

    fun stop() {
        live?.stop()
    }

    fun clear() {
        if (!busy) entries.clear()
    }

    fun installPreset(preset: TermuxPreset) {
        if (presetRuns[preset.id]?.running == true) return
        val run = PresetRun()
        presetRuns[preset.id] = run
        viewModelScope.launch {
            try {
                c.termux.bgStart(url, token, TermuxPresets.processId(preset), preset.script)
                poll(preset)
            } catch (e: Exception) {
                run.running = false
                run.exitCode = -1
                run.logs = e.message ?: "Kurulum başlatılamadı."
            }
        }
    }

    private fun poll(preset: TermuxPreset) {
        val run = presetRuns[preset.id] ?: return
        pollers[preset.id]?.cancel()
        pollers[preset.id] = viewModelScope.launch {
            var failures = 0
            while (true) {
                val info = runCatching { c.termux.bgLogs(url, token, TermuxPresets.processId(preset), tailLines = 200, autoWake = false) }.getOrNull()
                if (info == null) {
                    if (++failures > 5) { run.running = false; break }
                } else {
                    failures = 0
                    run.logs = info.logs
                    TermuxPresets.progress(info.logs)?.let { run.progress = it }
                    if (!info.running) {
                        run.running = false
                        run.exitCode = info.exitCode
                        break
                    }
                }
                delay(1500)
            }
            pollers.remove(preset.id)
            refresh()
        }
    }

    fun stopPreset(preset: TermuxPreset) = stopProcess(TermuxPresets.processId(preset))

    fun stopProcess(id: String) {
        viewModelScope.launch {
            runCatching { c.termux.bgStop(url, token, id, autoWake = false) }
            processes = runCatching { c.termux.bgList(url, token, autoWake = false) }.getOrDefault(processes)
        }
    }

    suspend fun processLogs(id: String): String =
        runCatching { c.termux.bgLogs(url, token, id, tailLines = 200, autoWake = false).logs }.getOrElse { it.message.orEmpty() }
}

private val TermBg = Color(0xFF0F131A)
private val TermText = Color(0xFFE5E7EB)
private val TermMuted = Color(0xFF8B95A7)
private val TermCyan = Color(0xFF38BDF8)
private val TermGreen = Color(0xFF4ADE80)
private val TermRed = Color(0xFFF87171)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    vm: TerminalViewModel,
    workspace: WorkspaceRef?,
    onBack: () -> Unit,
    onOpenTermuxSettings: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(Unit) { vm.refresh() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Terminal")
                        Text(
                            if (workspace != null && vm.mirrorEnabled) "Termux · ${workspace.name}" else "Termux · ana klasör",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri") } },
                actions = {
                    IconButton(onClick = vm::refresh, enabled = !vm.refreshing) { Icon(Icons.Default.Refresh, contentDescription = "Yenile") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().navigationBarsPadding().imePadding()) {
            SecondaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Komut") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Ortamlar") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Süreçler" + if (vm.processes.any { it.running }) " (${vm.processes.count { it.running }})" else "") })
            }
            ConnectionBanner(vm, onOpenTermuxSettings)
            when (tab) {
                0 -> CommandTab(vm, workspace)
                1 -> PresetsTab(vm)
                else -> ProcessesTab(vm)
            }
        }
    }
}

@Composable
private fun ConnectionBanner(vm: TerminalViewModel, onOpenTermuxSettings: () -> Unit) {
    val problem = when {
        !vm.enabled -> "Termux köprüsü kapalı."
        vm.connectionError != null -> vm.connectionError
        vm.health?.isOutdated == true -> "Termux köprüsü eski (v${vm.health?.version}); canlı çıktı için güncelleyin."
        else -> null
    } ?: return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = onOpenTermuxSettings) { Text("Ayarlar") }
        }
    }
}

@Composable
private fun CommandTab(vm: TerminalViewModel, workspace: WorkspaceRef?) {
    var input by rememberSaveable { mutableStateOf("") }
    var historyIndex by remember { mutableStateOf(-1) }
    val listState = rememberLazyListState()
    val last = vm.entries.lastOrNull()
    LaunchedEffect(vm.entries.size, last?.output?.length) {
        if (vm.entries.isNotEmpty()) listState.scrollToItem(vm.entries.size - 1, Int.MAX_VALUE / 2)
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(TermBg)) {
            if (vm.entries.isEmpty()) {
                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (workspace != null && vm.mirrorEnabled) "Komutlar projenin Termux aynasında çalışır;\ndeğişen dosyalar projeye geri yazılır."
                        else "Komutlar Termux ana klasöründe çalışır.",
                        color = TermMuted, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    val samples = if (workspace != null) listOf("ls -la", "git status", "./gradlew assembleDebug", "npm run build") else listOf("ls -la", "pkg list-installed | head", "df -h")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        samples.forEach { s ->
                            Surface(shape = RoundedCornerShape(8.dp), color = Color(0xFF1B212E), modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { input = s }) {
                                Text(s, color = TermCyan, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                        }
                    }
                }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Spacer(Modifier.size(4.dp)) }
                items(vm.entries, key = { it.id }) { e -> EntryView(e) }
                item { Spacer(Modifier.size(4.dp)) }
            }
        }
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$", color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 6.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; historyIndex = -1 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    placeholder = { Text("komut…", fontFamily = FontFamily.Monospace) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onSend = { vm.run(input, workspace); input = "" }),
                )
                if (vm.history.isNotEmpty() && !vm.busy) {
                    TextButton(onClick = {
                        historyIndex = if (historyIndex <= 0) vm.history.lastIndex else historyIndex - 1
                        input = vm.history[historyIndex]
                    }) { Text("↑", fontFamily = FontFamily.Monospace) }
                }
                if (vm.busy) {
                    IconButton(onClick = vm::stop) { Icon(Icons.Default.Stop, contentDescription = "Durdur", tint = MaterialTheme.colorScheme.error) }
                } else {
                    IconButton(onClick = { vm.run(input, workspace); input = "" }, enabled = input.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Çalıştır")
                    }
                    if (vm.entries.isNotEmpty()) {
                        IconButton(onClick = vm::clear) { Icon(Icons.Default.DeleteSweep, contentDescription = "Temizle") }
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryView(e: TerminalViewModel.Entry) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(e.where, color = TermGreen, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            Text("$ ${e.command}", color = TermCyan, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            when {
                e.running -> androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp, color = TermCyan)
                e.exitCode == 0 -> Text("✓ ${formatMs(e.durationMs)}", color = TermGreen, fontSize = 11.sp)
                else -> Text("çıkış ${e.exitCode} · ${formatMs(e.durationMs)}", color = TermRed, fontSize = 11.sp)
            }
        }
        if (e.output.isNotEmpty()) {
            val text = if (e.output.length > 12_000) "…\n" + e.output.takeLast(12_000) else e.output
            Text(
                text.trimEnd(),
                color = TermText,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            )
        }
        if (e.note.isNotBlank()) Text(e.note, color = TermMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}

private fun formatMs(ms: Long) = if (ms < 1000) "$ms ms" else String.format(java.util.Locale.US, "%.1f sn", ms / 1000.0)

@Composable
private fun PresetsTab(vm: TerminalViewModel) {
    val found = vm.health?.tools?.keys.orEmpty()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Tek dokunuşla geliştirme ortamı kur. Kurulum Termux'ta arka planda çalışır; ekrandan çıkabilirsin.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TermuxPresets.ALL.forEach { p -> PresetCard(p, found, vm.health != null, vm.presetRuns[p.id], vm) }
    }
}

@Composable
private fun PresetCard(p: TermuxPreset, found: Set<String>, known: Boolean, run: TerminalViewModel.PresetRun?, vm: TerminalViewModel) {
    val installed = known && p.isInstalled(found)
    var showLog by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (installed) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    Text("Kurulu", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (known && !installed) {
                Text("Eksik: " + p.missing(found).joinToString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (run != null) {
                val pr = run.progress
                if (run.running) {
                    if (pr != null) LinearProgressIndicator(progress = { (pr.step - 1 + 0.5f) / pr.total }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(pr?.let { "Adım ${it.step}/${it.total}: ${it.label}" } ?: "Başlatılıyor…", style = MaterialTheme.typography.labelMedium)
                } else {
                    val ok = run.exitCode == 0
                    Text(
                        if (ok) "✓ Kurulum tamamlandı" else "Kurulum başarısız (çıkış ${run.exitCode ?: "?"}) — günlüğe bakın",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (run?.running == true) {
                    OutlinedButton(onClick = { vm.stopPreset(p) }) { Text("Durdur") }
                } else if (installed) {
                    OutlinedButton(onClick = { vm.installPreset(p) }) { Text("Yeniden kur / güncelle") }
                } else {
                    Button(onClick = { vm.installPreset(p) }, enabled = vm.enabled) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Kur")
                    }
                }
                if (run != null && run.logs.isNotBlank()) {
                    TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Günlüğü gizle" else "Günlük") }
                }
            }
            if (showLog && run != null) LogBox(run.logs)
        }
    }
}

@Composable
private fun LogBox(text: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(TermBg).heightIn(max = 240.dp).verticalScroll(scroll).padding(10.dp),
    ) {
        Text(
            text.lineSequence().filterNot { it.startsWith(TermuxPresets.STEP_MARK) || it.startsWith(TermuxPresets.DONE_MARK) }.joinToString("\n").trim(),
            color = TermText, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
        )
    }
}

@Composable
private fun ProcessesTab(vm: TerminalViewModel) {
    val logs = remember { mutableStateMapOf<String, String>() }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(open) {
        val id = open ?: return@LaunchedEffect
        while (true) {
            logs[id] = vm.processLogs(id)
            delay(2000)
        }
    }
    if (vm.processes.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "Arka planda çalışan süreç yok.\nAjanın başlattığı geliştirme sunucuları ve kurulumlar burada görünür.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(vm.processes, key = { it.id }) { p ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (p.running) TermGreen else MaterialTheme.colorScheme.outline))
                        Text(p.id, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            if (p.running) "çalışıyor · pid ${p.pid}" else "bitti (${p.exitCode})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(p.command.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("set ") && !it.startsWith("echo \"##") }.orEmpty().take(120), fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { open = if (open == p.id) null else p.id }) { Text(if (open == p.id) "Günlüğü gizle" else "Günlük") }
                        if (p.running) OutlinedButton(onClick = { vm.stopProcess(p.id) }) { Text("Durdur") }
                    }
                    if (open == p.id) LogBox(logs[p.id] ?: p.logs)
                }
            }
        }
    }
}
