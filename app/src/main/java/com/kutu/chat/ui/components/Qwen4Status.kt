package com.kutu.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kutu.chat.data.Qwen4State
import com.kutu.chat.data.api.Qwen4Control
import com.kutu.chat.data.api.Qwen4Phase

private val GREEN = Color(0xFF3FB950)
private val RED = Color(0xFFE5534B)
private val AMBER = Color(0xFFD29922)
private val GREY = Color(0xFF8E8E93)

fun qwen4Color(state: Qwen4State): Color = when {
    state.busy -> AMBER
    state.phase == Qwen4Phase.ON -> GREEN
    state.phase == Qwen4Phase.OFF -> RED
    else -> GREY
}

fun qwen4Label(state: Qwen4State): String = when {
    state.sending -> "Gönderiliyor…"
    state.phase == Qwen4Phase.STARTING -> "Başlatılıyor…"
    state.phase == Qwen4Phase.STOPPING -> "Kapatılıyor…"
    state.phase == Qwen4Phase.ON -> if (state.status?.uncensored == true) "Açık (sansürsüz)" else "Açık"
    state.phase == Qwen4Phase.OFF -> "Kapalı"
    state.phase == Qwen4Phase.UNREACHABLE -> "Ulaşılamıyor"
    else -> "Denetleniyor…"
}

@Composable
fun Qwen4Dot(state: Qwen4State, size: Dp = 8.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(qwen4Color(state)))
}

/** Sohbet üst çubuğu için: durum çipi + dokununca başlat/durdur menüsü. */
@Composable
fun Qwen4StatusChip(
    state: Qwen4State,
    onStart: (uncensored: Boolean) -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.clip(CircleShape).clickable { open = true; onRefresh() },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (state.busy) CircularProgressIndicator(modifier = Modifier.size(8.dp), strokeWidth = 1.5.dp, color = AMBER)
                else Qwen4Dot(state, 7.dp)
                Text(qwen4Label(state), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                state.status?.let(Qwen4Control::describe) ?: qwen4Label(state),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            HorizontalDivider()
            val on = state.phase == Qwen4Phase.ON
            if (!on || state.status?.uncensored == true) {
                DropdownMenuItem(text = { Text("Başlat") }, enabled = !state.busy, onClick = { open = false; onStart(false) })
            }
            if (!on || state.status?.uncensored != true) {
                DropdownMenuItem(text = { Text(if (on) "Sansürsüze geç" else "Başlat (sansürsüz)") }, enabled = !state.busy, onClick = { open = false; onStart(true) })
            }
            DropdownMenuItem(
                text = { Text("Durdur (enerji tasarrufu)", color = if (on) MaterialTheme.colorScheme.error else Color.Unspecified) },
                enabled = on && !state.busy,
                onClick = { open = false; onStop() },
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Qwen4 ayarları") }, onClick = { open = false; onOpenSettings() })
        }
    }
}

/** Model seçici ve ayarlar için: durum, başlat/durdur ve (isteğe bağlı) otomatik kapanma süresi. */
@Composable
fun Qwen4ControlPanel(
    state: Qwen4State,
    onStart: (uncensored: Boolean) -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onSetIdle: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.busy) CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = AMBER)
                else Qwen4Dot(state, 12.dp)
                Column(Modifier.weight(1f)) {
                    Text("Qwen4 · ${qwen4Label(state)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    state.status?.takeIf { state.phase == Qwen4Phase.ON }?.let {
                        Text(Qwen4Control.describe(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Durumu yenile", modifier = Modifier.size(18.dp))
                }
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val on = state.phase == Qwen4Phase.ON
                if (on) {
                    Button(onClick = onStop, enabled = !state.busy) {
                        Icon(Icons.Default.PowerSettingsNew, null, modifier = Modifier.size(16.dp)); Text("  Durdur")
                    }
                    OutlinedButton(onClick = { onStart(state.status?.uncensored != true) }, enabled = !state.busy) {
                        Text(if (state.status?.uncensored == true) "Normale geç" else "Sansürsüze geç")
                    }
                } else {
                    Button(onClick = { onStart(false) }, enabled = !state.busy && state.phase != Qwen4Phase.UNREACHABLE) { Text("Başlat") }
                    OutlinedButton(onClick = { onStart(true) }, enabled = !state.busy && state.phase != Qwen4Phase.UNREACHABLE) { Text("Sansürsüz") }
                }
            }
            if (onSetIdle != null && state.status != null) {
                val current = state.status.idleMinutes
                Text("Boşta kalınca otomatik kapat (uygulamadan başlatılan model için):", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Kapalı", 5 to "5 dk", 15 to "15 dk", 30 to "30 dk", 60 to "1 sa").forEach { (m, label) ->
                        FilterChip(selected = current == m, onClick = { onSetIdle(m) }, enabled = !state.sending, label = { Text(label) })
                    }
                }
            }
        }
    }
}
