package dev.herdwatch.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Copies [text] to the system clipboard.
 *
 * Terminal output, diagnostics and chat messages frequently contain credentials, tokens, or
 * internal paths. On Android 13+ (API 33), marking the clip with [ClipDescription.EXTRA_IS_SENSITIVE]
 * masks the clipboard preview overlay and keeps the content out of plain clipboard histories.
 */
internal fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean = true,
) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    manager.setPrimaryClip(clip)
}
