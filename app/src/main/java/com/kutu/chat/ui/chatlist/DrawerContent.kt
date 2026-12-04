package com.kutu.chat.ui.chatlist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kutu.chat.data.db.ChatEntity
import com.kutu.chat.ui.ChatListViewModel
import com.kutu.chat.ui.components.ConfirmDialog
import com.kutu.chat.ui.components.KutuLogo
import com.kutu.chat.ui.components.TextInputDialog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class BulkCleanAction {
    EMPTY,
    UNPINNED,
    OLDER_30,
    ALL,
    SELECTED,
}

/** Sohbetleri "Sabitlenenler / Bugün / Dün / Son 7 gün / Son 30 gün / Daha eski" başlıkları altında gruplar. */
fun groupChats(chats: List<ChatEntity>, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, List<ChatEntity>>> {
    fun label(c: ChatEntity): String {
        if (c.pinned) return "Sabitlenenler"
        val day = Instant.ofEpochMilli(c.updatedAt).atZone(zone).toLocalDate()
        val age = java.time.temporal.ChronoUnit.DAYS.between(day, today)
        return when {
            age <= 0 -> "Bugün"
            age == 1L -> "Dün"
            age <= 7 -> "Son 7 gün"
            age <= 30 -> "Son 30 gün"
            else -> "Daha eski"
        }
    }
    val order = listOf("Sabitlenenler", "Bugün", "Dün", "Son 7 gün", "Son 30 gün", "Daha eski")
    return chats.groupBy(::label).toList().sortedBy { order.indexOf(it.first) }
}

@Composable
fun DrawerContent(
    vm: ChatListViewModel,
    selectedId: Long?,
    onNewChat: () -> Unit,
    onOpenChat: (Long) -> Unit,
    onChatDeleted: (Long) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenPersonas: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSkills: () -> Unit = {},
    onChatsDeleted: (List<Long>) -> Unit = { ids -> ids.forEach(onChatDeleted) },
    onFeedback: (String) -> Unit = {},
) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<ChatEntity?>(null) }
    var deleting by remember { mutableStateOf<ChatEntity?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var cleanMenuOpen by remember { mutableStateOf(false) }
    var pendingBulkClean by remember { mutableStateOf<BulkCleanAction?>(null) }
    val groups = remember(chats) { groupChats(chats) }

    BackHandler(enabled = selectionMode) {
        selectionMode = false
        selectedIds = emptySet()
    }

    // Liste değiştiğinde artık var olmayan seçim ID'lerini ayıkla.
    LaunchedEffect(chats) {
        if (selectionMode) {
            val valid = chats.map { it.id }.toSet()
            selectedIds = selectedIds.intersect(valid)
            if (chats.isEmpty()) selectionMode = false
        }
    }

    fun finishBulkDelete(removed: List<Long>, emptyMsg: String) {
        if (removed.isEmpty()) {
            onFeedback(emptyMsg)
        } else {
            onChatsDeleted(removed)
            onFeedback("${removed.size} sohbet temizlendi.")
        }
    }

    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KutuLogo(40.dp)
                Column {
                    Text("CodeMate", style = MaterialTheme.typography.titleLarge)
                    Text("Kodlama ajanı & sohbet", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            FilledTonalButton(onClick = onNewChat, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Yeni sohbet", modifier = Modifier.padding(start = 8.dp))
            }

            TextField(
                value = query,
                onValueChange = { vm.query.value = it },
                placeholder = { Text("Sohbetlerde ara") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Default.Close, contentDescription = "Temizle") }
                    }
                },
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                ),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )

            // Toplu yönetim ve temizleme araç çubuğu
            if (chats.isNotEmpty()) {
                if (selectionMode) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "${selectedIds.size} seçili",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        onClick = {
                                            val allIds = chats.map { it.id }.toSet()
                                            selectedIds = if (selectedIds.size == allIds.size) emptySet() else allIds
                                        },
                                    ) {
                                        Text(
                                            if (selectedIds.size == chats.size) "Hiçbiri" else "Tümü",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                    TextButton(
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        onClick = {
                                            selectionMode = false
                                            selectedIds = emptySet()
                                        },
                                    ) {
                                        Text("İptal", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val unpinnedIds = remember(chats) { chats.filterNot { it.pinned }.map { it.id }.toSet() }
                                if (unpinnedIds.isNotEmpty() && unpinnedIds.size < chats.size) {
                                    TextButton(
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        onClick = { selectedIds = unpinnedIds },
                                    ) {
                                        Text("Sabitlenmemişleri seç", style = MaterialTheme.typography.labelSmall)
                                    }
                                } else {
                                    Spacer(Modifier.size(1.dp))
                                }
                                TextButton(
                                    enabled = selectedIds.isNotEmpty(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    onClick = { pendingBulkClean = BulkCleanAction.SELECTED },
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = if (selectedIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "Sil (${selectedIds.size})",
                                        modifier = Modifier.padding(start = 4.dp),
                                        color = if (selectedIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 12.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${chats.size} sohbet",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                onClick = {
                                    selectionMode = true
                                    selectedIds = emptySet()
                                },
                            ) {
                                Icon(Icons.Default.CheckBox, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text("Seç", modifier = Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
                            }
                            Box {
                                TextButton(
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    onClick = { cleanMenuOpen = true },
                                ) {
                                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Text("Temizle", modifier = Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
                                }
                                DropdownMenu(expanded = cleanMenuOpen, onDismissRequest = { cleanMenuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Boş sohbetleri temizle") },
                                        onClick = { cleanMenuOpen = false; pendingBulkClean = BulkCleanAction.EMPTY },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Sabitlenmemiş sohbetleri sil") },
                                        onClick = { cleanMenuOpen = false; pendingBulkClean = BulkCleanAction.UNPINNED },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("30 günden eski sohbetleri sil") },
                                        onClick = { cleanMenuOpen = false; pendingBulkClean = BulkCleanAction.OLDER_30 },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Tüm sohbetleri sil", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = {
                                            Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        },
                                        onClick = { cleanMenuOpen = false; pendingBulkClean = BulkCleanAction.ALL },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            LazyColumn(modifier = Modifier.weight(1f).padding(top = 4.dp)) {
                if (chats.isEmpty()) {
                    item {
                        Text(
                            if (query.isBlank()) "Henüz sohbet yok." else "Sonuç bulunamadı.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
                groups.forEach { (label, list) ->
                    item(key = "h:$label") {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 4.dp),
                        )
                    }
                    items(list, key = { it.id }) { chat ->
                        ChatRow(
                            chat = chat,
                            selected = chat.id == selectedId,
                            selectionMode = selectionMode,
                            checked = chat.id in selectedIds,
                            onClick = {
                                if (selectionMode) {
                                    selectedIds = if (chat.id in selectedIds) selectedIds - chat.id else selectedIds + chat.id
                                } else {
                                    onOpenChat(chat.id)
                                }
                            },
                            onStartSelect = {
                                selectionMode = true
                                selectedIds = setOf(chat.id)
                            },
                            onPin = { vm.togglePin(chat) },
                            onRename = { renaming = chat },
                            onDelete = { deleting = chat },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                DrawerLink(Icons.Default.School, "Beceriler (Skills)", onOpenSkills)
                DrawerLink(Icons.Default.Face, "Kişiler ve şablonlar", onOpenPersonas)
                DrawerLink(Icons.Default.Psychology, "Hafıza", onOpenMemory)
                DrawerLink(Icons.Default.Settings, "Ayarlar", onOpenSettings)
            }
        }
    }

    renaming?.let { chat ->
        TextInputDialog("Sohbeti yeniden adlandır", chat.title, "Başlık",
            onConfirm = { vm.rename(chat.id, it); renaming = null }, onDismiss = { renaming = null })
    }
    deleting?.let { chat ->
        ConfirmDialog("Sohbet silinsin mi?", "“${chat.title}” kalıcı olarak silinecek.",
            onConfirm = { vm.delete(chat.id) { onChatDeleted(chat.id) }; deleting = null }, onDismiss = { deleting = null })
    }
    pendingBulkClean?.let { action ->
        val (title, body, confirmText) = when (action) {
            BulkCleanAction.EMPTY -> Triple(
                "Boş sohbetler temizlensin mi?",
                "Hiç mesaj içermeyen tüm sohbetler silinecek.",
                "Temizle",
            )
            BulkCleanAction.UNPINNED -> {
                val count = chats.count { !it.pinned }
                Triple(
                    "Sabitlenmemiş sohbetler silinsin mi?",
                    "Sabitlenmemiş tüm sohbetler ($count adet) ve ekleri kalıcı olarak silinecek. Sabitlenen sohbetler korunacak.",
                    "Sil",
                )
            }
            BulkCleanAction.OLDER_30 -> Triple(
                "30 günden eski sohbetler silinsin mi?",
                "Son 30 gündür güncellenmeyen sabitlenmemiş sohbetler kalıcı olarak silinecek.",
                "Sil",
            )
            BulkCleanAction.ALL -> Triple(
                "Tüm sohbetler silinsin mi?",
                "Sabitlenenler dahil tüm sohbetler (${chats.size} adet), mesajlar ve ekler kalıcı olarak silinecek.",
                "Tümünü sil",
            )
            BulkCleanAction.SELECTED -> Triple(
                "Seçili sohbetler silinsin mi?",
                "Seçilen ${selectedIds.size} sohbet, mesajları ve ekleri kalıcı olarak silinecek.",
                "Sil (${selectedIds.size})",
            )
        }
        ConfirmDialog(
            title = title,
            message = body,
            confirmText = confirmText,
            onConfirm = {
                pendingBulkClean = null
                when (action) {
                    BulkCleanAction.EMPTY -> vm.deleteEmpty { finishBulkDelete(it, "Silinecek boş sohbet bulunmadı.") }
                    BulkCleanAction.UNPINNED -> vm.deleteUnpinned { finishBulkDelete(it, "Silinecek sabitlenmemiş sohbet yok.") }
                    BulkCleanAction.OLDER_30 -> vm.deleteOlder(30) { finishBulkDelete(it, "30 günden eski sohbet bulunmadı.") }
                    BulkCleanAction.ALL -> vm.deleteAll { finishBulkDelete(it, "Silinecek sohbet yok.") }
                    BulkCleanAction.SELECTED -> {
                        val ids = selectedIds
                        selectionMode = false
                        selectedIds = emptySet()
                        vm.deleteSelected(ids) { finishBulkDelete(it, "Seçili sohbet yok.") }
                    }
                }
            },
            onDismiss = { pendingBulkClean = null },
        )
    }
}

@Composable
private fun DrawerLink(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    NavigationDrawerItem(
        icon = { Icon(icon, contentDescription = null) },
        label = { Text(label) },
        selected = false,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: ChatEntity,
    selected: Boolean,
    selectionMode: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
    onStartSelect: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val bg = when {
        selectionMode && checked -> MaterialTheme.colorScheme.secondaryContainer
        !selectionMode && selected -> MaterialTheme.colorScheme.primaryContainer
        else -> Color.Transparent
    }
    val fg = when {
        selectionMode && checked -> MaterialTheme.colorScheme.onSecondaryContainer
        !selectionMode && selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 1.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(bg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { if (selectionMode) onClick() else menu = true },
            )
            .padding(start = if (selectionMode) 4.dp else 16.dp, end = if (selectionMode) 12.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(checked = checked, onCheckedChange = { onClick() })
        }
        if (chat.pinned) {
            Icon(Icons.Default.PushPin, contentDescription = "Sabit", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            Box(modifier = Modifier.size(6.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(
                chat.title,
                style = MaterialTheme.typography.bodyLarge,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chat.workspaceUri.isNotBlank()) {
                Text(
                    "📁 ${chat.workspaceName.ifBlank { "Proje" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!selectionMode) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreHoriz, contentDescription = "Seçenekler", tint = fg.copy(alpha = 0.6f), modifier = Modifier.size(20.dp)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (chat.pinned) "Sabitlemeyi kaldır" else "Sabitle") }, onClick = { menu = false; onPin() })
                    DropdownMenuItem(text = { Text("Yeniden adlandır") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Çoklu seçim") }, onClick = { menu = false; onStartSelect() })
                    DropdownMenuItem(text = { Text("Sil", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
