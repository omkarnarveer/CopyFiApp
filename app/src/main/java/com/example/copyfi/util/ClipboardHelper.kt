package com.example.copyfi.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * Encapsulates Android system clipboard interactions without deprecated Compose APIs.
 */
object ClipboardHelper {
    fun copyText(context: Context, text: String, label: String = "CopyFi") {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun readText(context: Context): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount <= 0) return ""
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }
}
