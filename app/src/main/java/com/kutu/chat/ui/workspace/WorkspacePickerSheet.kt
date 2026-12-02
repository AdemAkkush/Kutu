package com.kutu.chat.ui.workspace

import android.os.Environment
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kutu.chat.data.github.GitHubApi
import com.kutu.chat.data.github.GitHubBranch
import com.kutu.chat.data.github.GitHubRepo
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.ProjectTemplate
import com.kutu.chat.data.workspace.WorkspaceKind
import com.kutu.chat.data.workspace.WorkspaceRef
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspacePickerSheet(
    currentUri: String,
    internalProjects: List<WorkspaceRef>,
    recentWorkspaces: List<WorkspaceRef>,
    hasAllFilesAccess: Boolean,
    error: String?,
    githubToken: String = "",
    githubUser: String = "",
    githubSync: GitHubSyncManager? = null,
    cloningGitHub: Boolean = false,
    onSelectWorkspace: (WorkspaceRef) -> Unit,
    onCreateInternal: (String, ProjectTemplate) -> Unit,
    onCloneGitHub: (owner: String, repo: String, branch: String) -> Unit = { _, _, _ -> },
    onOpenGitHubSettings: () -> Unit = {},
    onDeleteInternal: (WorkspaceRef) -> Unit,
    onPickSafFolder: () -> Unit,
    onOpenDirectPath: (String) -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onDetach: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var showCreate by remember { mutableStateOf(false) }
    var showClone by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(ProjectTemplate.KOTLIN) }
    var cloneRepoInput by remember { mutableStateOf("") }
    var cloneBranchInput by remember { mutableStateOf("main") }
    var cloneError by remember { mutableStateOf<String?>(null) }
    var repoQuery by remember { mutableStateOf("") }
    var privateOnly by remember { mutableStateOf(false) }
    var loadingRepos by remember { mutableStateOf(false) }
    var userRepos by remember { mutableStateOf<List<GitHubRepo>>(emptyList()) }
    var repoBranches by remember { mutableStateOf<List<GitHubBranch>>(emptyList()) }
    var showDirectInput by remember { mutableStateOf(false) }
    var directPath by remember {
        mutableStateOf(
            runCatching { Environment.getExternalStorageDirectory().absolutePath + "/Documents" }.getOrDefault("/storage/emulated/0/Documents"),
        )
    }

    LaunchedEffect(showClone, githubToken) {
        if (showClone && githubToken.isNotBlank() && githubSync != null && userRepos.isEmpty()) {
            loadingRepos = true
            runCatching { githubSync.api.listRepos(githubToken) }
                .onSuccess { userRepos = it }
                .onFailure { cloneError = it.message }
            loadingRepos = false
        }
    }

    fun loadBranchesFor(fullName: String) {
        val parsed = GitHubApi.parseOwnerRepo(fullName) ?: return
        val sync = githubSync ?: return
        scope.launch {
            runCatching { sync.api.listBranches(githubToken, parsed.first, parsed.second) }
                .onSuccess { repoBranches = it }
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Çalışma Alanı (Kodlama Ajanı)", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Bir proje klasörü bağlayın; ajan telefondaki dosyaları okuyabilir, düzenleyebilir ve komut çalıştırabilir.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (currentUri.isNotBlank()) {
                    TextButton(onClick = { onDetach(); onDismiss() }) {
                        Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Ayır")
                    }
                }
            }

            val visibleError = cloneError ?: error
            if (!visibleError.isNullOrBlank()) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(
                        visibleError,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                    )
                }
            }

            // Hızlı aksiyonlar: Yeni proje / GitHub'dan klonla / Android Klasör Seçici (SAF)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { showCreate = !showCreate; showClone = false; showDirectInput = false },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Yeni proje")
                }
                OutlinedButton(
                    onClick = onPickSafFolder,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Klasör seç (SAF)")
                }
            }

            FilledTonalButton(
                onClick = { showClone = !showClone; showCreate = false; showDirectInput = false },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("GitHub'dan klonla (özel + açık depolar)")
            }

            if (showClone) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("GitHub deposunu telefona klonla", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (githubUser.isNotBlank()) "Bağlı hesap: @$githubUser"
                                    else if (githubToken.isNotBlank()) "GitHub token bağlı"
                                    else "Özel (private) depolarınız için GitHub hesabınızı bağlayın.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (githubToken.isBlank()) {
                                TextButton(onClick = { onDismiss(); onOpenGitHubSettings() }) { Text("Hesap bağla") }
                            }
                        }

                        if (loadingRepos) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text("Depolarınız yükleniyor…", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        if (userRepos.isNotEmpty()) {
                            OutlinedTextField(
                                value = repoQuery,
                                onValueChange = { repoQuery = it },
                                label = { Text("Depolarınızda ara (${userRepos.size} repo)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val privateCount = remember(userRepos) { userRepos.count { it.private } }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = !privateOnly,
                                    onClick = { privateOnly = false },
                                    label = { Text("Tümü (${userRepos.size})") },
                                )
                                FilterChip(
                                    selected = privateOnly,
                                    onClick = { privateOnly = true },
                                    label = { Text("🔒 Özel ($privateCount)") },
                                )
                            }
                            val filtered = remember(userRepos, repoQuery, privateOnly) {
                                val q = repoQuery.trim()
                                userRepos.filter { r ->
                                    (!privateOnly || r.private) &&
                                        (q.isEmpty() || r.fullName.contains(q, ignoreCase = true) || r.description.orEmpty().contains(q, ignoreCase = true))
                                }.take(20)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                filtered.forEach { r ->
                                    val isSelected = cloneRepoInput.equals(r.fullName, ignoreCase = true)
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable {
                                            cloneRepoInput = r.fullName
                                            cloneBranchInput = r.defaultBranch
                                            cloneError = null
                                            repoBranches = emptyList()
                                            loadBranchesFor(r.fullName)
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    (if (r.private) "🔒 " else "") + r.fullName,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    "Dal: ${r.defaultBranch}" + (r.description?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (isSelected) Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = cloneRepoInput,
                            onValueChange = { cloneRepoInput = it; cloneError = null },
                            label = { Text("Depo (sahip/depo veya URL)") },
                            placeholder = { Text("AdemAkkush/ozel-repo") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = cloneBranchInput,
                            onValueChange = { cloneBranchInput = it },
                            label = { Text("Dal (branch)") },
                            placeholder = { Text("main, master veya dal adı") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (repoBranches.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                repoBranches.forEach { b ->
                                    FilterChip(
                                        selected = cloneBranchInput == b.name,
                                        onClick = { cloneBranchInput = b.name },
                                        label = { Text(b.name) },
                                    )
                                }
                            }
                        }
                        if (cloningGitHub) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Depo indiriliyor…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { showClone = false }) { Text("İptal") }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                enabled = !cloningGitHub && cloneRepoInput.isNotBlank() && cloneBranchInput.isNotBlank(),
                                onClick = {
                                    val parsed = GitHubApi.parseOwnerRepo(cloneRepoInput)
                                    if (parsed == null) {
                                        cloneError = "Geçerli bir 'sahip/depo' formatı girin (örn. AdemAkkush/Kutu)."
                                    } else {
                                        cloneError = null
                                        onCloneGitHub(parsed.first, parsed.second, cloneBranchInput.trim())
                                    }
                                },
                            ) { Text("Klonla ve aç") }
                        }
                    }
                }
            }

            // Yeni uygulama içi proje formu
            if (showCreate) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Yeni uygulama içi proje (shell destekli)", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Proje adı") },
                            placeholder = { Text("örn. hesap-makinesi") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ProjectTemplate.entries.forEach { t ->
                                FilterChip(
                                    selected = template == t,
                                    onClick = { template = t },
                                    label = { Text(t.label) },
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { showCreate = false }) { Text("İptal") }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    onCreateInternal(newName.ifBlank { "yeni-proje" }, template)
                                    newName = ""
                                    showCreate = false
                                    onDismiss()
                                },
                            ) { Text("Oluştur ve aç") }
                        }
                    }
                }
            }

            // Tüm Dosyalara Erişim + Doğrudan depolama yolu kartı
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (hasAllFilesAccess) Icons.Default.SdStorage else Icons.Default.Security,
                            null,
                            tint = if (hasAllFilesAccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (hasAllFilesAccess) "Tüm Dosyalara Erişim etkin" else "Doğrudan depolama erişimi (isteğe bağlı)",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                if (hasAllFilesAccess) "Gerçek klasör yollarını (/storage/emulated/0/…) doğrudan açabilir ve shell çalıştırabilirsiniz."
                                else "SAF klasör seçici izin istemeden çalışır. Dış klasörlerde shell ve daha hızlı erişim için bu izni açabilirsiniz.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!hasAllFilesAccess) {
                            OutlinedButton(onClick = onRequestAllFilesAccess) { Text("İzin ayarını aç") }
                        } else {
                            OutlinedButton(onClick = { showDirectInput = !showDirectInput; showCreate = false }) {
                                Text(if (showDirectInput) "Gizle" else "Yol ile aç (/storage/…)")
                            }
                        }
                    }
                    if (showDirectInput && hasAllFilesAccess) {
                        OutlinedTextField(
                            value = directPath,
                            onValueChange = { directPath = it },
                            label = { Text("Klasör yolu") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Button(onClick = { onOpenDirectPath(directPath) }) { Text("Bu klasörü aç") }
                        }
                    }
                }
            }

            if (internalProjects.isNotEmpty()) {
                HorizontalDivider()
                Text("Uygulama içi projeler", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                internalProjects.forEach { ws ->
                    WorkspaceRow(
                        ref = ws,
                        selected = ws.uri == currentUri,
                        onClick = { onSelectWorkspace(ws); onDismiss() },
                        onDelete = { onDeleteInternal(ws) },
                    )
                }
            }

            val externalRecent = remember(recentWorkspaces, internalProjects) {
                val internalUris = internalProjects.map { it.uri }.toSet()
                recentWorkspaces.filterNot { it.uri in internalUris }
            }
            if (externalRecent.isNotEmpty()) {
                HorizontalDivider()
                Text("Son açılan klasörler", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                externalRecent.forEach { ws ->
                    WorkspaceRow(
                        ref = ws,
                        selected = ws.uri == currentUri,
                        onClick = { onSelectWorkspace(ws); onDismiss() },
                        onDelete = null,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun WorkspaceRow(
    ref: WorkspaceRef,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val icon = when (ref.kind) {
        WorkspaceKind.INTERNAL -> Icons.Default.PhoneAndroid
        WorkspaceKind.SAF_TREE -> Icons.Default.Folder
        WorkspaceKind.DIRECT_PATH -> Icons.Default.SdStorage
    }
    val kindLabel = when (ref.kind) {
        WorkspaceKind.INTERNAL -> "Uygulama içi · Shell destekli"
        WorkspaceKind.SAF_TREE -> "Android SAF klasörü"
        WorkspaceKind.DIRECT_PATH -> "Doğrudan yol · Shell destekli"
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(ref.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(kindLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) {
                Icon(Icons.Default.CheckCircle, "Seçili", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
            if (onDelete != null && !selected) {
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.DeleteOutline, "Sil", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
