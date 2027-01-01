package com.hydrogen.agent.llm

import com.hydrogen.agent.core.Tools
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ChatClientTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun client(key: String = "sk-secret") =
        ChatClient(server.url("/v1").toString(), key, "gemini-helium", Provider.GEMINI.extras(), retryDelayMillis = 1)

    private val toolReply = """{"choices":[{"message":{"role":"assistant","content":null,"annotations":[],
        "tool_calls":[{"id":"c1","type":"function","extra_content":{"google":{"thought_signature":"SIG"}},
        "function":{"name":"tap","arguments":"{\"element\":1,\"reason\":\"r\"}"}}]}}]}"""

    @Test
    fun sendsToolsAndKeepsTheThoughtSignature() = runBlocking {
        server.enqueue(MockResponse().setBody(toolReply))

        val reply = client().complete(JSONArray().put(JSONObject().put("role", "user").put("content", "hi")), Tools.schema)

        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-secret", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("gemini-helium", body.getString("model"))
        assertEquals("low", body.getString("reasoning_effort"))
        assertEquals(Tools.schema.length(), body.getJSONArray("tools").length())

        assertEquals("tap", reply.toolCalls.single().name)
        assertEquals("SIG", reply.message.getJSONArray("tool_calls").getJSONObject(0)
            .getJSONObject("extra_content").getJSONObject("google").getString("thought_signature"))
        assertFalse(reply.message.has("annotations"))
    }

    @Test
    fun retriesBusyServersThenSucceeds() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(toolReply))

        assertEquals(1, client().complete(JSONArray(), Tools.schema).toolCalls.size)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun errorsNeverContainTheKey() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key sk-secret"}}"""))
        try {
            client().complete(JSONArray(), Tools.schema)
            fail("expected an error")
        } catch (e: ModelError) {
            assertTrue(e.message!!.contains("401"))
            assertFalse(e.message!!.contains("sk-secret"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun noKeyMeansNoAuthorizationHeader() = runBlocking {
        server.enqueue(MockResponse().setBody(toolReply))
        client(key = "").complete(JSONArray(), Tools.schema)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun geminiAcceptsTheNameAsShown() {
        for ((typed, id) in listOf(
            "Gemini 3.8 Flash" to "gemini-3.8-flash",
            "Gemini 3.5 Flash-Lite" to "gemini-3.5-flash-lite",
            " models/gemini-helium " to "gemini-helium",
            "gemini-helium" to "gemini-helium",
        )) {
            assertEquals(id, Provider.GEMINI.modelId(typed))
        }
        assertEquals("openai/gpt-6.1-terra", Provider.OPENROUTER.modelId(" openai/gpt-6.1-terra "))
        assertEquals("llama3.2-vision:11b", Provider.CUSTOM.modelId("llama3.2-vision:11b"))
    }

    @Test
    fun setupMistakesSayWhatToCheck() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""[{"error":{"message":"GenerateContentRequest.model: unexpected model name format"}}]"""),
        )
        try {
            client().complete(JSONArray(), Tools.schema)
            fail("expected an error")
        } catch (e: ModelError) {
            assertTrue(e.message!!.contains("unexpected model name format"))
            assertTrue(e.message!!.contains("Check the model name"))
        }
    }

    @Test
    fun plainHttpOnlyOnTheLocalNetwork() {
        for (ok in listOf("https://api.example.com/v1", "http://192.168.1.5:11434/v1", "http://10.0.2.2:8000/v1",
            "http://172.20.0.3/v1", "http://localhost:1234/v1")) {
            assertNull(ok, ServerAddress.problem(ok))
        }
        for (bad in listOf("http://api.example.com/v1", "http://172.40.0.1/v1", "http://8.8.8.8/v1", "ftp://x/v1", "nonsense")) {
            assertTrue(bad, ServerAddress.problem(bad) != null)
        }
    }
}
