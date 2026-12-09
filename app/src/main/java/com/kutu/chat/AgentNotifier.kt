package com.kutu.chat

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.domain.ChatEngine
import com.kutu.chat.domain.Generation
import com.kutu.chat.domain.agent.ApprovalDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Uygulama arka plandayken uzun ajan görevleri için bildirim gösterir:
 * görev bitince (ya da hatayla durunca) ve ajan onay/yanıt beklediğinde.
 * Onay bekleyen işlemler bildirimden onaylanıp reddedilebilir.
 */
class AgentNotifier(
    private val app: Application,
    private val engine: ChatEngine,
    private val db: AppDatabase,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    @Volatile private var startedActivities = 0
    val inForeground: Boolean get() = startedActivities > 0

    private val startedAt = HashMap<Long, Long>()
    private val notifiedWaits = HashMap<Long, String>()

    fun start() {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        ensureChannel(app)
        scope.launch {
            var previous: Map<Long, Generation> = emptyMap()
            engine.generations.collect { current ->
                runCatching { onChange(previous, current) }
                previous = current
            }
        }
    }

    private fun onChange(previous: Map<Long, Generation>, current: Map<Long, Generation>) {
        val now = System.currentTimeMillis()
        for ((chatId, gen) in current) {
            if (chatId !in previous) startedAt[chatId] = now
            val waitKey = waitKey(gen)
            if (waitKey == null) {
                if (notifiedWaits.remove(chatId) != null) cancel(waitId(chatId))
            } else if (notifiedWaits[chatId] != waitKey) {
                notifiedWaits[chatId] = waitKey
                if (shouldNotify()) postWaiting(chatId, gen)
            }
        }
        for ((chatId, gen) in previous) {
            if (chatId in current) continue
            val began = startedAt.remove(chatId) ?: now
            if (notifiedWaits.remove(chatId) != null) cancel(waitId(chatId))
            val long = now - began >= MIN_TASK_MS || gen.agentStep > 0
            if (long && shouldNotify()) {
                scope.launch { runCatching { postFinished(chatId, gen.messageId) } }
            }
        }
    }

    private fun waitKey(gen: Generation): String? = gen.pendingApproval?.let { "a:" + it.toolCallId }
        ?: gen.pendingQuestion?.let { "q:" + it.toolCallId }
        ?: gen.pendingPlan?.let { "p:" + it.toolCallId }

    private fun shouldNotify(): Boolean = !inForeground && settings.settings.value.taskNotifications && canPost(app)

    private fun postWaiting(chatId: Long, gen: Generation) {
        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_kutu)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openChatIntent(app, chatId))
        val approval = gen.pendingApproval
        when {
            approval != null -> {
                builder.setContentTitle("Ajan onay bekliyor")
                    .setContentText(approval.summary)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(approval.summary + "\n" + approval.detail.take(400)))
                    .addAction(0, "Onayla", actionIntent(chatId, approval.toolCallId, ApprovalDecision.APPROVE))
                    .addAction(0, "Reddet", actionIntent(chatId, approval.toolCallId, ApprovalDecision.REJECT))
            }
            gen.pendingQuestion != null -> builder.setContentTitle("Ajan bir soru soruyor")
                .setContentText(gen.pendingQuestion.question)
                .setStyle(NotificationCompat.BigTextStyle().bigText(gen.pendingQuestion.question))
            else -> builder.setContentTitle("Plan onayınızı bekliyor")
                .setContentText("Uygulamaya geçmeden önce planı inceleyin.")
        }
        post(waitId(chatId), builder)
    }

    private suspend fun postFinished(chatId: Long, messageId: Long) {
        val msg = db.messageDao().get(messageId)
        val chat = db.chatDao().get(chatId)
        val failed = msg?.status == com.kutu.chat.data.db.STATUS_ERROR
        val body = msg?.content.orEmpty().replace(Regex("\\s+"), " ").trim().take(300)
            .ifBlank { if (failed) "Görev bir hatayla durdu." else "Görev tamamlandı." }
        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_kutu)
            .setContentTitle((if (failed) "Görev durdu" else "Görev bitti") + (chat?.title?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openChatIntent(app, chatId))
        post(doneId(chatId), builder)
    }

    private fun actionIntent(chatId: Long, toolCallId: String, decision: ApprovalDecision): PendingIntent {
        val intent = Intent(app, NotificationActionReceiver::class.java)
            .setAction(ACTION_DECIDE)
            .putExtra(EXTRA_CHAT_ID, chatId)
            .putExtra(EXTRA_TOOL_CALL_ID, toolCallId)
            .putExtra(EXTRA_DECISION, decision.name)
        val req = (chatId * 4 + decision.ordinal).toInt()
        return PendingIntent.getBroadcast(app, req, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun post(id: Int, builder: NotificationCompat.Builder) {
        if (!canPost(app)) return
        @Suppress("MissingPermission")
        runCatching { NotificationManagerCompat.from(app).notify(id, builder.build()) }
    }

    private fun cancel(id: Int) = runCatching { NotificationManagerCompat.from(app).cancel(id) }

    companion object {
        const val CHANNEL_ID = "agent_tasks"
        const val ACTION_DECIDE = "com.kutu.chat.AGENT_DECIDE"
        const val EXTRA_CHAT_ID = "com.kutu.chat.extra.CHAT_ID"
        const val EXTRA_TOOL_CALL_ID = "com.kutu.chat.extra.TOOL_CALL_ID"
        const val EXTRA_DECISION = "com.kutu.chat.extra.DECISION"
        private const val MIN_TASK_MS = 15_000L

        fun waitId(chatId: Long): Int = 3_000 + (chatId % 100_000).toInt() * 2
        fun doneId(chatId: Long): Int = waitId(chatId) + 1

        fun canPost(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Ajan görevleri", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Uzun görev bitince ya da ajan onayınızı beklediğinde haber verir."
                },
            )
        }

        fun openChatIntent(context: Context, chatId: Long): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_CHAT)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            return PendingIntent.getActivity(
                context, (chatId % 100_000).toInt(), intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        const val ACTION_OPEN_CHAT = "com.kutu.chat.OPEN_CHAT"
    }
}

/** Bildirimdeki "Onayla"/"Reddet" düğmeleri. Yalnızca hâlâ aynı işlem bekleniyorsa karar iletilir. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AgentNotifier.ACTION_DECIDE) return
        val engine = (context.applicationContext as? KutuApp)?.container?.engine
        if (engine != null) decide(engine, intent)
        NotificationManagerCompat.from(context).cancel(AgentNotifier.waitId(intent.getLongExtra(AgentNotifier.EXTRA_CHAT_ID, -1L)))
    }

    companion object {
        /** Kararı yalnızca bildirimdeki işlem hâlâ bekliyorsa iletir; eski bildirimler yeni bir işlemi onaylayamaz. */
        fun decide(engine: ChatEngine, intent: Intent): Boolean {
            val chatId = intent.getLongExtra(AgentNotifier.EXTRA_CHAT_ID, -1L)
            val toolCallId = intent.getStringExtra(AgentNotifier.EXTRA_TOOL_CALL_ID).orEmpty()
            val decision = runCatching { ApprovalDecision.valueOf(intent.getStringExtra(AgentNotifier.EXTRA_DECISION).orEmpty()) }.getOrNull()
            if (chatId < 0 || decision == null) return false
            val pending = engine.generations.value[chatId]?.pendingApproval ?: return false
            if (pending.toolCallId != toolCallId) return false
            engine.respondApproval(chatId, decision)
            return true
        }
    }
}
