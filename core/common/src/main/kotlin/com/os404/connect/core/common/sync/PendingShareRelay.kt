package com.os404.connect.core.common.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface SharedIntakePayload {
    data class Files(val uris: List<String>) : SharedIntakePayload
    data class TextOrUrl(val text: String, val isUrl: Boolean, val subject: String?) : SharedIntakePayload
}

/**
 * Holds pending content shared into 404 Connect via the Android Sharesheet
 * (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) until the Sync/Browser UI consumes it.
 */
object PendingShareRelay {
    private val _pending = MutableStateFlow<SharedIntakePayload?>(null)
    val pending: StateFlow<SharedIntakePayload?> = _pending.asStateFlow()

    fun publish(payload: SharedIntakePayload) {
        _pending.value = payload
    }

    fun consume(): SharedIntakePayload? {
        val current = _pending.value
        _pending.value = null
        return current
    }
}
