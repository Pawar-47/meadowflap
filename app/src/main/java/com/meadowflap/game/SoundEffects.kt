package com.meadowflap.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SoundEffects {

    private val executor = Executors.newFixedThreadPool(4)

    @Volatile
    var isMuted: Boolean = false

    private val sampleRate = 22050
    private val flapPcm = synthesizeSweep(startHz = 290.0, endHz = 560.0, durationMs = 90, volume = 0.25)
    private val pointPcm = synthesizeToneSequence(doubleArrayOf(659.25, 987.77), 65, 0.20)
    private val swoopPcm = synthesizeToneSequence(doubleArrayOf(659.25, 880.0, 1174.66), 65, 0.22)
    private val dewdropPcm = synthesizeToneSequence(doubleArrayOf(880.0, 1108.73, 1318.51), 50, 0.20)
    private val crashPcm = synthesizePainChirp()

    fun playFlap() {
        playBuffer(flapPcm)
    }

    fun playPoint(cleanSwoop: Boolean) {
        playBuffer(if (cleanSwoop) swoopPcm else pointPcm)
    }

    fun playDewdrop() {
        playBuffer(dewdropPcm)
    }

    fun playCrash() {
        playBuffer(crashPcm)
    }

    fun release() {
        executor.shutdownNow()
    }

    private fun synthesizePainChirp(): ShortArray {
        val count = sampleRate * 360 / 1000
        val pcm = ShortArray(count)
        var phase = 0.0
        for (i in pcm.indices) {
            val t = i.toDouble() / count
            val freq = 1550.0 - 820.0 * t + 180.0 * sin(2.0 * PI * t * 4.0)
            phase += 2.0 * PI * freq / sampleRate
            val envelope = (1.0 - t) * (0.65 + 0.35 * sin(2.0 * PI * t * 4.0))
            pcm[i] = ((sin(phase) + 0.35 * sin(phase * 2.0)) * envelope * 0.24 * Short.MAX_VALUE)
                .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return pcm
    }

    private fun synthesizeSweep(startHz: Double, endHz: Double, durationMs: Int, volume: Double): ShortArray {
        val count = (sampleRate * durationMs) / 1000
        val pcm = ShortArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / count
            val freq = startHz + (endHz - startHz) * t
            phase += (2.0 * PI * freq) / sampleRate
            val env = exp(-t * 3.2)
            pcm[i] = (sin(phase) * env * volume * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return pcm
    }

    private fun synthesizeToneSequence(freqs: DoubleArray, stepMs: Int, volume: Double): ShortArray {
        val stepSamples = (sampleRate * stepMs) / 1000
        val pcm = ShortArray(stepSamples * freqs.size)
        for ((idx, freq) in freqs.withIndex()) {
            val base = idx * stepSamples
            for (i in 0 until stepSamples) {
                val t = i.toDouble() / stepSamples
                val env = exp(-t * 2.8)
                val s = sin(2.0 * PI * freq * (i.toDouble() / sampleRate))
                pcm[base + i] = (s * env * volume * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm
    }

    private fun playBuffer(pcm: ShortArray) {
        if (isMuted) return
        executor.execute {
            try {
                val minBytes = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val byteLen = (pcm.size * 2).coerceAtLeast(minBytes)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(byteLen)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((pcm.size * 1000L) / sampleRate + 30L)
                track.release()
            } catch (_: Throwable) {
                // Ignore audio device errors on muted/headset transitions
            }
        }
    }
}
