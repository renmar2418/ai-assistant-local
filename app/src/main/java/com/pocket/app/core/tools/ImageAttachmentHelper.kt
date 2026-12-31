package com.pocket.app.core.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.pocket.app.core.model.MediaAttachment
import com.pocket.app.core.storage.MediaCasStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID

/**
 * Wave 3 Multimodal Vision + Smart Vision Auto-Compress Helper:
 * - Downscales large phone camera/gallery images (default max 1280px longest edge) and compresses to JPEG (quality 82)
 *   so cloud vision calls stay fast, sharp, and token-efficient.
 * - Encodes stored image attachments to base64 / data URLs on demand (never bloating SQLite checkpoints with raw base64!).
 */
object ImageAttachmentHelper {
    const val DEFAULT_MAX_DIMENSION = 1280
    const val DEFAULT_JPEG_QUALITY = 82
    private const val MAX_ENCODED_IMAGE_BYTES = 4 * 1024 * 1024 // 4 MB safety ceiling

    fun compressAndSaveFromUri(
        context: Context,
        uri: Uri,
        attachmentsDir: File,
        maxDimension: Int = DEFAULT_MAX_DIMENSION,
        jpegQuality: Int = DEFAULT_JPEG_QUALITY,
        mediaCasStore: MediaCasStore? = null
    ): Result<MediaAttachment> = runCatching {
        attachmentsDir.mkdirs()
        val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }?.takeIf { it.isNotBlank() } ?: "photo_${System.currentTimeMillis()}.jpg"

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: error("Unable to read image stream")

        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: error("Unsupported or corrupt image format")

        try {
            saveCompressedBitmap(decoded, attachmentsDir, displayName, maxDimension, jpegQuality, mediaCasStore)
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    fun saveCompressedBitmap(
        bitmap: Bitmap,
        attachmentsDir: File,
        displayName: String = "capture_${System.currentTimeMillis()}.jpg",
        maxDimension: Int = DEFAULT_MAX_DIMENSION,
        jpegQuality: Int = DEFAULT_JPEG_QUALITY,
        mediaCasStore: MediaCasStore? = null
    ): MediaAttachment {
        attachmentsDir.mkdirs()
        val scaled = scaleDownIfNeeded(bitmap, maxDimension)
        val id = "img-${UUID.randomUUID().toString().take(8)}"
        val safeBase = displayName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9._-]"), "_").take(32).ifBlank { "image" }
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(40, 95), baos)
        val jpegBytes = baos.toByteArray()
        val casEntry = mediaCasStore?.let { runCatching { it.putBytes(jpegBytes, "jpg") }.getOrNull() }
        val outFile = casEntry?.file ?: File(attachmentsDir, "${safeBase}_$id.jpg").also { it.writeBytes(jpegBytes) }
        val w = scaled.width
        val h = scaled.height
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        return MediaAttachment(
            id = id,
            path = outFile.absolutePath,
            mimeType = "image/jpeg",
            displayName = displayName,
            width = w,
            height = h
        )
    }

    fun compressBitmapToJpegBytes(
        bitmap: Bitmap,
        maxDimension: Int = DEFAULT_MAX_DIMENSION,
        jpegQuality: Int = DEFAULT_JPEG_QUALITY
    ): ByteArray {
        val scaled = scaleDownIfNeeded(bitmap, maxDimension)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(40, 95), baos)
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        return baos.toByteArray()
    }

    fun encodeBase64(path: String): String? {
        val file = File(path)
        if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > MAX_ENCODED_IMAGE_BYTES) {
            return null
        }
        return runCatching {
            Base64.getEncoder().encodeToString(file.readBytes())
        }.getOrNull()
    }

    fun encodeDataUrl(attachment: MediaAttachment): String? {
        if (!attachment.mimeType.startsWith("image/", ignoreCase = true)) return null
        val b64 = encodeBase64(attachment.path) ?: return null
        return "data:${attachment.mimeType};base64,$b64"
    }

    fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        var inSample = 1
        while (width / (inSample * 2) >= maxDim || height / (inSample * 2) >= maxDim) {
            inSample *= 2
        }
        return inSample
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxDim || maxDim <= 0) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val newW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val newH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }
}
