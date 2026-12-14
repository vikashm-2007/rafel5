package com.example.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

sealed class ClipboardReadResult {
    data class Success(val text: String) : ClipboardReadResult()
    data object Empty : ClipboardReadResult()
    data class Restricted(val reason: String) : ClipboardReadResult()
}

/**
 * Clipboard reader & writer honoring Android 10+ foreground focus rules.
 */
object ClipboardHelper {

    fun readClipboard(context: Context): ClipboardReadResult {
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return ClipboardReadResult.Restricted("Clipboard service unavailable.")

            if (!clipboard.hasPrimaryClip()) {
                return ClipboardReadResult.Empty
            }

            val clip = clipboard.primaryClip
                ?: return ClipboardReadResult.Restricted(
                    "Android blocks background clipboard reads. Please open Rafel app to read clipboard."
                )

            if (clip.itemCount == 0) {
                return ClipboardReadResult.Empty
            }

            val text = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (text.isBlank()) {
                ClipboardReadResult.Empty
            } else {
                ClipboardReadResult.Success(text)
            }
        } catch (se: SecurityException) {
            ClipboardReadResult.Restricted(
                "Clipboard access denied from background. Bring Rafel to foreground and try again."
            )
        } catch (e: Exception) {
            ClipboardReadResult.Restricted("Could not read clipboard: ${e.message}")
        }
    }

    fun writeClipboard(context: Context, text: String, label: String = "Rafel"): String {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return "Nothing to copy: clipboard text is empty."
        }
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return "Clipboard service unavailable."
            clipboard.setPrimaryClip(ClipData.newPlainText(label, clean))
            "Copied to clipboard: \"${clean.take(120)}${if (clean.length > 120) "..." else ""}\""
        } catch (e: Exception) {
            "Failed to copy to clipboard: ${e.message}"
        }
    }
}
