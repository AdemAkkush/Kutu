package com.kutu.chat.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kutu.chat.AppContainer
import com.kutu.chat.data.AppSettings
import com.kutu.chat.data.ModelsState
import com.kutu.chat.data.db.ChatEntity
import com.kutu.chat.data.db.MemoryEntity
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_ASSISTANT
import com.kutu.chat.data.AttachmentException
import com.kutu.chat.data.BackupException
import com.kutu.chat.data.db.PersonaEntity
import com.kutu.chat.data.db.TemplateEntity
import com.kutu.chat.domain.Attachment
import com.kutu.chat.domain.Attachments
import com.kutu.chat.domain.Personas
import com.kutu.chat.domain.PersonaDef
import com.kutu.chat.domain.TemplateDef
import com.kutu.chat.domain.toDef
import com.kutu.chat.domain.EngineEvent
import com.kutu.chat.domain.ModelRef
import com.kutu.chat.domain.Providers
import com.kutu.chat.domain.Generation
import com.kutu.chat.domain.splitThinking
import com.kutu.chat.data.workspace.ProjectTemplate
import com.kutu.chat.data.workspace.WorkspaceManager
import com.kutu.chat.data.workspace.WorkspaceRef
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.McpServerConfig
import com.kutu.chat.domain.agent.OnlineSkillHit
import com.kutu.chat.domain.agent.PlanDecision
import com.kutu.chat.domain.agent.SkillEntry
import com.kutu.chat.domain.agent.SkillManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val MAX_PENDING = 6

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class ChatViewModel(private val c: AppContainer) : ViewModel() {
    private val chatDao = c.db.chatDao()
    private val messageDao = c.db.messageDao()

    // ---- Qwen4 (ev bilgisayarı) ----
    val qwen4: StateFlow<com.kutu.chat.data.Qwen4State> = c.qwen4.state
    /** Qwen4 başlatılıyor ve hazır olunca bekleyen işlem (mesaj gönderme / yeniden üretme) yapılacak. */
    var qwen4Waiting by mutableStateOf(false)
        private set
    private var qwen4WaitJob: kotlinx.coroutines.Job? = null

    suspend fun pollQwen4() = c.qwen4.poll()
    fun refreshQwen4() { viewModelScope.launch { c.qwen4.refresh() } }
    fun startQwen4(uncensored: Boolean = false) { viewModelScope.launch { c.qwen4.start(uncensored) } }
    fun stopQwen4() { viewModelScope.launch { c.qwen4.stop() } }

    /** Qwen4'ü başlatır, hazır olunca [then]'i çalıştırır; olmazsa [onFail] hata metniyle çağrılır. */
    fun startQwen4Then(uncensored: Boolean = false, onFail: (String) -> Unit, then: () -> Unit) {
        qwen4WaitJob?.cancel()
        qwen4Waiting = true
        qwen4WaitJob = viewModelScope.launch {
            val ok = try { c.qwen4.startAndAwait(uncensored) } finally { qwen4Waiting = false }
            if (ok) then() else onFail(c.qwen4.state.value.error ?: "Qwen4 başlatılamadı.")
        }
    }

    fun cancelQwen4Wait() {
        qwen4WaitJob?.cancel()
        qwen4Waiting = false
    }

    val workspaces: WorkspaceManager get() = c.workspaces
    val checkpoints: CheckpointStore get() = c.checkpoints
    val github: com.kutu.chat.data.github.GitHubSyncManager get() = c.github
    val session: com.kutu.chat.data.UiSessionStore get() = c.session

    /** null = henüz oluşturulmamış yeni sohbet (ilk mesajda oluşturulur). */
    val currentChatId = MutableStateFlow<Long?>(null)
    val ready = MutableStateFlow(false)
    private val pendingModel = MutableStateFlow<ModelRef?>(null)

    /** Henüz oluşturulmamış yeni sohbet için seçili çalışma alanı ve otonom mod. */
    val pendingWorkspace = MutableStateFlow<WorkspaceRef?>(null)
    val pendingAutoApprove = MutableStateFlow(false)
    val pendingPlanMode = MutableStateFlow(false)
    var workspaceError by mutableStateOf<String?>(null)
    var cloningGitHub by mutableStateOf(false)
    var workspaceRefreshTick by mutableStateOf(0)
    /** `@dosya` otomatik tamamlama için bağlı çalışma alanındaki dosya yolları. */
    var workspaceFiles by mutableStateOf<List<String>>(emptyList())

    var input by mutableStateOf("")

    fun updateInput(text: String) {
        input = text
        c.session.saveChatDraft(currentChatId.value, text)
    }

    /** Gönderilmeyi bekleyen ekler. */
    val pending = mutableStateListOf<Attachment>()
    var attachError by mutableStateOf<String?>(null)
    var attaching by mutableStateOf(false)

    var searchOpen by mutableStateOf(false)
    var searchQuery by mutableStateOf("")

    /** Henüz oluşturulmamış yeni sohbet için seçili kişilik. */
    val pendingPersona = MutableStateFlow<PersonaDef?>(null)

    val speaking: StateFlow<Long?> get() = c.speaker.speaking
    val speakerPreparing: StateFlow<Boolean> get() = c.speaker.preparing
    val speakerError: StateFlow<String?> get() = c.speaker.error
    fun clearSpeakerError() = c.speaker.clearError()

    val settings: StateFlow<AppSettings> = c.settings.settings
    val modelsState: StateFlow<ModelsState> = c.models.state
    val memoryEvents = c.engine.events

    val chat: StateFlow<ChatEntity?> = currentChatId
        .flatMapLatest { id -> if (id == null) flowOf(null) else chatDao.observe(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val messages: StateFlow<List<MessageEntity>> = currentChatId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else messageDao.observe(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val generation: StateFlow<Generation?> = combine(currentChatId, c.engine.generations) { id, map ->
        id?.let { map[it] }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Geçerli sohbetin (ya da oluşturulacak yeni sohbetin) çalışma alanı. */
    val activeWorkspace: StateFlow<WorkspaceRef?> = combine(chat, pendingWorkspace) { ch, pending ->
        when {
            ch != null && ch.workspaceUri.isNotBlank() ->
                WorkspaceRef(ch.workspaceUri, ch.workspaceName.ifBlank { "Proje" }, c.workspaces.kindOf(ch.workspaceUri))
            ch == null -> pending
            else -> null
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Geçerli sohbetin (ya da yeni sohbetin) otonom mod durumu. */
    val activeAutoApprove: StateFlow<Boolean> = combine(chat, pendingAutoApprove) { ch, pending ->
        ch?.agentAutoApprove ?: pending
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Geçerli sohbetin (ya da yeni sohbetin) Plan Modu durumu. */
    val activePlanMode: StateFlow<Boolean> = combine(currentChatId, c.engine.planModes, pendingPlanMode) { id, modes, pending ->
        if (id == null) pending else id in modes
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Geçerli sohbetin (ya da oluşturulacak yeni sohbetin) sağlayıcısı + modeli. */
    val activeRef: StateFlow<ModelRef> = combine(chat, pendingModel, pendingPersona, c.settings.settings) { chat, picked, persona, s ->
        chat?.let { ModelRef(it.provider, it.model) } ?: picked
            ?: persona?.model?.takeIf { it.isNotBlank() }?.let(ModelRef::parse) ?: s.defaultRef
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), c.settings.settings.value.defaultRef)

    /** Hazır + kullanıcı kişilikleri / şablonları. */
    val personas: StateFlow<List<PersonaDef>> = c.db.personaDao().observeAll()
        .map { list -> Personas.builtIn + list.map { it.toDef() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Personas.builtIn)
    val templates: StateFlow<List<TemplateDef>> = c.db.templateDao().observeAll()
        .map { list -> Personas.builtInTemplates.map { TemplateDef(0, it.first, it.second) } + list.map { it.toDef() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            // "Kaldığımız yerden devam": en son açık sohbeti ve yarım kalan taslağını geri yükle.
            val last = c.settings.settings.value.lastChatId
            val existing = if (last > 0) chatDao.get(last) else null
            val restoredId = (existing ?: chatDao.latest())?.id
            currentChatId.value = restoredId
            input = c.session.getChatDraft(restoredId)
            pendingAutoApprove.value = c.settings.settings.value.agentAutoApproveDefault
            ready.value = true
        }
        // API anahtarı girilince/değişince model listesini (ve çalışan varsayılanları) otomatik yenile.
        viewModelScope.launch {
            c.settings.settings
                .map { Triple(it.apiKey.trim(), it.providerKeys, it.customBaseUrl.trim()) }
                .distinctUntilChanged()
                .debounce(1200)
                .collect { c.models.refreshAll() }
        }
    }

    fun refreshModels(provider: String) {
        viewModelScope.launch { c.models.refresh(provider) }
    }

    fun newChat() {
        c.session.saveChatDraft(currentChatId.value, input)
        currentChatId.value = null
        pendingModel.value = null
        pendingPersona.value = null
        pendingWorkspace.value = null
        pendingAutoApprove.value = c.settings.settings.value.agentAutoApproveDefault
        workspaceError = null
        discardPending()
        closeSearch()
        input = c.session.getChatDraft(null)
    }

    /** Yeni bir sohbeti seçilen kişilikle başlatır (ilk mesajda oluşturulur). */
    fun startChatWith(persona: PersonaDef) {
        newChat()
        pendingPersona.value = persona
    }

    fun clearPersona() { pendingPersona.value = null }

    fun openChat(id: Long) {
        c.session.saveChatDraft(currentChatId.value, input)
        discardPending()
        closeSearch()
        workspaceError = null
        currentChatId.value = id
        input = c.session.getChatDraft(id)
        c.settings.update { it.copy(lastChatId = id) }
    }

    // ---- Çalışma alanı ve Kodlama Ajanı ----

    fun attachWorkspace(ref: WorkspaceRef) {
        workspaceError = null
        c.workspaces.rememberRecent(ref)
        val id = currentChatId.value
        if (id == null) {
            pendingWorkspace.value = ref
        } else {
            viewModelScope.launch { chatDao.setWorkspace(id, ref.uri, ref.name) }
        }
        workspaceRefreshTick++
    }

    fun detachWorkspace() {
        workspaceError = null
        val id = currentChatId.value
        if (id == null) {
            pendingWorkspace.value = null
        } else {
            viewModelScope.launch { chatDao.setWorkspace(id, "", "") }
        }
    }

    fun createAndAttachWorkspace(name: String, template: ProjectTemplate) {
        runCatching { c.workspaces.createInternalWorkspace(name, template) }
            .onSuccess { attachWorkspace(it) }
            .onFailure { workspaceError = it.message ?: "Proje oluşturulamadı." }
    }

    fun cloneFromGitHub(owner: String, repo: String, branch: String, onDone: (String) -> Unit) {
        if (cloningGitHub) return
        cloningGitHub = true
        workspaceError = null
        viewModelScope.launch {
            runCatching {
                c.github.cloneToInternal(owner, repo, branch, c.settings.settings.value.githubToken, c.workspaces)
            }.onSuccess { (wsRef, pullRes) ->
                attachWorkspace(wsRef)
                onDone("Klonlandı ($owner/$repo @ $branch): ${pullRes.updatedFiles.size} dosya.")
            }.onFailure { e ->
                workspaceError = e.message ?: "GitHub deposu klonlanamadı."
            }
            cloningGitHub = false
        }
    }

    fun deleteInternalWorkspace(ref: WorkspaceRef) {
        c.workspaces.deleteInternalWorkspace(ref.uri)
        c.github.unlink(ref.uri)
        workspaceRefreshTick++
    }

    fun attachSafTree(treeUri: Uri) {
        runCatching { c.workspaces.registerSafTree(treeUri) }
            .onSuccess { attachWorkspace(it) }
            .onFailure { workspaceError = it.message ?: "Klasör bağlanamadı." }
    }

    fun attachDirectPath(path: String): Boolean {
        return runCatching { c.workspaces.registerDirectPath(path) }
            .onSuccess { attachWorkspace(it) }
            .onFailure { workspaceError = it.message ?: "Klasör bulunamadı." }
            .isSuccess
    }

    fun toggleAutoApprove() {
        val next = !activeAutoApprove.value
        val id = currentChatId.value
        if (id == null) pendingAutoApprove.value = next
        else viewModelScope.launch { chatDao.setAgentAutoApprove(id, next) }
    }

    fun togglePlanMode() = setPlanMode(!activePlanMode.value)

    fun setPlanMode(enabled: Boolean) {
        val id = currentChatId.value
        if (id == null) pendingPlanMode.value = enabled
        else c.engine.setPlanMode(id, enabled)
    }

    fun respondApproval(decision: ApprovalDecision) {
        val id = currentChatId.value ?: return
        c.engine.respondApproval(id, decision)
    }

    fun answerQuestion(answer: String) {
        val id = currentChatId.value ?: return
        c.engine.answerQuestion(id, answer)
    }

    fun respondPlan(decision: PlanDecision) {
        val id = currentChatId.value ?: return
        c.engine.respondPlan(id, decision)
    }

    fun refreshWorkspaceFiles() {
        val uri = activeWorkspace.value?.uri.orEmpty()
        if (uri.isBlank()) {
            workspaceFiles = emptyList()
            return
        }
        viewModelScope.launch {
            workspaceFiles = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    c.workspaces.open(uri).walkFiles("", maxFiles = 200)
                        .filter { !it.isDir }
                        .map { it.path }
                        .sortedBy { it.lowercase() }
                }.getOrDefault(emptyList())
            }
        }
    }

    fun compactCurrentChat(onResult: (String) -> Unit) {
        val id = currentChatId.value
        if (id == null) {
            onResult("Özetlenecek aktif sohbet yok.")
            return
        }
        viewModelScope.launch {
            val res = c.engine.compactChatNow(id)
            onResult(res.getOrElse { "Sıkıştırılamadı: ${it.message}" })
        }
    }

    fun undoToolChange(messageId: Long, toolCallId: String, onResult: (String) -> Unit) {
        val id = currentChatId.value ?: return
        viewModelScope.launch {
            val res = c.engine.undoToolChange(id, messageId, toolCallId)
            onResult(res.getOrElse { "Geri alınamadı: ${it.message}" })
        }
    }

    /**
     * Mesaj kutusundaki `/plan`, `/review`, `/skill`, `/test`, `/compact`, `/clear` slash komutlarını
     * veya normal mesaj gönderimini yürütür.
     */
    fun sendWithCommands(
        onFeedback: (String) -> Unit = {},
        onOpenSkills: () -> Unit = {},
    ) {
        val trimmed = input.trim()
        if (trimmed.startsWith("/") && pending.isEmpty()) {
            val cmd = trimmed.substringBefore(' ').lowercase()
            val arg = trimmed.substringAfter(' ', "").trim()
            when (cmd) {
                "/plan" -> {
                    setPlanMode(true)
                    if (arg.isBlank()) {
                        input = ""
                        onFeedback("Plan Modu açıldı. Görevini yaz, ajan önce onaylı plan sunacak.")
                        return
                    }
                    input = arg
                    send()
                    return
                }
                "/review" -> {
                    input = if (arg.isBlank()) {
                        "Çalışma alanındaki değişiklikleri ve temel dosyaları `run_subagent(role=\"reviewer\", ...)` kullanarak hata, kenar durum ve güvenlik açısından incele ve önem sırasına göre raporla."
                    } else {
                        "`run_subagent(role=\"reviewer\", ...)` kullanarak şu konuda kod ve güvenlik incelemesi yap: $arg"
                    }
                    send()
                    return
                }
                "/skill" -> {
                    if (arg.isBlank() && activeWorkspace.value == null) {
                        input = ""
                        onOpenSkills()
                        return
                    }
                    input = if (arg.isBlank()) {
                        "Bu projenin teknoloji yığınını incele, `find_skills` ile en uygun SKILL.md becerilerini bul ve hangilerini `.kutu/skills/` içine eklemem gerektiğini öner (uygun olanları kur)."
                    } else {
                        "`find_skills` ile \"$arg\" konusundaki SKILL.md becerilerini ara ve uygun olanı `install_skill` ile projeye ekle."
                    }
                    send()
                    return
                }
                "/test" -> {
                    input = if (arg.isBlank()) {
                        "`verify_project` aracını çalıştırarak projeyi derle/test et; hata varsa kök nedenini bulup düzelt."
                    } else {
                        "`verify_project(command=\"$arg\")` ile doğrulama çalıştır; hata varsa düzelt."
                    }
                    send()
                    return
                }
                "/compact" -> {
                    input = ""
                    compactCurrentChat(onFeedback)
                    return
                }
                "/clear" -> {
                    input = ""
                    clearCurrentChat { n -> onFeedback(if (n > 0) "$n mesaj temizlendi." else "Sohbet temizlendi.") }
                    return
                }
            }
        }
        send()
    }

    fun send() {
        val text = input.trim()
        if ((text.isEmpty() && pending.isEmpty()) || generation.value != null || attaching) return
        val files = pending.toList()
        val prevChatId = currentChatId.value
        input = ""
        c.session.saveChatDraft(prevChatId, "")
        pending.clear()
        attachError = null
        viewModelScope.launch {
            val id = currentChatId.value ?: run {
                val persona = pendingPersona.value
                val ref = activeRef.value
                val ws = pendingWorkspace.value
                val startPlan = pendingPlanMode.value
                c.engine.createChat(
                    model = ref.model,
                    systemPrompt = persona?.systemPrompt.orEmpty(),
                    persona = persona?.label.orEmpty(),
                    provider = ref.provider,
                    workspaceUri = ws?.uri.orEmpty(),
                    workspaceName = ws?.name.orEmpty(),
                    agentAutoApprove = pendingAutoApprove.value,
                ).also { newId ->
                    if (startPlan) c.engine.setPlanMode(newId, true)
                }
            }.also {
                currentChatId.value = it
                pendingPersona.value = null
                pendingWorkspace.value = null
                pendingPlanMode.value = false
                c.settings.update { s -> s.copy(lastChatId = it) }
            }
            c.session.saveChatDraft(id, "")
            c.engine.send(id, text, files)
        }
    }

    // ---- Ekler ----

    fun addImage(uri: Uri) = attach { listOf(c.attachments.importImage(uri)) }
    fun addTextFile(uri: Uri) = attach { listOf(c.attachments.importText(uri)) }
    fun addDocument(uri: Uri) = attach { c.attachments.importDocument(uri) }

    /** Kameranın yazdığı geçici dosyayı ekler ve ardından siler (önbellekte birikmesin). */
    fun addCameraPhoto(file: java.io.File) = attach {
        try { listOf(c.attachments.importImage(Uri.fromFile(file))) } finally { file.delete() }
    }

    /** Başka bir uygulamadan "Paylaş → Kutu" ile gelen metin ve dosyalar. */
    fun receiveShared(text: String?, uris: List<Uri>) {
        if (!text.isNullOrBlank()) updateInput(if (input.isBlank()) text else input.trimEnd() + "\n\n" + text)
        uris.take(MAX_PENDING).forEach { uri ->
            val type = runCatching { c.app.contentResolver.getType(uri) }.getOrNull().orEmpty()
            if (type.startsWith("image/")) addImage(uri) else addDocument(uri)
        }
    }

    private fun attach(load: suspend () -> List<Attachment>) {
        if (pending.size >= MAX_PENDING) {
            attachError = "Bir mesaja en fazla $MAX_PENDING dosya eklenebilir."
            return
        }
        attaching = true
        attachError = null
        viewModelScope.launch {
            try {
                load().forEach { if (pending.size < MAX_PENDING) pending.add(it) }
            } catch (e: AttachmentException) {
                attachError = e.message
            } catch (e: Exception) {
                attachError = "Dosya eklenemedi: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                attaching = false
            }
        }
    }

    fun removePending(a: Attachment) {
        pending.remove(a)
        c.attachments.delete(listOf(a))
    }

    private fun discardPending() {
        c.attachments.delete(pending.toList())
        pending.clear()
        attachError = null
    }

    fun insertTemplate(text: String) {
        updateInput(if (input.isBlank()) text else input.trimEnd() + "\n\n" + text)
    }

    fun appendDictation(text: String) {
        updateInput(if (input.isBlank()) text else input.trimEnd() + " " + text)
    }

    // ---- Mesaj işlemleri ----

    fun deleteMessage(id: Long) {
        val chatId = currentChatId.value ?: return
        viewModelScope.launch { c.engine.deleteMessage(chatId, id) }
    }

    fun pruneAfterMessage(id: Long, onDone: (Int) -> Unit = {}) {
        val chatId = currentChatId.value ?: return
        viewModelScope.launch { onDone(c.engine.pruneAfterMessage(chatId, id)) }
    }

    fun deleteErrorMessages(onDone: (Int) -> Unit = {}) {
        val chatId = currentChatId.value ?: return
        viewModelScope.launch { onDone(c.engine.deleteErrorMessages(chatId)) }
    }

    fun clearCurrentChat(onDone: (Int) -> Unit = {}) {
        val chatId = currentChatId.value ?: return
        viewModelScope.launch {
            c.speaker.stop()
            closeSearch()
            onDone(c.engine.clearChat(chatId))
        }
    }

    fun switchVersion(messageId: Long, target: Int) {
        viewModelScope.launch { c.engine.switchVersion(messageId, target) }
    }

    fun toggleSpeak(messageId: Long, text: String) = c.speaker.toggle(messageId, text)
    fun stopSpeaking() = c.speaker.stop()

    fun closeSearch() {
        searchOpen = false
        searchQuery = ""
    }

    /** Tur inceleme sayfası için açık mesaj ve yüklenen veri. */
    var turnReviewMessageId by mutableStateOf<Long?>(null)
        private set
    var turnReview by mutableStateOf<com.kutu.chat.domain.agent.TurnReview?>(null)
        private set
    var turnReviewBusy by mutableStateOf(false)
        private set
    var turnReviewError by mutableStateOf<String?>(null)
        private set

    fun openTurnReview(messageId: Long) {
        val id = currentChatId.value ?: return
        turnReviewMessageId = messageId
        turnReview = null
        turnReviewError = null
        turnReviewBusy = true
        viewModelScope.launch {
            c.engine.turnChanges(id, messageId)
                .onSuccess { turnReview = it }
                .onFailure { turnReviewError = it.message ?: "İnceleme yüklenemedi." }
            turnReviewBusy = false
        }
    }

    fun closeTurnReview() {
        turnReviewMessageId = null
        turnReview = null
        turnReviewError = null
    }

    fun undoTurn(onResult: (String) -> Unit) {
        val id = currentChatId.value ?: return
        val mid = turnReviewMessageId ?: return
        turnReviewBusy = true
        viewModelScope.launch {
            val res = c.engine.undoTurn(id, mid)
            turnReviewBusy = false
            res.onSuccess { closeTurnReview() }
            onResult(res.getOrElse { "Geri alınamadı: ${it.message}" })
        }
    }

    fun pushTurn(commitMessage: String, onResult: (String) -> Unit) {
        val id = currentChatId.value ?: return
        turnReviewBusy = true
        viewModelScope.launch {
            val res = c.engine.pushTurn(id, commitMessage)
            turnReviewBusy = false
            res.onSuccess { closeTurnReview() }
            onResult(res.getOrElse { "Gönderilemedi: ${it.message}" })
        }
    }

    fun stopCommand() {
        currentChatId.value?.let { c.engine.stopCommand(it) }
    }

    fun stop() {
        currentChatId.value?.let { c.engine.stop(it) }
    }

    fun regenerate() {
        currentChatId.value?.let { c.engine.regenerate(it) }
    }

    /** Son yanıtı başka bir modelle yeniden üretir; eski yanıt sürüm olarak kalır, karşılaştırılabilir. */
    fun regenerateWith(ref: ModelRef) {
        currentChatId.value?.let { c.engine.regenerate(it, ref) }
    }

    /** Hata ile yarım kalmış yanıtı kaldığı yerden sürdürür. */
    fun continueMessage() {
        currentChatId.value?.let { c.engine.continueMessage(it) }
    }

    fun notificationsAsked() = c.settings.notificationsAsked()
    fun markNotificationsAsked() = c.settings.markNotificationsAsked()

    fun editAndResend(messageId: Long, text: String) {
        currentChatId.value?.let { c.engine.editAndResend(it, messageId, text) }
    }

    fun selectModel(ref: ModelRef) {
        val id = currentChatId.value
        if (id == null) pendingModel.value = ref else viewModelScope.launch { chatDao.setModel(id, ref.provider, ref.model) }
        c.settings.update { it.copy(defaultProvider = ref.provider, defaultModel = ref.model) }
    }

    fun toggleFavorite(model: String) {
        c.settings.update {
            it.copy(favoriteModels = if (model in it.favoriteModels) it.favoriteModels - model else it.favoriteModels + model)
        }
    }

    fun rename(title: String) {
        val id = currentChatId.value ?: return
        viewModelScope.launch { chatDao.setTitle(id, title.trim().ifBlank { "Yeni sohbet" }, true) }
    }

    fun setChatSystemPrompt(prompt: String) {
        val id = currentChatId.value ?: return
        viewModelScope.launch { chatDao.setSystemPrompt(id, prompt.trim()) }
    }

    fun deleteCurrent() {
        val id = currentChatId.value ?: return
        viewModelScope.launch {
            c.engine.deleteChat(id)
            c.session.clearChatMemory(id)
            currentChatId.value = null
            input = c.session.getChatDraft(null)
        }
    }

    /** Sohbeti paylaşılabilir Markdown metnine çevirir. */
    fun exportMarkdown(): String {
        val title = chat.value?.title ?: "Sohbet"
        return buildString {
            append("# ").append(title).append("\n\n")
            messages.value.filter { it.content.isNotBlank() }.forEach { m ->
                val answer = if (m.role == ROLE_ASSISTANT) splitThinking(m.content, m.reasoning).answer else m.content
                append(if (m.role == ROLE_ASSISTANT) "**Asistan:**\n\n" else "**Ben:**\n\n")
                val files = Attachments.parse(m.attachments)
                if (files.isNotEmpty()) append("_Ekler: ").append(files.joinToString { it.name }).append("_\n\n")
                append(answer).append("\n\n")
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatListViewModel(private val c: AppContainer) : ViewModel() {
    val query = MutableStateFlow("")

    val chats: StateFlow<List<ChatEntity>> = query.flatMapLatest { q ->
        val trimmed = q.trim()
        if (trimmed.isEmpty()) c.db.chatDao().observeAll() else c.db.chatDao().search(trimmed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun delete(id: Long, onDeleted: () -> Unit) {
        viewModelScope.launch {
            c.engine.deleteChat(id)
            c.session.clearChatMemory(id)
            onDeleted()
        }
    }

    fun deleteSelected(ids: Set<Long>, onDeleted: (List<Long>) -> Unit) {
        viewModelScope.launch {
            val removed = c.engine.deleteChats(ids)
            removed.forEach(c.session::clearChatMemory)
            onDeleted(removed)
        }
    }

    fun deleteUnpinned(onDeleted: (List<Long>) -> Unit) {
        viewModelScope.launch {
            val removed = c.engine.deleteUnpinnedChats()
            removed.forEach(c.session::clearChatMemory)
            onDeleted(removed)
        }
    }

    fun deleteEmpty(onDeleted: (List<Long>) -> Unit) {
        viewModelScope.launch {
            val removed = c.engine.deleteEmptyChats()
            removed.forEach(c.session::clearChatMemory)
            onDeleted(removed)
        }
    }

    fun deleteOlder(days: Int = 30, onDeleted: (List<Long>) -> Unit) {
        viewModelScope.launch {
            val removed = c.engine.deleteOlderChats(days)
            removed.forEach(c.session::clearChatMemory)
            onDeleted(removed)
        }
    }

    fun deleteAll(onDeleted: (List<Long>) -> Unit) {
        viewModelScope.launch {
            val removed = c.engine.deleteAllChats()
            removed.forEach(c.session::clearChatMemory)
            onDeleted(removed)
        }
    }

    fun rename(id: Long, title: String) {
        viewModelScope.launch { c.db.chatDao().setTitle(id, title.trim().ifBlank { "Yeni sohbet" }, true) }
    }

    fun togglePin(chat: ChatEntity) {
        viewModelScope.launch { c.db.chatDao().setPinned(chat.id, !chat.pinned) }
    }
}

data class EnrichedMemory(
    val entity: MemoryEntity,
    val meta: com.kutu.chat.data.MemoryMeta,
)

data class ProjectMemoryDoc(
    val workspaceUri: String,
    val workspaceName: String,
    val fileName: String,
    val content: String,
)

class MemoryViewModel(private val c: AppContainer) : ViewModel() {
    private val dao = c.db.memoryDao()
    private val chatDao = c.db.chatDao()
    private val metaStore = c.memoryMeta

    val memories: StateFlow<List<MemoryEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val entries: StateFlow<List<EnrichedMemory>> = combine(dao.observeAll(), metaStore.state) { list, metaMap ->
        list.map { m ->
            val meta = metaMap[m.id] ?: com.kutu.chat.data.MemoryMeta(
                category = com.kutu.chat.data.MemoryCategory.infer(m.content).id,
            )
            EnrichedMemory(m, meta)
        }.sortedWith(
            compareByDescending<EnrichedMemory> { it.meta.pinned }
                .thenByDescending { it.entity.enabled }
                .thenByDescending { it.meta.clampedImportance }
                .thenByDescending { it.entity.updatedAt },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatSummaries: StateFlow<List<ChatEntity>> = chatDao.observeAll()
        .map { chats -> chats.filter { it.summary.isNotBlank() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = c.settings.settings

    var projectMemories by mutableStateOf<List<ProjectMemoryDoc>>(emptyList())
        private set

    var recentProjectNames by mutableStateOf<List<String>>(emptyList())
        private set

    init {
        refreshProjectMemories()
    }

    fun refreshProjectMemories() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val recents = runCatching { c.workspaces.recentWorkspaces() }.getOrDefault(emptyList())
            val internals = runCatching { c.workspaces.listInternalWorkspaces() }.getOrDefault(emptyList())
            val allWs = (recents + internals).distinctBy { it.uri }
            val docs = ArrayList<ProjectMemoryDoc>()
            for (ws in allWs) {
                val doc = runCatching {
                    val backend = c.workspaces.open(ws.uri)
                    val fileName = when {
                        backend.exists("CODEMATE.md") && !backend.isDirectory("CODEMATE.md") -> "CODEMATE.md"
                        backend.exists("KUTU.md") && !backend.isDirectory("KUTU.md") -> "KUTU.md"
                        else -> "KUTU.md"
                    }
                    val text = if (backend.exists(fileName) && !backend.isDirectory(fileName)) backend.readFile(fileName) else ""
                    ProjectMemoryDoc(ws.uri, ws.name, fileName, text)
                }.getOrNull()
                if (doc != null) docs.add(doc)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                projectMemories = docs
                recentProjectNames = allWs.map { it.name }.filter { it.isNotBlank() }.distinct()
            }
        }
    }

    fun saveProjectMemory(doc: ProjectMemoryDoc, content: String, onDone: (String) -> Unit = {}) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val res = runCatching {
                val backend = c.workspaces.open(doc.workspaceUri)
                backend.writeFile(doc.fileName, content.trimEnd() + if (content.isNotBlank()) "\n" else "")
            }
            refreshProjectMemories()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone(if (res.isSuccess) "${doc.workspaceName}/${doc.fileName} kaydedildi." else "Kaydedilemedi: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    fun add(
        text: String,
        category: com.kutu.chat.data.MemoryCategory = com.kutu.chat.data.MemoryCategory.infer(text),
        importance: Int = 3,
        pinned: Boolean = false,
        scope: String = "",
        tags: List<String> = emptyList(),
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            val id = dao.insert(MemoryEntity(content = clean, createdAt = now, updatedAt = now))
            metaStore.put(
                id,
                com.kutu.chat.data.MemoryMeta(
                    category = category.id,
                    importance = importance.coerceIn(1, 5),
                    pinned = pinned,
                    scope = scope,
                    tags = tags,
                    origin = "manual",
                ),
            )
        }
    }

    fun edit(
        memory: MemoryEntity,
        text: String,
        category: com.kutu.chat.data.MemoryCategory? = null,
        importance: Int? = null,
        pinned: Boolean? = null,
        scope: String? = null,
        tags: List<String>? = null,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            dao.update(memory.copy(content = clean, updatedAt = System.currentTimeMillis()))
            metaStore.update(memory.id, clean) { cur ->
                cur.copy(
                    category = category?.id ?: cur.category,
                    importance = importance?.coerceIn(1, 5) ?: cur.importance,
                    pinned = pinned ?: cur.pinned,
                    scope = scope ?: cur.scope,
                    tags = tags ?: cur.tags,
                )
            }
        }
    }

    fun togglePin(entry: EnrichedMemory) {
        metaStore.update(entry.entity.id, entry.entity.content) { it.copy(pinned = !it.pinned) }
    }

    fun setEnabled(memory: MemoryEntity, enabled: Boolean) {
        viewModelScope.launch { dao.update(memory.copy(enabled = enabled)) }
    }

    fun delete(memory: MemoryEntity) {
        viewModelScope.launch {
            dao.delete(memory.id)
            metaStore.remove(memory.id)
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            dao.deleteAll()
            metaStore.clearAll()
        }
    }

    /** Aynı veya birebir normalize edilmiş tekrar hafıza kayıtlarını temizler. */
    fun deduplicate(onDone: (Int) -> Unit) {
        viewModelScope.launch {
            val all = dao.list()
            val seen = HashSet<String>()
            var removed = 0
            for (m in all) {
                val key = com.kutu.chat.domain.MemoryLogic.normalize(m.content)
                if (!seen.add(key)) {
                    dao.delete(m.id)
                    metaStore.remove(m.id)
                    removed++
                }
            }
            metaStore.pruneOrphans(dao.list().map { it.id }.toSet())
            onDone(removed)
        }
    }

    fun exportMarkdown(): String = buildString {
        append("# CodeMate Uzun Süreli Hafıza\n\n")
        val list = entries.value
        if (list.isEmpty()) {
            append("_Kayıtlı bilgi yok._\n")
        } else {
            list.groupBy { it.meta.categoryEnum }.forEach { (cat, items) ->
                append("## ${cat.label}\n")
                items.forEach { e ->
                    val pin = if (e.meta.pinned) "★ " else ""
                    val scope = if (e.meta.isProjectScoped) " [Proje: ${e.meta.projectName}]" else ""
                    val state = if (!e.entity.enabled) " (pasif)" else ""
                    append("- $pin${e.entity.content}$scope (Önem ${e.meta.clampedImportance}/5)$state\n")
                }
                append('\n')
            }
        }
    }

    fun updateChatSummary(chat: ChatEntity, summary: String) {
        viewModelScope.launch {
            chatDao.setSummary(chat.id, summary.trim(), if (summary.isBlank()) 0L else chat.summarizedUpTo)
        }
    }

    fun clearChatSummary(chat: ChatEntity) {
        viewModelScope.launch { chatDao.setSummary(chat.id, "", 0L) }
    }

    fun setMemoryEnabled(enabled: Boolean) = c.settings.update { it.copy(memoryEnabled = enabled) }
    fun setAutoMemory(enabled: Boolean) = c.settings.update { it.copy(autoMemory = enabled) }
}

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val session: com.kutu.chat.data.UiSessionStore get() = c.session
    val settings: StateFlow<AppSettings> = c.settings.settings
    val modelsState: StateFlow<ModelsState> = c.models.state

    // ---- Harcama özeti ----
    data class SpendSummary(
        val today: com.kutu.chat.data.Spend,
        val week: com.kutu.chat.data.Spend,
        val month: com.kutu.chat.data.Spend,
        val days: List<Pair<java.time.LocalDate, com.kutu.chat.data.Spend>>,
        val topChats: List<Pair<String, com.kutu.chat.data.Spend>>,
    )

    var spendSummary by mutableStateOf<SpendSummary?>(null)
        private set

    fun loadSpend() {
        viewModelScope.launch {
            val ledger = c.spend
            val top = ledger.topChats(5).map { (id, s) ->
                (c.db.chatDao().get(id)?.title?.takeIf { it.isNotBlank() } ?: "Sohbet #$id") to s
            }
            spendSummary = SpendSummary(ledger.day(), ledger.range(7), ledger.range(30), ledger.lastDays(7), top)
        }
    }

    // ---- Model sınama ----
    var probeRef by mutableStateOf<com.kutu.chat.domain.ModelRef?>(null)
        private set
    var probeResults by mutableStateOf<List<com.kutu.chat.domain.ModelProbe.Check>?>(null)
        private set
    var probing by mutableStateOf(false)
        private set

    fun probeModel(ref: com.kutu.chat.domain.ModelRef) {
        if (probing) return
        probing = true
        probeRef = ref
        probeResults = null
        viewModelScope.launch {
            try {
                val s = c.settings.settings.value.forProvider(ref.provider)
                probeResults = com.kutu.chat.domain.ModelProbe(c.api).run(s, ref.model)
            } finally {
                probing = false
            }
        }
    }

    // ---- Qwen4 (ev bilgisayarı) ----
    val qwen4: StateFlow<com.kutu.chat.data.Qwen4State> = c.qwen4.state
    var qwen4Diag by mutableStateOf<List<com.kutu.chat.data.api.Qwen4DiagStep>?>(null)
    var qwen4Testing by mutableStateOf(false)

    suspend fun pollQwen4() = c.qwen4.poll()
    fun refreshQwen4() { viewModelScope.launch { c.qwen4.refresh() } }
    fun startQwen4(uncensored: Boolean) { viewModelScope.launch { c.qwen4.start(uncensored) } }
    fun stopQwen4() { viewModelScope.launch { c.qwen4.stop() } }
    fun setQwen4Idle(minutes: Int) { viewModelScope.launch { c.qwen4.setIdleMinutes(minutes) } }

    fun testQwen4() {
        if (qwen4Testing) return
        qwen4Testing = true
        qwen4Diag = null
        viewModelScope.launch {
            try {
                val steps = c.qwen4.diagnose()
                qwen4Diag = steps
                if (steps.all { it.ok == true }) c.models.refresh(com.kutu.chat.domain.Providers.QWEN4)
            } finally {
                qwen4Testing = false
            }
        }
    }

    var backupBusy by mutableStateOf(false)
    var backupStatus by mutableStateOf<String?>(null)

    var githubTesting by mutableStateOf(false)
    var githubStatus by mutableStateOf<String?>(null)

    fun testGitHubConnection(token: String) {
        if (githubTesting) return
        githubTesting = true
        githubStatus = null
        viewModelScope.launch {
            runCatching { c.github.api.verifyToken(token) }
                .onSuccess { info ->
                    c.settings.update { it.copy(githubToken = token, githubUser = info.user.login) }
                    val warn = if (info.missingClassicPrivateScope) {
                        "\nUyarı: Bu token'da 'repo' izni yok; özel (private) depolar görünmeyebilir."
                    } else ""
                    githubStatus = "Bağlandı: @${info.user.login} · ${info.totalRepos} repo (${info.privateRepos} özel)$warn"
                }
                .onFailure { e ->
                    githubStatus = "Hata: ${e.message ?: e.javaClass.simpleName}"
                }
            githubTesting = false
        }
    }

    fun disconnectGitHub() {
        c.settings.update { it.copy(githubToken = "", githubUser = "") }
        githubStatus = null
    }

    var termuxTesting by mutableStateOf(false)
    var termuxStatus by mutableStateOf<String?>(null)

    var termuxDiagnosis by mutableStateOf<com.kutu.chat.domain.agent.TermuxDiagnosis?>(null)

    fun testTermuxBridge(url: String, token: String, termuxInstalled: Boolean = true, runCommandGranted: Boolean = true) {
        if (termuxTesting) return
        termuxTesting = true
        termuxStatus = null
        termuxDiagnosis = null
        viewModelScope.launch {
            val diag = runCatching { c.termux.diagnose(url, token, termuxInstalled, runCommandGranted, storageRequired = !c.settings.settings.value.termuxMirror) }.getOrNull()
            termuxDiagnosis = diag
            val info = diag?.health
            termuxStatus = when {
                diag == null -> "Hata: Termux köprüsü denetlenemedi."
                info != null && diag.allOk -> {
                    val tools = info.tools.keys.sorted().joinToString(", ")
                    if (tools.isNotBlank()) "Bağlandı · Algılanan araçlar: $tools"
                    else "Bağlandı · Henüz derleme aracı algılanmadı (ajan gerektiğinde pkg ile kurabilir)."
                }
                info != null -> "Bağlandı, ancak köprü güncellenmeli: ${diag.firstProblem?.hint.orEmpty()}"
                else -> "Hata: ${diag.firstProblem?.label.orEmpty()} — ${diag.firstProblem?.hint.orEmpty()}"
            }
            termuxTesting = false
        }
    }

    var termuxFixing by mutableStateOf<com.kutu.chat.domain.agent.TermuxFix?>(null)

    /**
     * Bağlantı sınamasındaki kırmızı adımı tek dokunuşla düzeltir: betiği Termux'ta çalıştırır (RUN_COMMAND), ardından
     * adım düzelene kadar sınamayı tekrarlar. İlk kurulumda Termux harici komutlara henüz izin vermiyor olabilir; bu yüzden
     * kurulum komutu ayrıca panoya kopyalanır.
     */
    fun applyTermuxFix(fix: com.kutu.chat.domain.agent.TermuxFix, url: String, token: String) {
        if (termuxFixing != null) return
        val app = c.app
        val script = when (fix) {
            com.kutu.chat.domain.agent.TermuxFix.GRANT_STORAGE -> com.kutu.chat.domain.agent.TermuxBridge.STORAGE_SETUP_SCRIPT
            else -> com.kutu.chat.domain.agent.TermuxBridge.bridgeSetupCommand(token)
        }
        val started = com.kutu.chat.domain.agent.TermuxBridge.runInTermux(app, script, background = false)
        if (fix != com.kutu.chat.domain.agent.TermuxFix.GRANT_STORAGE) {
            val cm = app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Kutu Termux", script))
        }
        if (!started) {
            app.packageManager.getLaunchIntentForPackage(com.kutu.chat.domain.agent.TermuxBridge.TERMUX_PACKAGE)
                ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { app.startActivity(it) } }
            termuxStatus = if (fix == com.kutu.chat.domain.agent.TermuxFix.GRANT_STORAGE) {
                "Termux'ta 'termux-setup-storage' yazıp çıkan izni verin."
            } else "Komut panoya kopyalandı: Termux'a yapıştırıp Enter'a basın."
        } else {
            termuxStatus = when (fix) {
                com.kutu.chat.domain.agent.TermuxFix.GRANT_STORAGE -> "Termux'ta açılan pencerede dosya erişimine izin verin…"
                com.kutu.chat.domain.agent.TermuxFix.INSTALL_BRIDGE ->
                    "Kurulum Termux'ta başlatıldı. Termux açılmadıysa komut panoda: Termux'a yapıştırıp Enter'a basın."
                else -> "Köprü Termux'ta güncelleniyor…"
            }
        }
        termuxFixing = fix
        viewModelScope.launch {
            val installed = com.kutu.chat.domain.agent.TermuxBridge.isTermuxInstalled(app)
            val granted = com.kutu.chat.domain.agent.TermuxBridge.hasRunCommandPermission(app)
            var last: com.kutu.chat.domain.agent.TermuxDiagnosis? = null
            // Kurulum (pkg indirme) birkaç dakika sürebilir; adım düzelene kadar 3 dakika boyunca yokla.
            repeat(72) {
                kotlinx.coroutines.delay(2_500)
                val d = runCatching { c.termux.diagnose(url, token, installed, granted, storageRequired = !c.settings.settings.value.termuxMirror) }.getOrNull() ?: return@repeat
                last = d
                termuxDiagnosis = d
                if (d.steps.none { st -> !st.ok && st.fix == fix } && d.health != null) {
                    termuxStatus = if (d.allOk) "Tamam: Termux hazır." else "Bu adım düzeldi. Kalan: ${d.firstProblem?.label.orEmpty()}"
                    termuxFixing = null
                    return@launch
                }
            }
            termuxStatus = "Hata: ${last?.firstProblem?.label ?: "Termux"} hâlâ düzelmedi. Termux'taki çıktıya bakın; komut panoda."
            termuxFixing = null
        }
    }

    fun regenerateTermuxToken() {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rng = java.security.SecureRandom()
        val token = buildString(24) { repeat(24) { append(chars[rng.nextInt(chars.length)]) } }
        c.settings.update { it.copy(termuxToken = token) }
        termuxStatus = "Yeni güvenlik anahtarı oluşturuldu. Termux köprü komutunu yeniden kopyalayıp çalıştırın."
    }

    // ---- Kablosuz ADB (Termux android-tools + mDNS) ----

    var adbBusy by mutableStateOf(false)
    var adbStatus by mutableStateOf<String?>(null)
    var adbDiscoveredConnect by mutableStateOf<List<com.kutu.chat.domain.agent.AdbEndpoint>>(emptyList())
    var adbDiscoveredPairing by mutableStateOf<List<com.kutu.chat.domain.agent.AdbEndpoint>>(emptyList())
    var adbPairingHostPort by mutableStateOf("")
    var adbPairingCode by mutableStateOf("")
    var adbShowPairing by mutableStateOf(false)

    fun autoConnectAdb() {
        if (adbBusy) return
        val s = c.settings.settings.value
        if (!s.termuxEnabled || s.termuxUrl.isBlank()) {
            adbStatus = "Hata: Önce yukarıdan Termux köprüsünü etkinleştirin."
            return
        }
        adbBusy = true
        adbStatus = "mDNS taranıyor ve ADB bağlanıyor…"
        viewModelScope.launch {
            runCatching {
                c.adb.ensureConnected(s.termuxUrl, s.termuxToken, s.adbTarget, autoInstall = true)
            }.onSuccess { res ->
                if (res.discoveredEndpoints.isNotEmpty()) adbDiscoveredConnect = res.discoveredEndpoints
                adbDevices = res.devices
                if (res.ok && res.activeSerial.isNotBlank()) {
                    c.settings.update { it.copy(adbTarget = res.activeSerial, adbEnabled = true) }
                }
                adbStatus = if (res.ok) "✓ ${res.message}" else "Hata: ${res.message}"
            }.onFailure { e ->
                adbStatus = "Hata: ${e.message ?: "ADB bağlanamadı"}"
            }
            adbBusy = false
        }
    }

    fun scanAdbPairingPorts() {
        if (adbBusy) return
        adbBusy = true
        adbStatus = "Eşleştirme portu (mDNS) taranıyor…"
        viewModelScope.launch {
            runCatching { c.adb.discoverPairingEndpoints(3_500L, collectAll = true) }
                .onSuccess { list ->
                    adbDiscoveredPairing = list
                    // Başka cihazın eşleştirme portu kendi IP'siyle kullanılmalı; 127.0.0.1 yalnızca bu telefon içindir.
                    val first = list.firstOrNull { !it.isLocal } ?: list.firstOrNull()
                    if (first != null) {
                        adbPairingHostPort = pairingAddress(first)
                        adbStatus = if (list.size > 1) {
                            "${list.size} cihaz eşleştirme bekliyor. Listeden doğru cihazı seçip kodunu girin."
                        } else {
                            "Eşleştirme portu bulundu: ${adbPairingHostPort}. Kodu girip Eşleştir'e basın."
                        }
                    } else {
                        adbStatus = "Eşleştirme portu bulunamadı. Hedef cihazda Kablosuz Hata Ayıklama → 'Eşleştirme kodu ile cihaz eşle' penceresini açın " +
                            "(bu telefonsa bölünmüş ekranda). Bulunamazsa pencerede yazan IP:port'u elle girin."
                    }
                }
                .onFailure { e ->
                    adbStatus = "Hata: ${e.message ?: "Tarama başarısız"}"
                }
            adbBusy = false
        }
    }

    fun pairingAddress(ep: com.kutu.chat.domain.agent.AdbEndpoint): String =
        if (ep.isLocal) "127.0.0.1:${ep.port}" else ep.hostPort

    var adbDevices by mutableStateOf<List<com.kutu.chat.domain.agent.AdbDeviceInfo>>(emptyList())

    /** Ağdaki Kablosuz Hata Ayıklama cihazlarını ve adb'ye bağlı cihazları birlikte listeler. */
    fun scanAdbDevices() {
        if (adbBusy) return
        val s = c.settings.settings.value
        adbBusy = true
        adbStatus = "Ağdaki cihazlar taranıyor…"
        viewModelScope.launch {
            val found = runCatching { c.adb.discoverConnectEndpoints(3_500L, collectAll = true) }.getOrDefault(emptyList())
            adbDiscoveredConnect = found
            if (s.termuxEnabled && s.termuxUrl.isNotBlank()) {
                adbDevices = runCatching { c.adb.listDevices(s.termuxUrl, s.termuxToken) }.getOrDefault(emptyList())
            }
            adbStatus = when {
                found.isEmpty() -> "Ağda Kablosuz Hata Ayıklama açık cihaz bulunamadı. Eski cihazlar (Android 10 ve altı, TV) görünmez; IP adresini elle girin."
                else -> "${found.size} cihaz bulundu. Bağlanmak için birine dokunun."
            }
            adbBusy = false
        }
    }

    // ---- USB (OTG) ADB: uygulama içi istemci ----
    var usbDevices by mutableStateOf<List<com.kutu.chat.domain.agent.usb.UsbAdbDevice>>(emptyList())
    var usbBusy by mutableStateOf(false)
    var usbStatus by mutableStateOf<String?>(null)
    val usbSupported: Boolean get() = c.adb.usb?.isSupported == true

    fun refreshUsbDevices() {
        val mgr = c.adb.usb ?: return
        usbDevices = mgr.listDevices()
        usbStatus = when {
            !mgr.isSupported -> "Hata: Bu telefon USB Host (OTG) desteklemiyor."
            usbDevices.isEmpty() -> "USB cihazı görünmüyor. OTG kabloyu takın ve hedef cihazda Geliştirici Seçenekleri → USB hata ayıklama'yı açın. " +
                "Hedef cihaz 'USB kullanımı' sorarsa 'Dosya aktarımı'nı seçin."
            else -> null
        }
    }

    fun connectUsb(device: com.kutu.chat.domain.agent.usb.UsbAdbDevice) {
        val mgr = c.adb.usb ?: return
        if (usbBusy) return
        usbBusy = true
        usbStatus = "Bağlanıyor… İzin penceresi çıkarsa onaylayın; hedef cihazda 'USB hata ayıklamasına izin ver' sorulursa " +
            "'Bu bilgisayara her zaman izin ver'i işaretleyip onaylayın."
        viewModelScope.launch {
            runCatching { mgr.connection(device.target.takeIf { device.serial.isNotBlank() } ?: ("usb:" + device.deviceName), authWaitMs = 45_000) }
                .onSuccess { (dev, conn) ->
                    c.settings.update { it.copy(adbTarget = dev.target, adbEnabled = true) }
                    val model = runCatching { conn.shell("getprop ro.product.model", 5_000).output.trim() }.getOrDefault("")
                    usbStatus = "✓ USB ile bağlandı: ${model.ifBlank { dev.label }}. Ajan artık bu cihazı kullanacak."
                }
                .onFailure { e -> usbStatus = "Hata: ${e.message ?: "USB bağlantısı kurulamadı"}" }
            usbDevices = mgr.listDevices()
            usbBusy = false
        }
    }

    /** Ajan ve araçların kullanacağı etkin cihazı seçer. */
    fun selectAdbDevice(serial: String) {
        c.settings.update { it.copy(adbTarget = serial, adbEnabled = true) }
        adbStatus = "✓ Etkin cihaz: $serial"
    }

    fun pairAdb(hostPort: String, code: String) {
        if (adbBusy) return
        val s = c.settings.settings.value
        if (!s.termuxEnabled || s.termuxUrl.isBlank()) {
            adbStatus = "Hata: Önce yukarıdan Termux köprüsünü etkinleştirin."
            return
        }
        adbBusy = true
        adbStatus = "Eşleştiriliyor…"
        viewModelScope.launch {
            runCatching { c.adb.pair(s.termuxUrl, s.termuxToken, hostPort, code) }
                .onSuccess { (ok, msg) ->
                    adbStatus = if (ok) "✓ $msg" else "Hata: $msg"
                }
                .onFailure { e ->
                    adbStatus = "Hata: ${e.message ?: "Eşleştirme başarısız"}"
                }
            adbBusy = false
        }
    }

    fun connectAdb(hostPort: String) {
        if (adbBusy) return
        val s = c.settings.settings.value
        if (!s.termuxEnabled || s.termuxUrl.isBlank()) {
            adbStatus = "Hata: Önce yukarıdan Termux köprüsünü etkinleştirin."
            return
        }
        adbBusy = true
        adbStatus = "Bağlanıyor…"
        viewModelScope.launch {
            runCatching { c.adb.connect(s.termuxUrl, s.termuxToken, hostPort) }
                .onSuccess { res ->
                    if (res.ok && res.activeSerial.isNotBlank()) {
                        c.settings.update { it.copy(adbTarget = res.activeSerial, adbEnabled = true) }
                    }
                    adbDevices = res.devices
                    adbStatus = if (res.ok) "✓ ${res.message}" else "Hata: ${res.message}"
                }
                .onFailure { e ->
                    adbStatus = "Hata: ${e.message ?: "Bağlanılamadı"}"
                }
            adbBusy = false
        }
    }

    fun exportBackup(uri: Uri) = runBackup("Yedek alındı.") {
        val out = c.app.contentResolver.openOutputStream(uri) ?: throw BackupException("Dosya yazılamadı.")
        out.use { c.backup.export(it) }
        "Yedek alındı."
    }

    fun importBackup(uri: Uri) = runBackup("") {
        val input = c.app.contentResolver.openInputStream(uri) ?: throw BackupException("Dosya açılamadı.")
        input.use { c.backup.import(it).summary }
    }

    private fun runBackup(@Suppress("UNUSED_PARAMETER") ok: String, block: suspend () -> String) {
        backupBusy = true
        backupStatus = null
        viewModelScope.launch {
            backupStatus = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() }
            } catch (e: BackupException) {
                "Hata: ${e.message}"
            } catch (e: Exception) {
                "Hata: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                backupBusy = false
            }
        }
    }

    // ---- Depolama & Sohbet Temizliği ----

    data class StorageStats(
        val chatCount: Int = 0,
        val messageCount: Int = 0,
        val attachmentBytes: Long = 0L,
        val checkpointBytes: Long = 0L,
    )

    var storageStats by mutableStateOf(StorageStats())
    var cleanupBusy by mutableStateOf(false)
    var cleanupStatus by mutableStateOf<String?>(null)

    fun refreshStorageStats() {
        viewModelScope.launch {
            storageStats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                StorageStats(
                    chatCount = c.db.chatDao().countAll(),
                    messageCount = c.db.messageDao().countAll(),
                    attachmentBytes = c.attachments.totalBytes(),
                    checkpointBytes = c.checkpoints.totalBytes(),
                )
            }
        }
    }

    fun clearUnpinnedChats(onDeleted: (List<Long>) -> Unit) = runCleanup {
        val removed = c.engine.deleteUnpinnedChats()
        removed.forEach(c.session::clearChatMemory)
        onDeleted(removed)
        if (removed.isEmpty()) "Silinecek sabitlenmemiş sohbet yok." else "${removed.size} sabitlenmemiş sohbet temizlendi."
    }

    fun clearAllChats(onDeleted: (List<Long>) -> Unit) = runCleanup {
        val removed = c.engine.deleteAllChats()
        removed.forEach(c.session::clearChatMemory)
        onDeleted(removed)
        if (removed.isEmpty()) "Silinecek sohbet yok." else "${removed.size} sohbet kalıcı olarak silindi."
    }

    fun cleanCacheAndOrphans() = runCleanup {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val referenced = c.db.messageDao().allAttachmentJson()
                .flatMap { Attachments.parse(it) }
                .map { it.file }
                .toSet()
            val orphanFiles = c.attachments.sweepOrphans(referenced, minAgeMs = 0L)
            val tempBytes = c.attachments.clearTempCache()
            val chatIds = c.db.chatDao().allIds().toSet()
            val orphanCps = c.checkpoints.pruneOrphans(chatIds)
            if (orphanFiles == 0 && tempBytes == 0L && orphanCps == 0) {
                "Temizlenecek sahipsiz dosya veya önbellek bulunmadı."
            } else {
                val kb = (tempBytes / 1024L).coerceAtLeast(if (tempBytes > 0) 1 else 0)
                "Temizlendi: $orphanFiles sahipsiz ek, $orphanCps eski yedek, ${kb} KB önbellek."
            }
        }
    }

    private fun runCleanup(block: suspend () -> String) {
        if (cleanupBusy) return
        cleanupBusy = true
        cleanupStatus = null
        viewModelScope.launch {
            cleanupStatus = runCatching { block() }.getOrElse { "Hata: ${it.message ?: it.javaClass.simpleName}" }
            refreshStorageStats()
            cleanupBusy = false
        }
    }

    // ---- MCP (Model Context Protocol) Sunucuları ----

    var mcpTestingId by mutableStateOf<String?>(null)
    var mcpStatus by mutableStateOf<String?>(null)

    fun saveMcpServers(list: List<McpServerConfig>) {
        c.settings.update { it.copy(mcpServersJson = McpClient.encodeConfigs(list)) }
    }

    fun testMcpServer(server: McpServerConfig) {
        if (mcpTestingId != null) return
        mcpTestingId = server.id
        mcpStatus = null
        viewModelScope.launch {
            runCatching { c.mcp.listTools(server) }
                .onSuccess { tools ->
                    val names = tools.take(6).joinToString(", ") { it.toolName }
                    mcpStatus = if (tools.isEmpty()) {
                        "${server.name}: Bağlandı (araç bildirmedi)."
                    } else {
                        "${server.name}: Bağlandı · ${tools.size} araç ($names${if (tools.size > 6) "…" else ""})"
                    }
                }
                .onFailure { e ->
                    mcpStatus = "Hata (${server.name}): ${e.message ?: e.javaClass.simpleName}"
                }
            mcpTestingId = null
        }
    }

    fun update(block: (AppSettings) -> AppSettings) = c.settings.update(block)

    val speaking: StateFlow<Long?> get() = c.speaker.speaking
    val speakerPreparing: StateFlow<Boolean> get() = c.speaker.preparing
    val speakerError: StateFlow<String?> get() = c.speaker.error
    fun clearSpeakerError() = c.speaker.clearError()
    val deviceVoices: StateFlow<List<com.kutu.chat.data.DeviceVoice>> get() = c.speaker.deviceVoices
    fun loadDeviceVoices() = c.speaker.loadDeviceVoices()
    fun previewDeviceVoice(name: String, text: String) = c.speaker.previewDeviceVoice(name, -3, text)
    fun stopSpeaking() = c.speaker.stop()

    /** Seçili ses ayarlarıyla kısa bir örnek okutur (id -1 = Türkçe, -2 = İngilizce örnek). */
    fun speakSample(id: Long, text: String) = c.speaker.toggle(id, text)

    fun refreshModels(provider: String = Providers.NVIDIA) {
        viewModelScope.launch { c.models.refresh(provider) }
    }

    fun toggleFavorite(model: String) {
        c.settings.update {
            it.copy(favoriteModels = if (model in it.favoriteModels) it.favoriteModels - model else it.favoriteModels + model)
        }
    }
}

class SkillsViewModel(private val c: AppContainer) : ViewModel() {
    val session: com.kutu.chat.data.UiSessionStore get() = c.session
    var installed by mutableStateOf<List<SkillEntry>>(emptyList())
    var detectedStack by mutableStateOf<List<String>>(emptyList())
    var searchResults by mutableStateOf<List<OnlineSkillHit>>(emptyList())
    var loading by mutableStateOf(false)
    var searching by mutableStateOf(false)
    var status by mutableStateOf<String?>(null)

    private var currentWorkspaceUri: String = ""

    fun load(workspaceUri: String) {
        currentWorkspaceUri = workspaceUri
        loading = true
        viewModelScope.launch {
            val backend = workspaceUri.takeIf { it.isNotBlank() }?.let { runCatching { c.workspaces.open(it) }.getOrNull() }
            val disabled = c.settings.settings.value.disabledSkills
            installed = c.skills.discoverSkills(backend, disabled)
            detectedStack = c.skills.detectProjectStack(backend)
            if (searchResults.isEmpty()) {
                searchResults = c.skills.searchSkills("", githubToken = c.settings.settings.value.githubToken, stackHints = detectedStack, limit = 12)
            }
            loading = false
        }
    }

    fun search(query: String) {
        searching = true
        status = null
        viewModelScope.launch {
            runCatching {
                c.skills.searchSkills(
                    query = query,
                    githubToken = c.settings.settings.value.githubToken,
                    stackHints = detectedStack,
                    limit = 14,
                )
            }.onSuccess {
                searchResults = it
            }.onFailure {
                status = "Hata: ${it.message}"
            }
            searching = false
        }
    }

    fun toggleEnabled(skill: SkillEntry) {
        c.settings.update { s ->
            val next = if (skill.name in s.disabledSkills) s.disabledSkills - skill.name else s.disabledSkills + skill.name
            s.copy(disabledSkills = next)
        }
        load(currentWorkspaceUri)
    }

    fun installHit(hit: OnlineSkillHit, toProject: Boolean) {
        loading = true
        status = null
        viewModelScope.launch {
            runCatching {
                val (desc, body) = if (hit.curatedSlug.isNotBlank()) {
                    val curated = SkillManager.CURATED_SKILLS.first { it.name == hit.curatedSlug }
                    curated.description to curated.instructions
                } else {
                    val raw = c.skills.fetchSkillFromUrl(hit.rawUrl, c.settings.settings.value.githubToken)
                    val parsed = SkillManager.parseSkillMarkdown(raw, fallbackName = hit.name)
                    parsed.description to raw
                }
                if (toProject && currentWorkspaceUri.isNotBlank()) {
                    val backend = c.workspaces.open(currentWorkspaceUri)
                    val entry = c.skills.installToWorkspace(backend, hit.name, desc, body)
                    "Projeye eklendi: ${entry.path}"
                } else {
                    val entry = c.skills.saveGlobalSkill(hit.name, desc, body)
                    "Global becerilere eklendi: ${entry.name}"
                }
            }.onSuccess { msg ->
                status = msg
                load(currentWorkspaceUri)
            }.onFailure { e ->
                status = "Hata: ${e.message ?: "Skill kurulamadı"}"
                loading = false
            }
        }
    }

    fun createCustom(name: String, description: String, instructions: String, toProject: Boolean) {
        if (name.isBlank() || instructions.isBlank()) return
        loading = true
        status = null
        viewModelScope.launch {
            runCatching {
                if (toProject && currentWorkspaceUri.isNotBlank()) {
                    val backend = c.workspaces.open(currentWorkspaceUri)
                    val entry = c.skills.installToWorkspace(backend, name, description, instructions)
                    "Özel skill projeye eklendi: ${entry.path}"
                } else {
                    val entry = c.skills.saveGlobalSkill(name, description, instructions)
                    "Özel global skill eklendi: ${entry.name}"
                }
            }.onSuccess { msg ->
                status = msg
                load(currentWorkspaceUri)
            }.onFailure { e ->
                status = "Hata: ${e.message}"
                loading = false
            }
        }
    }

    fun delete(skill: SkillEntry) {
        viewModelScope.launch {
            val backend = currentWorkspaceUri.takeIf { it.isNotBlank() }?.let { runCatching { c.workspaces.open(it) }.getOrNull() }
            c.skills.deleteSkill(skill, backend)
            status = "Silindi: ${skill.name}"
            load(currentWorkspaceUri)
        }
    }
}

class PersonasViewModel(private val c: AppContainer) : ViewModel() {
    val session: com.kutu.chat.data.UiSessionStore get() = c.session
    val personas: StateFlow<List<PersonaEntity>> = c.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val templates: StateFlow<List<TemplateEntity>> = c.db.templateDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun savePersona(id: Long, name: String, emoji: String, prompt: String, model: String) {
        if (name.isBlank() || prompt.isBlank()) return
        viewModelScope.launch {
            val e = PersonaEntity(
                id = id, name = name.trim(), emoji = emoji.trim().ifBlank { "🤖" },
                systemPrompt = prompt.trim(), model = model.trim(), createdAt = System.currentTimeMillis(),
            )
            if (id == 0L) c.db.personaDao().insert(e)
            else c.db.personaDao().update(e.copy(createdAt = c.db.personaDao().list().firstOrNull { it.id == id }?.createdAt ?: e.createdAt))
        }
    }

    fun deletePersona(id: Long) { viewModelScope.launch { c.db.personaDao().delete(id) } }

    fun saveTemplate(id: Long, title: String, text: String) {
        if (title.isBlank() || text.isBlank()) return
        viewModelScope.launch {
            val e = TemplateEntity(id = id, title = title.trim(), text = text, createdAt = System.currentTimeMillis())
            if (id == 0L) c.db.templateDao().insert(e)
            else c.db.templateDao().update(e.copy(createdAt = c.db.templateDao().list().firstOrNull { it.id == id }?.createdAt ?: e.createdAt))
        }
    }

    fun deleteTemplate(id: Long) { viewModelScope.launch { c.db.templateDao().delete(id) } }
}
