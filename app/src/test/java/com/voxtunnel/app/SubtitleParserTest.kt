package com.voxtunnel.app

import com.voxtunnel.app.extractor.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleParserTest {
    @Test
    fun parsesSrtAndRoundTrips() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,500
            Hello <i>world</i> &amp; welcome!

            2
            00:00:04,000 --> 00:00:06,200
            Let&#39;s test offline dubbing.
        """.trimIndent()
        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals("Hello world & welcome!", cues[0].originalText)
        assertEquals("Let's test offline dubbing.", cues[1].originalText)

        val exported = SubtitleParser.toSrt(cues)
        assertTrue(exported.contains("00:00:01,000 --> 00:00:03,500"))
        assertTrue(exported.contains("Hello world & welcome!"))
    }

    @Test
    fun parsesVttAndDedupesRollingLines() {
        val vtt = """
            WEBVTT

            00:00.000 --> 00:01.500
            Hello everyone

            00:01.000 --> 00:02.500
            Hello everyone today we build
        """.trimIndent()
        val cues = SubtitleParser.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals("Hello everyone", cues[0].originalText)
        assertEquals("today we build", cues[1].originalText)
        assertEquals(1000L, cues[0].endMs)
    }

    @Test
    fun parsesYouTubeJson3AndXml() {
        val json3 = """{"events":[{"tStartMs":500,"dDurationMs":1500,"segs":[{"utf8":"Hi "},{"utf8":"there"}]}]}"""
        val jCues = SubtitleParser.parse(json3)
        assertEquals(1, jCues.size)
        assertEquals("Hi there", jCues[0].originalText)
        assertEquals(500L, jCues[0].startMs)

        val xml = """<transcript><text start="1.2" dur="2.0">First &amp;amp; second</text></transcript>"""
        val xCues = SubtitleParser.parse(xml)
        assertEquals(1, xCues.size)
        assertEquals("First & second", xCues[0].originalText)

        val ttml = """
            <?xml version="1.0" encoding="utf-8"?>
            <tt xml:lang="en" xmlns="http://www.w3.org/ns/ttml">
              <body><div>
                <p begin="00:00:01.200" end="00:00:03.500">Hello<br/>world</p>
                <p begin="4.5s" dur="1500ms">Second line</p>
              </div></body>
            </tt>
        """.trimIndent()
        val tCues = SubtitleParser.parse(ttml)
        assertEquals(2, tCues.size)
        assertEquals(1200L, tCues[0].startMs)
        assertEquals(3500L, tCues[0].endMs)
        assertEquals("Hello world", tCues[0].originalText)
        assertEquals(4500L, tCues[1].startMs)
        assertEquals(6000L, tCues[1].endMs)
        assertEquals("Second line", tCues[1].originalText)
    }

    @Test
    fun mergesShortCuesIntoSentences() {
        val srt = """
            1
            00:00:00,000 --> 00:00:01,000
            Welcome to

            2
            00:00:01,100 --> 00:00:02,000
            the channel.

            3
            00:00:02,200 --> 00:00:03,500
            Next topic here!
        """.trimIndent()
        val merged = SubtitleParser.mergeCuesForDubbing(SubtitleParser.parse(srt))
        assertEquals(2, merged.size)
        assertEquals("Welcome to the channel.", merged[0].originalText)
        assertEquals(2000L, merged[0].endMs)
        assertEquals("Next topic here!", merged[1].originalText)
    }
}
