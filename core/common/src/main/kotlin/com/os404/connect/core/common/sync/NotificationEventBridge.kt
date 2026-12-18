package com.os404.connect.core.common.sync

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed interface AndroidNotificationSignal {
    data class Posted(
        val notificationId: String,
        val systemKey: String,
        val appName: String,
        val packageName: String,
        val title: String,
        val body: String?,
        val postedAtEpochSecs: Long,
        val dismissible: Boolean,
        val isSensitive: Boolean,
        val iconBase64: String?,
        val category: String? = null
    ) : AndroidNotificationSignal

    data class Removed(
        val notificationId: String,
        val systemKey: String,
        val packageName: String
    ) : AndroidNotificationSignal
}

/**
 * In-process bridge decoupling Android's NotificationListenerService (:feature:notifications)
 * from SynchronizationEngine (:service:synchronization).
 */
object NotificationEventBridge {
    private val _signals = MutableSharedFlow<AndroidNotificationSignal>(extraBufferCapacity = 64)
    val signals: SharedFlow<AndroidNotificationSignal> = _signals.asSharedFlow()

    private val _dismissCommands = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val dismissCommands: SharedFlow<String> = _dismissCommands.asSharedFlow()

    fun emitPosted(signal: AndroidNotificationSignal.Posted) {
        _signals.tryEmit(signal)
    }

    fun emitRemoved(signal: AndroidNotificationSignal.Removed) {
        _signals.tryEmit(signal)
    }

    fun requestCancelNotification(notificationId: String) {
        _dismissCommands.tryEmit(notificationId)
    }
}
