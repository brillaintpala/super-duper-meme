package com.voxtunnel.app

import com.voxtunnel.app.ai.TimedAudioClip
import com.voxtunnel.app.ai.WavAudioMixer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class WavAudioMixerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeToneWav(file: File, sampleRate: Int, channels: Int, durationMs: Int, includeJunk: Boolean = false) {
        val frames = (sampleRate * durationMs) / 1000
        val pcm = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * 440.0 * i / sampleRate) * 12000.0).toInt().toShort()
            repeat(channels) { pcm.putShort(s) }
        }
        val data = pcm.array()
        if (!includeJunk) {
            file.writeBytes(WavAudioMixer.buildWavHeader(data.size, sampleRate, channels, 16) + data)
            return
        }
        val junk = ByteArray(10)
        val out = ByteArrayOutputStream()
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
        hdr.putInt(4 + 24 + 8 + junk.size + 8 + data.size)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.write(hdr.array())
        val fmt = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        fmt.put("fmt ".toByteArray(Charsets.US_ASCII))
        fmt.putInt(16)
        fmt.putShort(1)
        fmt.putShort(channels.toShort())
        fmt.putInt(sampleRate)
        fmt.putInt(sampleRate * channels * 2)
        fmt.putShort((channels * 2).toShort())
        fmt.putShort(16)
        out.write(fmt.array())
        out.write("JUNK".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(junk.size).array())
        out.write(junk)
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
        out.write(data)
        file.writeBytes(out.toByteArray())
    }

    @Test
    fun readsStereoWavWithJunkChunkAndResamples() {
        val f = tmp.newFile("tone.wav")
        writeToneWav(f, sampleRate = 44100, channels = 2, durationMs = 200, includeJunk = true)
        val audio = WavAudioMixer.readWavAsMono(f)
        assertEquals(44100, audio.sampleRate)
        assertEquals(8820, audio.samples.size)

        val resampled = WavAudioMixer.resample(audio.samples, 44100, 22050)
        assertEquals(4410, resampled.size)
    }

    @Test
    fun mixesTimelineAndTimeCompressesLongClip() {
        val c1 = tmp.newFile("c1.wav")
        val c2 = tmp.newFile("c2.wav")
        writeToneWav(c1, 22050, 1, 900) // Longer than 700ms window -> compressed
        writeToneWav(c2, 22050, 1, 300)

        val out = File(tmp.root, "mixed.wav")
        WavAudioMixer.mixTimeline(
            clips = listOf(
                TimedAudioClip(startMs = 200L, maxWindowMs = 700L, wavFile = c1),
                TimedAudioClip(startMs = 1500L, maxWindowMs = 500L, wavFile = c2)
            ),
            totalDurationMs = 2500L,
            outputFile = out,
            targetSampleRate = 22050,
            timeFit = true
        )
        assertTrue(out.exists())
        val mixed = WavAudioMixer.readWavAsMono(out)
        assertEquals(22050, mixed.sampleRate)
        assertTrue(mixed.durationMs >= 2500L)
        // First 100ms must remain silent
        assertTrue(mixed.samples.take(1500).all { it.toInt() == 0 })
    }
}
