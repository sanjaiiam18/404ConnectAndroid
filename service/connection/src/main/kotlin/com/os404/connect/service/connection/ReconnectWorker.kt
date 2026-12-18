package com.os404.connect.service.connection

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.TrustRepository
import com.os404.connect.core.network.MtlsSessionController
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * Bounded deferred reconnection worker scheduled via WorkManager when Wi-Fi becomes available
 * instead of running an unrestricted permanent background daemon.
 */
@HiltWorker
class ReconnectWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val trustRepository: TrustRepository,
    private val preferencesRepository: AppPreferencesRepository,
    private val sessionController: MtlsSessionController
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = preferencesRepository.preferences.first()
        if (!prefs.autoReconnect) return Result.success()
        if (sessionController.connectionState.value == ConnectionState.CONNECTED) {
            return Result.success()
        }

        val trusted = trustRepository.listTrustedDevices()
            .firstOrNull { it.autoReconnect && !it.revoked && !it.lastIpAddress.isNullOrBlank() }
            ?: return Result.success()

        val ip = trusted.lastIpAddress ?: return Result.success()
        val res = sessionController.connectToTrustedDevice(
            deviceId = trusted.deviceId,
            host = ip,
            port = trusted.lastTcpPort,
            expectedFingerprint = trusted.certFingerprint
        )
        return if (res.isSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "404connect_reconnect_once"

        fun enqueueWhenNetworkReady(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<ReconnectWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, req)
        }
    }
}
