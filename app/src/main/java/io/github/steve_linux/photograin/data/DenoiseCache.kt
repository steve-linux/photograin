// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import io.github.steve_linux.photograin.model.ModelPack
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The AI noise reduction of whole photos, kept on disk in [DenoiseBlocks] blocks: SCUNet takes
 * minutes for a photo of a few megapixels, so an export computes each block once and the next
 * exports of the same photo read it back. A photo is known by its address, size and the bytes at
 * its start and end, so a file changed in place is worked out again.
 */
object DenoiseCache {
    private const val TAG = "DenoiseCache"
    private const val DIR = "ai-denoise"

    /** Disk space for all the photos together; the photos used least recently go first. */
    private const val BUDGET = 1L shl 30

    /** Bytes read from each end of the file for its key. */
    private const val SAMPLE = 64 * 1024

    /**
     * The folder of the blocks of the photo at [uri], or null when the photo cannot be read to
     * tell it apart. The model's checksum is part of the key, so a new model starts afresh.
     */
    fun folder(context: Context, uri: Uri): File? {
        val key = try {
            key(context, uri)
        } catch (e: IOException) {
            Log.w(TAG, "No cache for $uri", e)
            return null
        } catch (e: SecurityException) {
            Log.w(TAG, "No cache for $uri", e)
            return null
        } ?: return null
        val root = File(context.cacheDir, DIR)
        val folder = File(root, key)
        if (!folder.isDirectory) {
            trim(root, BUDGET)
            if (!folder.mkdirs()) return null
        }
        // Marks the photo as used now, for trim().
        folder.setLastModified(System.currentTimeMillis())
        return folder
    }

    private fun key(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        val size = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        }.getOrNull()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$uri\n$size\n${ModelPack.DENOISE.sha256}\n".toByteArray())
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(SAMPLE)
            val n = readUpTo(input, buffer)
            digest.update(buffer, 0, n)
            // The end of the file, without reading the middle into memory.
            if (size != null && size > 2L * SAMPLE) {
                var skip = size - n - SAMPLE
                while (skip > 0) {
                    val skipped = input.skip(skip)
                    if (skipped <= 0) break
                    skip -= skipped
                }
                digest.update(buffer, 0, readUpTo(input, buffer))
            }
        } ?: return null
        return ModelPack.hex(digest.digest()).take(32)
    }

    /** Reads into [buffer] until it is full or the stream ends; the bytes read. */
    private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
        var n = 0
        while (n < buffer.size) {
            val read = input.read(buffer, n, buffer.size - n)
            if (read < 0) break
            n += read
        }
        return n
    }

    /** Removes the least recently used photos until the rest takes at most [budget] bytes. */
    private fun trim(root: File, budget: Long) {
        val folders = root.listFiles()?.filter { it.isDirectory } ?: return
        var total = folders.sumOf { size(it) }
        for (folder in folders.sortedBy { it.lastModified() }) {
            if (total <= budget) break
            total -= size(folder)
            folder.deleteRecursively()
        }
    }

    private fun size(folder: File): Long = folder.listFiles()?.sumOf { it.length() } ?: 0L

    /** One lock for each block file, so the editor and an export never work out the same block twice. */
    private val locks = HashMap<String, Any>()

    /**
     * Runs [action] while no one else works on the block in [file]: an export that needs a block
     * the editor is working out waits for it and then reads it from disk, instead of running the
     * model on it a second time.
     */
    fun <T> withBlock(file: File, action: () -> T): T {
        val lock = synchronized(locks) { locks.getOrPut(file.path) { Any() } }
        return synchronized(lock) { action() }
    }

    /** The file of the block [bx], [by] of the photo decoded with [sampleSize]. */
    fun blockFile(folder: File, sampleSize: Int, bx: Int, by: Int) = File(folder, "s${sampleSize}_${bx}_$by.px")

    /** The block in [file], or null when there is none or it cannot be read. */
    fun read(file: File, space: ColorSpace): Bitmap? {
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val width = input.readInt()
                val height = input.readInt()
                val config = Bitmap.Config.valueOf(input.readUTF())
                val bytes = ByteArray(input.readInt())
                input.readFully(bytes)
                Bitmap.createBitmap(width, height, config, true, space).apply {
                    copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read $file", e)
            file.delete()
            null
        }
    }

    /** Stores [block] in [file]; a failure only means the block is computed again next time. */
    fun write(file: File, block: Bitmap) {
        val temp = File(file.path + ".tmp")
        try {
            val buffer = ByteBuffer.allocate(block.byteCount)
            block.copyPixelsToBuffer(buffer)
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeInt(block.width)
                out.writeInt(block.height)
                out.writeUTF(block.config!!.name)
                out.writeInt(buffer.capacity())
                out.write(buffer.array())
            }
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Cannot write $file", e)
            temp.delete()
        }
    }
}

