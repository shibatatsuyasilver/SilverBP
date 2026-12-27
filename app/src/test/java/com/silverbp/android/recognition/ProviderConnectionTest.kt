package com.silverbp.android.recognition

import com.silverbp.android.recognition.ProviderConnectionResult.*
import com.silverbp.android.recognition.RecognitionBackend.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderConnectionTest {
    private val requests = mutableListOf<Request>()
    private val timeouts = mutableListOf<Long>()
    private var status = 200
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        timeouts += chain.call().timeout().timeoutNanos()
        if (status == 0) throw IOException("private transport error")
        Response.Builder()
            .request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(status).message("private error")
            .header("Location", "https://other.invalid/")
            .body("private response".toResponseBody()).build()
    }.build()

    @Test
    fun sendsOnlyModelLookupWithProviderSpecificHeaders() = runBlocking {
        assertEquals(Connected, testProviderConnection(Cloud, "AIza-test", "gemini-helium", http))
        assertEquals(Connected, testProviderConnection(OpenAI, "sk-test", "gpt-6.2-sol", http))
        assertEquals(Connected, testProviderConnection(Anthropic, "sk-ant-test", "claude-sonnet-5-6", http))
        assertEquals(Connected, testProviderConnection(XAI, "xai-test", "grok-4.7", http))
        assertEquals(
            listOf(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-helium",
                "https://api.openai.com/v1/models/gpt-6.2-sol",
                "https://api.anthropic.com/v1/models/claude-sonnet-5-6",
                "https://api.x.ai/v1/models/grok-4.7",
            ),
            requests.map { it.url.toString() },
        )
        requests.forEach {
            assertEquals("GET", it.method)
            assertNull(it.body)
        }
        assertEquals(listOf(TimeUnit.SECONDS.toNanos(15)), timeouts.distinct())
        assertEquals(listOf("AIza-test", null, null, null), requests.map { it.header("x-goog-api-key") })
        assertEquals(listOf(null, "Bearer sk-test", null, "Bearer xai-test"), requests.map { it.header("Authorization") })
        assertEquals(listOf(null, null, "sk-ant-test", null), requests.map { it.header("x-api-key") })
        assertEquals(listOf(null, null, "2023-06-01", null), requests.map { it.header("anthropic-version") })
    }

    @Test
    fun rejectsInvalidInputBeforeMakingRequests() = runBlocking {
        assertEquals(Rejected, testProviderConnection(Cloud, "", "test", http))
        assertEquals(Rejected, testProviderConnection(OpenAI, "sk-ant-test", "test", http))
        assertEquals(Rejected, testProviderConnection(Local, "value", "test", http))
        assertEquals(Rejected, testProviderConnection(AICore, "value", "test", http))
        assertEquals(ModelUnavailable, testProviderConnection(Anthropic, "sk-ant-test", "../invalid", http))
        assertEquals(ModelUnavailable, testProviderConnection(OpenAI, "private", "private", http))
        for (provider in listOf(Cloud, OpenAI, Anthropic)) {
            assertEquals(Rejected, testProviderConnection(provider, "xai-test", "test", http))
            assertEquals(ModelUnavailable, testProviderConnection(provider, "private", "xai-test", http))
        }
        for (otherKey in listOf("sk-test", "sk-ant-test", "AIza-test", "")) {
            assertEquals(Rejected, testProviderConnection(XAI, otherKey, "grok-4.7", http))
        }
        assertEquals(ModelUnavailable, testProviderConnection(XAI, "xai-test", XaiConfig.VOICE_MODEL, http))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun reportsFailuresWithoutSurfacingPrivateResponseOrTransportDetails() = runBlocking {
        val cases = mapOf(
            400 to Rejected, 401 to Rejected, 403 to Rejected, 404 to ModelUnavailable,
            429 to RateLimited, 302 to Failed, 500 to Failed, 0 to Failed,
        )
        for ((code, expected) in cases) {
            status = code
            assertEquals(expected, testProviderConnection(Cloud, "AIza-test", "test", http))
            assertEquals(expected, testProviderConnection(XAI, "xai-test", "grok-4.7", http))
        }
        assertEquals(cases.size * 2, requests.size)
    }

    @Test
    fun cancellationStopsInFlightLookup() = runBlocking {
        val started = CompletableDeferred<Call>()
        val blocked = OkHttpClient.Builder().addInterceptor { chain ->
            val call = chain.call()
            started.complete(call)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            throw IOException("cancelled")
        }.build()
        val job = launch { testProviderConnection(OpenAI, "sk-test", "model", blocked) }
        withTimeout(3000) {
            val call = started.await()
            job.cancelAndJoin()
            assertTrue(call.isCanceled())
        }
    }
}
