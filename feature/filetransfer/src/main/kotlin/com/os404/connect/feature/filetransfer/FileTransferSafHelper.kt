package com.os404.connect.feature.filetransfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts

data class SelectedTransferFile(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long
)

object FileTransferSafHelper {
    fun createDocumentPickerContract(): ActivityResultContracts.OpenDocument =
        ActivityResultContracts.OpenDocument()

    fun createMultipleDocumentsPickerContract(): ActivityResultContracts.OpenMultipleDocuments =
        ActivityResultContracts.OpenMultipleDocuments()

    fun createDirectoryPickerContract(): ActivityResultContracts.OpenDocumentTree =
        ActivityResultContracts.OpenDocumentTree()

    fun inspectSelectedFile(context: Context, uri: Uri): SelectedTransferFile? {
        val cursor = context.contentResolver.query(uri, null, null, null, null) ?: return null
        return cursor.use {
            if (!it.moveToFirst()) return null
            val nameIdx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = it.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIdx >= 0) it.getString(nameIdx) else "file"
            val size = if (sizeIdx >= 0) it.getLong(sizeIdx) else 0L
            SelectedTransferFile(uri, name, size)
        }
    }
}
