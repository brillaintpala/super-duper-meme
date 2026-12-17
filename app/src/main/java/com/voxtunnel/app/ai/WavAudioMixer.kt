package com.voxtunnel.app.ai

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

data class PcmAudio(
    val samples: ShortArray,
    val sampleRate: Int
) {
    val durationMs: Long get() = (samples.size.toLong() * 1000L) / sampleRate.coerceAtLeast(1)
}

data class TimedAudioClip(
    val startMs: Long,
    val maxWindowMs: Long,
    val wavFile: File
)

/**
 * Pure Kotlin streaming WAV mixer for building time-aligned offline dub tracks.
 * Writes directly into a sparse [RandomAccessFile] so even long videos use minimal RAM.
 */
object WavAudioMixer {
    private const val MAX_DURATION_MS = 3L * 3_600_000L // 3-hour safety cap

    fun buildWavHeader(dataSize: Int, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM chunk size
        buf.putShort(1) // AudioFormat = PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign)
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        return buf.array()
    }

    /**
     * Reads a WAV file (16-bit PCM, skipping arbitrary LIST/JUNK/fact chunks) and converts to mono.
     */
    fun readWavAsMono(file: File): PcmAudio {
        val bytes = file.readBytes()
        if (bytes.size < 44) throw IOException("WAV file too small: ${file.name}")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") throw IOException("Not a valid RIFF/WAVE file: ${file.name}")

        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0
        var pos = 12

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4).coerceAtLeast(0)
            val payloadStart = pos + 8
            if (chunkId == "fmt " && payloadStart + 16 <= bytes.size) {
                channels = bb.getShort(payloadStart + 2).toInt().coerceAtLeast(1)
                sampleRate = bb.getInt(payloadStart + 4).coerceAtLeast(8000)
                bitsPerSample = bb.getShort(payloadStart + 14).toInt()
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataSize = min(chunkSize, bytes.size - payloadStart).coerceAtLeast(0)
                break
            }
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        if (dataOffset < 0 || dataSize <= 0) return PcmAudio(ShortArray(0), sampleRate)
        if (bitsPerSample != 16) throw IOException("Unsupported WAV bit depth: $bitsPerSample")

