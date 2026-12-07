package com.splitbox.installer.core

import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed interface InstallEvent {
    val sessionId: Int

    data class PendingUserAction(
        override val sessionId: Int,
        val confirmIntent: Intent
    ) : InstallEvent

    data class Success(
        override val sessionId: Int,
        val packageName: String?
    ) : InstallEvent

    data class Failure(
        override val sessionId: Int,
        val status: Int,
        val statusMessage: String?
    ) : InstallEvent
}

object InstallSessionBus {
    private val _events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<InstallEvent> = _events.asSharedFlow()

    fun emit(event: InstallEvent) {
        _events.tryEmit(event)
    }
}
