package com.sanchar.meshline.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Stores small, app-private image attachments for offline relay. */
data class StoredAttachment(
    val id: String,
    val mimeType: String,
    val bytes: ByteArray
)

object AttachmentStore {
    const val IMAGE_MIME = "image/jpeg"
    const val MAX_IMAGE_BYTES = 24 * 1024
    private const val MAX_DIMENSION = 900

    fun importImage(context: Context, uri: Uri): StoredAttachment? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0)

        var sample = 1
        while (bounds.outWidth / sample > MAX_DIMENSION * 2 ||
            bounds.outHeight / sample > MAX_DIMENSION * 2
        ) sample *= 2

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val resized = if (decoded.width > MAX_DIMENSION || decoded.height > MAX_DIMENSION) {
            val ratio = minOf(
                MAX_DIMENSION.toFloat() / decoded.width,
                MAX_DIMENSION.toFloat() / decoded.height
            )
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else decoded

        var working = resized
        var encoded = ByteArrayOutputStream()
        var quality = 68
        while (true) {
            encoded = ByteArrayOutputStream()
            working.compress(Bitmap.CompressFormat.JPEG, quality, encoded)
            if (encoded.size() <= MAX_IMAGE_BYTES) break
            if (quality > 40) {
                quality -= 8
                continue
            }
            if (working.width <= 320 && working.height <= 320) break
            val ratio = minOf(0.78f, 320f / working.width, 320f / working.height)
            val smaller = Bitmap.createScaledBitmap(
                working,
                (working.width * ratio).toInt().coerceAtLeast(1),
                (working.height * ratio).toInt().coerceAtLeast(1),
                true
            )
            working.recycle()
            working = smaller
            quality = 58
        }
        working.recycle()
        val bytes = encoded.toByteArray()
        require(bytes.isNotEmpty() && bytes.size <= MAX_IMAGE_BYTES) {
            "This photo is too detailed to send offline. Choose a smaller image."
        }

        val id = UUID.randomUUID().toString()
        check(saveBytes(context, id, IMAGE_MIME, bytes)) { "Could not store the selected image." }
        StoredAttachment(id, IMAGE_MIME, bytes)
    }.getOrNull()

    fun saveBytes(context: Context, attachmentId: String, mimeType: String, bytes: ByteArray): Boolean {
        if (!isValidId(attachmentId) || mimeType != IMAGE_MIME ||
            bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES
        ) return false
        return runCatching {
            val directory = attachmentDirectory(context)
            if (!directory.exists()) directory.mkdirs()
            val target = File(directory, "$attachmentId.jpg")
            val temporary = File(directory, "$attachmentId.tmp")
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(target)) {
                temporary.copyTo(target, overwrite = true)
                temporary.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun read(context: Context, attachmentId: String): ByteArray? = runCatching {
        if (!isValidId(attachmentId)) return null
        val file = File(attachmentDirectory(context), "$attachmentId.jpg")
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES.toLong()) return null
        file.readBytes()
    }.getOrNull()

    fun decodeBitmap(context: Context, attachmentId: String): Bitmap? = runCatching {
        if (!isValidId(attachmentId)) return null
        val file = File(attachmentDirectory(context), "$attachmentId.jpg")
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES.toLong()) return null
        BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull()

    private fun attachmentDirectory(context: Context) =
        File(context.applicationContext.filesDir, "mesh_attachments")

    private fun isValidId(value: String): Boolean =
        value.matches(Regex("^[a-fA-F0-9-]{36}$"))
}
