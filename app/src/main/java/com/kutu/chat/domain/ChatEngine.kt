package com.kutu.chat.domain

import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.ApiException
import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.ChatRequest
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.StreamEvent
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.db.ChatEntity
import com.kutu.chat.data.db.DEFAULT_CHAT_TITLE
import com.kutu.chat.data.db.MemoryEntity
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_ASSISTANT
import com.kutu.chat.data.db.ROLE_USER
import com.kutu.chat.data.db.STATUS_DONE
import com.kutu.chat.data.db.STATUS_ERROR
import com.kutu.chat.data.db.STATUS_STREAMING
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.domain.agent.AgentSystemPrompt
import com.kutu.chat.domain.agent.AgentToolEvents
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentToolRecord
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.PendingApproval
import com.kutu.chat.domain.agent.PendingQuestion
import com.kutu.chat.domain.agent.PromptToolProtocol
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.domain.agent.ToolStatus
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Şu anda akmakta olan bir yanıt. UI bunu veritabanındaki yer tutucu mesajın üstüne bindirir. */
data class Generation(
    val chatId: Long,
    val messageId: Long,
    val text: String,
    val reasoning: String,
    /** Geçici durum bilgisi, örn. "Bağlantı koptu, yeniden deneniyor (1/3)…". */
    val notice: String = "",
    /** Kodlama ajanının bu yanıtta yaptığı araç çağrıları. */
    val toolEvents: List<AgentToolRecord> = emptyList(),
    /** Kullanıcı onayı bekleyen dosya değişikliği veya shell komutu. */
    val pendingApproval: PendingApproval? = null,
    /** Modelin ask_user ile sorduğu ve yanıt bekleyen etkileşimli soru. */
    val pendingQuestion: PendingQuestion? = null,
    /** Kodlama ajanı döngü adımı (0 = normal sohbet). */
    val agentStep: Int = 0,
    /** Kodlama ajanı için maksimum adım sayısı (0 = sınırsız). */
    val agentMaxSteps: Int = 0,
)

sealed interface EngineEvent {
    data class MemoryChanged(val added: List<String>, val removed: Int) : EngineEvent
}

/** Yeniden üretimde yeni yer tutucuya aktarılan sürüm listesi. */
private data class VersionCarry(val json: String, val active: Int)

/**
 * Sohbetin tüm "beyni": yanıt üretimi (akış), kodlama ajanı araç döngüsü, kalıcılık, otomatik başlık,
 * uzun sohbet özetleme ve uzun süreli hafıza çıkarımı. Uygulama kapsamında çalıştığı için ekran değişse de üretim sürer.
 */
