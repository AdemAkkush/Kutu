package com.kutu.chat.ui.skills

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kutu.chat.domain.agent.OnlineSkillHit
import com.kutu.chat.domain.agent.SkillEntry
import com.kutu.chat.domain.agent.SkillScope
import com.kutu.chat.ui.SkillsViewModel
import com.kutu.chat.ui.components.ConfirmDialog

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SkillsScreen(
    vm: SkillsViewModel,
    workspaceUri: String,
    workspaceName: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(workspaceUri) { vm.load(workspaceUri) }

    var tab by remember { mutableIntStateOf(vm.session.skillsTab) } // 0 = Kurulu, 1 = Keşfet & Ekle
    var query by remember { mutableStateOf(vm.session.skillsQuery) }
    var viewingSkill by remember { mutableStateOf<SkillEntry?>(null) }
    var deletingSkill by remember { mutableStateOf<SkillEntry?>(null) }
    var showCreate by remember { mutableStateOf(false) }

    val hasWorkspace = workspaceUri.isNotBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Beceriler (SKILL.md)")
                        if (hasWorkspace) {
                            Text(
                                "Proje: ${workspaceName.ifBlank { "Bağlı klasör" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }) {
                Icon(Icons.Default.Add, contentDescription = "Özel skill oluştur")
            }
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val tabs = listOf("Kurulu (${vm.installed.size})", "Keşfet & Ekle")
                tabs.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = tab == idx,
                        onClick = {
                            tab = idx
                            vm.session.skillsTab = idx
                        },
                        shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                    ) { Text(label) }
                }
            }

            if (vm.detectedStack.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Algılanan yığın:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    vm.detectedStack.forEach { tech ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                tech,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            vm.status?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (msg.startsWith("Hata")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (msg.startsWith("Hata")) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            if (tab == 0) {
                if (vm.loading && vm.installed.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (vm.installed.isEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Henüz kurulu skill yok", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "SKILL.md dosyaları ajana Android, React, FastAPI, Test, Güvenlik gibi konularda kanıtlanmış uzman kuralları kazandırır. " +
                                    "“Keşfet & Ekle” sekmesinden tek dokunuşla projeye veya global kütüphaneye ekleyebilirsin.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = { tab = 1 }) { Text("Keşfet & Ekle'ye git") }
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 84.dp),
                    ) {
                        items(vm.installed, key = { "${it.scope}:${it.name}" }) { skill ->
                            InstalledSkillCard(
                                skill = skill,
                                onToggle = { vm.toggleEnabled(skill) },
                                onView = { viewingSkill = skill },
                                onDelete = { deletingSkill = skill },
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            vm.session.skillsQuery = it
                        },
                        placeholder = { Text("Skill ara (örn. compose, fastapi, docker…)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = !vm.searching,
                        onClick = { vm.search(query) },
                    ) {
                        if (vm.searching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Search, contentDescription = "Ara", modifier = Modifier.size(18.dp))
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 84.dp),
                ) {
                    items(vm.searchResults, key = { "${it.source}:${it.repo}:${it.path}:${it.name}" }) { hit ->
                        val alreadyInProject = vm.installed.any { it.name.equals(hit.name, ignoreCase = true) && it.scope == SkillScope.PROJECT }
                        val alreadyGlobal = vm.installed.any { it.name.equals(hit.name, ignoreCase = true) && it.scope == SkillScope.GLOBAL }
                        DiscoverSkillCard(
                            hit = hit,
                            hasWorkspace = hasWorkspace,
                            alreadyInProject = alreadyInProject,
                            alreadyGlobal = alreadyGlobal,
                            busy = vm.loading,
                            onInstallProject = { vm.installHit(hit, toProject = true) },
                            onInstallGlobal = { vm.installHit(hit, toProject = false) },
                        )
                    }
                }
            }
        }
    }

    viewingSkill?.let { s ->
        AlertDialog(
            onDismissRequest = { viewingSkill = null },
            title = { Text(s.name) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(s.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (s.path.isNotBlank()) {
                        Text(s.path, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(s.instructions, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { viewingSkill = null }) { Text("Kapat") } },
        )
    }

    deletingSkill?.let { s ->
        ConfirmDialog(
            title = "Skill silinsin mi?",
            message = "“${s.name}” (${if (s.scope == SkillScope.PROJECT) s.path else "Global"}) kalıcı olarak silinecek.",
            confirmText = "Sil",
            onConfirm = { vm.delete(s); deletingSkill = null },
            onDismiss = { deletingSkill = null },
        )
    }

    if (showCreate) {
        CreateSkillDialog(
            hasWorkspace = hasWorkspace,
            onCreate = { name, desc, body, toProject ->
                vm.createCustom(name, desc, body, toProject)
                showCreate = false
            },
            onDismiss = { showCreate = false },
        )
    }
}

@Composable
private fun InstalledSkillCard(
    skill: SkillEntry,
    onToggle: () -> Unit,
    onView: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onView),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    if (skill.scope == SkillScope.PROJECT) Icons.Default.FolderOpen else Icons.Default.Public,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(skill.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (skill.scope == SkillScope.PROJECT) "Proje · ${skill.path}" else "Global (tüm projeler)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(checked = skill.enabled, onCheckedChange = { onToggle() })
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Sil", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                }
            }
            Text(skill.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DiscoverSkillCard(
    hit: OnlineSkillHit,
    hasWorkspace: Boolean,
    alreadyInProject: Boolean,
    alreadyGlobal: Boolean,
    busy: Boolean,
    onInstallProject: () -> Unit,
    onInstallGlobal: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.School, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(hit.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val srcLabel = if (hit.source == "curated") "Yerleşik CodeMate kataloğu (çevrimdışı hazır)" else "${hit.repo} · ${hit.path}" + if (hit.stars > 0) " · ★${hit.stars}" else ""
                    Text(srcLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(hit.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasWorkspace) {
                    FilledTonalButton(
                        enabled = !busy && !alreadyInProject,
                        onClick = onInstallProject,
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(if (alreadyInProject) "Projede kurulu" else "Projeye ekle")
                    }
                }
                OutlinedButton(
                    enabled = !busy && !alreadyGlobal,
                    onClick = onInstallGlobal,
                ) {
                    Text(if (alreadyGlobal) "Globalde kurulu" else "Global ekle")
                }
            }
        }
    }
}

@Composable
private fun CreateSkillDialog(
    hasWorkspace: Boolean,
    onCreate: (name: String, desc: String, instructions: String, toProject: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var toProject by remember { mutableStateOf(hasWorkspace) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Yeni SKILL.md oluştur") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Skill adı (slug)") },
                    placeholder = { Text("örn. compose-animasyon") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Kısa açıklama") },
                    placeholder = { Text("Ajan bu skill'i ne zaman kullanmalı?") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Talimatlar (Markdown)") },
                    placeholder = { Text("# Kurallar\n- ...") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasWorkspace) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(if (toProject) "Konum: Proje (.kutu/skills/)" else "Konum: Global (tüm projeler)", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = toProject, onCheckedChange = { toProject = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && body.isNotBlank(),
                onClick = { onCreate(name, desc, body, toProject) },
            ) { Text("Kaydet") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("İptal") } },
    )
}
