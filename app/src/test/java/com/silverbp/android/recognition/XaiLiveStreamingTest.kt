package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.chat.XaiTextClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * With XAI_API_KEY in the environment, opt in to one live, billable chat with
 * SILVERBP_LIVE_XAI=1 ./gradlew :app:testDebugUnitTest --tests '*XaiLiveStreamingTest' --rerun
 * Only timings, counts and HTTP status go into the test report.
 */
class XaiLiveStreamingTest {
    @Test fun streamsTraditionalChineseAnswer() {
        assumeTrue(System.getenv("SILVERBP_LIVE_XAI") == "1")
        val key = checkNotNull(System.getenv("XAI_API_KEY")) { "Missing XAI_API_KEY" }
        val statuses = mutableListOf<Int>()
        val http = NativeCloudTransport.defaultClient.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request()).also { statuses += it.code }
        }.build()
        val client = XaiTextClient(1, http) { key }
        val question = ChatMessage(
            role = ChatMessage.Role.User,
            text = "在家量血壓時，怎麼做才能量得比較準確？請用繁體中文簡短列出三點。",
        )
        var deltas = 0
        var firstMs: Long? = null
        runBlocking {
            val start = System.nanoTime()
            fun elapsedMs() = (System.nanoTime() - start) / 1_000_000
            try {
                client.chat(listOf(question)).collect {
                    if (deltas++ == 0) firstMs = elapsedMs()
                }
            } finally {
                println("xAI HTTP=$statuses deltas=$deltas firstMs=$firstMs totalMs=${elapsedMs()}")
            }
        }
        assertEquals(listOf(200), statuses)
        assertTrue("Expected multiple streamed deltas", deltas > 1)
    }
}
