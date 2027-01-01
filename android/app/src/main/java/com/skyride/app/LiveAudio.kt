package com.skyride.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LiveMic(private val onChunk: (ByteArray) -> Unit) {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true

        val sampleRate = 16_000
        val chunkBytes = 1280 // 40ms @ 16kHz 16-bit mono
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(chunkBytes * 4)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
        } catch (_: Throwable) {
            running.set(false)
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            running.set(false)
            return false
        }

        val aec = runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            } else null
        }.getOrNull()

        val ns = runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            } else null
        }.getOrNull()

        worker = Thread({
            val buf = ByteArray(chunkBytes)
            try {
                record.startRecording()
                while (running.get()) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        val copy = if (read == buf.size) buf.copyOf() else buf.copyOfRange(0, read)
                        onChunk(copy)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
                // Mic closed
            } finally {
                runCatching { record.stop() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.release() }
                running.set(false)
            }
        }, "skyride-mic").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker = null
    }

    fun isRunning(): Boolean = running.get()
}

class LiveSpeaker {
    private val running = AtomicBoolean(false)
    private val queue = LinkedBlockingQueue<ByteArray>(256)
    @Volatile
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val sampleRate = 24_000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4800)

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track = audioTrack
        worker = Thread({
            try {
                audioTrack.play()
                while (running.get()) {
                    val chunk = queue.poll(120, TimeUnit.MILLISECONDS) ?: continue
                    if (!running.get()) break
                    audioTrack.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                }
            } catch (_: Throwable) {
                // Playback stopped
            } finally {
                runCatching { audioTrack.pause() }
                runCatching { audioTrack.flush() }
                runCatching { audioTrack.release() }
                track = null
                running.set(false)
            }
        }, "skyride-speaker").apply {
            isDaemon = true
            start()
        }
    }

    fun enqueue(pcm24k: ByteArray) {
        if (!running.get() || pcm24k.isEmpty()) return
        if (!queue.offer(pcm24k)) {
            queue.poll()
            queue.offer(pcm24k)
        }
    }

    fun clear() {
        queue.clear()
        val t = track ?: return
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                t.pause()
                t.flush()
                t.play()
            }
        }
    }

    fun stop() {
        running.set(false)
        queue.clear()
        worker?.interrupt()
        worker = null
    }
}