        val frameSize = channels * 2
        val frames = dataSize / frameSize
        val mono = ShortArray(frames)
        var cursor = dataOffset
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) {
                sum += bb.getShort(cursor).toInt()
                cursor += 2
            }
            mono[i] = (sum / channels).toShort()
        }
        return PcmAudio(mono, sampleRate)
    }

    fun resample(samples: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (samples.isEmpty() || srcRate == dstRate) return samples
        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLen = (samples.size * ratio).roundToInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val inv = 1.0 / ratio
        for (i in 0 until outLen) {
            val srcPos = i * inv
            val idx = srcPos.toInt()
            val frac = srcPos - idx
            val s0 = samples[idx.coerceAtMost(samples.lastIndex)].toDouble()
            val s1 = samples[(idx + 1).coerceAtMost(samples.lastIndex)].toDouble()
            out[i] = (s0 + (s1 - s0) * frac).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    fun trimSilence(samples: ShortArray, sampleRate: Int, threshold: Int = 320, padMs: Int = 35): ShortArray {
        if (samples.isEmpty()) return samples
        val pad = (sampleRate * padMs) / 1000
        var start = 0
        while (start < samples.size && abs(samples[start].toInt()) < threshold) start++
        if (start >= samples.size) return ShortArray(0)
        var end = samples.lastIndex
        while (end > start && abs(samples[end].toInt()) < threshold) end--
        val lo = (start - pad).coerceAtLeast(0)
        val hi = (end + pad + 1).coerceAtMost(samples.size)
        return samples.copyOfRange(lo, hi)
    }

    /**
     * Pitch-preserving SOLA/OLA overlap-add time-scale compression for [speedFactor] in 1.0..1.45.
     */
    fun timeCompress(samples: ShortArray, sampleRate: Int, speedFactor: Double): ShortArray {
        if (speedFactor <= 1.02 || samples.size < sampleRate / 10) return samples
        val factor = speedFactor.coerceIn(1.0, 1.45)
        val winSize = (sampleRate * 0.040).roundToInt().coerceAtLeast(256) // 40ms Hann window
        val synthHop = winSize / 2
        val analHop = (synthHop * factor).roundToInt().coerceAtLeast(synthHop + 1)
        val outLen = (samples.size / factor).roundToInt().coerceAtLeast(winSize)
        val accum = DoubleArray(outLen + winSize)
        val norm = DoubleArray(outLen + winSize)
        val window = DoubleArray(winSize) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / (winSize - 1))) }

        var inPos = 0
        var outPos = 0
        while (inPos + winSize <= samples.size && outPos + winSize < accum.size) {
            for (j in 0 until winSize) {
                val w = window[j]
                accum[outPos + j] += samples[inPos + j] * w
                norm[outPos + j] += w
            }
            inPos += analHop
            outPos += synthHop
        }

        val finalLen = min(outPos + synthHop, outLen).coerceAtLeast(1)
        val out = ShortArray(finalLen)
        for (i in 0 until finalLen) {
            val n = norm[i]
            val v = if (n > 1e-4) accum[i] / n else 0.0
            out[i] = v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Assembles [clips] into a single time-aligned mono 16-bit WAV file at [outputFile].
     */
    fun mixTimeline(
        clips: List<TimedAudioClip>,
        totalDurationMs: Long,
        outputFile: File,
        targetSampleRate: Int = 22_050,
        timeFit: Boolean = true
    ): File {
        val sorted = clips.sortedBy { it.startMs }
        val maxEndHint = sorted.maxOfOrNull { it.startMs + it.maxWindowMs + 1500L } ?: 1000L
        val safeDurMs = maxOf(totalDurationMs, maxEndHint).coerceIn(500L, MAX_DURATION_MS)
        val totalSamples = ((safeDurMs * targetSampleRate) / 1000L).toInt().coerceAtLeast(1)
        val dataBytes = totalSamples * 2

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.setLength(44L + dataBytes.toLong())
            raf.seek(0L)
            raf.write(buildWavHeader(dataBytes, targetSampleRate, 1, 16))

            var cursorSample = 0
            val ioBuf = ByteArray(16 * 1024)

            for ((idx, clip) in sorted.withIndex()) {
                if (!clip.wavFile.exists() || clip.wavFile.length() <= 44L) continue
                val raw = runCatching { readWavAsMono(clip.wavFile) }.getOrNull() ?: continue
                var pcm = resample(raw.samples, raw.sampleRate, targetSampleRate)
                pcm = trimSilence(pcm, targetSampleRate)
                if (pcm.isEmpty()) continue

                val desiredStart = ((clip.startMs * targetSampleRate) / 1000L).toInt().coerceAtLeast(0)
                val nextStart = sorted.getOrNull(idx + 1)?.let {
                    ((it.startMs * targetSampleRate) / 1000L).toInt()
                } ?: totalSamples

                val gapAfterPrev = (targetSampleRate * 0.05).toInt()
                val actualStart = maxOf(desiredStart, if (idx == 0) 0 else cursorSample + gapAfterPrev)
                val availableSamples = (nextStart - actualStart).coerceAtLeast(
                    ((clip.maxWindowMs * targetSampleRate) / 1000L).toInt().coerceAtLeast(targetSampleRate / 2)
                )

                if (timeFit && pcm.size > availableSamples && availableSamples > targetSampleRate / 4) {
                    val neededSpeed = (pcm.size.toDouble() / availableSamples.toDouble()).coerceAtMost(1.38)
                    pcm = timeCompress(pcm, targetSampleRate, neededSpeed)
                }

                // Short 10ms fade-in/out to eliminate clicks
                val fade = min((targetSampleRate * 0.01).toInt(), pcm.size / 4)
                for (f in 0 until fade) {
                    val g = f.toDouble() / fade.coerceAtLeast(1)
                    pcm[f] = (pcm[f] * g).roundToInt().toShort()
                    pcm[pcm.lastIndex - f] = (pcm[pcm.lastIndex - f] * g).roundToInt().toShort()
                }

                val writable = min(pcm.size, (totalSamples - actualStart).coerceAtLeast(0))
                if (writable <= 0) continue

                raf.seek(44L + actualStart.toLong() * 2L)
                var written = 0
                while (written < writable) {
                    val chunkSamples = min(writable - written, ioBuf.size / 2)
                    val bb = ByteBuffer.wrap(ioBuf, 0, chunkSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (k in 0 until chunkSamples) bb.putShort(pcm[written + k])
                    raf.write(ioBuf, 0, chunkSamples * 2)
                    written += chunkSamples
                }
                cursorSample = actualStart + writable
            }
        }
        return outputFile
    }
}
