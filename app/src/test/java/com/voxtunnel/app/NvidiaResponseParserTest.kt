package com.voxtunnel.app

import com.voxtunnel.app.ai.NvidiaResponseParser
import com.voxtunnel.app.data.model.CaptionCue
import org.junit.Assert.assertEquals
import org.junit.Test

class NvidiaResponseParserTest {
    @Test
    fun parsesNumberedLinesAndStripsThinking() {
        val batch = listOf(
            CaptionCue(0, 0, 1000, "Hello"),
            CaptionCue(1, 1000, 2000, "Goodbye")
        )
        val raw = """
            <think>
            Translate naturally into Hindi.
            </think>
            ```
            [0] नमस्ते
            [1] अलविदा
            ```
        """.trimIndent()
        val map = NvidiaResponseParser.parseNumberedTranslations(raw, batch)
        assertEquals("नमस्ते", map[0])
        assertEquals("अलविदा", map[1])
    }

    @Test
    fun parsesRivaLineTranslations() {
        val batch = listOf(
            CaptionCue(3, 0, 1000, "One"),
            CaptionCue(4, 1000, 2000, "Two")
        )
        val map = NvidiaResponseParser.parseRivaLineTranslations("Uno\nDos", batch)
        assertEquals("Uno", map[3])
        assertEquals("Dos", map[4])
    }

    @Test
    fun parsesParakeetWordOffsetsIntoCues() {
        val asrJson = """
            {
              "words": [
                {"word": "Hello", "start_time": 0.1, "end_time": 0.4},
                {"word": "world.", "start_time": 0.5, "end_time": 0.9},
                {"word": "How", "start_time": 2.0, "end_time": 2.2},
                {"word": "are", "start_time": 2.3, "end_time": 2.5},
                {"word": "you?", "start_time": 2.6, "end_time": 2.9}
              ]
            }
        """.trimIndent()
        val cues = NvidiaResponseParser.parseAsrResponse(asrJson, 5000L)
        assertEquals(2, cues.size)
        assertEquals("Hello world.", cues[0].originalText)
        assertEquals(100L, cues[0].startMs)
        assertEquals("How are you?", cues[1].originalText)
        assertEquals(2000L, cues[1].startMs)
    }
}
