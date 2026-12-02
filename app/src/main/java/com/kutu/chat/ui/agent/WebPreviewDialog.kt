package com.kutu.chat.ui.agent

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kutu.chat.domain.agent.WebPreviewData

/**
 * Kodlama ajanının ürettiği HTML/CSS/JS sayfalarını veya Termux'ta çalışan yerel web sunucularını
 * (`http://127.0.0.1:...`) Kutu içinde canlı olarak önizleyen tam ekran WebView penceresi.
 * JS konsol çıktılarını ve hatalarını alt şeritte yakalar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebPreviewDialog(
    preview: WebPreviewData,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val consoleLogs = remember(preview) { mutableStateListOf<Pair<Boolean, String>>() }
    var showConsole by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val errorCount = consoleLogs.count { it.first }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Kapat")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                preview.title.ifBlank { "Web Önizleme" },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (preview.url.isNotBlank()) {
                                Text(
                                    preview.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showConsole = !showConsole }) {
                            Icon(
                                Icons.Default.BugReport,
                                contentDescription = "JS Konsolu",
                                tint = if (errorCount > 0) MaterialTheme.colorScheme.error
                                else if (showConsole) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            consoleLogs.clear()
                            webViewRef?.reload()
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Yenile")
                        }
                        if (preview.url.startsWith("http://") || preview.url.startsWith("https://")) {
                            IconButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preview.url)))
                                }
                            }) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Tarayıcıda aç")
                            }
                        }
                    },
                )
            },
        ) { inner ->
            Column(modifier = Modifier.fillMaxSize().padding(inner)) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                webViewClient = WebViewClient()
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                                        val isErr = msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                                        val line = "[${msg.messageLevel().name}] ${msg.message()} (L${msg.lineNumber()})"
                                        if (consoleLogs.size > 100) consoleLogs.removeAt(0)
                                        consoleLogs.add(isErr to line)
                                        if (isErr) showConsole = true
                                        return true
                                    }
                                }
                                if (preview.html.isNotBlank()) {
                                    val base = preview.url.ifBlank { "https://kutu.local/" }
                                    loadDataWithBaseURL(base, preview.html, "text/html", "UTF-8", null)
                                } else if (preview.url.isNotBlank()) {
                                    loadUrl(preview.url)
                                }
                                webViewRef = this
                            }
                        },
                    )
                }

                AnimatedVisibility(visible = showConsole) {
                    Surface(
                        color = Color(0xFF12161F),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(color = Color(0xFF2D3548))
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "JS Konsolu (${consoleLogs.size})" + if (errorCount > 0) " · $errorCount hata" else "",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (errorCount > 0) Color(0xFFF87171) else Color(0xFF9CA3AF),
                                )
                                IconButton(onClick = { showConsole = false }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Konsolu gizle", tint = Color(0xFF9CA3AF), modifier = Modifier.size(16.dp))
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp, max = 160.dp)
                                    .verticalScroll(rememberScrollState())
                                    .background(Color(0xFF0C0F16))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                if (consoleLogs.isEmpty()) {
                                    Text(
                                        "Konsol çıktısı yok.",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = Color(0xFF6B7280),
                                    )
                                } else {
                                    consoleLogs.forEach { (isErr, line) ->
                                        Text(
                                            line,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = if (isErr) Color(0xFFFCA5A5) else Color(0xFFD1D5DB),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
