package com.enve.engine.sessionhistory

import kotlinx.coroutines.flow.StateFlow

enum class SessionHistoryKind {
    SEEK,
    SKIP,
    PAUSE,
    SERVER_SESSION,
}

data class SessionHistoryEntry(
    val id: String,
    val bookKey: String,
    val kind: SessionHistoryKind,
    val positionMs: Long,
    val recordedAtMs: Long,
    val sessionStartMs: Long? = null,
    val device: String? = null,
)

enum class ServerHistoryStatus {
    UNAVAILABLE,
    LOADING,
    LOADED,
    OFFLINE,
}

data class SessionHistory(
    val bookKey: String? = null,
    val entries: List<SessionHistoryEntry> = emptyList(),
    val server: ServerHistoryStatus = ServerHistoryStatus.UNAVAILABLE,
)

interface SessionHistoryFacade {
    val history: StateFlow<SessionHistory>
    fun refreshServerSessions()
    fun jumpTo(entry: SessionHistoryEntry): Boolean
}
