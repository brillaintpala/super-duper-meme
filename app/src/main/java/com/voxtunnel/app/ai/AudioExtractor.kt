package com.voxtunnel.app.ai

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Decodes the audio track of a local/downloaded video (MP4/MKV/WebM) into a compact
 * 16 kHz, 16-bit mono PCM WAV file using native Android MediaExtractor + MediaCodec
 * (no FFmpeg binary required), ready for NVIDIA Parakeet ASR.
 */
object AudioExtractor {
    private const val TARGET_RATE = 16_000
    private const val MAX_OUTPUT_BYTES = 22 * 1024 * 1024 // ~11.5 minutes of 16kHz mono PCM16

    suspend fun extractToMono16kWav(
        context: Context,
        sourceUri: Uri,
        outputWav: File,
        onProgress: (Float) -> Unit = {}
    ): Long = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, sourceUri, null)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IOException("No audio track found in video.")
            }

            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            outputWav.parentFile?.mkdirs()
            if (outputWav.exists()) outputWav.delete()

            var srcRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44_100
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 1

            var pcmBytesWritten = 0
            var sawInputEos = false
            var sawOutputEos = false
            val info = MediaCodec.BufferInfo()
            var resamplePhase = 0.0

            FileOutputStream(outputWav).use { fos ->
                // Placeholder 44-byte WAV header
                fos.write(ByteArray(44))

                while (!sawOutputEos && isActive && pcmBytesWritten < MAX_OUTPUT_BYTES) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val chunk = ByteArray(info.size)
                                outBuf.get(chunk)
                                val (resampled, nextPhase) = downmixAndResample(chunk, srcChannels, srcRate, TARGET_RATE, resamplePhase)
                                resamplePhase = nextPhase
                                val allowed = minOf(resampled.size, MAX_OUTPUT_BYTES - pcmBytesWritten)
                                if (allowed > 0) {
                                    fos.write(resampled, 0, allowed)
                                    pcmBytesWritten += allowed
                                }
                            }
                            if (durationUs > 0L && info.presentationTimeUs > 0L) {
                                onProgress((info.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                    }
                }
            }

            if (pcmBytesWritten == 0) {
                outputWav.delete()
                throw IOException("Decoded 0 bytes of audio from video.")
            }

            RandomAccessFile(outputWav, "rw").use { raf ->
                raf.seek(0)
                raf.write(WavAudioMixer.buildWavHeader(pcmBytesWritten, TARGET_RATE, 1, 16))
            }
            val durationMs = (pcmBytesWritten / 2L) * 1000L / TARGET_RATE
            durationMs
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun downmixAndResample(
        pcm16: ByteArray,
        channels: Int,
        srcRate: Int,
        dstRate: Int,
        startPhase: Double
    ): Pair<ByteArray, Double> {
        val ch = channels.coerceAtLeast(1)
        val frameCount = pcm16.size / (2 * ch)
        if (frameCount <= 0) return ByteArray(0) to startPhase

        val bb = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN)
        val mono = ShortArray(frameCount)
        for (i in 0 until frameCount) {
            var sum = 0
            for (c in 0 until ch) sum += bb.short.toInt()
            mono[i] = (sum / ch).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        val step = srcRate.toDouble() / dstRate.toDouble()
        var phase = startPhase
        val outList = ShortArray(((frameCount / step) + 4).toInt().coerceAtLeast(1))
        var outCount = 0
        while (phase < frameCount - 1) {
            val idx = phase.toInt()
            val frac = phase - idx
            val sample = mono[idx] * (1.0 - frac) + mono[idx + 1] * frac
            if (outCount < outList.size) {
                outList[outCount++] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            phase += step
        }
        val nextPhase = (phase - frameCount).coerceAtLeast(0.0)
        val outBytes = ByteArray(outCount * 2)
        val outBb = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outCount) outBb.putShort(outList[i])
        return outBytes to nextPhase
    }
}
