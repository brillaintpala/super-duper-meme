package com.voxtunnel.app.extractor

import com.voxtunnel.app.data.model.CaptionCue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

object SubtitleParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val TIMESTAMP_REGEX = Regex(
        """(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})"""
    )
    private val XML_TEXT_REGEX = Regex(
        """<text\b[^>]*start="([^"]+)"(?:[^>]*dur="([^"]+)")?[^>]*>(.*?)</text>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val XML_P_REGEX = Regex(
        """<p\b[^>]*\bt="(\d+)"(?:[^>]*\bd="(\d+)")?[^>]*>(.*?)</p>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val TTML_P_REGEX = Regex(
        """<p\b[^>]*\bbegin="([^"]+)"(?:[^>]*\bend="([^"]+)")?(?:[^>]*\bdur="([^"]+)")?[^>]*>(.*?)</p>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val CLOCK_TIME_REGEX = Regex("""^(\d{1,2}:)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?$""")
    private val BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("<[^>]+>")
    private val NUMERIC_ENTITY_DEC = Regex("&#(\\d+);")
    private val NUMERIC_ENTITY_HEX = Regex("&#x([0-9a-fA-F]+);")

    fun parse(raw: String): List<CaptionCue> {
        val content = raw.removePrefix("\uFEFF").trim()
        if (content.isEmpty()) return emptyList()

        val parsed = when {
            content.startsWith("{") -> parseJson3(content)
            content.startsWith("<") && (content.contains("<text") || content.contains("<p ") || content.contains("<timedtext") || content.contains("<transcript") || content.contains("<tt")) ->
                parseXml(content)
            else -> parseSrtOrVtt(content)
        }
        return normalizeAndDedupe(parsed)
    }

    private fun parseJson3(content: String): List<CaptionCue> {
        val root = runCatching { json.parseToJsonElement(content).jsonObject }.getOrNull() ?: return emptyList()
        val events = (root["events"] as? JsonArray) ?: return emptyList()
        val out = mutableListOf<CaptionCue>()
        for (el in events) {
            val obj = el as? JsonObject ?: continue
            val start = obj["tStartMs"]?.jsonPrimitive?.longOrNull ?: continue
            val dur = obj["dDurationMs"]?.jsonPrimitive?.longOrNull ?: 2500L
            val segs = (obj["segs"] as? JsonArray) ?: continue
            val text = buildString {
                for (seg in segs) {
                    val utf8 = (seg as? JsonObject)?.get("utf8")?.jsonPrimitive?.contentOrNull ?: continue
                    append(utf8)
                }
            }
            val cleaned = cleanText(text)
            if (cleaned.isNotEmpty()) {
                out.add(CaptionCue(out.size, start, start + dur.coerceAtLeast(300L), cleaned))
            }
        }
        return out
    }

    private fun parseXml(content: String): List<CaptionCue> {
        val out = mutableListOf<CaptionCue>()
        val pMatches = XML_P_REGEX.findAll(content).toList()
        if (pMatches.isNotEmpty()) {
            for (m in pMatches) {
                val start = m.groupValues[1].toLongOrNull() ?: continue
                val dur = m.groupValues[2].toLongOrNull() ?: 2500L
                val text = cleanText(m.groupValues[3])
                if (text.isNotEmpty()) {
                    out.add(CaptionCue(out.size, start, start + dur.coerceAtLeast(300L), text))
                }
            }
            return out
        }
        val ttmlMatches = TTML_P_REGEX.findAll(content).toList()
        if (ttmlMatches.isNotEmpty()) {
            for (m in ttmlMatches) {
                val start = parseTtmlTime(m.groupValues[1]) ?: continue
                val end = m.groupValues[2].takeIf { it.isNotBlank() }?.let(::parseTtmlTime)
                    ?: m.groupValues[3].takeIf { it.isNotBlank() }?.let(::parseTtmlTime)?.let { start + it }
                    ?: (start + 2500L)
                val text = cleanText(m.groupValues[4])
                if (text.isNotEmpty()) {
                    out.add(CaptionCue(out.size, start, maxOf(end, start + 300L), text))
                }
            }
            return out
        }
        for (m in XML_TEXT_REGEX.findAll(content)) {
            val startSec = m.groupValues[1].toDoubleOrNull() ?: continue
            val durSec = m.groupValues[2].toDoubleOrNull() ?: 2.5
            val start = (startSec * 1000.0).toLong()
            val end = start + (durSec * 1000.0).toLong().coerceAtLeast(300L)
            val text = cleanText(m.groupValues[3])
            if (text.isNotEmpty()) {
                out.add(CaptionCue(out.size, start, end, text))
            }
        }
        return out
    }

    private fun parseSrtOrVtt(content: String): List<CaptionCue> {
        val lines = content.replace("\r\n", "\n").replace("\r", "\n").lines()
        val out = mutableListOf<CaptionCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = TIMESTAMP_REGEX.find(line)
            if (match != null) {
                val start = toMs(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
                val end = toMs(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    textLines.add(lines[i].trim())
                    i++
                }
                val text = cleanText(textLines.joinToString(" "))
                if (text.isNotEmpty() && end > start) {
                    out.add(CaptionCue(out.size, start, end, text))
                }
            } else {
                i++
            }
        }
        return out
    }

    private fun parseTtmlTime(raw: String): Long? {
        val s = raw.trim().lowercase()
        if (s.isEmpty()) return null
        if (s.endsWith("ms")) return s.removeSuffix("ms").toDoubleOrNull()?.toLong()
        if (s.endsWith("s")) return s.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        val m = CLOCK_TIME_REGEX.matchEntire(s) ?: return null
        return toMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4].ifEmpty { "0" })
    }

    private fun toMs(hPart: String, mPart: String, sPart: String, msPart: String): Long {
        val h = hPart.removeSuffix(":").toLongOrNull() ?: 0L
        val m = mPart.toLongOrNull() ?: 0L
        val s = sPart.toLongOrNull() ?: 0L
        val ms = msPart.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return h * 3_600_000L + m * 60_000L + s * 1_000L + ms
    }

    private fun cleanText(raw: String): String {
        val decodedTwice = decodeEntities(decodeEntities(raw))
        val withBreaks = BR_REGEX.replace(decodedTwice, " ")
        return TAG_REGEX.replace(withBreaks, "")
            .replace("\n", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun decodeEntities(input: String): String {
        var s = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
        s = NUMERIC_ENTITY_DEC.replace(s) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        s = NUMERIC_ENTITY_HEX.replace(s) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        return s
    }

    private fun normalizeAndDedupe(cues: List<CaptionCue>): List<CaptionCue> {
        if (cues.isEmpty()) return emptyList()
        val sorted = cues.sortedWith(compareBy<CaptionCue> { it.startMs }.thenBy { it.endMs })
        val out = mutableListOf<CaptionCue>()
        for (cue in sorted) {
            if (cue.originalText.isBlank()) continue
            val prev = out.lastOrNull()
            if (prev != null) {
                // Skip exact rolling duplicates emitted by YouTube auto-VTT
                if (prev.originalText.equals(cue.originalText, ignoreCase = true) && cue.startMs <= prev.endMs + 250L) {
                    continue
                }
                // Strip duplicated prefix when YouTube auto-captions repeat the previous line
                val adjustedText = if (cue.startMs <= prev.endMs + 200L &&
                    cue.originalText.startsWith(prev.originalText + " ")
                ) {
                    cue.originalText.removePrefix(prev.originalText).trim()
                } else {
                    cue.originalText
                }
                if (adjustedText.isBlank()) continue
                // Avoid wildly overlapping end times from auto-captions
                if (prev.endMs > cue.startMs + 80L && cue.startMs > prev.startMs) {
                    out[out.lastIndex] = prev.copy(endMs = cue.startMs)
                }
                out.add(cue.copy(index = out.size, originalText = adjustedText, endMs = maxOf(cue.endMs, cue.startMs + 350L)))
            } else {
                out.add(cue.copy(index = 0, endMs = maxOf(cue.endMs, cue.startMs + 350L)))
            }
        }
        return out
    }

    /**
     * Merges choppy YouTube auto-caption fragments into smooth natural sentences so
     * translation and voice dubbing sound natural and require far fewer TTS calls.
     */
    fun mergeCuesForDubbing(
        cues: List<CaptionCue>,
        maxChars: Int = 210,
        maxDurationMs: Long = 14_000L,
        maxGapMs: Long = 750L
    ): List<CaptionCue> {
        if (cues.size <= 1) return cues.mapIndexed { i, c -> c.copy(index = i) }
        val result = mutableListOf<CaptionCue>()
        var current = cues.first().copy(index = 0)

        for (i in 1 until cues.size) {
            val next = cues[i]
            val gap = next.startMs - current.endMs
            val combinedLen = current.originalText.length + 1 + next.originalText.length
            val combinedDur = next.endMs - current.startMs
            val endsSentence = current.originalText.trimEnd().lastOrNull() in setOf('.', '?', '!', '।', '。', '؟')

            if (!endsSentence && gap <= maxGapMs && combinedLen <= maxChars && combinedDur <= maxDurationMs) {
                val mergedTr = if (current.translatedText != null && next.translatedText != null) {
                    "${current.translatedText} ${next.translatedText}".trim()
                } else null
                current = current.copy(
                    endMs = maxOf(current.endMs, next.endMs),
                    originalText = "${current.originalText} ${next.originalText}".trim(),
                    translatedText = mergedTr
                )
            } else {
                result.add(current.copy(index = result.size))
                current = next.copy(index = result.size)
            }
        }
        result.add(current.copy(index = result.size))
        return result
    }

    fun toSrt(cues: List<CaptionCue>, preferTranslated: Boolean = true): String = buildString {
        cues.forEachIndexed { i, cue ->
            val text = if (preferTranslated) cue.spokenText() else cue.originalText
            append(i + 1).append('\n')
            append(formatSrtTime(cue.startMs)).append(" --> ").append(formatSrtTime(cue.endMs)).append('\n')
            append(text).append("\n\n")
        }
    }

    fun toVtt(cues: List<CaptionCue>, preferTranslated: Boolean = true): String = buildString {
        append("WEBVTT\n\n")
        cues.forEach { cue ->
            val text = if (preferTranslated) cue.spokenText() else cue.originalText
            append(formatSrtTime(cue.startMs).replace(',', '.'))
                .append(" --> ")
                .append(formatSrtTime(cue.endMs).replace(',', '.'))
                .append('\n')
            append(text).append("\n\n")
        }
    }

    private fun formatSrtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val h = clamped / 3_600_000L
        val m = (clamped % 3_600_000L) / 60_000L
        val s = (clamped % 60_000L) / 1_000L
        val rem = clamped % 1_000L
        return String.format("%02d:%02d:%02d,%03d", h, m, s, rem)
    }
}
