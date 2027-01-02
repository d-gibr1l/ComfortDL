/*
 * Ported from Photon Gallery (https://github.com/Bn5prS/Photon_Gallery), GPL-3.0, like Comfort.
 * Adapted for Comfort: package, imports and the pieces Photon's app provides that Comfort doesn't
 * (see the notes where they were changed).
 */
package com.comfort.app.ui.viewer

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import com.comfort.app.R

object ShareUtils {

    fun resolveMimeType(context: Context, uri: Uri): String {
        return context.contentResolver.getType(uri) ?: run {
            val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
            if (!extension.isNullOrEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
            } else null
        } ?: "image/*"
    }

    private fun getSharedMimeType(context: Context, uris: List<Uri>): String {
        if (uris.isEmpty()) return "image/*"
        val types = uris.map { resolveMimeType(context, it) }
        val allImages = types.all { it.startsWith("image/") }
        val allVideos = types.all { it.startsWith("video/") }

        return when {
            types.size == 1 -> types.first()
            allImages -> if (types.distinct().size == 1) types.first() else "image/*"
            allVideos -> if (types.distinct().size == 1) types.first() else "video/*"
            else -> "*/*"
        }
    }

    fun shareMedia(
        context: Context,
        uris: List<Uri>,
    ) {
        val urisToShare = uris.filterNotNull()
        if (urisToShare.isEmpty()) return

        val mimeType = getSharedMimeType(context, urisToShare)

        val intent = if (urisToShare.size == 1) {
            val singleUri = urisToShare.first()
            val singleMime = resolveMimeType(context, singleUri)
            Intent(Intent.ACTION_SEND).apply {
                type = singleMime
                putExtra(Intent.EXTRA_STREAM, singleUri)
                clipData = ClipData.newUri(context.contentResolver, context.getString(R.string.media), singleUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(urisToShare))
                val firstUri = urisToShare.first()
                val clip = ClipData.newRawUri(context.getString(R.string.shared_media), firstUri)
                for (i in 1 until urisToShare.size) {
                    clip.addItem(ClipData.Item(urisToShare[i]))
                }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        val chooser = Intent.createChooser(intent, context.getString(R.string.share_via)).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(chooser) }.onFailure {
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.no_app_available_to_open_this),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }
}
