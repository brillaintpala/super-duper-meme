package com.voxtunnel.app.data.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

enum class RequestCategory(val label: String) {
    VIDEO("Video"),
    METADATA("Meta"),
    CAPTIONS("Captions"),
    THUMBNAIL("Thumb"),
    NVIDIA_AI("NVIDIA AI"),
    OTHER("Other")
}

data class RequestLogEntry(
    val id: Int,
    val timestampMs: Long,
    val category: RequestCategory,
    val method: String,
    val hostAndPath: String,
    val statusCode: Int? = null,
    val note: String = ""
)

data class RequestStats(
    val videoCount: Int = 0,
    val metadataCount: Int = 0,
    val captionsCount: Int = 0,
    val thumbnailCount: Int = 0,
    val aiCount: Int = 0,
    val otherCount: Int = 0,
    val logs: List<RequestLogEntry> = emptyList()
) {
    val totalCount: Int
        get() = videoCount + metadataCount + captionsCount + thumbnailCount + aiCount + otherCount
}

/**
 * Tracks every HTTP request made by the app so users can verify strict single-request behavior.
 * Never records API keys, auth headers, or query secrets.
 */
class NetworkRequestTracker {
    private val seq = AtomicInteger(0)
    private val entries = CopyOnWriteArrayList<RequestLogEntry>()
    private val counts = mutableMapOf<RequestCategory, Int>()

    private val _stats = MutableStateFlow(RequestStats())
    val stats: StateFlow<RequestStats> = _stats.asStateFlow()

    @Synchronized
    fun record(
        category: RequestCategory,
        method: String,
        rawUrl: String,
        statusCode: Int? = null,
        note: String = ""
    ): Int {
        val id = seq.incrementAndGet()
        val safeUrl = redactUrl(rawUrl)
        counts[category] = (counts[category] ?: 0) + 1
        entries.add(
            0,
            RequestLogEntry(
                id = id,
                timestampMs = System.currentTimeMillis(),
                category = category,
                method = method.uppercase(),
                hostAndPath = safeUrl,
                statusCode = statusCode,
                note = note
            )
        )
        while (entries.size > MAX_LOGS) {
            entries.removeAt(entries.size - 1)
        }
        publish()
        return id
    }

    @Synchronized
    fun updateStatus(id: Int, statusCode: Int?, note: String = "") {
        val idx = entries.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val old = entries[idx]
            entries[idx] = old.copy(
                statusCode = statusCode,
                note = if (note.isNotBlank()) note else old.note
            )
            publish()
        }
    }

    @Synchronized
    fun resetSession() {
        counts.clear()
        entries.clear()
        publish()
    }

    private fun publish() {
        _stats.value = RequestStats(
            videoCount = counts[RequestCategory.VIDEO] ?: 0,
            metadataCount = counts[RequestCategory.METADATA] ?: 0,
            captionsCount = counts[RequestCategory.CAPTIONS] ?: 0,
            thumbnailCount = counts[RequestCategory.THUMBNAIL] ?: 0,
            aiCount = counts[RequestCategory.NVIDIA_AI] ?: 0,
            otherCount = counts[RequestCategory.OTHER] ?: 0,
            logs = entries.toList()
        )
    }

    companion object {
        private const val MAX_LOGS = 120

        fun redactUrl(raw: String): String {
            return runCatching {
                val u = java.net.URI(raw)
                val host = u.host ?: "unknown"
                val path = (u.path ?: "/").take(64)
                "$host$path"
            }.getOrElse { raw.substringBefore("?").take(80) }
        }
    }
}
