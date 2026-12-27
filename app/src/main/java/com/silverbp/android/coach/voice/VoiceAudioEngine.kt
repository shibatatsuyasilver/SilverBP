package com.silverbp.android.coach.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

interface VoiceAudio {
    /** onInput takes ownership of a fresh PCM buffer and must enqueue it without blocking. */
    fun start(onInput: (ByteArray) -> Unit, onInterrupted: () -> Unit)
    fun mute(muted: Boolean)
    fun play(pcm: ByteArray)
    fun stopPlayback()
    fun isPlaying(): Boolean
    fun release()
}

/** One foreground call. No audio is captured until the controller confirms session.updated. */
class VoiceAudioEngine(context: Context) : VoiceAudio {
    private val app = context.applicationContext
    private val manager = checkNotNull(app.getSystemService(AudioManager::class.java))
    private val attributes = AudioAttributes.Builder()
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { if (it < 0) interruptCall() }
        .build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = interruptCall()
    }
    private val modeChanged = AudioManager.OnModeChangedListener {
        // Android may temporarily switch to normal mode during an idle mute.
        if (it != AudioManager.MODE_IN_COMMUNICATION && it != AudioManager.MODE_NORMAL) interruptCall()
    }
    private var route: Int? = null
    private val deviceChanged = AudioManager.OnCommunicationDeviceChangedListener {
        if (it?.id != route) interruptCall()
    }
    // The actual playing device can differ from the system's communication device.
    // Pausing for barge-in temporarily leaves the track without any active route.
    private var playingDevice: Int? = null
    private val routingChanged = AudioRouting.OnRoutingChangedListener { routing ->
        routing.routedDevice?.id?.let { id ->
            if (playingDevice != null && playingDevice != id) interruptCall()
            playingDevice = id
        }
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val playback = PcmPlaybackBuffer()
    private var previousMode: Int? = null
    private var recorder: AudioRecord? = null
    private var echo: AcousticEchoCanceler? = null
    private var track: AudioTrack? = null
    private var interrupted: (() -> Unit)? = null
    private var closed = false
    private var muted = false
    private var generation = 0

    override fun start(onInput: (ByteArray) -> Unit, onInterrupted: () -> Unit) {
        lock.withLock {
            check(!closed && interrupted == null)
            interrupted = onInterrupted
            try {
                check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                check(manager.mode != AudioManager.MODE_IN_CALL && manager.mode != AudioManager.MODE_RINGTONE)
                previousMode = manager.mode
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                app.registerReceiver(
                    noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED,
                )
                manager.addOnModeChangedListener(app.mainExecutor, modeChanged)
                val output = openTrack()
                track = output
                check(output.state == AudioTrack.STATE_INITIALIZED)
                output.addOnRoutingChangedListener(routingChanged, Handler(Looper.getMainLooper()))
                output.setStartThresholdInFrames(1)
                val input = openRecorder()
                recorder = input
                route = manager.communicationDevice?.id
                manager.addOnCommunicationDeviceChangedListener(app.mainExecutor, deviceChanged)
                worker("Coach playback") { stream(output) }
                worker("Coach capture") { capture(input, onInput) }
            } catch (failure: Exception) {
                release()
                throw failure
            }
        }
    }

    private fun openTrack(): AudioTrack {
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBytes = AudioTrack.getMinBufferSize(VoicePcm.RATE, channel, encoding)
        check(minBytes > 0)
        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setChannelMask(channel)
            .setSampleRate(VoicePcm.RATE)
            .build()
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, VoicePcm.RATE * VoicePcm.BYTES_PER_FRAME / 10))
            .build()
    }

    private fun openRecorder(): AudioRecord {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException()
        }
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        for (rate in intArrayOf(VoicePcm.RATE, 48_000, 44_100, 16_000)) {
            val minBytes = AudioRecord.getMinBufferSize(rate, channel, encoding)
            if (minBytes <= 0) continue
            var input: AudioRecord? = null
            try {
                val bytes = maxOf(minBytes * 2, rate * VoicePcm.BYTES_PER_FRAME / 10)
                input = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, channel, encoding, bytes)
                check(input.state == AudioRecord.STATE_INITIALIZED)
                runCatching {
                    if (AcousticEchoCanceler.isAvailable()) {
                        echo = AcousticEchoCanceler.create(input.audioSessionId)
                        echo?.enabled = true
                    }
                }
                input.startRecording()
                check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                return input
            } catch (failure: RuntimeException) {
                runCatching { echo?.release() }
                echo = null
                runCatching { input?.release() }
                if (failure is SecurityException) throw failure
            }
        }
        error("Audio input unavailable")
    }

    private fun worker(name: String, block: () -> Unit) = thread(name = name) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            block()
        } catch (_: Exception) {
            interruptCall()
        }
    }

    private fun capture(input: AudioRecord, onInput: (ByteArray) -> Unit) {
        val rate = input.sampleRate
        val block = rate / 50 // 20 ms
        val samples = ShortArray(block * 4)
        while (true) {
            val version = lock.withLock {
                while (muted && !closed) changed.await()
                if (closed) return
                generation
            }
            var offset = 0
            while (offset < samples.size) {
                val read = input.read(samples, offset, minOf(block, samples.size - offset), AudioRecord.READ_BLOCKING)
                if (lock.withLock { closed || generation != version }) break
                check(read > 0)
                offset += read
            }
            if (offset == samples.size) {
                val pcm = VoicePcm.encode(samples, rate)
                lock.withLock {
                    if (!closed && version == generation) onInput(pcm)
                }
            }
            samples.fill(0)
        }
    }

    override fun mute(muted: Boolean) = guarded {
        val input = recorder ?: return@guarded
        if (this.muted == muted) return@guarded
        generation++
        this.muted = muted
        if (muted) {
            input.stop()
        } else {
            check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            changed.signalAll()
        }
    }

    override fun play(pcm: ByteArray) = guarded {
        check(playback.append(pcm))
        changed.signalAll()
    }

    private fun stream(output: AudioTrack) {
        while (true) lock.withLock {
            while (!closed && !playback.hasPending) changed.await()
            if (closed) return
            if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
            // A blocking write would delay or even undo a concurrent barge-in flush.
            val bytes = playback.writeTo { pcm, offset, size ->
                output.write(pcm, offset, size, AudioTrack.WRITE_NON_BLOCKING)
            }
            if (bytes == 0) changed.await(5, TimeUnit.MILLISECONDS)
        }
    }

    override fun isPlaying(): Boolean {
        var playing = false
        guarded { playing = track?.let { playback.isPlaying(it.playbackHeadPosition) } ?: false }
        return playing
    }

    override fun stopPlayback() = guarded {
        track?.apply {
            pause()
            flush()
        }
        playback.clear()
    }

    private fun guarded(action: () -> Unit) {
        try {
            lock.withLock { if (!closed) action() }
        } catch (_: RuntimeException) {
            interruptCall()
        }
    }

    private fun interruptCall() {
        val notify = lock.withLock {
            val callback = interrupted ?: return
            release()
            callback
        }
        notify()
    }

    override fun release() {
        lock.withLock {
            if (closed) return
            closed = true
            if (interrupted == null) return
            interrupted = null
            changed.signalAll()
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.removeOnRoutingChangedListener(routingChanged) }
            runCatching { track?.release() }
            track = null
            playback.clear()
            runCatching { recorder?.stop() }
            runCatching { echo?.release() }
            echo = null
            runCatching { recorder?.release() }
            recorder = null
            runCatching { app.unregisterReceiver(noisy) }
            runCatching { manager.removeOnCommunicationDeviceChangedListener(deviceChanged) }
            runCatching { manager.removeOnModeChangedListener(modeChanged) }
            previousMode?.let { runCatching { manager.mode = it } }
            runCatching { manager.abandonAudioFocusRequest(focus) }
        }
    }
}
