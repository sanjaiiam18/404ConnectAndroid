package com.os404.connect.feature.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Documents Android clipboard access rules and provides foreground-compliant
 * clipboard read/write helpers with sensitive-content detection.
 */
object ClipboardAccessPolicy {
    fun requiresForegroundFocus(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun restrictionSummary(): String {
        return if (requiresForegroundFocus()) {
            "Android 10+ restricts background clipboard reads. Clipboard sync activates while 404 Connect is in the foreground or via explicit share/sync actions."
        } else {
            "Clipboard synchronization ready."
        }
    }

    fun isSensitiveText(text: String): Boolean {
        val lower = text.trim().lowercase()
        if (lower.isEmpty()) return false
        if (lower.contains("-----begin ") && lower.contains("private key-----")) return true
        val prefixes = listOf("ghp_", "gho_", "ghu_", "glpat-", "xoxb-", "xoxp-", "sk_live_", "akia")
        if (prefixes.any { lower.contains(it) }) return true
        val markers = listOf("password=", "passwd=", "secret=", "api_key=", "bearer ")
        return markers.any { lower.contains(it) }
    }

    fun isClipMarkedSensitive(description: ClipDescription?): Boolean {
        if (description == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true) {
                return true
            }
        }
        return description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
    }

    fun readCurrentClipboardText(context: Context): Pair<String, Boolean>? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        if (!cm.hasPrimaryClip()) return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val sensitiveFlag = isClipMarkedSensitive(clip.description)
        val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
        if (text.isEmpty()) return null
        return text to (sensitiveFlag || isSensitiveText(text))
    }

    fun writeClipboardText(context: Context, label: String, text: String, markSensitive: Boolean = false) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (markSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
    }
}
