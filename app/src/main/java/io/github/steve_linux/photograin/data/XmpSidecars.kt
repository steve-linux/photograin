// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.XmpSidecar
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Reads and writes .xmp sidecars through files the person picks. */
object XmpSidecars {
    /** The type XMP files are registered with; file managers that do not know it still save the file. */
    const val MIME_TYPE = "application/rdf+xml"
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** The sidecar name Lightroom and darktable look for next to [photoName]: the same name with .xmp. */
    fun fileName(photoName: String?): String =
        (photoName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "photo") + ".xmp"

    /** The sidecar at [uri]; throws if it cannot be read or is not XMP. */
    fun read(context: Context, uri: Uri): XmpSidecar {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw IOException("File too large")
            }
            out.toByteArray()
        } ?: throw IOException("Cannot open $uri")
        return XmpSidecar.read(bytes.decodeToString())
    }

    /** Saves the rating, rejection, color label and keywords Photograin keeps for [photo] to the sidecar at [target]. */
    fun write(context: Context, photo: Uri, target: Uri) {
        val prefs = Preferences(context)
        val sidecar = XmpSidecar(
            rating = prefs.rating(photo),
            rejected = prefs.flag(photo) == PhotoLibraryQuery.Flag.REJECT,
            keywords = CatalogStore.get(context).keywords(photo),
            label = prefs.label(photo),
        )
        context.contentResolver.openOutputStream(target, "wt")?.use { it.write(sidecar.write().encodeToByteArray()) }
            ?: throw IOException("Cannot write $target")
    }
}
