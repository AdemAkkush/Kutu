package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.Usage

/**
 * Bir ajan turunda harcanan tokenları toplar. Sağlayıcı akışta `usage` bildirirse gerçek değerler
 * (önbellek isabeti ve OpenRouter maliyeti dahil), bildirmezse tahmin kullanılır.
 */
class TokenMeter {
    var prompt = 0L; private set
    var completion = 0L; private set
    var cached = 0L; private set
    var cost = 0.0; private set
    /** En az bir istekte sağlayıcı gerçek kullanımı bildirdi mi? */
    var reported = false; private set

    val total: Long get() = prompt + completion

    @Synchronized
    fun add(usage: Usage?, estimatedPrompt: Int, estimatedCompletion: Int) {
        if (usage != null) {
            reported = true
            prompt += usage.promptTokens
            completion += usage.completionTokens
            cached += usage.cachedTokens.coerceAtMost(usage.promptTokens)
            cost += usage.cost
        } else {
            prompt += estimatedPrompt
            completion += estimatedCompletion
        }
    }
}
