package com.sanchar.meshline.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Stores compressed, app-private images for offline peer-to-peer relay. */
data class StoredAttachment(
    val id: String,
    val mimeType: String,
    val bytes: ByteArray
)

object AttachmentStore {
    const val IMAGE_MIME = "image/jpeg"

    // Nearby Connections supports byte payloads up to 1,047,552 bytes. Keep images
    // comfortably below that limit so the metadata envelope also fits in one payload.
    const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
    private const val MAX_DIMENSION = 1280
    private const val MIN_DIMENSION = 320

    fun importImage(context: Context, uri: Uri): StoredAttachment? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "The selected image could not be read." }

        var sample = 1
        while (bounds.outWidth / sample > MAX_DIMENSION * 2 ||
            bounds.outHeight / sample > MAX_DIMENSION * 2
        ) {
            sample *= 2
        }

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var working = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        try {
            if (working.width > MAX_DIMENSION || working.height > MAX_DIMENSION) {
                val scale = minOf(
                    MAX_DIMENSION.toFloat() / working.width,
                    MAX_DIMENSION.toFloat() / working.height
                )
                val scaled = Bitmap.createScaledBitmap(
                    working,
                    (working.width * scale).toInt().coerceAtLeast(1),
                    (working.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled !== working) working.recycle()
                working = scaled
            }

            var finalBytes: ByteArray? = null
            var quality = 82
            while (finalBytes == null) {
                val output = ByteArrayOutputStream()
                val compressed = working.compress(Bitmap.CompressFormat.JPEG, quality, output)
                require(compressed) { "The image could not be compressed." }
                val candidate = output.toByteArray()
                if (candidate.isNotEmpty() && candidate.size <= MAX_IMAGE_BYTES) {
                    finalBytes = candidate
                    break
                }

                if (quality > 50) {
                    quality = (quality - 8).coerceAtLeast(50)
                    continue
                }

                val longestSide = maxOf(working.width, working.height)
                if (longestSide <= MIN_DIMENSION) {
                    throw IllegalArgumentException("This image is too large to send offline. Choose another image.")
                }

                val targetLongestSide = maxOf(MIN_DIMENSION, (longestSide * 0.82f).toInt())
                val scale = targetLongestSide.toFloat() / longestSide
                val smaller = Bitmap.createScaledBitmap(
                    working,
                    (working.width * scale).toInt().coerceAtLeast(1),
                    (working.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (smaller !== working) working.recycle()
                working = smaller
                quality = 68
            }

            val id = UUID.randomUUID().toString()
            val bytes = finalBytes ?: return null
            check(saveBytes(context, id, IMAGE_MIME, bytes)) { "Could not store the selected image." }
            StoredAttachment(id, IMAGE_MIME, bytes)
        } finally {
            if (!working.isRecycled) working.recycle()
        }
    }.getOrNull()

    fun saveBytes(context: Context, attachmentId: String, mimeType: String, bytes: ByteArray): Boolean {
        if (!isValidId(attachmentId) || mimeType != IMAGE_MIME ||
            bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES
        ) return false
        return runCatching {
            val directory = attachmentDirectory(context)
            if (!directory.exists() && !directory.mkdirs()) return false
            val target = File(directory, "$attachmentId.jpg")
            val temporary = File(directory, "$attachmentId.tmp")
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(target)) {
                temporary.copyTo(target, overwrite = true)
                temporary.delete()
            }
            target.isFile && target.length() == bytes.size.toLong()
        }.getOrDefault(false)
    }

    fun read(context: Context, attachmentId: String): ByteArray? = runCatching {
        if (!isValidId(attachmentId)) return null
        val file = File(attachmentDirectory(context), "$attachmentId.jpg")
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES.toLong()) return null
        file.readBytes()
    }.getOrNull()

    fun exists(context: Context, attachmentId: String): Boolean {
        if (!isValidId(attachmentId)) return false
        val file = File(attachmentDirectory(context), "$attachmentId.jpg")
        return file.isFile && file.length() in 1..MAX_IMAGE_BYTES.toLong()
    }

    /** Returns the app-private image file for Nearby's native FILE payload transport. */
    fun fileForSending(context: Context, attachmentId: String): File? {
        if (!exists(context, attachmentId)) return null
        return File(attachmentDirectory(context), "$attachmentId.jpg")
    }

    fun decodeBitmap(context: Context, attachmentId: String): Bitmap? = runCatching {
        val file = fileForSending(context, attachmentId) ?: return null
        BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull()

    private fun attachmentDirectory(context: Context) =
        File(context.applicationContext.filesDir, "mesh_attachments")

    private fun isValidId(value: String): Boolean =
        value.matches(Regex("^[a-fA-F0-9-]{36}$"))
}
