package com.kutu.chat

import com.kutu.chat.data.AppSettings
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.domain.ModelProbe
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelProbeTest {
    private val server = MockWebServer()
    @After fun stop() = server.shutdown()

    private fun sse(vararg chunks: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(chunks.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n")

    /** Gemini gibi davranan sahte sunucu: araç sonucu imzasız gelirse 400 verir. */
    private fun geminiLike(requireSignature: Boolean) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body.readUtf8()
            return when {
                "image_url" in body -> sse("""{"choices":[{"delta":{"content":"Kırmızı"},"finish_reason":"stop"}]}""")
                "\"role\":\"tool\"" in body ->
                    if (requireSignature && "SIG-1" !in body) MockResponse().setResponseCode(400).setBody("""[{"error":{"code":400,"message":"Function call is missing a thought_signature"}}]""")
                    else sse("""{"choices":[{"delta":{"content":"İstanbul'da saat 14:05."},"finish_reason":"stop"}]}""")
                "get_city_time" in body -> sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","extra_content":{"google":{"thought_signature":"SIG-1"}},"function":{"name":"get_city_time","arguments":"{\"city\":\"Istanbul\"}"}}]},"finish_reason":"tool_calls"}]}""")
                else -> sse("""{"choices":[{"delta":{"content":"tamam"},"finish_reason":"stop"}]}""")
            }
        }
    }

    @Test fun allChecksPassWhenSignatureIsSentBack() = runBlocking {
        server.dispatcher = geminiLike(requireSignature = true)
        server.start()
        val s = AppSettings(apiKey = "k", baseUrl = server.url("/v1").toString().trimEnd('/'))
        val r = ModelProbe(NvidiaApi()).run(s, "gemini-3-flash")
        assertEquals(r.toString(), listOf(ModelProbe.Status.OK, ModelProbe.Status.OK, ModelProbe.Status.OK), r.map { it.status })
    }

    @Test fun reportsFailureDetailFromServer() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}""")
        }
        server.start()
        val s = AppSettings(apiKey = "k", baseUrl = server.url("/v1").toString().trimEnd('/'))
        val r = ModelProbe(NvidiaApi()).run(s, "m", includeVision = false)
        assertTrue(r.all { it.status == ModelProbe.Status.FAIL })
        assertTrue(r[0].detail, r[0].detail.contains("401"))
    }
}
