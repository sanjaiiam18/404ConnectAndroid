package com.os404.connect.core.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.os404.connect.core.protocol.DeviceType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class LocalDeviceIdentity(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
    val certFingerprint: String
) {
    val certDer: ByteArray
        get() = certificate.encoded

    override fun toString(): String {
        return "LocalDeviceIdentity(deviceId=$deviceId, deviceName=$deviceName, deviceType=$deviceType, fp=${PairingCrypto.formatFingerprintShort(certFingerprint)}, privateKey=<redacted>)"
    }
}

interface DeviceIdentityProvider {
    fun getOrCreateIdentity(preferredDeviceName: String? = null): LocalDeviceIdentity
    fun updateDeviceName(newName: String): LocalDeviceIdentity
}

/**
 * Manages the Android device's persistent ECDSA P-256 identity using `AndroidKeyStore`.
 * Private keys never leave the Keystore hardware/secure enclave boundary.
 */
@Singleton
class AndroidKeyStoreIdentityManager @Inject constructor(
    @ApplicationContext private val context: Context
) : DeviceIdentityProvider {

    private val lock = Any()
    private var cached: LocalDeviceIdentity? = null

    private val identityDir: File
        get() = File(context.filesDir, "404connect").apply { mkdirs() }

    private val deviceIdFile: File
        get() = File(identityDir, "device_id")

    private val deviceNameFile: File
        get() = File(identityDir, "device_name")

    private val certFile: File
        get() = File(identityDir, "device.crt.der")

    override fun getOrCreateIdentity(preferredDeviceName: String?): LocalDeviceIdentity {
        synchronized(lock) {
            cached?.let { existing ->
                val clean = preferredDeviceName?.trim()?.takeIf { it.isNotEmpty() }
                if (clean != null && clean != existing.deviceName) {
                    deviceNameFile.writeText(clean)
                    val updated = existing.copy(deviceName = clean)
                    cached = updated
                    return updated
                }
                return existing
            }

            val deviceId = loadOrCreateDeviceId()
            val deviceName = resolveDeviceName(preferredDeviceName)
            val deviceType = detectDeviceType()

            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existingKey = if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.getKey(KEY_ALIAS, null) as? PrivateKey
            } else {
                null
            }

            val (privateKey, cert) = if (existingKey != null && certFile.exists() && isKeyCompatibleWithTls13(existingKey)) {
                val loadedCert = loadCertFromFile(certFile)
                existingKey to loadedCert
            } else {
                if (keyStore.containsAlias(KEY_ALIAS)) {
                    runCatching { keyStore.deleteEntry(KEY_ALIAS) }
                }
                generateAndPersistKeypair(deviceId)
            }

            val fp = PairingCrypto.sha256Hex(cert.encoded)
            val identity = LocalDeviceIdentity(
                deviceId = deviceId,
                deviceName = deviceName,
                deviceType = deviceType,
                certificate = cert,
                privateKey = privateKey,
                certFingerprint = fp
            )
            cached = identity
            return identity
        }
    }

    override fun updateDeviceName(newName: String): LocalDeviceIdentity {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 128) {
            "Device name must be 1..128 characters"
        }
        return getOrCreateIdentity(trimmed)
    }

    private fun loadOrCreateDeviceId(): String {
        if (deviceIdFile.exists()) {
            val existing = deviceIdFile.readText().trim()
            if (existing.isNotEmpty()) return existing
        }
        val fresh = UUID.randomUUID().toString()
        deviceIdFile.writeText(fresh)
        return fresh
    }

    private fun resolveDeviceName(preferred: String?): String {
        val cleanPref = preferred?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPref != null) {
            deviceNameFile.writeText(cleanPref)
            return cleanPref
        }
        if (deviceNameFile.exists()) {
            val stored = deviceNameFile.readText().trim()
            if (stored.isNotEmpty()) return stored
        }
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android Device" }
        deviceNameFile.writeText(model)
        return model
    }

    private fun detectDeviceType(): DeviceType {
        val swDp = context.resources.configuration.smallestScreenWidthDp
        return if (swDp >= 600) DeviceType.TABLET else DeviceType.PHONE
    }

    private fun generateAndPersistKeypair(deviceId: String): Pair<PrivateKey, X509Certificate> {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // DIGEST_NONE is required by Conscrypt/BoringSSL when signing TLS 1.3 CertificateVerify digests.
            .setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA512
            )
            .build()
        kpg.initialize(spec)
        val kp = kpg.generateKeyPair()
        val cert = X509CertificateGenerator.generateSelfSigned(deviceId, kp.public, kp.private)
        certFile.writeBytes(cert.encoded)
        return kp.private to cert
    }

    private fun isKeyCompatibleWithTls13(privateKey: PrivateKey): Boolean {
        val hasDigestNone = runCatching {
            val factory = KeyFactory.getInstance(privateKey.algorithm, ANDROID_KEYSTORE)
            val info = factory.getKeySpec(privateKey, KeyInfo::class.java)
            info.digests.contains(KeyProperties.DIGEST_NONE)
        }.getOrDefault(false)
        if (!hasDigestNone) return false

        return runCatching {
            val sig = Signature.getInstance("NONEwithECDSA")
            sig.initSign(privateKey)
            sig.update(ByteArray(32))
            sig.sign()
            true
        }.getOrDefault(false)
    }

    private fun loadCertFromFile(file: File): X509Certificate {
        val bytes = file.readBytes()
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "404connect_device_identity_v1"
    }
}

/**
 * Software ECDSA P-256 identity provider for JVM unit tests and headless daemon integration tests.
 */
class SoftwareDeviceIdentityProvider(
    private val deviceId: String = UUID.randomUUID().toString(),
    private var deviceName: String = "Test Android Phone",
    private val deviceType: DeviceType = DeviceType.PHONE
) : DeviceIdentityProvider {
    private val keyPair: KeyPair by lazy {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        kpg.generateKeyPair()
    }
    private val cert: X509Certificate by lazy {
        X509CertificateGenerator.generateSelfSigned(deviceId, keyPair.public, keyPair.private)
    }
    private val fp: String by lazy { PairingCrypto.sha256Hex(cert.encoded) }

    override fun getOrCreateIdentity(preferredDeviceName: String?): LocalDeviceIdentity {
        preferredDeviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { deviceName = it }
        return LocalDeviceIdentity(
            deviceId = deviceId,
            deviceName = deviceName,
            deviceType = deviceType,
            certificate = cert,
            privateKey = keyPair.private,
            certFingerprint = fp
        )
    }

    override fun updateDeviceName(newName: String): LocalDeviceIdentity = getOrCreateIdentity(newName)
}
