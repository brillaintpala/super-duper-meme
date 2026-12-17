package com.voxtunnel.app

import com.voxtunnel.app.extractor.ParsedInput
import com.voxtunnel.app.extractor.YouTubeUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeUrlParserTest {
    @Test
    fun parsesStandardWatchUrl() {
        val res = YouTubeUrlParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        assertTrue(res is ParsedInput.YouTube)
        assertEquals("dQw4w9WgXcQ", (res as ParsedInput.YouTube).videoId)
    }

    @Test
    fun parsesShortAndShortsAndMobileUrls() {
        assertEquals("abcDEF123_-", (YouTubeUrlParser.parse("https://youtu.be/abcDEF123_-?si=xyz") as ParsedInput.YouTube).videoId)
        assertEquals("abcDEF123_-", (YouTubeUrlParser.parse("https://m.youtube.com/shorts/abcDEF123_-") as ParsedInput.YouTube).videoId)
        assertEquals("abcDEF123_-", (YouTubeUrlParser.parse("https://www.youtube.com/embed/abcDEF123_-") as ParsedInput.YouTube).videoId)
        assertEquals("abcDEF123_-", (YouTubeUrlParser.parse("https://www.youtube.com/live/abcDEF123_-") as ParsedInput.YouTube).videoId)
    }

    @Test
    fun parsesBareIdAndSharedText() {
        assertEquals("dQw4w9WgXcQ", (YouTubeUrlParser.parse("dQw4w9WgXcQ") as ParsedInput.YouTube).videoId)
        val shared = YouTubeUrlParser.parse("Check out this video! https://youtu.be/dQw4w9WgXcQ?feature=shared")
        assertEquals("dQw4w9WgXcQ", (shared as ParsedInput.YouTube).videoId)
    }

    @Test
    fun parsesDirectMp4AndRejectsGarbage() {
        val direct = YouTubeUrlParser.parse("https://cdn.example.com/media/sample.mp4?token=1")
        assertTrue(direct is ParsedInput.DirectVideo)
        assertEquals("sample.mp4", (direct as ParsedInput.DirectVideo).suggestedTitle)
        assertEquals(ParsedInput.Invalid, YouTubeUrlParser.parse("not a link"))
        assertEquals(ParsedInput.Invalid, YouTubeUrlParser.parse(""))
    }
}
