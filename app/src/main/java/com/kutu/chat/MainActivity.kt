package com.kutu.chat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.material3.MaterialTheme
import com.kutu.chat.ui.ChatListViewModel
import com.kutu.chat.ui.ChatViewModel
import com.kutu.chat.ui.MemoryViewModel
import com.kutu.chat.ui.PersonasViewModel
import com.kutu.chat.ui.SettingsViewModel
import com.kutu.chat.ui.SkillsViewModel
import com.kutu.chat.ui.personas.PersonasScreen
import com.kutu.chat.ui.chat.ChatScreen
import com.kutu.chat.ui.chatlist.DrawerContent
import com.kutu.chat.ui.memory.MemoryScreen
import com.kutu.chat.ui.settings.SettingsScreen
import com.kutu.chat.ui.skills.SkillsScreen
import com.kutu.chat.ui.theme.KutuTheme
import com.kutu.chat.ui.workspace.WorkspaceExplorerScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Başka uygulamalardan "Paylaş → Kutu" ile gelen içerik; sohbet ekranı tüketir. */
    private val shared = MutableStateFlow<SharedContent?>(null)
    /** Bildirime dokunulunca açılacak sohbet. */
    private val openChat = MutableStateFlow<Long?>(null)

    private fun chatIdFrom(intent: Intent?): Long? =
        intent?.takeIf { it.action == AgentNotifier.ACTION_OPEN_CHAT }
            ?.getLongExtra(AgentNotifier.EXTRA_CHAT_ID, -1L)?.takeIf { it >= 0 }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared.value = SharedContent.from(intent)
        chatIdFrom(intent)?.let { openChat.value = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            shared.value = SharedContent.from(intent)
            openChat.value = chatIdFrom(intent)
        }
        enableEdgeToEdge()
        val container = (application as KutuApp).container
        val factory = viewModelFactory {
            initializer { ChatViewModel(container) }
            initializer { ChatListViewModel(container) }
            initializer { MemoryViewModel(container) }
            initializer { SettingsViewModel(container) }
            initializer { PersonasViewModel(container) }
            initializer { SkillsViewModel(container) }
            initializer { com.kutu.chat.ui.terminal.TerminalViewModel(container) }
        }
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            KutuTheme(settings.theme, settings.dynamicColor) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    AppRoot(factory, shared, openChat)
                }
            }
        }
    }
}

data class SharedContent(val text: String?, val uris: List<Uri>) {
    companion object {
        fun from(intent: Intent?): SharedContent? {
            if (intent == null || (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE)) return null
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            @Suppress("DEPRECATION")
            val uris = if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            return if (text.isNullOrBlank() && uris.isEmpty()) null else SharedContent(text, uris)
        }
    }
}

@Composable
private fun AppRoot(
    factory: androidx.lifecycle.ViewModelProvider.Factory,
    shared: MutableStateFlow<SharedContent?>,
    openChat: MutableStateFlow<Long?>,
) {
    val nav = rememberNavController()
    val chatVm: ChatViewModel = viewModel(factory = factory)
    val incoming by shared.collectAsStateWithLifecycle()
    LaunchedEffect(incoming) {
        incoming?.let {
            chatVm.receiveShared(it.text, it.uris)
            shared.value = null
            nav.popBackStack("main", inclusive = false)
        }
    }
    val openChatId by openChat.collectAsStateWithLifecycle()
    LaunchedEffect(openChatId) {
        openChatId?.let {
            chatVm.openChat(it)
            openChat.value = null
            nav.popBackStack("main", inclusive = false)
        }
    }

    NavHost(navController = nav, startDestination = "main") {
        composable("main") {
            val listVm: ChatListViewModel = viewModel(factory = factory)
            val drawerState = rememberDrawerState(DrawerValue.Closed)
            val scope = rememberCoroutineScope()
            val snackbar = remember { SnackbarHostState() }
            val currentId by chatVm.currentChatId.collectAsStateWithLifecycle()

            androidx.activity.compose.BackHandler(enabled = drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }

            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    DrawerContent(
                        vm = listVm,
                        selectedId = currentId,
                        onNewChat = { chatVm.newChat(); scope.launch { drawerState.close() } },
                        onOpenChat = { chatVm.openChat(it); scope.launch { drawerState.close() } },
                        onChatDeleted = { if (currentId == it) chatVm.newChat() },
                        onChatsDeleted = { ids -> if (currentId != null && currentId in ids) chatVm.newChat() },
                        onFeedback = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        onOpenMemory = { scope.launch { drawerState.close() }; nav.navigate("memory") },
                        onOpenPersonas = { scope.launch { drawerState.close() }; nav.navigate("personas") },
                        onOpenSkills = { scope.launch { drawerState.close() }; nav.navigate("skills") },
                        onOpenSettings = { scope.launch { drawerState.close() }; nav.navigate("settings") },
                    )
                },
            ) {
                ChatScreen(
                    vm = chatVm,
                    snackbar = snackbar,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenSettings = { nav.navigate("settings") },
                    onOpenMemory = { nav.navigate("memory") },
                    onOpenPersonas = { nav.navigate("personas") },
                    onOpenWorkspaceExplorer = { nav.navigate("workspace") },
                    onOpenSkills = { nav.navigate("skills") },
                    onOpenTerminal = { nav.navigate("terminal") },
                )
            }
        }
        composable("workspace") {
            val ws by chatVm.activeWorkspace.collectAsStateWithLifecycle()
            val chatId by chatVm.currentChatId.collectAsStateWithLifecycle()
            WorkspaceExplorerScreen(
                workspaceUri = ws?.uri.orEmpty(),
                workspaceName = ws?.name.orEmpty(),
                chatId = chatId ?: 0L,
                workspaces = chatVm.workspaces,
                checkpoints = chatVm.checkpoints,
                onAskAgent = { refText ->
                    chatVm.insertTemplate(refText)
                    nav.popBackStack()
                },
                onBack = { nav.popBackStack() },
                session = chatVm.session,
            )
        }
        composable("skills") {
            val ws by chatVm.activeWorkspace.collectAsStateWithLifecycle()
            val vm: SkillsViewModel = viewModel(factory = factory)
            SkillsScreen(
                vm = vm,
                workspaceUri = ws?.uri.orEmpty(),
                workspaceName = ws?.name.orEmpty(),
                onBack = { nav.popBackStack() },
            )
        }
        composable("personas") {
            val vm: PersonasViewModel = viewModel(factory = factory)
            PersonasScreen(
                vm,
                onBack = { nav.popBackStack() },
                onStart = { persona -> chatVm.startChatWith(persona); nav.popBackStack() },
            )
        }
        composable("terminal") {
            val ws by chatVm.activeWorkspace.collectAsStateWithLifecycle()
            val vm: com.kutu.chat.ui.terminal.TerminalViewModel = viewModel(factory = factory)
            com.kutu.chat.ui.terminal.TerminalScreen(
                vm = vm,
                workspace = ws,
                onBack = { nav.popBackStack() },
                onOpenTermuxSettings = { nav.navigate("settings") },
            )
        }
        composable("memory") {
            val vm: MemoryViewModel = viewModel(factory = factory)
            MemoryScreen(vm, onBack = { nav.popBackStack() })
        }
        composable("settings") {
            val vm: SettingsViewModel = viewModel(factory = factory)
            SettingsScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onOpenMemory = { nav.navigate("memory") },
                onOpenTerminal = { nav.navigate("terminal") },
                onChatsDeleted = { ids ->
                    val openId = chatVm.currentChatId.value
                    if (openId != null && openId in ids) chatVm.newChat()
                },
            )
        }
    }
}