class ChatEngine(
    private val db: AppDatabase,
    private val api: NvidiaApi,
    private val settingsStore: SettingsStore,
    private val attachmentStore: AttachmentStore,
    private val scope: CoroutineScope,
    private val workspaceOpener: ((String) -> WorkspaceBackend)? = null,
    private val checkpoints: CheckpointStore? = null,
    private val githubSync: GitHubSyncManager? = null,
    private val termuxBridge: TermuxBridge? = null,
) {
    private val chats = db.chatDao()
    private val messages = db.messageDao()
    private val memories = db.memoryDao()

    private val _generations = MutableStateFlow<Map<Long, Generation>>(emptyMap())
    val generations: StateFlow<Map<Long, Generation>> = _generations.asStateFlow()

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val pendingApprovals = ConcurrentHashMap<Long, CompletableDeferred<ApprovalDecision>>()
    private val pendingQuestions = ConcurrentHashMap<Long, CompletableDeferred<String>>()

    private val _activeJobs = MutableStateFlow(0)
    /** Çalışan üretim / arka plan işi sayısı. Sıfırdan büyükken uygulama ön plan servisiyle canlı tutulur. */
    val activeJobs: StateFlow<Int> = _activeJobs.asStateFlow()

    /** Bağlantı kopunca yeniden deneme öncesi bekleme süreleri (ms). Testlerde kısaltılır. */
    @Volatile var retryDelaysMs: List<Long> = listOf(1_500, 4_000, 9_000)

    /** Uygulama süreci yanıt sırasında öldüyse yarım kalan mesajları düzeltir; sahipsiz ek dosyalarını siler. */
    suspend fun recoverInterrupted() {
        for (m in messages.streaming()) {
            if (m.content.isBlank() && m.reasoning.isBlank() && m.toolEvents.isBlank()) {
                messages.delete(m.id)
            } else {
                messages.update(m.copy(status = STATUS_ERROR, error = "Yanıt yarıda kesildi."))
            }
        }
        runCatching {
            val referenced = messages.allAttachmentJson().flatMap { Attachments.parse(it) }.map { it.file }.toSet()
            attachmentStore.sweep(referenced)
        }
    }

    suspend fun createChat(
        model: String,
        systemPrompt: String = "",
        persona: String = "",
        provider: String = Providers.NVIDIA,
        workspaceUri: String = "",
        workspaceName: String = "",
        agentAutoApprove: Boolean = false,
    ): Long {
        val now = System.currentTimeMillis()
        return chats.insert(
            ChatEntity(
                model = model, provider = provider, systemPrompt = systemPrompt, persona = persona,
                createdAt = now, updatedAt = now, workspaceUri = workspaceUri,
                workspaceName = workspaceName, agentAutoApprove = agentAutoApprove,
            ),
        )
    }

    suspend fun deleteChat(chatId: Long) {
        stop(chatId)
        val files = messages.attachmentJsonOfChat(chatId).flatMap { Attachments.parse(it) }
        chats.delete(chatId)
        attachmentStore.delete(files)
        runCatching { checkpoints?.deleteForChat(chatId) }
    }

    /**
     * Mevcut sohbetteki tüm mesajları, ekleri, özeti ve geri alma kayıtlarını temizler;
     * sohbetin başlığı, bağlı proje klasörü, seçili model ve sistem istemi korunur.
     */
    suspend fun clearChat(chatId: Long): Int {
        stop(chatId)
        val count = messages.count(chatId)
        val files = messages.attachmentJsonOfChat(chatId).flatMap { Attachments.parse(it) }
        messages.deleteAllInChat(chatId)
        chats.setSummary(chatId, "", 0L)
        chats.touch(chatId, System.currentTimeMillis())
        attachmentStore.delete(files)
        runCatching { checkpoints?.deleteForChat(chatId) }
        return count
    }

    /** Birden fazla sohbeti güvenli biçimde siler (aktif üretimleri durdurur, ekleri ve yedekleri temizler). */
    suspend fun deleteChats(chatIds: Collection<Long>): List<Long> {
        val unique = chatIds.distinct()
        for (id in unique) deleteChat(id)
        return unique
    }

    /** Sabitlenmemiş tüm sohbetleri siler; sabitlenenler korunur. */
    suspend fun deleteUnpinnedChats(): List<Long> = deleteChats(chats.unpinnedIds())

    /** Hiç mesajı olmayan boş sohbetleri temizler. */
    suspend fun deleteEmptyChats(): List<Long> = deleteChats(chats.emptyChatIds())

    /** [days] günden eski (ve sabitlenmemiş) sohbetleri temizler. */
    suspend fun deleteOlderChats(days: Int = 30): List<Long> {
        val cutoff = System.currentTimeMillis() - days.coerceAtLeast(1) * 86_400_000L
        return deleteChats(chats.olderUnpinnedIds(cutoff))
    }

    /** Tüm sohbetleri kalıcı olarak siler. */
    suspend fun deleteAllChats(): List<Long> = deleteChats(chats.allIds())

    fun isGenerating(chatId: Long) = jobs[chatId]?.isActive == true

    /** Bekleyen dosya değişikliği veya shell komutu onayına kullanıcının kararını iletir. */
    fun respondApproval(chatId: Long, decision: ApprovalDecision) {
        pendingApprovals[chatId]?.complete(decision)
    }

    /** Modelin `ask_user` ile sorduğu soruya kullanıcının yanıtını iletir. */
    fun answerQuestion(chatId: Long, answer: String) {
        pendingQuestions[chatId]?.complete(answer)
    }

    /** Bir araç çağrısının dosya değişikliğini kayıtlı kontrol noktasından geri alır. */
    suspend fun undoToolChange(chatId: Long, messageId: Long, toolCallId: String): Result<String> = runCatching {
        val chat = chats.get(chatId) ?: error("Sohbet bulunamadı.")
        val opener = workspaceOpener ?: error("Çalışma alanı yöneticisi kullanılamıyor.")
        val cpStore = checkpoints ?: error("Geri alma deposu kullanılamıyor.")
        if (chat.workspaceUri.isBlank()) error("Bu sohbette bağlı çalışma alanı yok.")
        val msg = messages.get(messageId) ?: error("Mesaj bulunamadı.")
        val list = AgentToolEvents.parse(msg.toolEvents).toMutableList()
        val idx = list.indexOfFirst { it.id == toolCallId }
        if (idx < 0) error("Araç kaydı bulunamadı.")
        val rec = list[idx]
        if (rec.checkpointId.isBlank()) error("Bu işlem için geri alma kaydı yok.")
        val backend = opener(chat.workspaceUri)
        val cp = cpStore.undo(chatId, rec.checkpointId, backend)
        list[idx] = rec.copy(status = ToolStatus.UNDONE)
        messages.update(msg.copy(toolEvents = AgentToolEvents.encode(list)))
        "Geri alındı: ${cp.summary}"
    }

    fun send(chatId: Long, text: String, attachments: List<Attachment> = emptyList()) {
        val clean = text.trim()
        if ((clean.isEmpty() && attachments.isEmpty()) || isGenerating(chatId)) return
        launchGeneration(chatId) {
            insertUserMessage(chatId, clean, attachments)
            null
        }
    }

    /**
     * Son asistan yanıtını yeniden üretir. Eski yanıt silinmez, sürüm olarak saklanır
     * (hatalı denemeler hariç) ve kullanıcı sürümler arasında gezinebilir.
     */
    fun regenerate(chatId: Long, with: ModelRef? = null) {
        if (isGenerating(chatId)) return
        launchGeneration(chatId, model = with) {
            val list = messages.list(chatId)
            val lastUser = list.lastOrNull { it.role == ROLE_USER } ?: return@launchGeneration null
            val old = list.firstOrNull { it.id > lastUser.id && it.role == ROLE_ASSISTANT }
                ?: return@launchGeneration null
            val versions = Versions.parse(old.versions).toMutableList()
            val active = old.activeVersion.coerceIn(0, maxOf(0, versions.lastIndex))
            if (versions.isEmpty()) versions.add(Versions.snapshot(old)) else versions[active] = Versions.snapshot(old)
            if (old.status == STATUS_ERROR) versions.removeAt(if (versions.size > 1) active else 0)
            versions.add(Version())
            invalidateSummaryIfNeeded(chatId, old.id)
            messages.deleteFrom(chatId, old.id)
            VersionCarry(Versions.encode(versions), versions.lastIndex)
        }
    }

    /** Bir kullanıcı mesajını düzenler (ekleri korunur), ondan sonraki her şeyi siler ve yeniden yanıtlatır. */
    fun editAndResend(chatId: Long, messageId: Long, newText: String) {
        val clean = newText.trim()
        if (isGenerating(chatId)) return
        launchGeneration(chatId) {
            val original = messages.get(messageId) ?: return@launchGeneration null
            val kept = Attachments.parse(original.attachments)
            if (clean.isEmpty() && kept.isEmpty()) return@launchGeneration null
            invalidateSummaryIfNeeded(chatId, messageId)
            // Sonraki mesajların (yeniden üretim sürümleri dahil) ekleri sahipsiz kalmasın.
            val later = messages.list(chatId).filter { it.id > messageId }
                .flatMap { Attachments.parse(it.attachments) }
            messages.deleteFrom(chatId, messageId)
            attachmentStore.delete(later)
            insertUserMessage(chatId, clean, kept)
            null
        }
    }

    /** Tek bir mesajı siler. Kullanıcı mesajıysa hemen ardındaki yanıtı da siler. */
    suspend fun deleteMessage(chatId: Long, messageId: Long) {
        if (isGenerating(chatId)) return
        val list = messages.list(chatId)
        val index = list.indexOfFirst { it.id == messageId }
        if (index < 0) return
        val doomed = mutableListOf(list[index])
        if (list[index].role == ROLE_USER) {
            list.getOrNull(index + 1)?.takeIf { it.role == ROLE_ASSISTANT }?.let { doomed.add(it) }
        }
        invalidateSummaryIfNeeded(chatId, doomed.minOf { it.id })
        doomed.forEach { messages.delete(it.id) }
        attachmentStore.delete(doomed.flatMap { Attachments.parse(it.attachments) })
    }

    /** [messageId] sonrasındaki tüm mesajları temizler; seçilen mesajın kendisi korunur. */
    suspend fun pruneAfterMessage(chatId: Long, messageId: Long): Int {
        if (isGenerating(chatId)) return 0
        val doomed = messages.list(chatId).filter { it.id > messageId }
        if (doomed.isEmpty()) return 0
        invalidateSummaryIfNeeded(chatId, doomed.minOf { it.id })
        messages.deleteAfter(chatId, messageId)
        attachmentStore.delete(doomed.flatMap { Attachments.parse(it.attachments) })
        chats.touch(chatId, System.currentTimeMillis())
        return doomed.size
    }

    /** Sohbetteki hatalı (STATUS_ERROR) yanıtları tek seferde temizler. */
    suspend fun deleteErrorMessages(chatId: Long): Int {
        if (isGenerating(chatId)) return 0
        val doomed = messages.list(chatId).filter { it.status == STATUS_ERROR }
        if (doomed.isEmpty()) return 0
        invalidateSummaryIfNeeded(chatId, doomed.minOf { it.id })
        doomed.forEach { messages.delete(it.id) }
        attachmentStore.delete(doomed.flatMap { Attachments.parse(it.attachments) })
        chats.touch(chatId, System.currentTimeMillis())
        return doomed.size
    }

    /** Asistan yanıtının başka bir sürümünü etkin yapar. */
    suspend fun switchVersion(messageId: Long, target: Int) {
        val m = messages.get(messageId) ?: return
        if (isGenerating(m.chatId)) return
        val versions = Versions.parse(m.versions).toMutableList()
        if (target !in versions.indices) return
        val active = m.activeVersion.coerceIn(0, versions.lastIndex)
        if (target == active) return
        versions[active] = Versions.snapshot(m)
        messages.update(
            Versions.apply(m, versions[target]).copy(versions = Versions.encode(versions), activeVersion = target),
        )
    }

    fun stop(chatId: Long) {
        pendingApprovals.remove(chatId)?.cancel()
        pendingQuestions.remove(chatId)?.cancel()
        jobs[chatId]?.cancel()
    }

    fun stopAll() {
        pendingApprovals.values.forEach { it.cancel() }
        pendingApprovals.clear()
        pendingQuestions.values.forEach { it.cancel() }
        pendingQuestions.clear()
        jobs.values.forEach { it.cancel() }
    }

    /** Hata ile yarıda kalmış son yanıtı, kaldığı yerden sürdürür. */
    fun continueMessage(chatId: Long) {
        if (isGenerating(chatId)) return
        launchGeneration(chatId, resumeLast = true) { null }
    }

    private suspend fun insertUserMessage(chatId: Long, text: String, attachments: List<Attachment>) {
        val now = System.currentTimeMillis()
        messages.insert(
            MessageEntity(
                chatId = chatId, role = ROLE_USER, content = text, createdAt = now,
                attachments = Attachments.encode(attachments),
            ),
        )
        chats.touch(chatId, now)
        val chat = chats.get(chatId)
        if (chat != null && !chat.titleLocked && chat.title == DEFAULT_CHAT_TITLE) {
            val seed = text.ifBlank { attachments.firstOrNull()?.name.orEmpty() }
            if (seed.isNotBlank()) chats.setTitle(chatId, seed.replace(Regex("\\s+"), " ").take(40), false)
        }
    }

    private suspend fun invalidateSummaryIfNeeded(chatId: Long, deletedFromId: Long) {
        val chat = chats.get(chatId) ?: return
        if (chat.summary.isNotEmpty() && deletedFromId <= chat.summarizedUpTo) {
            chats.setSummary(chatId, "", 0)
        }
    }

    private fun launchGeneration(chatId: Long, resumeLast: Boolean = false, model: ModelRef? = null, prepare: suspend () -> VersionCarry?) {
        _activeJobs.update { it + 1 }
        val job = scope.launch {
            val carry = prepare()
            val resumeId = if (resumeLast) {
                messages.list(chatId).lastOrNull()
                    ?.takeIf { it.role == ROLE_ASSISTANT && it.status == STATUS_ERROR && it.content.isNotBlank() }?.id
                    ?: return@launch
            } else null
            runGeneration(chatId, carry, resumeId, model)
        }
        jobs[chatId] = job
        job.invokeOnCompletion {
            jobs.remove(chatId, job)
            _activeJobs.update { it - 1 }
        }
    }

    /** [override]: yalnızca bu yanıt için başka bir model (ör. "başka modelle yanıtla"); sohbetin modeli değişmez. */
    private suspend fun runGeneration(chatId: Long, carry: VersionCarry?, resumeId: Long? = null, override: ModelRef? = null) {
        val chat = chats.get(chatId) ?: return
        val ref = override ?: ModelRef(chat.provider, chat.model)
        val provider = Providers.byId(ref.provider)
        // API istemcisi anahtarı ve adresi ayarlardan okur; seçilen sağlayıcınınkiler yerleştirilir.
        val settings = settingsStore.settings.value.forProvider(ref.provider)
        val startedAt = System.currentTimeMillis()
        var firstTokenMs = 0L
        // Sağlayıcılar parametrelerde ayrışır; 400 ile reddedilen parametre bir kez uyarlanıp yeniden denenir.
        var completionTokens = provider?.completionTokensParam == true
        var sendTemperature = true
        val history = messages.list(chatId)
        // Kaldığı yerden devam: yarım kalan yanıt bağlama "asistan" mesajı olarak eklenir, bağlamdan çıkarılır.
        val resumed = resumeId?.let { id -> history.firstOrNull { it.id == id } }
        val baseHistory = if (resumed != null) history.filter { it.id != resumed.id } else history
        val mems = if (settings.memoryEnabled) memories.list() else emptyList()
        val context = withContext(Dispatchers.IO) {
            ContextBuilder.build(settings, chat, mems, baseHistory, source = attachmentStore)
        }
        val hadImages = context.any { it.images.isNotEmpty() }

        // Çalışma alanı bağlıysa (ve kaldığı yerden düz devam değilse) kodlama ajanı döngüsüne geç.
        if (chat.workspaceUri.isNotBlank() && workspaceOpener != null && resumed == null) {
            runAgentGeneration(chat, ref, settings, context, carry, startedAt, completionTokens, sendTemperature, hadImages)
            return
        }

        var current: MessageEntity
        if (resumed != null) {
            current = resumed.copy(status = STATUS_STREAMING, error = "")
            messages.update(current)
        } else {
            val placeholder = MessageEntity(
                chatId = chatId,
                role = ROLE_ASSISTANT,
                content = "",
                model = ref.key,
                status = STATUS_STREAMING,
                createdAt = System.currentTimeMillis(),
                versions = carry?.json.orEmpty(),
                activeVersion = carry?.active ?: 0,
            )
            current = placeholder.copy(id = messages.insert(placeholder))
        }
        val messageId = current.id

        val text = StringBuilder(resumed?.content.orEmpty())
        val reasoning = StringBuilder(resumed?.reasoning.orEmpty())
        var notice = ""
        var lastUi = 0L
        var lastDb = 0L
        fun publish() {
            _generations.update { it + (chatId to Generation(chatId, messageId, text.toString(), reasoning.toString(), notice)) }
        }
        publish()

        var failure: String? = null
        try {
            var attempt = 0
            while (true) {
                try {
                    // Bu turda zaten yazılmış bir yanıt kısmı varsa model kaldığı yerden sürdürür; yoksa baştan başlar.
                    val soFar = splitThinking(text.toString(), "").answer
                    val requestMessages = if (soFar.isNotBlank()) {
                        context + ChatMessageDto("assistant", soFar) + ChatMessageDto("user", CONTINUE_PROMPT)
                    } else {
                        text.setLength(0); reasoning.setLength(0)
                        context
                    }
                    val request = ChatRequest(
                        model = ref.model,
                        messages = requestMessages,
                        stream = true,
                        temperature = settings.temperature.takeIf { sendTemperature },
                        maxTokens = settings.maxTokens.takeIf { !completionTokens },
                        maxCompletionTokens = settings.maxTokens.takeIf { completionTokens },
                    )
                    api.streamChat(settings, request).collect { event ->
                        if (event is StreamEvent.Chunk) {
                            if (notice.isNotEmpty()) notice = ""
                            if (firstTokenMs == 0L && (event.content.isNotEmpty() || event.reasoning.isNotEmpty())) {
                                firstTokenMs = System.currentTimeMillis() - startedAt
                            }
                            text.append(event.content)
                            reasoning.append(event.reasoning)
                            if (event.content.isNotEmpty() && text.length >= 160) {
                                com.kutu.chat.domain.agent.OutputGuard.detectDegeneration(text.toString())?.let { reason ->
                                    throw ApiException(reason, retriable = false)
                                }
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastUi >= UI_THROTTLE_MS) {
                                lastUi = now
                                publish()
                            }
                            if (now - lastDb >= DB_THROTTLE_MS) {
                                lastDb = now
                                current = current.copy(content = text.toString(), reasoning = reasoning.toString())
                                messages.update(current)
                            }
                        }
                    }
                    break
                } catch (e: ApiException) {
                    val msg = e.message.orEmpty().lowercase()
                    if (e.code == 400 && !completionTokens && "max_tokens" in msg && "max_completion_tokens" in msg) {
                        completionTokens = true; continue
                    }
                    if (e.code == 400 && sendTemperature && "temperature" in msg) {
                        sendTemperature = false; continue
                    }
                    // Geçici ağ sorunu (örn. uygulama arka plana atıldı, ağ değişti): bekleyip aynı yanıtı sürdür.
                    if (!e.retriable || attempt >= retryDelaysMs.size) throw e
                    val wait = retryDelaysMs[attempt]
                    attempt++
                    notice = "Bağlantı koptu, yeniden deneniyor ($attempt/${retryDelaysMs.size})…"
                    current = current.copy(content = text.toString(), reasoning = reasoning.toString())
                    messages.update(current)   // yarım yanıtı hemen kaydet; süreç ölse bile kaybolmaz
                    publish()
                    delay(wait)
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                finish(chatId, current, text.toString(), reasoning.toString(), error = null)
                _generations.update { it - chatId }
            }
            throw e
        } catch (e: ApiException) {
            failure = e.message ?: "Bilinmeyen hata"
            markUnavailableIfGone(e, ref.key)
            if (hadImages && e.code in IMAGE_REJECT_CODES) {
                val msg = e.message.orEmpty().lowercase()
                if ("multimodal" in msg || "image" in msg || "vision" in msg) {
                    settingsStore.update { it.copy(visionRejected = it.visionRejected + ref.key, visionConfirmed = it.visionConfirmed - ref.key) }
                }
                failure += "\n\nBu model görselleri desteklemiyor olabilir. Görsel destekli bir model seçin " +
                    "(örn. gemma-4-31b-it) ya da görseli kaldırıp tekrar deneyin."
            }
            if (e.retriable && splitThinking(text.toString(), "").answer.isNotBlank()) {
                failure += "\n\nYanıtın bir kısmı kaydedildi; “Devam et” ile kaldığı yerden sürdürebilirsiniz."
            }
        } catch (e: Exception) {
            failure = "Beklenmeyen hata: ${e.message ?: e.javaClass.simpleName}"
        }

        val finalText = text.toString()
        if (failure == null) {
            val split = splitThinking(finalText, reasoning.toString())
            failure = when {
                finalText.isBlank() && reasoning.isBlank() ->
                    "Model boş yanıt döndürdü. Başka bir model deneyin ya da tekrar üretin."
                split.answer.isBlank() ->
                    "Model yalnızca düşündü ve cevaba geçemedi (token sınırı dolmuş olabilir). " +
                        "Ayarlar'dan maksimum yanıt uzunluğunu artırın ya da düşünmeyen bir model seçin."
                else -> null
            }
        }
        current = current.copy(durationMs = System.currentTimeMillis() - startedAt, firstTokenMs = firstTokenMs)
        finish(chatId, current, finalText, reasoning.toString(), failure)
        _generations.update { it - chatId }

        if (failure == null && hadImages && ref.key !in settings.visionConfirmed) {
            settingsStore.update { it.copy(visionConfirmed = it.visionConfirmed + ref.key, visionRejected = it.visionRejected - ref.key) }
        }
        if (failure == null) {
            tracked { postProcess(chatId) }
        }
    }

    /**
     * Kodlama ajanı döngüsü: model araç çağrıları ürettikçe telefondaki çalışma alanında çalıştırır,
     * değişikliklerde (otonom mod kapalıysa) diff önizlemesiyle kullanıcı onayı bekler ve sonucu modele geri besler.
     */
    private suspend fun runAgentGeneration(
        chat: ChatEntity,
        ref: ModelRef,
        settings: com.kutu.chat.data.AppSettings,
        baseContext: List<ChatMessageDto>,
        carry: VersionCarry?,
        startedAt: Long,
        initialCompletionTokens: Boolean,
        initialSendTemperature: Boolean,
        hadImages: Boolean,
    ) {
        val chatId = chat.id
        var completionTokens = initialCompletionTokens
        var sendTemperature = initialSendTemperature
        var firstTokenMs = 0L
        var autoApprove = chat.agentAutoApprove
        val unlimitedSteps = settings.agentMaxSteps <= 0
        val maxSteps = if (unlimitedSteps) 500 else settings.agentMaxSteps.coerceIn(5, 300)

        val placeholder = MessageEntity(
            chatId = chatId,
            role = ROLE_ASSISTANT,
            content = "",
            model = ref.key,
            status = STATUS_STREAMING,
            createdAt = System.currentTimeMillis(),
            versions = carry?.json.orEmpty(),
            activeVersion = carry?.active ?: 0,
        )
        var current = placeholder.copy(id = messages.insert(placeholder))
        val messageId = current.id

        val fullText = StringBuilder()
        val fullReasoning = StringBuilder()
        val toolRecords = ArrayList<AgentToolRecord>()
        var liveStepText = ""
        var liveStepReasoning = ""
        var notice = ""
        var pendingApproval: PendingApproval? = null
        var pendingQuestion: PendingQuestion? = null
        var currentStep = 1
        var lastUi = 0L
        var lastDb = 0L

        fun combinedText(): String = when {
            fullText.isEmpty() -> liveStepText
            liveStepText.isBlank() -> fullText.toString()
            else -> fullText.toString() + "\n\n" + liveStepText
        }

        fun combinedReasoning(): String = when {
            fullReasoning.isEmpty() -> liveStepReasoning
            liveStepReasoning.isBlank() -> fullReasoning.toString()
            else -> fullReasoning.toString() + "\n\n" + liveStepReasoning
        }

        fun publish() {
            _generations.update {
                it + (chatId to Generation(
                    chatId = chatId,
                    messageId = messageId,
                    text = combinedText(),
                    reasoning = combinedReasoning(),
                    notice = notice,
                    toolEvents = toolRecords.toList(),
                    pendingApproval = pendingApproval,
                    pendingQuestion = pendingQuestion,
                    agentStep = currentStep,
                    agentMaxSteps = if (unlimitedSteps) 0 else maxSteps,
                ))
            }
        }
        publish()

        var failure: String? = null
        try {
            val backend = workspaceOpener!!.invoke(chat.workspaceUri)
            val hasShell = backend.nativeDir != null
            val gitLink = githubSync?.getLink(chat.workspaceUri)
            val liveSettings = settingsStore.settings.value
            val hasTermux = termuxBridge != null && liveSettings.termuxEnabled && liveSettings.termuxUrl.isNotBlank()
            val topEntries = runCatching {
                backend.listDir("", maxDepth = 2, maxEntries = 35).map { if (it.isDir) "${it.path}/" else it.path }
            }.getOrDefault(emptyList())
            val projectRules = runCatching {
                val rulePath = listOf("KUTU.md", ".kutu/rules.md").firstOrNull { backend.exists(it) && !backend.isDirectory(it) }
                if (rulePath != null) backend.readFile(rulePath, maxBytes = 12_000) else ""
            }.getOrDefault("")
            val executor = AgentToolExecutor(
                backend = backend,
                checkpoints = checkpoints,
                chatId = chatId,
                workspaceUri = chat.workspaceUri,
                githubSync = githubSync,
                githubToken = liveSettings.githubToken,
                termuxBridge = if (hasTermux) termuxBridge else null,
                termuxUrl = liveSettings.termuxUrl,
                termuxToken = liveSettings.termuxToken,
            )
            var usePromptFallback = false

            fun buildConversationSystem(promptFallback: Boolean): ChatMessageDto {
                val baseSys = baseContext.firstOrNull { it.role == "system" }?.content.orEmpty()
                val agentAppendix = AgentSystemPrompt.build(
                    workspaceName = chat.workspaceName.ifBlank { "Proje" },
                    rootPath = backend.rootDisplayPath,
                    topEntries = topEntries,
                    hasShell = hasShell,
                    promptFallbackMode = promptFallback,
                    githubRepo = gitLink?.fullName.orEmpty(),
                    githubBranch = gitLink?.branch.orEmpty(),
                    hasTermux = hasTermux,
                    projectRules = projectRules,
                )
                return ChatMessageDto("system", baseSys + agentAppendix)
            }

            val conversation = ArrayList<ChatMessageDto>().apply {
                add(buildConversationSystem(promptFallback = false))
                addAll(baseContext.filter { it.role != "system" })
            }

            val toolDefs = AgentTools.definitions(
                includeShell = hasShell,
                includeGitHub = gitLink != null,
                includeTermux = hasTermux,
            )
            // Kodlama ajanı araç çağrılarında düşük sıcaklık kullanmak JSON ve örnekleme çökmesini (anlamsız metni) önler.
            val agentTemperature = settings.temperature.coerceAtMost(0.3f)

            for (step in 1..maxSteps) {
                currentStep = step
                liveStepText = ""
                liveStepReasoning = ""
                if (step > 3) {
                    com.kutu.chat.domain.agent.OutputGuard.compactConversationToolResults(conversation, keepRecent = 8)
                }
                notice = if (step > 1) {
                    if (unlimitedSteps) "Adım $step…" else "Adım $step/$maxSteps…"
                } else ""
                publish()

                var stepTextBuf = StringBuilder()
                var stepReasonBuf = StringBuilder()
                val callAccumulators = LinkedHashMap<Int, ToolCallAccumulator>()

                var attempt = 0
                while (true) {
                    try {
                        stepTextBuf = StringBuilder()
                        stepReasonBuf = StringBuilder()
                        callAccumulators.clear()
                        val request = ChatRequest(
                            model = ref.model,
                            messages = conversation,
                            stream = true,
                            temperature = agentTemperature.takeIf { sendTemperature },
                            maxTokens = settings.maxTokens.takeIf { !completionTokens },
                            maxCompletionTokens = settings.maxTokens.takeIf { completionTokens },
                            tools = if (usePromptFallback) null else toolDefs,
                            toolChoice = if (usePromptFallback) null else "auto",
                        )
                        api.streamChat(settings, request).collect { event ->
                            if (event is StreamEvent.Chunk) {
                                if (firstTokenMs == 0L && (event.content.isNotEmpty() || event.reasoning.isNotEmpty() || event.toolCallDeltas.isNotEmpty())) {
                                    firstTokenMs = System.currentTimeMillis() - startedAt
                                }
                                if (event.content.isNotEmpty()) stepTextBuf.append(event.content)
                                if (event.reasoning.isNotEmpty()) stepReasonBuf.append(event.reasoning)
                                for (delta in event.toolCallDeltas) {
                                    val acc = callAccumulators.getOrPut(delta.index) { ToolCallAccumulator() }
                                    if (!delta.id.isNullOrBlank()) acc.id = delta.id
                                    if (!delta.function?.name.isNullOrBlank()) acc.name.append(delta.function!!.name)
                                    if (!delta.function?.arguments.isNullOrEmpty()) acc.arguments.append(delta.function!!.arguments)
                                }
                                val rawLive = stepTextBuf.toString()
                                if (event.content.isNotEmpty() && rawLive.length >= 160) {
                                    com.kutu.chat.domain.agent.OutputGuard.detectDegeneration(rawLive)?.let { reason ->
                                        throw ApiException(reason, retriable = false)
                                    }
                                }
                                val tagStart = rawLive.indexOf("<tool_call>", ignoreCase = true)
                                liveStepText = if (tagStart >= 0) rawLive.substring(0, tagStart).trimEnd() else rawLive
                                liveStepReasoning = stepReasonBuf.toString()
                                notice = when {
                                    callAccumulators.isNotEmpty() -> {
                                        val lastFn = callAccumulators.values.lastOrNull()?.name?.toString()?.trim().orEmpty()
                                        if (lastFn.isNotBlank()) "Araç hazırlanıyor: ${AgentTools.displayTitle(lastFn)}…"
                                        else "Araç çağrısı hazırlanıyor…"
                                    }
                                    tagStart >= 0 -> "Araç çağrısı hazırlanıyor…"
                                    else -> ""
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastUi >= UI_THROTTLE_MS) {
                                    lastUi = now
                                    publish()
                                }
                                if (now - lastDb >= DB_THROTTLE_MS) {
                                    lastDb = now
                                    current = current.copy(
                                        content = combinedText(),
                                        reasoning = combinedReasoning(),
                                        toolEvents = AgentToolEvents.encode(toolRecords),
                                    )
                                    messages.update(current)
                                }
                            }
                        }
                        break
                    } catch (e: ApiException) {
                        val msg = e.message.orEmpty().lowercase()
                        if (e.code == 400 && !completionTokens && "max_tokens" in msg && "max_completion_tokens" in msg) {
                            completionTokens = true; continue
                        }
                        if (e.code == 400 && sendTemperature && "temperature" in msg) {
                            sendTemperature = false; continue
                        }
                        if (e.code in setOf(400, 422) && !usePromptFallback && ("tool" in msg || "function" in msg || "unsupported" in msg)) {
                            usePromptFallback = true
                            conversation[0] = buildConversationSystem(promptFallback = true)
                            notice = "Model yerel araç çağrısını desteklemiyor; uyumlu kipte devam ediliyor…"
                            publish()
                            continue
                        }
                        if (!e.retriable || attempt >= retryDelaysMs.size) throw e
                        val wait = retryDelaysMs[attempt]
                        attempt++
                        notice = "Bağlantı koptu, yeniden deneniyor ($attempt/${retryDelaysMs.size})…"
                        publish()
                        delay(wait)
                    }
                }

                val rawStepText = stepTextBuf.toString()
                val rawStepReason = stepReasonBuf.toString()
                val nativeCalls = callAccumulators.entries.sortedBy { it.key }.mapIndexedNotNull { idx, (_, acc) ->
                    val fnName = acc.name.toString().trim()
                    if (fnName.isEmpty()) null
                    else ToolCallDto(
                        id = acc.id.ifBlank { "call_${step}_$idx" },
                        function = ToolCallFunctionDto(fnName, acc.arguments.toString()),
                    )
                }

                val calls: List<ToolCallDto>
                val visibleStepText: String
                if (nativeCalls.isNotEmpty()) {
                    calls = nativeCalls
                    visibleStepText = rawStepText.trim()
                } else {
                    val parsed = PromptToolProtocol.parse(rawStepText, step)
                    calls = parsed.calls
                    visibleStepText = parsed.cleanedText
                }

                if (visibleStepText.isNotBlank()) {
                    if (fullText.isNotEmpty()) fullText.append("\n\n")
                    fullText.append(visibleStepText)
                }
                if (rawStepReason.isNotBlank()) {
                    if (fullReasoning.isNotEmpty()) fullReasoning.append("\n\n")
                    fullReasoning.append(rawStepReason)
                }
                liveStepText = ""
                liveStepReasoning = ""

                if (calls.isEmpty()) {
                    publish()
                    break
                }

                // Asistanın araç çağırma turunu konuşmaya ekle.
                if (nativeCalls.isNotEmpty()) {
                    conversation.add(ChatMessageDto(role = "assistant", content = visibleStepText, toolCalls = calls))
                } else {
                    conversation.add(ChatMessageDto(role = "assistant", content = rawStepText))
                }

                for (call in calls) {
                    val tStart = System.currentTimeMillis()
                    val prepared = executor.prepare(call.id, call.function.name, call.function.arguments)
                    val recordIdx = toolRecords.size
                    toolRecords.add(
                        AgentToolRecord(
                            id = call.id,
                            name = call.function.name,
                            summary = prepared.summary,
                            argumentsJson = call.function.arguments,
                            status = ToolStatus.RUNNING,
                            diff = prepared.diff,
                            addedLines = prepared.addedLines,
                            removedLines = prepared.removedLines,
                        ),
                    )
                    notice = "${AgentTools.displayTitle(call.function.name)}: ${prepared.summary}"
                    publish()

                    val toolModelOutput: String
                    if (prepared.preError == null && prepared.pendingQuestion != null) {
                        // Etkileşimli anket/soru aracı: otonom mod açık olsa bile kullanıcı yanıtını bekler.
                        toolRecords[recordIdx] = toolRecords[recordIdx].copy(status = ToolStatus.AWAITING_ANSWER)
                        pendingQuestion = prepared.pendingQuestion
                        notice = "Yanıtınız bekleniyor"
                        publish()

                        val qGate = CompletableDeferred<String>()
                        pendingQuestions[chatId] = qGate
                        val answer = try {
                            qGate.await().trim()
                        } finally {
                            pendingQuestions.remove(chatId, qGate)
                            pendingQuestion = null
                        }
                        val formatted = if (answer.isBlank()) "Kullanıcı soruyu atladı." else answer
                        toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                            status = ToolStatus.COMPLETED,
                            output = formatted,
                            durationMs = System.currentTimeMillis() - tStart,
                        )
                        toolModelOutput = if (answer.isBlank()) {
                            "Kullanıcı bu soruyu atladı. En makul varsayılanla devam edin."
                        } else {
                            "Kullanıcı yanıtı: $answer"
                        }
                    } else {
                        // Onay gereken değişiklik veya shell komutu: otonom mod kapalıysa kullanıcı kararını bekle.
                        var rejected = false
                        if (prepared.preError == null && prepared.mutating && !autoApprove) {
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(status = ToolStatus.AWAITING_APPROVAL)
                            pendingApproval = PendingApproval(
                                toolCallId = call.id,
                                toolName = call.function.name,
                                summary = prepared.summary,
                                detail = prepared.detail,
                                diff = prepared.diff,
                                addedLines = prepared.addedLines,
                                removedLines = prepared.removedLines,
                            )
                            notice = "Onayınız bekleniyor: ${prepared.summary}"
                            publish()

                            val gate = CompletableDeferred<ApprovalDecision>()
                            pendingApprovals[chatId] = gate
                            val decision = try {
                                gate.await()
                            } finally {
                                pendingApprovals.remove(chatId, gate)
                                pendingApproval = null
                            }
                            when (decision) {
                                ApprovalDecision.APPROVE -> Unit
                                ApprovalDecision.APPROVE_AND_AUTO -> {
                                    autoApprove = true
                                    chats.setAgentAutoApprove(chatId, true)
                                }
                                ApprovalDecision.REJECT -> rejected = true
                            }
                        }

                        if (rejected) {
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                                status = ToolStatus.REJECTED,
                                output = "Kullanıcı tarafından reddedildi.",
                                durationMs = System.currentTimeMillis() - tStart,
                            )
                            toolModelOutput = "Kullanıcı bu işlemi reddetti. Başka bir yaklaşım önerin veya nasıl devam etmek istediğini sorun."
                        } else {
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(status = ToolStatus.RUNNING)
                            notice = "${AgentTools.displayTitle(call.function.name)} çalışıyor…"
                            publish()
                            val res = executor.execute(prepared)
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                                status = if (res.ok) ToolStatus.COMPLETED else ToolStatus.ERROR,
                                diff = res.diff,
                                addedLines = res.addedLines,
                                removedLines = res.removedLines,
                                output = res.displayOutput,
                                checkpointId = res.checkpointId,
                                durationMs = System.currentTimeMillis() - tStart,
                            )
                            toolModelOutput = res.modelOutput
                        }
                    }

                    if (nativeCalls.isNotEmpty()) {
                        conversation.add(
                            ChatMessageDto(
                                role = "tool",
                                content = toolModelOutput,
                                toolCallId = call.id,
                                name = call.function.name,
                            ),
                        )
                    } else {
                        conversation.add(
                            ChatMessageDto(
                                role = "user",
                                content = PromptToolProtocol.formatToolResult(call, toolModelOutput),
                            ),
                        )
                    }

                    current = current.copy(
                        content = fullText.toString(),
                        reasoning = fullReasoning.toString(),
                        toolEvents = AgentToolEvents.encode(toolRecords),
                    )
                    messages.update(current)
                    publish()
                }

                if (step == maxSteps) {
                    if (fullText.isNotEmpty()) fullText.append("\n\n")
                    fullText.append("_Maksimum adım sınırına ($maxSteps) ulaşıldı. Devam etmemi isterseniz “Devam et” yazabilirsiniz._")
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                pendingApprovals.remove(chatId)?.cancel()
                pendingQuestions.remove(chatId)?.cancel()
                val settled = toolRecords.map {
                    if (it.status == ToolStatus.RUNNING || it.status == ToolStatus.AWAITING_APPROVAL || it.status == ToolStatus.AWAITING_ANSWER) {
                        it.copy(status = ToolStatus.REJECTED, output = it.output.ifBlank { "Durduruldu." })
                    } else it
                }
                current = current.copy(toolEvents = AgentToolEvents.encode(settled))
                finish(chatId, current, combinedText(), combinedReasoning(), error = null)
                _generations.update { it - chatId }
            }
            throw e
        } catch (e: ApiException) {
            failure = e.message ?: "Bilinmeyen hata"
            markUnavailableIfGone(e, ref.key)
        } catch (e: Exception) {
            failure = "Ajan hatası: ${e.message ?: e.javaClass.simpleName}"
        }

        var finalText = combinedText()
        val finalReasoning = combinedReasoning()
        if (failure == null) {
            val split = splitThinking(finalText, finalReasoning)
            when {
                finalText.isBlank() && finalReasoning.isBlank() && toolRecords.isEmpty() ->
                    failure = "Model boş yanıt döndürdü. Başka bir model deneyin ya da tekrar üretin."
                split.answer.isBlank() && toolRecords.isNotEmpty() ->
                    finalText = "İşlemler tamamlandı (${toolRecords.size} araç çağrısı)."
                split.answer.isBlank() && toolRecords.isEmpty() ->
                    failure = "Model yalnızca düşündü ve cevaba geçemedi (token sınırı dolmuş olabilir). " +
                        "Ayarlar'dan maksimum yanıt uzunluğunu artırın ya da düşünmeyen bir model seçin."
            }
        }
        current = current.copy(
            durationMs = System.currentTimeMillis() - startedAt,
            firstTokenMs = firstTokenMs,
            toolEvents = AgentToolEvents.encode(toolRecords),
        )
        finish(chatId, current, finalText, finalReasoning, failure)
        _generations.update { it - chatId }

        if (failure == null && hadImages && ref.key !in settings.visionConfirmed) {
            settingsStore.update { it.copy(visionConfirmed = it.visionConfirmed + ref.key, visionRejected = it.visionRejected - ref.key) }
        }
        if (failure == null) {
            tracked { postProcess(chatId) }
        }
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    /** Arka plan işi çalıştığı sürece [activeJobs] > 0 olur; ön plan servisi buna göre açık kalır. */
    private fun tracked(block: suspend () -> Unit) {
        _activeJobs.update { it + 1 }
        scope.launch { try { block() } finally { _activeJobs.update { it - 1 } } }
    }

    private suspend fun finish(chatId: Long, base: MessageEntity, text: String, reasoning: String, error: String?) {
        if (error == null && text.isBlank() && reasoning.isBlank() && base.toolEvents.isBlank()) {
            val versions = Versions.parse(base.versions)
            if (versions.size > 1) {
                // Boş kalan yeni sürümü at, önceki sürüme dön.
                val rest = versions.toMutableList().also { it.removeAt(base.activeVersion.coerceIn(0, it.lastIndex)) }
                val target = (base.activeVersion - 1).coerceIn(0, rest.lastIndex)
                messages.update(Versions.apply(base, rest[target]).copy(versions = Versions.encode(rest), activeVersion = target))
            } else {
                messages.delete(base.id)
            }
            return
        }
        messages.update(
            base.copy(
                content = text,
                reasoning = reasoning,
                status = if (error == null) STATUS_DONE else STATUS_ERROR,
                error = error.orEmpty(),
            ),
        )
        chats.touch(chatId, System.currentTimeMillis())
    }

    // ---- Arka plan işleri: başlık, hafıza, özet ---------------------------------------------

    private suspend fun postProcess(chatId: Long) {
        runCatching { generateTitle(chatId) }
        runCatching { extractMemory(chatId) }
        runCatching { summarizeIfNeeded(chatId) }
    }

    /**
     * Başlık/özet/hafıza için küçük modeli dener; anahtarı yoksa ya da model kaldırılmışsa
     * sohbetin kendi modeline düşer (o az önce yanıt verdiği için çalıştığı bilinir).
     */
    private suspend fun background(prompt: List<ChatMessageDto>, maxTokens: Int, chat: ChatEntity? = null): String {
        val base = settingsStore.settings.value
        val candidates = listOfNotNull(base.memoryRef, chat?.let { ModelRef(it.provider, it.model) }, base.defaultRef)
            .filter { it.model.isNotBlank() && it.key !in base.unavailableModels && base.forProvider(it.provider).apiKey.isNotBlank() }
            .distinct()
        var last: ApiException? = null
        for (ref in candidates) {
            val s = base.forProvider(ref.provider)
            var completionTokens = Providers.byId(ref.provider)?.completionTokensParam == true
            var temperature: Float? = 0f
            var tries = 0
            while (tries++ < 3) {
                try {
                    return api.complete(
                        s,
                        ChatRequest(
                            model = ref.model, messages = prompt, stream = false, temperature = temperature,
                            maxTokens = maxTokens.takeIf { !completionTokens }, maxCompletionTokens = maxTokens.takeIf { completionTokens },
                        ),
                    )
                } catch (e: ApiException) {
                    val msg = e.message.orEmpty().lowercase()
                    if (e.code == 400 && !completionTokens && "max_completion_tokens" in msg) { completionTokens = true; continue }
                    if (e.code == 400 && temperature != null && "temperature" in msg) { temperature = null; continue }
                    markUnavailableIfGone(e, ref.key)
                    last = e
                    break   // sıradaki adayı dene
                }
            }
        }
        throw last ?: ApiException("Kullanılabilir arka plan modeli yok.")
    }

    private fun markUnavailableIfGone(e: ApiException, model: String) {
        if (e.code == 404 || e.code == 410) {
            settingsStore.update { it.copy(unavailableModels = it.unavailableModels + model) }
        }
    }

    private suspend fun generateTitle(chatId: Long) {
        val chat = chats.get(chatId) ?: return
        if (chat.titleLocked) return
        val list = messages.list(chatId).filter { it.status == STATUS_DONE }
        if (list.size > 4) return
        val user = list.firstOrNull { it.role == ROLE_USER } ?: return
        val assistant = list.firstOrNull { it.role == ROLE_ASSISTANT } ?: return
        val userText = user.content.ifBlank { Attachments.parse(user.attachments).joinToString { it.name } }
        val title = MemoryLogic.cleanTitle(
            background(MemoryLogic.titleMessages(userText, stripThinking(assistant.content)), 40, chat),
        )
        if (title.isNotBlank()) {
            val fresh = chats.get(chatId) ?: return
            if (!fresh.titleLocked) chats.setTitle(chatId, title, true)
        }
    }

    private suspend fun extractMemory(chatId: Long) {
        val settings = settingsStore.settings.value
        if (!settings.memoryEnabled || !settings.autoMemory) return
        val list = messages.list(chatId).filter { it.status == STATUS_DONE }
        val lastAssistant = list.lastOrNull { it.role == ROLE_ASSISTANT } ?: return
        val lastUser = list.lastOrNull { it.role == ROLE_USER && it.id < lastAssistant.id } ?: return
        if (lastUser.content.trim().length < 8) return

        val existing = memories.list()
        val raw = background(
            MemoryLogic.extractionMessages(existing, lastUser.content, stripThinking(lastAssistant.content)),
            400,
            chats.get(chatId),
        )
        val ops = MemoryLogic.parseOps(raw, existing)
        if (ops.isEmpty) return
        val now = System.currentTimeMillis()
        ops.remove.forEach { memories.delete(it) }
        ops.add.forEach {
            memories.insert(MemoryEntity(content = it, sourceChatId = chatId, createdAt = now, updatedAt = now))
        }
        _events.tryEmit(EngineEvent.MemoryChanged(ops.add, ops.remove.size))
    }

    private suspend fun summarizeIfNeeded(chatId: Long) {
        val settings = settingsStore.settings.value
        val chat = chats.get(chatId) ?: return
        val pending = messages.list(chatId).filter {
            it.id > chat.summarizedUpTo && it.status == STATUS_DONE && (it.content.isNotBlank() || it.attachments.isNotBlank())
        }
        val tokens = pending.sumOf { TokenEstimator.estimate(it) }
        if (tokens < settings.contextTokens * SUMMARY_TRIGGER) return
        if (pending.size <= KEEP_RECENT + 1) return

        val toFold = pending.dropLast(KEEP_RECENT)
        val summary = stripThinking(background(MemoryLogic.summaryMessages(chat.summary, toFold), 700, chat)).trim()
        if (summary.isBlank()) return
        chats.setSummary(chatId, summary, toFold.last().id)
    }

    companion object {
        const val UI_THROTTLE_MS = 50L
        const val DB_THROTTLE_MS = 1500L
        const val SUMMARY_TRIGGER = 0.7
        const val KEEP_RECENT = 6
        val IMAGE_REJECT_CODES = setOf(400, 415, 422)
        const val CONTINUE_PROMPT = "Yanıtın yarıda kesildi. Kaldığın yerden, daha önce yazdıklarını tekrarlamadan devam et."
    }
}