/**
 * How the decoded photo is cut into blocks for the AI noise reduction: [SIZE] decoded pixels a
 * side, each worked out with [CONTEXT] pixels of the photo around it so the model sees across
 * its edges. Pure arithmetic, so it can be tested on the JVM.
 */
object DenoiseBlocks {
    /** Decoded pixels a side: as large as the export tiles that ran the model before. */
    const val SIZE = 2048

    /** Decoded pixels of context on each side: as many as the model's tiles overlap. */
    const val CONTEXT = 48

    /** Blocks along a side of [decoded] pixels. */
    fun count(decoded: Int) = (decoded + SIZE - 1) / SIZE

    /** The first and last block (inclusive) that cover decoded pixels [from] until [until]. */
    fun covering(from: Int, until: Int, decoded: Int): IntRange {
        val last = count(decoded) - 1
        val first = (from / SIZE).coerceIn(0, last)
        return first..((until - 1) / SIZE).coerceIn(first, last)
    }

    /** Decoded pixels from and until which block [index] reaches, along a side of [decoded]. */
    fun span(index: Int, decoded: Int): IntRange = index * SIZE until minOf(decoded, (index + 1) * SIZE)

    /** The decoded pixels to give the model for block [index]: its span with its context. */
    fun withContext(index: Int, decoded: Int): IntRange {
        val span = span(index, decoded)
        return maxOf(0, span.first - CONTEXT) until minOf(decoded, span.last + 1 + CONTEXT)
    }

    /** Side of the model's square tile, as in denoiser.h (kTile). */
    const val MODEL_TILE = 256

    /** Pixels neighbouring model tiles share on each side, as in denoiser.h (kOverlap). */
    const val MODEL_OVERLAP = 24

    /** The model's tiles along a side of [n] pixels, as Denoiser::tileOrigins counts them. */
    fun modelTiles(n: Int): Int {
        if (n <= MODEL_TILE) return 1
        val step = MODEL_TILE - 2 * MODEL_OVERLAP
        return (n - MODEL_TILE + step - 1) / step + 1
    }

    /** The model's tiles for a [w] x [h] picture worked out in one go. */
    fun modelTiles(w: Int, h: Int): Int = modelTiles(w) * modelTiles(h)

    /** The model's tiles for block [bx], [by] of a [w] x [h] decoded photo, with its context. */
    fun blockTiles(bx: Int, by: Int, w: Int, h: Int): Int =
        modelTiles(withContext(bx, w).count(), withContext(by, h).count())

    /** The model's tiles for every block of a [w] x [h] decoded photo. */
    fun photoTiles(w: Int, h: Int): Int {
        var total = 0
        for (by in 0 until count(h)) for (bx in 0 until count(w)) total += blockTiles(bx, by, w, h)
        return total
    }

    /**
     * How much longer the editor may take on its preview so that the export finds the work done:
     * the preview is worked out on every pixel of the photo, the same blocks the export uses,
     * when that takes at most this many times the model's tiles of the smaller preview.
     */
    const val SHARED_PREVIEW_FACTOR = 2

    /**
     * Whether the editor works out the preview of a [w] x [h] photo on its full-size blocks,
     * which the export then reads from disk, rather than on a smaller copy that takes
     * [previewTiles] of the model's tiles and that the export cannot use. A 1600 x 1066 photo
     * takes 40 tiles in full against 24 for its copy: 40 in all before the first export is
     * written, instead of 64.
     */
    fun sharePreview(w: Int, h: Int, previewTiles: Int): Boolean =
        photoTiles(w, h) <= SHARED_PREVIEW_FACTOR * previewTiles

    /** Whether every block of a [w] x [h] photo decoded at full size is in [folder]. */
    fun allStored(folder: File, w: Int, h: Int): Boolean {
        for (by in 0 until count(h)) for (bx in 0 until count(w)) {
            if (!DenoiseCache.blockFile(folder, 1, bx, by).isFile) return false
        }
        return true
    }
}
