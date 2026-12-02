package com.kutu.chat.ui.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kutu.chat.data.github.GitHubApi
import com.kutu.chat.data.github.GitHubBranch
import com.kutu.chat.data.github.GitHubRepo
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.github.GitLocalStatus
import com.kutu.chat.data.github.WorkspaceGitLink
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceManager
import com.kutu.chat.ui.theme.LocalDarkTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubSyncSheet(
    workspaceUri: String,
    workspaceName: String,
    chatId: Long,
    githubToken: String,
    githubUser: String,
    githubSync: GitHubSyncManager,
    workspaces: WorkspaceManager,
    checkpoints: CheckpointStore,
    onSynced: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dark = LocalDarkTheme.current
    val addColor = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val modColor = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309)
    val delColor = if (dark) Color(0xFFF87171) else Color(0xFFB91C1C)

    var link by remember(workspaceUri) { mutableStateOf(githubSync.getLink(workspaceUri)) }
    var status by remember { mutableStateOf<GitLocalStatus?>(null) }
    var branches by remember { mutableStateOf<List<GitHubBranch>>(emptyList()) }
    var repos by remember { mutableStateOf<List<GitHubRepo>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var conflicts by remember { mutableStateOf<List<String>>(emptyList()) }

    // Bağlama formu
    var repoInput by remember { mutableStateOf("") }
    var branchInput by remember { mutableStateOf("main") }

    // Push ve yeni dal formu
    var commitMsg by remember { mutableStateOf("") }
    var showNewBranch by remember { mutableStateOf(false) }
    var newBranchName by remember { mutableStateOf("") }

    fun refreshStatusAndBranches(currentLink: WorkspaceGitLink? = link) {
        val l = currentLink ?: return
        scope.launch {
            busy = true
            error = null
            runCatching {
                val backend = workspaces.open(workspaceUri)
                githubSync.status(workspaceUri, backend)
            }.onSuccess { status = it }
                .onFailure { error = it.message }
            runCatching {
                githubSync.api.listBranches(githubToken, l.owner, l.repo)
            }.onSuccess { branches = it }
            busy = false
        }
    }

    LaunchedEffect(workspaceUri, link?.fullName, link?.branch) {
        if (link != null) {
            refreshStatusAndBranches(link)
        } else if (githubToken.isNotBlank()) {
            runCatching { githubSync.api.listRepos(githubToken) }.onSuccess { repos = it }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.CloudSync, null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text("GitHub Senkronizasyonu", style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (githubUser.isNotBlank()) "Bağlı hesap: @$githubUser · Proje: $workspaceName"
                        else if (githubToken.isNotBlank()) "GitHub token kayıtlı · Proje: $workspaceName"
                        else "Token yok (yalnızca herkese açık repolar okunabilir)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (link != null) {
                    IconButton(onClick = { refreshStatusAndBranches() }, enabled = !busy) {
                        Icon(Icons.Default.Refresh, contentDescription = "Yenile")
                    }
                }
            }

            if (githubToken.isBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Push yapmak ve özel depoları görmek için Ayarlar'dan GitHub Token ekleyin.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onDismiss(); onOpenSettings() }) {
                            Icon(Icons.Default.Settings, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Ayarlar")
                        }
                    }
                }
            }

            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("GitHub ile iletişim kuruluyor…", style = MaterialTheme.typography.bodySmall)
                }
            }

            message?.let {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                    Text(it, color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp))
                }
            }
            error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(it, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp))
                }
            }

            val activeLink = link
            if (activeLink == null) {
                // Henüz GitHub reposuna bağlı değil: bağlama ekranı
                OutlinedTextField(
                    value = repoInput,
                    onValueChange = { repoInput = it },
                    label = { Text("GitHub deposu (sahip/depo veya URL)") },
                    placeholder = { Text("AdemAkkush/Kutu") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = branchInput,
                    onValueChange = { branchInput = it },
                    label = { Text("Dal (branch)") },
                    placeholder = { Text("main veya ccr-…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && repoInput.isNotBlank() && branchInput.isNotBlank(),
                        onClick = {
                            val parsed = GitHubApi.parseOwnerRepo(repoInput)
                            if (parsed == null) {
                                error = "Geçerli bir 'sahip/depo' formatı girin (örn. AdemAkkush/Kutu)."
                                return@Button
                            }
                            scope.launch {
                                busy = true; error = null; message = null; conflicts = emptyList()
                                runCatching {
                                    val l = githubSync.linkWorkspace(workspaceUri, parsed.first, parsed.second, branchInput.trim())
                                    link = l
                                    val backend = workspaces.open(workspaceUri)
                                    val res = githubSync.pull(workspaceUri, backend, githubToken, chatId = chatId, checkpoints = checkpoints)
                                    link = githubSync.getLink(workspaceUri)
                                    res
                                }.onSuccess { res ->
                                    conflicts = res.conflicts
                                    message = res.summary
                                    onSynced()
                                    refreshStatusAndBranches()
                                }.onFailure { error = it.message }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Bağla ve Çek")
                    }
                    OutlinedButton(
                        enabled = !busy && repoInput.isNotBlank() && branchInput.isNotBlank(),
                        onClick = {
                            val parsed = GitHubApi.parseOwnerRepo(repoInput)
                            if (parsed == null) {
                                error = "Geçerli bir 'sahip/depo' formatı girin."
                                return@OutlinedButton
                            }
                            link = githubSync.linkWorkspace(workspaceUri, parsed.first, parsed.second, branchInput.trim())
                            onSynced()
                            refreshStatusAndBranches()
                        },
                    ) { Text("Sadece bağla") }
                }

                if (repos.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Depolarınız", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    repos.take(12).forEach { r ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable {
                                repoInput = r.fullName
                                branchInput = r.defaultBranch
                            },
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Text(r.fullName + if (r.private) " 🔒" else "", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Varsayılan dal: ${r.defaultBranch}" + (r.description?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else {
                // Bağlı repo: bilgi + dal seçimi + durum + Pull & Push
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(activeLink.fullName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Dal: ${activeLink.branch}" + if (activeLink.shortSha.isNotBlank()) " · ${activeLink.shortSha}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(
                            onClick = {
                                githubSync.unlink(workspaceUri)
                                link = null
                                status = null
                                branches = emptyList()
                                onSynced()
                            },
                        ) {
                            Icon(Icons.Default.LinkOff, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Ayır")
                        }
                    }
                }

                // Dallar
                if (branches.isNotEmpty() || githubToken.isNotBlank()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        branches.forEach { b ->
                            FilterChip(
                                selected = b.name == activeLink.branch,
                                enabled = !busy,
                                onClick = {
                                    if (b.name == activeLink.branch) return@FilterChip
                                    scope.launch {
                                        busy = true; error = null; message = null; conflicts = emptyList()
                                        runCatching {
                                            val backend = workspaces.open(workspaceUri)
                                            githubSync.switchOrCreateBranch(
                                                workspaceUri, backend, githubToken, b.name,
                                                createNew = false, chatId = chatId, checkpoints = checkpoints,
                                            )
                                        }.onSuccess { res ->
                                            link = githubSync.getLink(workspaceUri)
                                            conflicts = res.conflicts
                                            message = "Dal değiştirildi (${b.name}): ${res.summary}"
                                            onSynced()
                                            refreshStatusAndBranches()
                                        }.onFailure { error = it.message }
                                        busy = false
                                    }
                                },
                                label = { Text(b.name) },
                            )
                        }
                        if (githubToken.isNotBlank()) {
                            FilterChip(
                                selected = showNewBranch,
                                onClick = { showNewBranch = !showNewBranch },
                                leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Yeni dal") },
                            )
                        }
                    }
                }

                if (showNewBranch) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newBranchName,
                            onValueChange = { newBranchName = it },
                            label = { Text("Yeni dal adı") },
                            placeholder = { Text("feat/yeni-ozellik") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            enabled = !busy && newBranchName.isNotBlank(),
                            onClick = {
                                val target = newBranchName.trim()
                                scope.launch {
                                    busy = true; error = null; message = null
                                    runCatching {
                                        val backend = workspaces.open(workspaceUri)
                                        githubSync.switchOrCreateBranch(workspaceUri, backend, githubToken, target, createNew = true)
                                    }.onSuccess {
                                        link = githubSync.getLink(workspaceUri)
                                        newBranchName = ""
                                        showNewBranch = false
                                        message = "Yeni dal oluşturuldu: $target"
                                        onSynced()
                                        refreshStatusAndBranches()
                                    }.onFailure { error = it.message }
                                    busy = false
                                }
                            },
                        ) { Text("Oluştur") }
                    }
                }

                // Çek (Pull) düğmesi
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true; error = null; message = null; conflicts = emptyList()
                                runCatching {
                                    val backend = workspaces.open(workspaceUri)
                                    githubSync.pull(workspaceUri, backend, githubToken, chatId = chatId, checkpoints = checkpoints, force = false)
                                }.onSuccess { res ->
                                    link = githubSync.getLink(workspaceUri)
                                    conflicts = res.conflicts
                                    message = res.summary
                                    onSynced()
                                    refreshStatusAndBranches()
                                }.onFailure { error = it.message }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Güncellemeleri Çek (Pull)")
                    }
                }

                if (conflicts.isNotEmpty()) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true; error = null; message = null
                                runCatching {
                                    val backend = workspaces.open(workspaceUri)
                                    githubSync.pull(workspaceUri, backend, githubToken, chatId = chatId, checkpoints = checkpoints, force = true)
                                }.onSuccess { res ->
                                    link = githubSync.getLink(workspaceUri)
                                    conflicts = emptyList()
                                    message = "Zorla çekildi (eski kopyalar yedeğe alındı): ${res.summary}"
                                    onSynced()
                                    refreshStatusAndBranches()
                                }.onFailure { error = it.message }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Çakışmaların üzerine yaz (Zorla Pull)") }
                }

                HorizontalDivider()

                // Yerel değişiklikler (git status) + Commit & Push
                val st = status
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (st == null) "Yerel değişiklikler taranıyor…"
                            else if (st.isClean) "Yerel değişiklik yok (temiz)"
                            else "Yerel değişiklikler (${st.totalChanges} dosya)",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (st != null && !st.isClean) {
                            st.added.take(15).forEach { p ->
                                Text("+ $p", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = addColor)
                            }
                            st.modified.take(15).forEach { p ->
                                Text("~ $p", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = modColor)
                            }
                            st.deleted.take(15).forEach { p ->
                                Text("- $p", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = delColor)
                            }
                            val extra = st.totalChanges - (minOf(15, st.added.size) + minOf(15, st.modified.size) + minOf(15, st.deleted.size))
                            if (extra > 0) {
                                Text("… ve $extra dosya daha", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = commitMsg,
                    onValueChange = { commitMsg = it },
                    label = { Text("Commit mesajı") },
                    placeholder = { Text("örn. Yeni özellik eklendi") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = !busy && st != null && !st.isClean && githubToken.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busy = true; error = null; message = null
                            runCatching {
                                val backend = workspaces.open(workspaceUri)
                                githubSync.push(workspaceUri, backend, githubToken, commitMsg.ifBlank { "Kutu üzerinden güncelleme" })
                            }.onSuccess { res ->
                                link = githubSync.getLink(workspaceUri)
                                commitMsg = ""
                                message = res.summary
                                onSynced()
                                refreshStatusAndBranches()
                            }.onFailure { error = it.message }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Commit & Push (${activeLink.branch})")
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
