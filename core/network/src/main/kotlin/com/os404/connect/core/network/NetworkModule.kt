package com.os404.connect.core.network

import com.os404.connect.core.database.TrustRepository
import com.os404.connect.core.database.TrustStatus
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.security.DeviceIdentityProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    fun provideSessionTrustDelegate(
        trustRepository: TrustRepository
    ): SessionTrustDelegate {
        return object : SessionTrustDelegate {
            override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus =
                trustRepository.checkTrust(deviceId, certFingerprint)

            override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                trustRepository.recordPaired(
                    deviceId = identity.deviceId,
                    deviceName = identity.deviceName,
                    deviceType = identity.deviceType,
                    certFingerprint = identity.certFingerprint,
                    ipAddress = ipAddress,
                    tcpPort = tcpPort,
                    capabilities = identity.capabilities
                )
            }

            override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) {
                trustRepository.touchLastSeen(deviceId, ipAddress, tcpPort)
            }

            override suspend fun onLastSync(deviceId: String) {
                trustRepository.touchLastSync(deviceId)
            }
        }
    }

    @Provides
    @Singleton
    fun provideMtlsSessionController(
        identityProvider: DeviceIdentityProvider,
        trustDelegate: SessionTrustDelegate
    ): MtlsSessionController {
        return MtlsSessionController(
            identityProvider = identityProvider,
            trustDelegate = trustDelegate
        )
    }
}
