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
import com.kutu.chat.domain.agent.DiffUtil
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.McpRemoteTool
import com.kutu.chat.domain.agent.PendingApproval
import com.kutu.chat.domain.agent.PendingPlan
import com.kutu.chat.domain.agent.PendingQuestion
import com.kutu.chat.domain.agent.PlanData
import com.kutu.chat.domain.agent.PlanDecision
import com.kutu.chat.domain.agent.ProjectVerifier
import com.kutu.chat.domain.agent.PromptToolProtocol
import com.kutu.chat.domain.agent.RepoMapBuilder
import com.kutu.chat.domain.agent.SkillManager
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.domain.agent.ToolStatus
import com.kutu.chat.domain.agent.TurnFileChange
import com.kutu.chat.domain.agent.TurnReview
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
    /** Plan modunda modelin submit_plan ile sunduğu ve onay bekleyen uygulama planı. */
    val pendingPlan: PendingPlan? = null,
    /** Kodlama ajanı döngü adımı (0 = normal sohbet). */
    val agentStep: Int = 0,
    /** Kodlama ajanı için maksimum adım sayısı (0 = sınırsız). */
    val agentMaxSteps: Int = 0,
    /** Bu ajan turunda şimdiye kadar harcanan (gerçek ya da tahmini) toplam token. */
    val tokensUsed: Long = 0,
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
    private val skillManager: SkillManager? = null,
    private val mcpClient: McpClient? = null,
    private val adbBridge: com.kutu.chat.domain.agent.AdbBridge? = null,
    private val memoryMeta: com.kutu.chat.data.MemoryMetaStore? = null,
    private val termuxMirror: com.kutu.chat.domain.agent.TermuxMirror? = null,
    private val spendLedger: com.kutu.chat.data.SpendLedger? = null,
) {
    private val chats = db.chatDao()
    private val messages = db.messageDao()
    private val memories = db.memoryDao()

    private val _generations = MutableStateFlow<Map<Long, Generation>>(emptyMap())
    val generations: StateFlow<Map<Long, Generation>> = _generations.asStateFlow()

    private val _planModes = MutableStateFlow<Set<Long>>(emptySet())
    /** Plan modu (önce salt-okunur tasarla, onayla, sonra uygula) açık olan sohbet kimlikleri. */
    val planModes: StateFlow<Set<Long>> = _planModes.asStateFlow()

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    private val jobs = ConcurrentHashMap<Long, Job>()
    /** O an araç çalıştıran yürütücüler (Termux komutunu "Durdur" için). */
    private val liveExecutors = ConcurrentHashMap<Long, AgentToolExecutor>()
    private val pendingApprovals = ConcurrentHashMap<Long, CompletableDeferred<ApprovalDecision>>()
    private val pendingQuestions = ConcurrentHashMap<Long, CompletableDeferred<String>>()
    private val pendingPlans = ConcurrentHashMap<Long, CompletableDeferred<PlanDecision>>()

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
        spendLedger?.forgetChat(chatId)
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
        spendLedger?.forgetChat(chatId)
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

    /** Plan modunu (salt-okunur tasarla → onayla → uygula) açar veya kapatır. */
    fun setPlanMode(chatId: Long, enabled: Boolean) {
        _planModes.update { if (enabled) it + chatId else it - chatId }
    }

    fun isPlanMode(chatId: Long): Boolean = chatId in _planModes.value

    /** Plan modunda sunulan uygulama planına kullanıcının onayını veya revizyon talebini iletir. */
    fun respondPlan(chatId: Long, decision: PlanDecision) {
        if (decision.approved) setPlanMode(chatId, false)
        pendingPlans[chatId]?.complete(decision)
    }

    /** Sohbet bağlamını şimdi özetleyip sıkıştırır (`/compact` komutu). */
    suspend fun compactChatNow(chatId: Long): Result<String> = runCatching {
        if (isGenerating(chatId)) error("Yanıt üretimi sürerken sıkıştırma yapılamaz.")
        val chat = chats.get(chatId) ?: error("Sohbet bulunamadı.")
        val pending = messages.list(chatId).filter {
            it.id > chat.summarizedUpTo && it.status == STATUS_DONE && (it.content.isNotBlank() || it.attachments.isNotBlank())
        }
        if (pending.size <= 2) return@runCatching "Özetlenecek kadar uzun mesaj geçmişi yok."
        val toFold = pending.dropLast(minOf(4, pending.size - 1))
        val summary = stripThinking(background(MemoryLogic.summaryMessages(chat.summary, toFold), 800, chat)).trim()
        if (summary.isBlank()) error("Özet oluşturulamadı.")
        chats.setSummary(chatId, summary, toFold.last().id)
        "${toFold.size} eski mesaj özetlenerek bağlam sıkıştırıldı."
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

    /**
     * Bir asistan turunda değişen tüm dosyaları tek listede döndürür: her dosyanın tur öncesi hâli
     * (ilk yedek) ile şu anki hâli arasındaki birleşik fark.
     */
    suspend fun turnChanges(chatId: Long, messageId: Long): Result<TurnReview> = runCatching {
        val chat = chats.get(chatId) ?: error("Sohbet bulunamadı.")
        val opener = workspaceOpener ?: error("Çalışma alanı yöneticisi kullanılamıyor.")
        val cpStore = checkpoints ?: error("Geri alma deposu kullanılamıyor.")
        if (chat.workspaceUri.isBlank()) error("Bu sohbette bağlı çalışma alanı yok.")
        val msg = messages.get(messageId) ?: error("Mesaj bulunamadı.")
        val records = AgentToolEvents.parse(msg.toolEvents)
            .filter { it.checkpointId.isNotBlank() && it.status != ToolStatus.UNDONE }
        val backend = opener(chat.workspaceUri)
        val originals = LinkedHashMap<String, com.kutu.chat.data.workspace.FileSnapshot>()
        for (rec in records) {
            val cp = cpStore.get(chatId, rec.checkpointId) ?: continue
            if (cp.undone) continue
            cp.snapshots.forEach { snap -> originals.putIfAbsent(snap.path, snap) }
        }
        val files = originals.values.mapNotNull { snap ->
            val before = if (snap.existed) {
                runCatching { String(java.util.Base64.getDecoder().decode(snap.base64Content), Charsets.UTF_8) }.getOrNull()
            } else null
            val nowExists = backend.exists(snap.path) && !backend.isDirectory(snap.path)
            val after = if (nowExists) runCatching { backend.readFile(snap.path) }.getOrNull() else null
            if (snap.existed == nowExists && before == after) return@mapNotNull null
            val diff = DiffUtil.unified(snap.path, before, after)
            TurnFileChange(
                path = snap.path,
                kind = when {
                    !snap.existed -> TurnFileChange.Kind.ADDED
                    !nowExists -> TurnFileChange.Kind.DELETED
                    else -> TurnFileChange.Kind.MODIFIED
                },
                diff = diff.unified,
                added = diff.added,
                removed = diff.removed,
            )
        }
        TurnReview(
            files = files.sortedBy { it.path },
            undoableSteps = records.size,
            canPush = githubSync?.getLink(chat.workspaceUri) != null,
        )
    }

    /** Turdaki tüm dosya değişikliklerini sondan başa geri alır. */
    suspend fun undoTurn(chatId: Long, messageId: Long): Result<String> = runCatching {
        val chat = chats.get(chatId) ?: error("Sohbet bulunamadı.")
        val opener = workspaceOpener ?: error("Çalışma alanı yöneticisi kullanılamıyor.")
        val cpStore = checkpoints ?: error("Geri alma deposu kullanılamıyor.")
        if (chat.workspaceUri.isBlank()) error("Bu sohbette bağlı çalışma alanı yok.")
        if (isGenerating(chatId)) error("Ajan çalışırken geri alınamaz; önce durdurun.")
        val msg = messages.get(messageId) ?: error("Mesaj bulunamadı.")
        val list = AgentToolEvents.parse(msg.toolEvents).toMutableList()
        val backend = opener(chat.workspaceUri)
        var count = 0
        for (i in list.indices.reversed()) {
            val rec = list[i]
            if (rec.checkpointId.isBlank() || rec.status == ToolStatus.UNDONE) continue
            cpStore.undo(chatId, rec.checkpointId, backend)
            list[i] = rec.copy(status = ToolStatus.UNDONE)
            count++
        }
        if (count == 0) error("Geri alınacak değişiklik yok.")
        messages.update(msg.copy(toolEvents = AgentToolEvents.encode(list)))
        "$count değişiklik geri alındı."
    }

    /** Turun değişikliklerini (çalışma alanındaki tüm yerel farklarla birlikte) GitHub'a gönderir. */
    suspend fun pushTurn(chatId: Long, commitMessage: String): Result<String> = runCatching {
        val chat = chats.get(chatId) ?: error("Sohbet bulunamadı.")
        val opener = workspaceOpener ?: error("Çalışma alanı yöneticisi kullanılamıyor.")
        val sync = githubSync ?: error("GitHub eşitlemesi kullanılamıyor.")
        if (chat.workspaceUri.isBlank()) error("Bu sohbette bağlı çalışma alanı yok.")
        sync.getLink(chat.workspaceUri) ?: error("Çalışma alanı bir GitHub deposuna bağlı değil.")
        val result = sync.push(
            workspaceUri = chat.workspaceUri,
            backend = opener(chat.workspaceUri),
            token = settingsStore.settings.value.githubToken,
            commitMessage = commitMessage,
            chatId = chatId,
            checkpoints = checkpoints,
        )
        result.summary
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
        pendingPlans.remove(chatId)?.cancel()
        jobs[chatId]?.cancel()
    }

    /** Yalnızca çalışan Termux komutunu durdurur; ajan turu devam eder. */
    fun stopCommand(chatId: Long): Boolean = liveExecutors[chatId]?.stopLiveCommand() ?: false

    fun stopAll() {
        pendingApprovals.values.forEach { it.cancel() }
        pendingApprovals.clear()
        pendingQuestions.values.forEach { it.cancel() }
        pendingQuestions.clear()
        pendingPlans.values.forEach { it.cancel() }
        pendingPlans.clear()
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
        val memMeta = memoryMeta?.state?.value.orEmpty()
        val context = withContext(Dispatchers.IO) {
            ContextBuilder.build(
                settings = settings,
                chat = chat,
                memories = mems,
                history = baseHistory,
                source = attachmentStore,
                memoryMeta = memMeta,
                onMemoriesSelected = { ids -> memoryMeta?.recordHits(ids) },
            )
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
        initialRef: ModelRef,
        initialSettings: com.kutu.chat.data.AppSettings,
        baseContext: List<ChatMessageDto>,
        carry: VersionCarry?,
        startedAt: Long,
        initialCompletionTokens: Boolean,
        initialSendTemperature: Boolean,
        hadImages: Boolean,
    ) {
        val chatId = chat.id
        // Görev ortasında model hata verirse yedek modele geçilebilir (bkz. pickFallback).
        var ref = initialRef
        var settings = initialSettings
        var fallbackUsed = false
        var completionTokens = initialCompletionTokens
        var sendTemperature = initialSendTemperature
        var firstTokenMs = 0L
        var autoApprove = chat.agentAutoApprove
        val unlimitedSteps = settings.agentMaxSteps <= 0
        val maxSteps = if (unlimitedSteps) 500 else settings.agentMaxSteps.coerceIn(5, 300)
        // Harcama defterine adım adım işlenen kısım; sınır kontrolü diğer sohbetlerin harcamasını da görür.
        var recordedSpend = com.kutu.chat.data.Spend()
        var spendWarned = false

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
        var pendingPlan: PendingPlan? = null
        var currentStep = 1
        var lastUi = 0L
        var lastDb = 0L
        val meter = com.kutu.chat.domain.agent.TokenMeter()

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
                    pendingPlan = pendingPlan,
                    agentStep = currentStep,
                    tokensUsed = meter.total,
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
            // USB hedefi Termux gerektirmez (uygulama içi ADB istemcisi); kablosuz ADB Termux'taki adb'yi kullanır.
            val usbAdb = com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(liveSettings.adbTarget)
            val hasAdb = adbBridge != null && liveSettings.adbEnabled && (hasTermux || usbAdb)
            val topEntries = runCatching {
                backend.listDir("", maxDepth = 2, maxEntries = 35).map { if (it.isDir) "${it.path}/" else it.path }
            }.getOrDefault(emptyList())
            val projectRules = runCatching {
                val rulePath = listOf("KUTU.md", ".kutu/rules.md").firstOrNull { backend.exists(it) && !backend.isDirectory(it) }
                if (rulePath != null) backend.readFile(rulePath, maxBytes = 12_000) else ""
            }.getOrDefault("")
            val repoMap = if (liveSettings.repoMapEnabled) {
                runCatching { RepoMapBuilder.build(backend) }.getOrDefault("")
            } else ""
            val mgr = skillManager
            val skillsIndex = if (mgr != null) {
                runCatching {
                    val discovered = mgr.discoverSkills(backend, liveSettings.disabledSkills)
                    val stack = mgr.detectProjectStack(backend)
                    SkillManager.buildPromptIndex(discovered, stack)
                }.getOrDefault("")
            } else ""

            // Harici MCP sunucularından araçları keşfet (çevrimdışı sunucu varsa kısa zaman aşımıyla atla).
            val mcpConfigs = McpClient.parseConfigs(liveSettings.mcpServersJson).filter { it.enabled && it.url.isNotBlank() }
            val discoveredMcpTools = ArrayList<McpRemoteTool>()
            val connectedMcpNames = ArrayList<String>()
            if (mcpClient != null && mcpConfigs.isNotEmpty()) {
                notice = "MCP araçları bağlanıyor…"
                publish()
                for (cfg in mcpConfigs) {
                    val tools = withTimeoutOrNull(8_000L) {
                        runCatching { mcpClient.listTools(cfg) }.getOrNull()
                    }
                    if (!tools.isNullOrEmpty()) {
                        discoveredMcpTools.addAll(tools)
                        connectedMcpNames.add(cfg.name.ifBlank { cfg.id })
                    }
                }
            }

            // Kullanıcının son mesajındaki @dosya etiketlerini otomatik ön-bağlam olarak ekle.
            val lastUserContent = baseContext.lastOrNull { it.role == "user" }?.content.orEmpty()
            val mentionedFilesContext = runCatching { resolveMentionedFilesContext(backend, lastUserContent) }.getOrDefault("")

            var planModeActive = isPlanMode(chatId)
            var modifiedCodeInTurn = false
            var autoVerifyAttempts = 0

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
                adbBridge = if (hasAdb) adbBridge else null,
                adbTarget = liveSettings.adbTarget,
                skillManager = skillManager,
                disabledSkills = liveSettings.disabledSkills,
                mcpClient = mcpClient,
                mcpTools = discoveredMcpTools,
                projectRules = projectRules,
                customVerifyCommand = liveSettings.autoVerifyCommand,
                termuxEnabled = hasTermux,
                memoryDao = memories,
                memoryMeta = memoryMeta,
                workspaceName = chat.workspaceName,
                subagentRunner = { role, task, useBg ->
                    runIsolatedSubagent(
                        role = role,
                        task = task,
                        useBackgroundModel = useBg,
                        parentRef = ref,
                        backend = backend,
                        workspaceUri = chat.workspaceUri,
                        workspaceName = chat.workspaceName.ifBlank { "Proje" },
                        repoMap = repoMap,
                        skillsIndex = skillsIndex,
                        projectRules = projectRules,
                        hasGitHub = gitLink != null,
                        mcpTools = discoveredMcpTools,
                        liveSettings = liveSettings,
                        meter = meter,
                    )
                },
                termuxMirror = if (hasTermux && liveSettings.termuxMirror) termuxMirror else null,
            )
            var usePromptFallback = false
            var sendStreamOptions = true

            // Temel araçlar her istekte; GitHub/ADB/web/MCP gibi gruplar model `load_tools` ile isteyince eklenir.
            val allToolDefs = AgentTools.definitions(
                includeShell = hasShell,
                includeGitHub = gitLink != null,
                includeTermux = hasTermux,
                includeAdb = hasAdb,
                includePlanTool = true,
                includeSubagent = true,
                mcpTools = discoveredMcpTools,
            )
            val deferrableGroups: List<String> = if (liveSettings.agentLazyTools) {
                allToolDefs.mapNotNull { AgentTools.groupOf(it.function.name) }.distinct()
            } else emptyList()
            val loadedGroups = LinkedHashSet<String>()
            fun activeToolDefs(): List<com.kutu.chat.data.api.ToolDefinition> {
                val pending = deferrableGroups.filter { it !in loadedGroups }
                val core = allToolDefs.filter { d -> AgentTools.groupOf(d.function.name).let { it == null || it !in pending } }
                return if (pending.isEmpty()) core else core + AgentTools.loadToolsDefinition(pending)
            }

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
                    hasGitHubToken = liveSettings.githubToken.isNotBlank(),
                    hasTermux = hasTermux,
                    hasAdb = hasAdb,
                    projectRules = projectRules,
                    repoMap = repoMap,
                    skillsIndex = skillsIndex,
                    planMode = planModeActive,
                    mcpServerNames = connectedMcpNames,
                    deferredGroups = if (promptFallback) emptyList() else deferrableGroups,
                    termuxMirrorRoot = executor.termuxMirrorRoot,
                )
                // Dakikalı saat her turda sistem mesajını değiştirip sağlayıcı önbelleğini bozar; ajan için tarih yeterli.
                val stableBase = baseSys.replace(Regex("""(Şu anki tarih ve saat: \d{4}-\d{2}-\d{2}) \d{2}:\d{2}"""), "$1")
                return ChatMessageDto("system", stableBase + agentAppendix + mentionedFilesContext)
            }

            val conversation = ArrayList<ChatMessageDto>().apply {
                add(buildConversationSystem(promptFallback = false))
                addAll(baseContext.filter { it.role != "system" })
            }

            var toolDefs = activeToolDefs()
            // Kodlama ajanı araç çağrılarında düşük sıcaklık kullanmak JSON ve örnekleme çökmesini (anlamsız metni) önler.
            val agentTemperature = settings.temperature.coerceAtMost(0.3f)
            var simulatedToolRetries = 0
            class SimulatedToolLogException : RuntimeException()
            val knownToolNames: Set<String> = allToolDefs.map { it.function.name }.toSet() + AgentTools.SUBMIT_PLAN + AgentTools.LOAD_TOOLS
            val loopDetector = com.kutu.chat.domain.agent.ToolCallRepair.LoopDetector(threshold = 3)
            var truncatedToolArgs = false

            // Her adım konuşmanın tamamını + araç tanımlarını yeniden gönderir; bağlamı bütçede tutmazsak
            // toplam token adım sayısının karesiyle büyür (birkaç dakikalık bir görevde milyonlarca token).
            val protectedPrefix = conversation.size
            fun defsChars(defs: List<com.kutu.chat.data.api.ToolDefinition>) = runCatching {
                NvidiaApi.JSON.encodeToString(kotlinx.serialization.builtins.ListSerializer(com.kutu.chat.data.api.ToolDefinition.serializer()), defs).length
            }.getOrDefault(defs.size * 450)
            var toolDefsChars = defsChars(toolDefs)
            val agentBudget = settings.agentContextTokens.takeIf { it > 0 } ?: Int.MAX_VALUE / 4

            for (step in 1..maxSteps) {
                currentStep = step
                val ledger = spendLedger
                if (ledger != null) {
                    val nowSpend = com.kutu.chat.data.Spend(meter.total, meter.cost)
                    ledger.record(chatId, com.kutu.chat.data.Spend(nowSpend.tokens - recordedSpend.tokens, nowSpend.cost - recordedSpend.cost))
                    recordedSpend = nowSpend
                    val live = settingsStore.settings.value
                    val verdict = com.kutu.chat.data.SpendGuard.evaluate(
                        com.kutu.chat.data.SpendLimits(live.spendDailyTokens, live.spendChatTokens, live.spendDailyUsd),
                        day = ledger.day(),
                        chat = ledger.chat(chatId),
                    )
                    if (verdict.level == com.kutu.chat.data.SpendGuard.Level.STOP) {
                        if (fullText.isNotEmpty()) fullText.append("\n\n")
                        fullText.append("_${verdict.message} Görev durduruldu. Sınırı Ayarlar → Ajan → Harcama bölümünden değiştirebilirsiniz._")
                        break
                    }
                    if (verdict.level == com.kutu.chat.data.SpendGuard.Level.WARN && !spendWarned) {
                        spendWarned = true
                        if (fullText.isNotEmpty()) fullText.append("\n\n")
                        fullText.append("_Uyarı: ${verdict.message}_")
                    }
                }
                liveStepText = ""
                liveStepReasoning = ""
                val wantedDefs = activeToolDefs()
                if (wantedDefs.size != toolDefs.size) {
                    toolDefs = wantedDefs
                    toolDefsChars = defsChars(toolDefs)
                }
                if (step > 1) {
                    com.kutu.chat.domain.agent.AgentContextManager.fit(
                        conversation,
                        protectedPrefix = protectedPrefix,
                        budgetTokens = agentBudget,
                        toolDefsChars = if (usePromptFallback) 0 else toolDefsChars,
                    )
                }
                notice = if (step > 1) {
                    if (unlimitedSteps) "Adım $step…" else "Adım $step/$maxSteps…"
                } else ""
                publish()

                var stepTextBuf = StringBuilder()
                var stepReasonBuf = StringBuilder()
                val callAccumulators = LinkedHashMap<Int, ToolCallAccumulator>()
                val stepReasoningDetails = ArrayList<kotlinx.serialization.json.JsonObject>()
                truncatedToolArgs = false

                var attempt = 0
                var retryAfterSimulatedLog = false
                while (true) {
                    try {
                        stepTextBuf = StringBuilder()
                        stepReasonBuf = StringBuilder()
                        callAccumulators.clear()
                        stepReasoningDetails.clear()
                        truncatedToolArgs = false
                        val request = ChatRequest(
                            model = ref.model,
                            messages = conversation,
                            stream = true,
                            temperature = agentTemperature.takeIf { sendTemperature },
                            maxTokens = settings.maxTokens.takeIf { !completionTokens },
                            maxCompletionTokens = settings.maxTokens.takeIf { completionTokens },
                            tools = if (usePromptFallback) null else toolDefs,
                            toolChoice = if (usePromptFallback) null else "auto",
                            streamOptions = if (sendStreamOptions) com.kutu.chat.data.api.StreamOptions() else null,
                        )
                        var reportedUsage: com.kutu.chat.data.api.Usage? = null
                        try {
                        api.streamChat(settings, request).collect { event ->
                            if (event is StreamEvent.Chunk) {
                                event.usage?.let { reportedUsage = it }
                                if (firstTokenMs == 0L && (event.content.isNotEmpty() || event.reasoning.isNotEmpty() || event.toolCallDeltas.isNotEmpty())) {
                                    firstTokenMs = System.currentTimeMillis() - startedAt
                                }
                                if (event.content.isNotEmpty()) stepTextBuf.append(event.content)
                                if (event.reasoning.isNotEmpty()) stepReasonBuf.append(event.reasoning)
                                event.reasoningDetails?.let { com.kutu.chat.data.api.ThoughtSignatures.mergeDetails(stepReasoningDetails, it) }
                                if (event.finishReason == "length" && callAccumulators.isNotEmpty()) truncatedToolArgs = true
                                for (delta in event.toolCallDeltas) {
                                    accumulateToolDelta(callAccumulators, delta)
                                }
                                val rawLive = stepTextBuf.toString()
                                if (event.content.isNotEmpty() && callAccumulators.isEmpty() &&
                                    com.kutu.chat.domain.agent.OutputGuard.detectSimulatedToolLog(rawLive)
                                ) {
                                    throw SimulatedToolLogException()
                                }
                                if (event.content.isNotEmpty() && rawLive.length >= 160) {
                                    com.kutu.chat.domain.agent.OutputGuard.detectDegeneration(rawLive)?.let { reason ->
                                        throw ApiException(reason, retriable = false)
                                    }
                                }
                                val tagStart = rawLive.indexOf("<tool_call>", ignoreCase = true)
                                val trimmedLive = if (tagStart >= 0) rawLive.substring(0, tagStart).trimEnd() else rawLive
                                liveStepText = com.kutu.chat.domain.agent.OutputGuard.hideSimulatedLogTail(trimmedLive)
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
                        } finally {
                            // Başarısız/yeniden denenen istekler de faturalanır; sağlayıcı bildirmediyse tahmin et.
                            val gotOutput = stepTextBuf.isNotEmpty() || stepReasonBuf.isNotEmpty() || callAccumulators.isNotEmpty()
                            if (reportedUsage != null || gotOutput) meter.add(
                                reportedUsage,
                                com.kutu.chat.domain.agent.AgentContextManager.estimateTokens(
                                    conversation, if (usePromptFallback) 0 else toolDefsChars,
                                ),
                                (stepTextBuf.length + stepReasonBuf.length + callAccumulators.values.sumOf { it.arguments.length }) / 3,
                            )
                        }
                        break
                    } catch (_: SimulatedToolLogException) {
                        simulatedToolRetries++
                        liveStepText = ""
                        if (simulatedToolRetries <= 2) {
                            val correction = "SYSTEM CORRECTION: You printed a fake plain-text tool log (`[Araç işlemleri: ...]` / `termux_run(...)=completed`). " +
                                "NO command was actually executed! Do NOT narrate or simulate tool calls as plain text. " +
                                "Invoke the real tool call via structured function calling now."
                            val last = conversation.lastOrNull()
                            if (last != null && last.role == "user") {
                                conversation[conversation.lastIndex] = last.copy(content = last.content + "\n\n" + correction)
                            } else {
                                conversation.add(ChatMessageDto(role = "user", content = correction))
                            }
                            notice = "Model metin içinde sahte araç günlüğü üretti; gerçek araç çağrısı isteniyor ($simulatedToolRetries/2)…"
                            publish()
                            retryAfterSimulatedLog = true
                            break
                        } else {
                            throw ApiException(
                                "Model gerçek araç çağrısı yapmak yerine düz metin olarak sahte araç günlüğü üretti ve durduruldu. " +
                                    "Lütfen tekrar deneyin veya araç kullanımında daha kararlı bir model seçin.",
                                retriable = false,
                            )
                        }
                    } catch (e: ApiException) {
                        val msg = e.message.orEmpty().lowercase()
                        if (e.code == 400 && !completionTokens && "max_tokens" in msg && "max_completion_tokens" in msg) {
                            completionTokens = true; continue
                        }
                        if (e.code == 400 && sendTemperature && "temperature" in msg) {
                            sendTemperature = false; continue
                        }
                        if (e.code in setOf(400, 422) && sendStreamOptions && ("stream_options" in msg || "include_usage" in msg)) {
                            sendStreamOptions = false; continue
                        }
                        if (e.code in setOf(400, 422) && !usePromptFallback && ("tool" in msg || "function" in msg || "unsupported" in msg)) {
                            usePromptFallback = true
                            conversation[0] = buildConversationSystem(promptFallback = true)
                            notice = "Model yerel araç çağrısını desteklemiyor; uyumlu kipte devam ediliyor…"
                            publish()
                            continue
                        }
                        if (!e.retriable || attempt >= retryDelaysMs.size) {
                            val fb = if (!fallbackUsed && shouldFallback(e)) pickFallback(ref) else null
                            if (fb == null) throw e
                            // Yedek modele geç ve aynı adımı onunla yeniden dene; konuşma (araç sonuçları dahil) korunur.
                            fallbackUsed = true
                            val failed = ref
                            ref = fb
                            settings = settingsStore.settings.value.forProvider(fb.provider)
                            completionTokens = Providers.byId(fb.provider)?.completionTokensParam == true
                            sendTemperature = true
                            sendStreamOptions = true
                            attempt = 0
                            if (usePromptFallback) {
                                usePromptFallback = false
                                conversation[0] = buildConversationSystem(promptFallback = false)
                            }
                            if ("generativelanguage.googleapis.com" !in settings.baseUrl) {
                                for (i in conversation.indices) conversation[i] = com.kutu.chat.data.api.ThoughtSignatures.strip(conversation[i])
                            }
                            val why = e.code.takeIf { it > 0 }?.let { "hata $it" } ?: "bağlantı sorunu"
                            if (fullText.isNotEmpty()) fullText.append("\n\n")
                            fullText.append("_${failed.display} yanıt veremedi ($why); ${fb.display} ile devam edildi._")
                            current = current.copy(model = fb.key)
                            notice = "${failed.display} yanıt veremedi; ${fb.display} ile devam ediliyor…"
                            publish()
                            continue
                        }
                        val wait = retryDelaysMs[attempt]
                        attempt++
                        notice = "Bağlantı koptu, yeniden deneniyor ($attempt/${retryDelaysMs.size})…"
                        publish()
                        delay(wait)
                    }
                }
                if (retryAfterSimulatedLog) continue

                val rawStepText = stepTextBuf.toString()
                val rawStepReason = stepReasonBuf.toString()
                val nativeCalls = callAccumulators.entries.sortedBy { it.key }.mapIndexedNotNull { idx, (_, acc) ->
                    val fnName = com.kutu.chat.domain.agent.ToolCallRepair.normalizeToolName(acc.name.toString(), knownToolNames)
                    if (fnName.isEmpty()) null
                    else ToolCallDto(
                        id = acc.id.ifBlank { "call_${step}_$idx" },
                        function = ToolCallFunctionDto(fnName, acc.arguments.toString()),
                        extraContent = acc.extraContent,
                    )
                }.distinctBy { it.id }

                val calls: List<ToolCallDto>
                val visibleStepText: String
                if (nativeCalls.isNotEmpty()) {
                    calls = nativeCalls
                    visibleStepText = com.kutu.chat.domain.agent.OutputGuard.stripSimulatedToolLogs(rawStepText.trim())
                } else {
                    val parsed = PromptToolProtocol.parse(rawStepText, step)
                    calls = parsed.calls.map { c ->
                        c.copy(function = c.function.copy(name = com.kutu.chat.domain.agent.ToolCallRepair.normalizeToolName(c.function.name, knownToolNames)))
                    }
                    visibleStepText = com.kutu.chat.domain.agent.OutputGuard.stripSimulatedToolLogs(parsed.cleanedText)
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
                    // Otomatik Doğrulama & Kendi Kendini Düzeltme (Verify & Self-Heal Hook)
                    if (!planModeActive && modifiedCodeInTurn && liveSettings.autoVerifyEnabled && autoVerifyAttempts < 2 && step < maxSteps) {
                        val verifySpec = ProjectVerifier.detect(backend, liveSettings.autoVerifyCommand, projectRules)
                        if (verifySpec != null && (hasTermux || !verifySpec.requiresTermux)) {
                            autoVerifyAttempts++
                            val vStart = System.currentTimeMillis()
                            val vIdx = toolRecords.size
                            toolRecords.add(
                                AgentToolRecord(
                                    id = "autoverify_$autoVerifyAttempts",
                                    name = AgentTools.VERIFY_PROJECT,
                                    summary = "Otomatik doğrulama: ${verifySpec.command}",
                                    status = ToolStatus.RUNNING,
                                ),
                            )
                            notice = "Otomatik doğrulama çalışıyor: ${verifySpec.command}…"
                            publish()
                            val vRes = ProjectVerifier.run(
                                backend = backend,
                                spec = verifySpec,
                                termux = termuxBridge,
                                termuxEnabled = hasTermux,
                                termuxUrl = liveSettings.termuxUrl,
                                termuxToken = liveSettings.termuxToken,
                                termuxRunner = { c, t -> executor.runTermuxInProject(c, "", t) },
                            )
                            if (vRes.skippedReason.isNotBlank()) {
                                toolRecords[vIdx] = toolRecords[vIdx].copy(
                                    status = ToolStatus.COMPLETED,
                                    output = vRes.skippedReason,
                                    durationMs = System.currentTimeMillis() - vStart,
                                )
                                publish()
                                break
                            } else if (vRes.passed) {
                                toolRecords[vIdx] = toolRecords[vIdx].copy(
                                    status = ToolStatus.COMPLETED,
                                    output = "✓ Doğrulama geçti (${vRes.command})\n${vRes.output.take(1500)}",
                                    durationMs = System.currentTimeMillis() - vStart,
                                )
                                publish()
                                break
                            } else {
                                toolRecords[vIdx] = toolRecords[vIdx].copy(
                                    status = ToolStatus.ERROR,
                                    output = "✗ Doğrulama başarısız (çıkış=${vRes.exitCode})\n${vRes.output.take(3000)}",
                                    durationMs = System.currentTimeMillis() - vStart,
                                )
                                modifiedCodeInTurn = false
                                conversation.add(ChatMessageDto(role = "assistant", content = visibleStepText))
                                conversation.add(
                                    ChatMessageDto(
                                        role = "user",
                                        content = "[Auto-Verify Failed ($autoVerifyAttempts/2)] Command `${vRes.command}` exited with code ${vRes.exitCode}.\n" +
                                            "Fix the errors below before giving your final answer:\n\n${vRes.output.take(4000)}",
                                    ),
                                )
                                notice = "Doğrulama hatası bulundu; ajan kendini düzeltiyor ($autoVerifyAttempts/2)…"
                                publish()
                                continue
                            }
                        }
                    }
                    publish()
                    break
                }

                // Asistanın araç çağırma turunu konuşmaya ekle.
                if (nativeCalls.isNotEmpty()) {
                    conversation.add(
                        ChatMessageDto(
                            role = "assistant",
                            content = visibleStepText,
                            toolCalls = calls,
                            reasoningDetails = com.kutu.chat.data.api.ThoughtSignatures.toArray(stepReasoningDetails),
                        ),
                    )
                } else {
                    conversation.add(ChatMessageDto(role = "assistant", content = rawStepText))
                }

                for (call in calls) {
                    val tStart = System.currentTimeMillis()
                    // Yüklenmemiş bir gruptaki aracı doğrudan çağırdıysa grubu otomatik yükle (yürütücü tüm araçları tanır).
                    AgentTools.groupOf(call.function.name)?.let { g -> if (g in deferrableGroups) loadedGroups.add(g) }
                    if (call.function.name == AgentTools.LOAD_TOOLS) {
                        val argsObj = runCatching { NvidiaApi.JSON.parseToJsonElement(call.function.arguments.ifBlank { "{}" }) as? JsonObject }.getOrNull()
                        val requested = when (val g = argsObj?.get("groups") ?: argsObj?.get("group")) {
                            is JsonArray -> g.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            is JsonPrimitive -> g.contentOrNull.orEmpty().split(',')
                            else -> emptyList()
                        }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                        val valid = requested.filter { it in deferrableGroups }
                        loadedGroups.addAll(valid)
                        val newNames = allToolDefs.map { it.function.name }.filter { AgentTools.groupOf(it) in valid }
                        val out = if (valid.isEmpty()) {
                            "No such tool group: ${requested.joinToString()}. Available: ${deferrableGroups.joinToString()}."
                        } else {
                            "Loaded ${valid.joinToString()}. These tools are available now: ${newNames.joinToString()}."
                        }
                        toolRecords.add(
                            AgentToolRecord(
                                id = call.id,
                                name = AgentTools.LOAD_TOOLS,
                                summary = (valid.ifEmpty { requested }).joinToString(),
                                argumentsJson = call.function.arguments,
                                status = if (valid.isEmpty()) ToolStatus.ERROR else ToolStatus.COMPLETED,
                                output = out,
                                durationMs = System.currentTimeMillis() - tStart,
                            ),
                        )
                        if (nativeCalls.isNotEmpty()) {
                            conversation.add(ChatMessageDto(role = "tool", content = out, toolCallId = call.id, name = call.function.name))
                        } else {
                            conversation.add(ChatMessageDto(role = "user", content = PromptToolProtocol.formatToolResult(call, out)))
                        }
                        publish()
                        continue
                    }
                    if (call.function.name == AgentTools.SUBMIT_PLAN) {
                        val planData = parsePlanData(call.function.arguments)
                        val recordIdx = toolRecords.size
                        toolRecords.add(
                            AgentToolRecord(
                                id = call.id,
                                name = AgentTools.SUBMIT_PLAN,
                                summary = planData.title,
                                argumentsJson = call.function.arguments,
                                status = ToolStatus.AWAITING_APPROVAL,
                                output = NvidiaApi.JSON.encodeToString(PlanData.serializer(), planData),
                            ),
                        )
                        pendingPlan = PendingPlan(call.id, planData)
                        notice = "Plan onayınız bekleniyor: ${planData.title}"
                        publish()

                        val pGate = CompletableDeferred<PlanDecision>()
                        pendingPlans[chatId] = pGate
                        val decision = try {
                            pGate.await()
                        } finally {
                            pendingPlans.remove(chatId, pGate)
                            pendingPlan = null
                        }

                        val toolModelOutput: String
                        if (decision.approved) {
                            planModeActive = false
                            setPlanMode(chatId, false)
                            conversation[0] = buildConversationSystem(promptFallback = usePromptFallback)
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                                status = ToolStatus.COMPLETED,
                                durationMs = System.currentTimeMillis() - tStart,
                            )
                            toolModelOutput = "Plan APPROVED by user. Plan Mode is now OFF — proceed to implement the approved plan step by step."
                        } else {
                            val fb = decision.feedback.trim().ifBlank { "Planı yeniden gözden geçir." }
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                                status = ToolStatus.REJECTED,
                                durationMs = System.currentTimeMillis() - tStart,
                            )
                            toolModelOutput = "User requested plan revision: $fb. Stay in Plan Mode and call submit_plan again once revised."
                        }
                        if (nativeCalls.isNotEmpty()) {
                            conversation.add(ChatMessageDto(role = "tool", content = toolModelOutput, toolCallId = call.id, name = call.function.name))
                        } else {
                            conversation.add(ChatMessageDto(role = "user", content = PromptToolProtocol.formatToolResult(call, toolModelOutput)))
                        }
                        current = current.copy(content = fullText.toString(), reasoning = fullReasoning.toString(), toolEvents = AgentToolEvents.encode(toolRecords))
                        messages.update(current)
                        publish()
                        continue
                    }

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
                    if (planModeActive && prepared.mutating) {
                        val blocked = "Plan Modu aktif: dosya/komut değişikliği yapılamaz. Önce `submit_plan` ile planı kullanıcı onayına sunun."
                        toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                            status = ToolStatus.REJECTED,
                            output = blocked,
                            durationMs = System.currentTimeMillis() - tStart,
                        )
                        toolModelOutput = "Blocked: $blocked"
                    } else if (prepared.preError == null && prepared.pendingQuestion != null) {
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
                            // Termux çıktısı geldikçe karta yansıt (en fazla ~4 kez/sn).
                            val liveBuf = StringBuilder()
                            var lastLivePush = 0L
                            executor.liveOutput = { chunk ->
                                val tail = synchronized(liveBuf) {
                                    liveBuf.append(chunk)
                                    if (liveBuf.length > 8000) liveBuf.delete(0, liveBuf.length - 6000)
                                    liveBuf.toString()
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastLivePush > 250) {
                                    lastLivePush = now
                                    toolRecords[recordIdx] = toolRecords[recordIdx].copy(output = tail)
                                    publish()
                                }
                            }
                            liveExecutors[chatId] = executor
                            val res = try {
                                executor.execute(prepared)
                            } finally {
                                executor.liveOutput = null
                                liveExecutors.remove(chatId)
                            }
                            if (res.ok && AgentTools.isCodeModifyingTool(call.function.name)) {
                                modifiedCodeInTurn = true
                            }
                            toolRecords[recordIdx] = toolRecords[recordIdx].copy(
                                status = if (res.ok) ToolStatus.COMPLETED else ToolStatus.ERROR,
                                diff = res.diff,
                                addedLines = res.addedLines,
                                removedLines = res.removedLines,
                                output = res.displayOutput,
                                checkpointId = res.checkpointId,
                                durationMs = System.currentTimeMillis() - tStart,
                            )
                            val repeat = loopDetector.record(call.function.name, call.function.arguments, failed = !res.ok)
                            toolModelOutput = when {
                                !res.ok && truncatedToolArgs ->
                                    res.modelOutput + "\n\n[Not] Yanıtın token sınırına takıldığı için araç argümanları yarıda kesildi. " +
                                        "Büyük dosyaları tek seferde yazmak yerine `edit_file` ile küçük parçalar halinde değiştir."
                                !res.ok && loopDetector.isLooping(repeat) ->
                                    res.modelOutput + "\n\n[Döngü uyarısı] Bu aracı aynı argümanlarla $repeat kez çağırdın ve hep aynı hata alındı. " +
                                        "Aynı çağrıyı tekrarlama: önce hatanın nedenini incele (dosyayı oku, yolu doğrula) ya da farklı bir yaklaşım seç; " +
                                        "çözemiyorsan kullanıcıya ne gerektiğini sor."
                                else -> res.modelOutput
                            }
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

                // ADB ekran görüntüsü alındıysa ve seçili model görsel (Vision) destekliyorsa görüntüyü modele ilet.
                val latestShot = toolRecords.takeLast(calls.size).lastOrNull {
                    it.name == AgentTools.ADB_SCREENSHOT && it.status == ToolStatus.COMPLETED && it.output.startsWith("{")
                }
                if (latestShot != null) {
                    val canSee = Capabilities.describe(
                        ref.model, emptyMap(), liveSettings.visionConfirmed, liveSettings.visionRejected, key = ref.key,
                    ).has(Cap.VISION)
                    if (canSee) {
                        val payload = runCatching {
                            NvidiaApi.JSON.decodeFromString<com.kutu.chat.domain.agent.AdbScreenshotPayload>(latestShot.output)
                        }.getOrNull()
                        val dataUrl = payload?.filePath?.let(com.kutu.chat.domain.agent.AdbBridge::loadScreenshotDataUrl)
                        if (dataUrl != null) {
                            conversation.add(
                                ChatMessageDto(
                                    role = "user",
                                    content = "[ADB Ekran Görüntüsü] Cihazın güncel ekran görüntüsü ekte. Gördüklerine göre devam et.",
                                    images = listOf(dataUrl),
                                ),
                            )
                        }
                    }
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
                pendingPlans.remove(chatId)?.cancel()
                val settled = toolRecords.map {
                    if (it.status == ToolStatus.RUNNING || it.status == ToolStatus.AWAITING_APPROVAL || it.status == ToolStatus.AWAITING_ANSWER) {
                        it.copy(status = ToolStatus.REJECTED, output = it.output.ifBlank { "Durduruldu." })
                    } else it
                }
                spendLedger?.record(chatId, com.kutu.chat.data.Spend(meter.total - recordedSpend.tokens, meter.cost - recordedSpend.cost))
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
        spendLedger?.record(chatId, com.kutu.chat.data.Spend(meter.total - recordedSpend.tokens, meter.cost - recordedSpend.cost))
        recordedSpend = com.kutu.chat.data.Spend(meter.total, meter.cost)
        current = current.copy(
            durationMs = System.currentTimeMillis() - startedAt,
            firstTokenMs = firstTokenMs,
            toolEvents = AgentToolEvents.encode(toolRecords),
            promptTokens = meter.prompt,
            completionTokens = meter.completion,
            cachedTokens = meter.cached,
            cost = meter.cost,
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

    /** Kullanıcının hatası olmayan, başka modelle aşılabilecek hatalar (anahtar, kota, model yok, sunucu, bağlantı). */
    private fun shouldFallback(e: ApiException): Boolean =
        e.code == 0 || e.code in setOf(400, 401, 402, 403, 404, 408, 410, 413, 422, 429) || e.code >= 500

    /** Ayar: "" = arka plan modeli (farklıysa), "off" = kapalı, aksi halde ModelRef anahtarı. Sağlayıcısı yapılandırılmış olmalı. */
    private fun pickFallback(current: ModelRef): ModelRef? {
        val s = settingsStore.settings.value
        val choice = when (s.agentFallback) {
            "off" -> return null
            "" -> s.memoryRef
            else -> ModelRef.parse(s.agentFallback)
        }
        if (choice.model.isBlank() || choice == current || choice.provider !in s.configuredProviders) return null
        return choice
    }

    private class ToolCallAccumulator {
        var id: String = ""
        /** Gemini düşünce imzası (`extra_content`); genelde çağrının ilk parçasında gelir. */
        var extraContent: kotlinx.serialization.json.JsonObject? = null
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    /**
     * Akıştaki araç çağrısı parçasını birleştirir. `index` göndermeyen sağlayıcılarda farklı `id`
     * yeni bir çağrı demektir; adı/argümanı her parçada tekrar gönderenlerde çoğaltma yapılmaz.
     */
    private fun accumulateToolDelta(accs: LinkedHashMap<Int, ToolCallAccumulator>, delta: com.kutu.chat.data.api.ToolCallDelta) {
        var key = delta.index
        val incomingId = delta.id.orEmpty()
        val existing = accs[key]
        if (existing != null && incomingId.isNotBlank() && existing.id.isNotBlank() && existing.id != incomingId) {
            // Aynı index ile yeni id: önceden bu id'yi gördüysek ona yaz, yoksa yeni bir yuva aç.
            key = accs.entries.firstOrNull { it.value.id == incomingId }?.key ?: ((accs.keys.maxOrNull() ?: 0) + 1)
        }
        val acc = accs.getOrPut(key) { ToolCallAccumulator() }
        if (incomingId.isNotBlank()) acc.id = incomingId
        delta.extraContent?.let { acc.extraContent = it }
        val nameDelta = delta.function?.name.orEmpty()
        if (nameDelta.isNotBlank()) {
            val merged = com.kutu.chat.domain.agent.ToolCallRepair.mergeNameDelta(acc.name.toString(), nameDelta)
            acc.name.setLength(0); acc.name.append(merged)
        }
        val argDelta = delta.function?.arguments.orEmpty()
        if (argDelta.isNotEmpty()) {
            val merged = com.kutu.chat.domain.agent.ToolCallRepair.mergeArgsDelta(acc.arguments.toString(), argDelta)
            acc.arguments.setLength(0); acc.arguments.append(merged)
        }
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

        val chat = chats.get(chatId)
        val wsName = chat?.workspaceName.orEmpty()
        val existing = memories.list()
        val raw = background(
            MemoryLogic.extractionMessages(
                existing = existing,
                userText = lastUser.content,
                assistantText = stripThinking(lastAssistant.content),
                workspaceName = wsName,
                existingMeta = memoryMeta?.state?.value.orEmpty(),
            ),
            500,
            chat,
        )
        val ops = MemoryLogic.parseOps(raw, existing, activeWorkspaceName = wsName)
        if (ops.isEmpty) return
        val now = System.currentTimeMillis()
        ops.remove.forEach { id ->
            memories.delete(id)
            memoryMeta?.remove(id)
        }
        ops.drafts.forEach { draft ->
            val newId = memories.insert(
                MemoryEntity(content = draft.content, sourceChatId = chatId, createdAt = now, updatedAt = now),
            )
            memoryMeta?.put(
                newId,
                com.kutu.chat.data.MemoryMeta(
                    category = draft.category,
                    importance = draft.importance,
                    scope = draft.scope,
                    tags = draft.tags,
                    origin = "auto",
                ),
            )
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

    /**
     * Ana sohbet bağlamını kirletmeden salt-okunur araçlarla çalışan izole alt ajan (`run_subagent`).
     * Kod tabanı araştırması, log analizi veya kod/güvenlik incelemesi yapıp kısa rapor döner.
     */
    private suspend fun runIsolatedSubagent(
        role: String,
        task: String,
        useBackgroundModel: Boolean,
        parentRef: ModelRef,
        backend: WorkspaceBackend,
        workspaceUri: String,
        workspaceName: String,
        repoMap: String,
        skillsIndex: String,
        projectRules: String,
        hasGitHub: Boolean,
        mcpTools: List<McpRemoteTool>,
        liveSettings: com.kutu.chat.data.AppSettings,
        meter: com.kutu.chat.domain.agent.TokenMeter? = null,
    ): String {
        val bgRef = liveSettings.memoryRef
        val chosenRef = if (
            (useBackgroundModel || liveSettings.subagentUseBackgroundModel) &&
            bgRef.model.isNotBlank() &&
            bgRef.key !in liveSettings.unavailableModels &&
            liveSettings.forProvider(bgRef.provider).apiKey.isNotBlank()
        ) bgRef else parentRef
        val subSettings = liveSettings.forProvider(chosenRef.provider)
        val completionTokens = Providers.byId(chosenRef.provider)?.completionTokensParam == true

        val roleGuide = when (role.lowercase()) {
            "reviewer" -> "You are an expert senior Code & Security Reviewer. Inspect the workspace diff and modified/referenced files thoroughly. Report bugs, edge cases, security issues, and concrete file:line suggestions ordered by severity. Never edit files."
            "planner" -> "You are an expert Software Architect. Investigate the codebase structure and return a crisp, actionable implementation design with exact file paths, symbols, and trade-offs. Never edit files."
            else -> "You are a focused Codebase Researcher. Use read-only tools to investigate the task thoroughly and return a concise, factual summary with exact file paths and line numbers. Never edit files."
        }

        val subSys = buildString {
            appendLine(roleGuide)
            appendLine("Project: $workspaceName")
            if (repoMap.isNotBlank()) {
                appendLine("\n### Repository Map")
                appendLine(repoMap.take(3_500))
            }
            if (skillsIndex.isNotBlank()) {
                appendLine("\n### Skills")
                appendLine(skillsIndex.take(1_200))
            }
            if (projectRules.isNotBlank()) {
                appendLine("\n### Project Rules (KUTU.md)")
                appendLine(projectRules.take(2_000))
            }
            appendLine("\nReturn your final report concisely in Turkish with exact file paths.")
        }

        val subTools = AgentTools.definitions(
            includeShell = false,
            includeGitHub = hasGitHub,
            includeTermux = false,
            includePlanTool = false,
            includeSubagent = false,
            mcpTools = mcpTools,
            readOnlyOnly = true,
        )
        val subExecutor = AgentToolExecutor(
            backend = backend,
            checkpoints = checkpoints,
            chatId = 0L,
            workspaceUri = workspaceUri,
            githubSync = githubSync,
            githubToken = liveSettings.githubToken,
            skillManager = skillManager,
            disabledSkills = liveSettings.disabledSkills,
            mcpClient = mcpClient,
            mcpTools = mcpTools,
            projectRules = projectRules,
        )

        val conv = ArrayList<ChatMessageDto>().apply {
            add(ChatMessageDto("system", subSys))
            add(ChatMessageDto("user", task))
        }

        val maxSubSteps = 10
        var finalReport = ""
        var subStreamOptions = true
        val subDefsChars = subTools.size * 450
        for (step in 1..maxSubSteps) {
            if (step > 1) {
                com.kutu.chat.domain.agent.AgentContextManager.fit(conv, protectedPrefix = 2, budgetTokens = 24_000, toolDefsChars = subDefsChars)
            }
            val textBuf = StringBuilder()
            val callAccs = LinkedHashMap<Int, ToolCallAccumulator>()
            val subDetails = ArrayList<kotlinx.serialization.json.JsonObject>()
            val req = ChatRequest(
                model = chosenRef.model,
                messages = conv,
                stream = true,
                temperature = 0.2f,
                maxTokens = minOf(subSettings.maxTokens, 4096).takeIf { !completionTokens },
                maxCompletionTokens = minOf(subSettings.maxTokens, 4096).takeIf { completionTokens },
                tools = subTools,
                toolChoice = "auto",
                streamOptions = if (subStreamOptions) com.kutu.chat.data.api.StreamOptions() else null,
            )
            var usage: com.kutu.chat.data.api.Usage? = null
            try {
                api.streamChat(subSettings, req).collect { ev ->
                    if (ev is StreamEvent.Chunk) {
                        ev.usage?.let { usage = it }
                        if (ev.content.isNotEmpty()) textBuf.append(ev.content)
                        ev.reasoningDetails?.let { com.kutu.chat.data.api.ThoughtSignatures.mergeDetails(subDetails, it) }
                        for (d in ev.toolCallDeltas) accumulateToolDelta(callAccs, d)
                    }
                }
            } catch (e: ApiException) {
                val m = e.message.orEmpty()
                if (subStreamOptions && e.code in setOf(400, 422) && ("stream_options" in m || "include_usage" in m)) {
                    subStreamOptions = false
                    continue
                }
                throw e
            }
            meter?.add(
                usage,
                com.kutu.chat.domain.agent.AgentContextManager.estimateTokens(conv, subDefsChars),
                (textBuf.length + callAccs.values.sumOf { it.arguments.length }) / 3,
            )
            val stepText = textBuf.toString().trim()
            val calls = callAccs.entries.sortedBy { it.key }.mapIndexedNotNull { idx, (_, acc) ->
                val fn = com.kutu.chat.domain.agent.ToolCallRepair.normalizeToolName(acc.name.toString(), subTools.map { it.function.name })
                if (fn.isEmpty()) null else ToolCallDto(acc.id.ifBlank { "sub_${step}_$idx" }, function = ToolCallFunctionDto(fn, acc.arguments.toString()), extraContent = acc.extraContent)
            }.distinctBy { it.id }
            if (calls.isEmpty()) {
                finalReport = stepText
                break
            }
            conv.add(ChatMessageDto(role = "assistant", content = stepText, toolCalls = calls, reasoningDetails = com.kutu.chat.data.api.ThoughtSignatures.toArray(subDetails)))
            for (c in calls) {
                val prepared = subExecutor.prepare(c.id, c.function.name, c.function.arguments)
                val out = if (prepared.mutating) {
                    "Alt ajan salt-okunurdur; değişiklik yapılamaz."
                } else {
                    subExecutor.execute(prepared).modelOutput
                }
                conv.add(ChatMessageDto(role = "tool", content = out.take(12_000), toolCallId = c.id, name = c.function.name))
            }
            if (step == maxSubSteps && finalReport.isBlank()) {
                finalReport = stepText.ifBlank { "Alt ajan maksimum araştırma adımına ($maxSubSteps) ulaştı." }
            }
        }
        return "[Alt Ajan · $role · ${chosenRef.display}]\n\n${finalReport.ifBlank { "(Rapor üretilemedi)" }}"
    }

    private fun parsePlanData(rawArgs: String): PlanData {
        val obj = runCatching { NvidiaApi.JSON.parseToJsonElement(rawArgs.ifBlank { "{}" }) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
        val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "Uygulama Planı" }
        val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val steps = (obj["steps"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }.orEmpty()
        val files = (obj["files"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }.orEmpty()
        return PlanData(title = title, summary = summary, steps = steps, files = files)
    }

    /** Kullanıcı mesajındaki `@path/to/file` etiketlerini çözüp dosya içeriklerini ön-bağlam olarak ekler. */
    private suspend fun resolveMentionedFilesContext(backend: WorkspaceBackend, userText: String): String {
        if ('@' !in userText) return ""
        val matches = Regex("""(?:^|\s)@([A-Za-z0-9._/\-]+\.[A-Za-z0-9]+)""").findAll(userText)
            .map { it.groupValues[1].trim() }
            .distinct()
            .take(3)
            .toList()
        if (matches.isEmpty()) return ""

        val resolved = ArrayList<Pair<String, String>>()
        for (rawRef in matches) {
            val direct = runCatching { com.kutu.chat.data.workspace.WorkspaceBackend.normalizeRelative(rawRef) }.getOrNull().orEmpty()
            val targetPath = when {
                direct.isNotBlank() && backend.exists(direct) && !backend.isDirectory(direct) -> direct
                else -> {
                    // Kısa dosya adıyla (@ChatEngine.kt gibi) çalışma alanında eşleştir
                    runCatching { backend.walkFiles("", maxFiles = 300) }.getOrDefault(emptyList())
                        .firstOrNull { !it.isDir && (it.path.equals(direct, ignoreCase = true) || it.name.equals(rawRef, ignoreCase = true)) }
                        ?.path
                }
            } ?: continue
            val content = runCatching { backend.readFile(targetPath, maxBytes = 8_000) }.getOrNull() ?: continue
            resolved.add(targetPath to content)
        }
        if (resolved.isEmpty()) return ""
        return buildString {
            append("\n\n### User-Referenced Workspace Files (@mentions)\n")
            for ((path, body) in resolved) {
                append("\n#### `$path`\n```\n").append(body.take(8_000)).append("\n```\n")
            }
        }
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
