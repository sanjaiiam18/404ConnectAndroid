package com.os404.connect.service.synchronization

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.os404.connect.core.protocol.DeviceStatusUpdatePayload
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class LocalFileDescriptor(
    val sourceRef: String,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?
)

interface LocalSyncPlatform {
    fun readClipboardText(): Pair<String, Boolean>?
    fun writeClipboardText(text: String)
    fun inspectSource(sourceRef: String): LocalFileDescriptor?
    fun openSourceStream(sourceRef: String): InputStream?
    fun downloadDirectory(): File
    fun availableDownloadBytes(): Long
    fun exportFileToSafTree(treeUriString: String?, sourceFile: File, displayName: String): String? = null
    fun collectDeviceStatus(activePlugins: List<String>, connectionState: String): DeviceStatusUpdatePayload
}

@Singleton
class AndroidSyncPlatform @Inject constructor(
    @ApplicationContext private val context: Context,
    private val statusProvider: AndroidDeviceStatusProvider
) : LocalSyncPlatform {

    override fun readClipboardText(): Pair<String, Boolean>? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        if (!cm.hasPrimaryClip()) return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val sensitiveExtra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        }
        val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
        if (text.isEmpty()) return null
        return text to (sensitiveExtra || isSensitiveText(text))
    }

    override fun writeClipboardText(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("404 Connect", text))
    }

    override fun inspectSource(sourceRef: String): LocalFileDescriptor? {
        if (sourceRef.startsWith("file://") || sourceRef.startsWith("/")) {
            val f = if (sourceRef.startsWith("file://")) File(Uri.parse(sourceRef).path ?: return null) else File(sourceRef)
            if (!f.isFile || !f.canRead()) return null
            return LocalFileDescriptor(sourceRef, f.name, f.length(), null)
        }
        val uri = Uri.parse(sourceRef)
        val cursor = context.contentResolver.query(uri, null, null, null, null) ?: return null
        val mime = context.contentResolver.getType(uri)
        return cursor.use {
            if (!it.moveToFirst()) return null
            val nameIdx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = it.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIdx >= 0) it.getString(nameIdx) else "file"
            val size = if (sizeIdx >= 0) it.getLong(sizeIdx) else 0L
            LocalFileDescriptor(sourceRef, name, size, mime)
        }
    }

    override fun openSourceStream(sourceRef: String): InputStream? {
        if (sourceRef.startsWith("file://") || sourceRef.startsWith("/")) {
            val f = if (sourceRef.startsWith("file://")) File(Uri.parse(sourceRef).path ?: return null) else File(sourceRef)
            return if (f.isFile && f.canRead()) FileInputStream(f) else null
        }
        return context.contentResolver.openInputStream(Uri.parse(sourceRef))
    }

    override fun downloadDirectory(): File {
        val ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(ext ?: File(context.filesDir, "downloads"), "404Connect")
        dir.mkdirs()
        return dir
    }

    override fun availableDownloadBytes(): Long {
        return runCatching {
            val dir = downloadDirectory()
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }

    override fun exportFileToSafTree(treeUriString: String?, sourceFile: File, displayName: String): String? {
        if (treeUriString.isNullOrBlank() || !sourceFile.isFile) return null
        return runCatching {
            val treeUri = Uri.parse(treeUriString)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val ext = displayName.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                mime,
                displayName
            ) ?: return null
            context.contentResolver.openOutputStream(createdUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: return null
            createdUri.toString()
        }.getOrNull()
    }

    override fun collectDeviceStatus(
        activePlugins: List<String>,
        connectionState: String
    ): DeviceStatusUpdatePayload = statusProvider.collect(activePlugins, connectionState)

    companion object {
        fun isSensitiveText(text: String): Boolean {
            val lower = text.trim().lowercase()
            if (lower.isEmpty()) return false
            if (lower.contains("-----begin ") && lower.contains("private key-----")) return true
            val prefixes = listOf("ghp_", "gho_", "ghu_", "glpat-", "xoxb-", "xoxp-", "sk_live_", "akia")
            if (prefixes.any { lower.contains(it) }) return true
            val markers = listOf("password=", "passwd=", "secret=", "api_key=", "bearer ")
            return markers.any { lower.contains(it) }
        }

        fun sha256Hex(bytes: ByteArray): String {
            return MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        }
    }
}
