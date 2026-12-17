package com.voxtunnel.app.extractor

import java.net.URI

sealed class ParsedInput {
    data class YouTube(val videoId: String, val canonicalUrl: String) : ParsedInput()
    data class DirectVideo(val id: String, val url: String, val suggestedTitle: String) : ParsedInput()
    data object Invalid : ParsedInput()
}

object YouTubeUrlParser {
    private val ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_EXTRACT_REGEX = Regex("""https?://\S+""")
    private val YT_ID_PATTERNS = listOf(
        Regex("""(?:youtube\.com/watch\?(?:[^&\s]*&)*v=)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:youtu\.be/)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:youtube\.com/shorts/)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:youtube\.com/embed/)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:youtube\.com/live/)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:youtube-nocookie\.com/embed/)([A-Za-z0-9_-]{11})"""),
        Regex("""(?:[?&]v=)([A-Za-z0-9_-]{11})""")
    )

    fun parse(rawInput: String): ParsedInput {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ParsedInput.Invalid

        // Bare 11-char YouTube video ID
        if (ID_REGEX.matches(trimmed)) {
            return ParsedInput.YouTube(trimmed, "https://www.youtube.com/watch?v=$trimmed")
        }

        // Extract first URL if shared from YouTube with title text around it
        val candidateUrl = URL_EXTRACT_REGEX.find(trimmed)?.value?.trimEnd('.', ',', ')', ']') ?: trimmed

        for (pattern in YT_ID_PATTERNS) {
            val match = pattern.find(candidateUrl)
            if (match != null) {
                val id = match.groupValues[1]
                return ParsedInput.YouTube(id, "https://www.youtube.com/watch?v=$id")
            }
        }

        // Direct HTTP(S) media URL (e.g. .mp4, .webm, .mkv, or custom tunnel relay link)
        if (candidateUrl.startsWith("http://", true) || candidateUrl.startsWith("https://", true)) {
            val uri = runCatching { URI(candidateUrl) }.getOrNull()
            val path = uri?.path.orEmpty()
            val lower = path.lowercase()
            if (lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mkv") ||
                lower.endsWith(".mov") || lower.endsWith(".m4v") || lower.endsWith(".3gp") ||
                candidateUrl.contains("videoplayback", ignoreCase = true) ||
                candidateUrl.contains("latest_version", ignoreCase = true)
            ) {
                val name = path.substringAfterLast('/').substringBefore('?')
                    .ifBlank { "Direct Video" }
                val id = "url_" + Integer.toHexString(candidateUrl.hashCode())
                return ParsedInput.DirectVideo(id, candidateUrl, name)
            }
        }

        return ParsedInput.Invalid
    }
}
