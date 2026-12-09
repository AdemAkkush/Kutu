package com.kutu.chat

import android.app.Application
import com.kutu.chat.data.AiSpeech
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.RivaTtsService
import com.kutu.chat.data.BackupManager
import com.kutu.chat.data.Speaker
import com.kutu.chat.data.ModelsRepository
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.UiSessionStore
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceManager
import com.kutu.chat.domain.ChatEngine
import com.kutu.chat.domain.agent.AdbBridge
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.SkillManager
import com.kutu.chat.domain.agent.TermuxBridge
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = AppDatabase.create(app)
    val settings = SettingsStore(app)
    val session = UiSessionStore(app)
    val memoryMeta = com.kutu.chat.data.MemoryMetaStore(app)
    val api = NvidiaApi()
    val models = ModelsRepository(api, settings)
    val qwen4 = com.kutu.chat.data.Qwen4Monitor(settings)
    val attachments = AttachmentStore(app)
    val workspaces = WorkspaceManager(app)
    val checkpoints = CheckpointStore(app)
    val github = GitHubSyncManager(app)
    val termux = TermuxBridge(autoStarter = TermuxBridge.androidAutoStarter(app))
    val adb = AdbBridge(termux, app, usb = com.kutu.chat.domain.agent.usb.UsbAdbManager(app))
    val skills = SkillManager(app)
    val mcp = McpClient()
    val termuxMirror = com.kutu.chat.domain.agent.TermuxMirror(termux, java.io.File(app.filesDir, "termux-mirrors"))
    val spend = com.kutu.chat.data.SpendLedger(app)
    val engine = ChatEngine(db, api, settings, attachments, scope, workspaces::open, checkpoints, github, termux, skills, mcp, adb, memoryMeta, termuxMirror, spend).also { eng ->
        session.getPlanModes().forEach { eng.setPlanMode(it, true) }
    }
    val notifier = AgentNotifier(app, engine, db, settings, scope)
    val backup = BackupManager(db, attachments)
    val speaker by lazy { Speaker(app, settings, scope, AiSpeech(RivaTtsService(), settings)) }

    init {
        scope.launch { engine.recoverInterrupted() }
        notifier.start()
        scope.launch {
            engine.planModes.collectLatest { session.savePlanModes(it) }
        }
        // Üretim/arka plan işi sürerken ön plan servisini aç, bitince (kısa bir bekleyişle) kapat.
        scope.launch {
            engine.activeJobs.map { it > 0 }.distinctUntilChanged().collectLatest { busy ->
                if (busy) {
                    runCatching { ContextCompat.startForegroundService(app, Intent(app, GenerationService::class.java)) }
                } else {
                    delay(SERVICE_LINGER_MS)
                    app.stopService(Intent(app, GenerationService::class.java))
                }
            }
        }
    }

    private companion object {
        const val SERVICE_LINGER_MS = 2_500L
    }
}

class KutuApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
