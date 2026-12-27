package com.silverbp.android.coach.voice

import com.silverbp.android.recognition.XaiConfig
import com.silverbp.android.settings.VoiceMode
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrokRealtimeProtocolTest {
    private val codec = GrokRealtimeProtocol

    private fun session(config: VoiceConfig): JSONObject {
        val event = JSONObject(codec.update(config))
        assertEquals("session.update", event.getString("type"))
        return event.getJSONObject("session")
    }

    @Test
    fun liveCallsUseServerVadPcmAndChineseTranscriptionWithoutToolsOrResumption() {
        val session = session(VoiceConfig(VoiceOptions()))
        val vad = session.getJSONObject("turn_detection")
        assertEquals("server_vad", vad.getString("type"))
        assertEquals(45_000, vad.getInt("idle_timeout_ms"))
        assertEquals(0, session.getJSONArray("tools").length())
        assertFalse(session.has("resumption"))
        val audio = session.getJSONObject("audio")
        for (side in listOf("input", "output")) {
            val format = audio.getJSONObject(side).getJSONObject("format")
            assertEquals("audio/pcm", format.getString("type"))
            assertEquals(24_000, format.getInt("rate"))
        }
        val transcription = audio.getJSONObject("input").getJSONObject("transcription")
        assertEquals("zh", transcription.getString("language_hint"))
        assertEquals("grok-transcribe", transcription.getString("model"))
    }

    @Test
    fun instructionsRestrictMedicalAdviceAndOnlyIncludeTheSelectedSummary() {
        val summary = "有效血壓 4 筆，平均 128／76"
        for (generalOnly in listOf(true, false)) {
            val config = VoiceConfig(VoiceOptions(), if (generalOnly) "" else summary, generalOnly)
            val instructions = session(config).getString("instructions")
            for (rule in listOf(
                "台灣國語", "繁體中文", "zh-Hant-TW", "唯讀", "不提供疾病診斷", "增減藥量",
                "不可新增", "手動輸入", "不得推翻本機安全限制", "119", EMERGENCY_WARNING,
            )) assertTrue(instructions.contains(rule))
            assertEquals(generalOnly, instructions.contains("不提供訓練建議"))
            assertEquals(!generalOnly, instructions.contains(summary))
        }
    }

    @Test
    fun sendsFourLowercaseVoiceIdsAndBoundsSpeedOnlyAtAudioOutput() {
        val voices = listOf("ara", "rex", "eve", "leo")
        assertEquals(voices, VoiceMode.entries.map { it.raw })
        for (mode in VoiceMode.entries) {
            for ((requested, expected) in listOf(-1.0 to 0.7, 0.85 to 0.85, 2.0 to 1.5, Double.NaN to 1.0)) {
                val session = session(VoiceConfig(VoiceOptions(mode, requested)))
                assertEquals(mode.raw, session.getString("voice"))
                assertFalse(session.has("speed"))
                val audio = session.getJSONObject("audio")
                assertFalse(audio.has("speed"))
                assertEquals(expected, audio.getJSONObject("output").getDouble("speed"), 0.0)
            }
        }
    }

    // Server-shaped fixture independent of the client's encoder.
    private fun echo(voice: String = "Rex", type: String = "server_vad") = """
        {"type":"session.updated","session":{
          "voice":"Ara","turn_detection":{"type":"$type"},
          "audio":{
            "input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"language_hint":"zh"}},
            "output":{"format":{"type":"audio/pcm","rate":24000},"voice":"$voice","speed":0.9}
          }
        }}
    """.trimIndent()

    @Test
    fun reportsActualEchoedVoiceEvenWhenItDiffersFromTheRequest() {
        val actual = codec.decode(echo("rEx")) as GrokEvent.Updated
        assertEquals(VoiceMode.Rex, actual.mode)
        assertEquals(0.9, actual.speed!!, 0.0)
        assertTrue(actual.serverVad)
        val topLevelOnly = JSONObject(echo())
        topLevelOnly.getJSONObject("session").getJSONObject("audio").getJSONObject("output").remove("voice")
        assertEquals(VoiceMode.Ara, (codec.decode(topLevelOnly.toString()) as GrokEvent.Updated).mode)
    }

    @Test
    fun textOnlyTestTurnsSendExplicitNullAndAcceptClientControlledEcho() {
        val detection = session(VoiceConfig(VoiceOptions(), serverVad = false)).getJSONObject("turn_detection")
        assertTrue(detection.has("type") && detection.isNull("type"))
        assertFalse((codec.decode(echo(type = "client_controlled")) as GrokEvent.Updated).serverVad)
    }

    @Test
    fun invalidConfigurationAndCorruptPcmFailClosed() {
        for (frame in listOf(
            "private malformed frame", """{"type":"session.updated"}""",
            echo("unknown"), echo(type = "unsupported"), echo().replaceFirst("24000", "16000"),
            echo().replace("audio/pcm", "audio/opus"),
            """{"type":"response.output_audio.delta","delta":"bad!"}""",
            """{"type":"response.audio.delta","delta":"AQ=="}""",
            """{"type":"response.created","response":{}}""",
        )) {
            assertEquals(VoiceError.Protocol, (codec.decode(frame) as GrokEvent.Failure).error)
        }
    }

    @Test
    fun pcmAppendAndBothDeltaNamesPreserveBytesAndResponseIdentity() {
        val pcm = byteArrayOf(0, -1, 0, -128)
        val append = JSONObject(codec.append(pcm))
        assertEquals("input_audio_buffer.append", append.getString("type"))
        assertEquals("AP8AgA==", append.getString("audio"))
        assertEquals("response.cancel", JSONObject(codec.CANCEL).getString("type"))
        for (name in listOf("response.output_audio", "response.audio")) {
            val event = codec.decode(
                """{"type":"$name.delta","response_id":"r1","delta":"AP8AgA==","audio_duration_ms":489}""",
            ) as GrokEvent.Audio
            assertArrayEquals(pcm, event.pcm)
            assertEquals("r1", event.id)
            assertEquals(489, event.durationMs)
            assertEquals(name == "response.audio", event.legacy)
            val end = codec.decode("""{"type":"$name.done","response_id":"r1"}""") as GrokEvent.AudioDone
            assertEquals("r1", end.id)
        }
    }

    @Test
    fun decodesSessionAndVadSignalsWhileIgnoringAncillaryEvents() {
        fun signal(type: String) = codec.decode("""{"type":"$type"}""")
        assertEquals(GrokEvent.Created, signal("session.created"))
        assertNull(signal("conversation.created"))
        assertNull(signal("ping"))
        assertEquals(GrokEvent.SpeechStarted, signal("input_audio_buffer.speech_started"))
        assertEquals(GrokEvent.SpeechStopped, signal("input_audio_buffer.speech_stopped"))
        assertEquals(GrokEvent.IdleReminder, signal("input_audio_buffer.timeout_triggered"))
    }

    @Test
    fun distinguishesCumulativeUserTextFromCoachDeltasAndFinalTranscripts() {
        for (final in listOf(false, true)) {
            val input = if (final) "completed" else "updated"
            val user = codec.decode(
                """{"type":"conversation.item.input_audio_transcription.$input","item_id":"u1","transcript":"四天"}""",
            ) as GrokEvent.UserText
            assertEquals("u1", user.itemId)
            assertEquals("四天", user.text)
            assertEquals(final, user.final)
            val output = if (final) "done" else "delta"
            val field = if (final) "transcript" else "delta"
            val coach = codec.decode(
                """{"type":"response.output_audio_transcript.$output","response_id":"r2","$field":"收到"}""",
            ) as GrokEvent.CoachText
            assertEquals("r2", coach.id)
            assertEquals("收到", coach.text)
            assertEquals(final, coach.final)
        }
    }

    @Test
    fun responseLifecycleUsesNestedIdAndStatusEvenWithZeroUsage() {
        val created = codec.decode("""{"type":"response.created","response":{"id":"r3"}}""") as GrokEvent.Response
        for (status in listOf("completed", "cancelled", "canceled")) {
            val done = codec.decode(
                """{"type":"response.done","response":{"id":"r3","status":"$status","usage":{"total_tokens":0}}}""",
            ) as GrokEvent.Done
            assertEquals(created.id, done.id)
            assertEquals(status != "completed", done.cancelled)
        }
    }

    @Test
    fun errorsUseOnlyLocalMessagesAndTolerateLateCancellation() {
        fun error(code: String) = codec.decode(
            """{"type":"error","error":{"code":"$code","message":"private transport text"}}""",
        )
        assertNull(error("response_cancel_not_active"))
        assertEquals(VoiceError.RateLimit, (error("rate_limit_exceeded") as GrokEvent.Failure).error)
        val unknown = error("unknown") as GrokEvent.Failure
        assertEquals(VoiceError.Service, unknown.error)
        assertFalse(unknown.error.message.contains("private"))
        val failed = codec.decode(
            """{"type":"response.done","response":{"id":"r","status":"failed",
               "status_details":{"error":{"code":"insufficient_quota","message":"private"}}}}""",
        ) as GrokEvent.Failure
        assertEquals(VoiceError.Quota, failed.error)
    }

    @Test
    fun missingStaleAndWrongProviderCredentialsNeverAttemptAnUpgrade() = runBlocking {
        var attempts = 0
        val http = OkHttpClient.Builder().addInterceptor {
            attempts++
            throw IOException()
        }.build()
        for ((version, value) in listOf(0L to "", 7L to "", 7L to "sk-", 7L to "AIza", 7L to "bad\nvalue")) {
            val client = GrokRealtimeClient(http) {
                assertEquals(7L, it)
                value
            }
            val result = CompletableDeferred<GrokEvent>()
            client.connect(version) { result.complete(it) }
            val expected = if (value.isBlank()) VoiceError.MissingKey else VoiceError.InvalidKey
            assertEquals(expected, (withTimeout(5000) { result.await() } as GrokEvent.Failure).error)
            client.close()
        }
        assertEquals(0, attempts)
    }

    @Test
    fun syntheticHandshakeUsesFixedHostBearerAndSafeFailures() = runBlocking {
        val requests = mutableListOf<Request>()
        var status = 0
        var code = ""
        // Never proceed to DNS or a network connection.
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            if (status == 0) throw IOException("private transport failure")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("private server response")
                .header("Location", "https://other.invalid/")
                .body("""{"error":{"code":"$code","message":"private"}}""".toResponseBody()).build()
        }.build()
        assertEquals("wss://api.x.ai/v1/realtime", XaiConfig.REALTIME_ENDPOINT)
        for ((httpCode, wireCode, expected) in listOf(
            Triple(401, "", VoiceError.InvalidKey), Triple(403, "", VoiceError.Unavailable),
            Triple(429, "", VoiceError.RateLimit), Triple(429, "insufficient_quota", VoiceError.Quota),
            Triple(307, "", VoiceError.Service), Triple(0, "", VoiceError.Network),
        )) {
            status = httpCode
            code = wireCode
            requests.clear()
            val client = GrokRealtimeClient(http) { version ->
                assertEquals(9L, version)
                "offline-fixture"
            }
            val result = CompletableDeferred<GrokEvent>()
            client.connect(9) { result.complete(it) }
            assertFalse(client.sendTextTurn("測試"))
            val failure = withTimeout(5000) { result.await() } as GrokEvent.Failure
            assertEquals(expected, failure.error)
            assertFalse(failure.error.message.contains("private"))
            val request = requests.single()
            assertEquals("GET", request.method)
            assertNull(request.body)
            assertEquals("websocket", request.header("Upgrade"))
            assertEquals("https://api.x.ai/v1/realtime?model=grok-voice-latest", request.url.toString())
            assertTrue(request.headers("Authorization") == listOf("Bearer offline-fixture"))
            client.close()
            assertFalse(client.append(byteArrayOf(0, 0)))
            assertFalse(client.cancelResponse())
        }
    }

    @Test
    fun closingAnInFlightUpgradeCancelsTheTransport() = runBlocking {
        val started = CompletableDeferred<Call>()
        val finish = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            started.complete(it.call())
            finish.await(5, TimeUnit.SECONDS)
            throw IOException("cancelled")
        }.build()
        val client = GrokRealtimeClient(http) { "offline-fixture" }
        try {
            client.connect(1) {}
            val call = withTimeout(5000) { started.await() }
            client.close()
            client.close()
            assertTrue(call.isCanceled())
        } finally {
            finish.countDown()
        }
    }
}
