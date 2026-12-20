package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

object AttachmentHelper {
    const val MAX_FILE_BYTES = 15L * 1024L * 1024L // 15 MB hard cap for safety
    private const val MAX_IMAGE_DIM = 1440

    private val SUPPORTED_DOCUMENT_MIMES = setOf(
        "application/pdf",
        "text/plain",
        "text/markdown",
        "text/csv",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    )

    suspend fun loadImage(context: Context, uri: Uri): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val meta = queryFileMeta(context, uri)
            val mime = resolver.getType(uri) ?: "image/jpeg"
            if (meta.sizeBytes > MAX_FILE_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("Image exceeds the 15 MB limit."))
            }

            // Decode bounds first for memory safety
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > MAX_IMAGE_DIM || bounds.outHeight / sampleSize > MAX_IMAGE_DIM) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext Result.failure(IllegalStateException("Could not decode image."))

            val scaledBitmap = scaleBitmapIfNeeded(rawBitmap, MAX_IMAGE_DIM)
            Result.success(
                PendingAttachment(
                    name = meta.name.ifBlank { "image.jpg" },
                    mimeType = mime,
                    sizeBytes = meta.sizeBytes,
                    bitmap = scaledBitmap
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadDocument(context: Context, uri: Uri): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val meta = queryFileMeta(context, uri)
            val rawMime = resolver.getType(uri).orEmpty()
            val lowerName = meta.name.lowercase()

            if (rawMime.startsWith("image/")) {
                return@withContext loadImage(context, uri)
            }

            val resolvedMime = when {
                rawMime in SUPPORTED_DOCUMENT_MIMES -> rawMime
                lowerName.endsWith(".pdf") -> "application/pdf"
                lowerName.endsWith(".txt") || lowerName.endsWith(".md") || lowerName.endsWith(".csv") -> "text/plain"
                lowerName.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                else -> return@withContext Result.failure(
                    IllegalArgumentException("Unsupported file type. Choose PDF, TXT, DOCX, or an image.")
                )
            }

            if (meta.sizeBytes > MAX_FILE_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("File exceeds the 15 MB limit.")
                )
            }

            val bytes = resolver.openInputStream(uri)?.use { it.readBytesBounded(MAX_FILE_BYTES.toInt()) }
                ?: return@withContext Result.failure(IllegalStateException("Unable to read the selected file."))

            if (bytes.size.toLong() > MAX_FILE_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("File exceeds the 15 MB limit."))
            }

            val attachment = when (resolvedMime) {
                "text/plain", "text/markdown", "text/csv" -> {
                    PendingAttachment(
                        name = meta.name.ifBlank { "document.txt" },
                        mimeType = resolvedMime,
                        sizeBytes = bytes.size.toLong(),
                        extractedText = bytes.toString(Charsets.UTF_8)
                    )
                }
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                    val extracted = extractDocxText(bytes)
                        .ifBlank { "[Empty or unreadable DOCX file]" }
                    PendingAttachment(
                        name = meta.name.ifBlank { "document.docx" },
                        mimeType = resolvedMime,
                        sizeBytes = bytes.size.toLong(),
                        extractedText = extracted
                    )
                }
                else -> {
                    // PDF sent as inlineData for Gemini multimodal understanding
                    PendingAttachment(
                        name = meta.name.ifBlank { "document.pdf" },
                        mimeType = "application/pdf",
                        sizeBytes = bytes.size.toLong(),
                        inlineBytes = bytes
                    )
                }
            }
            Result.success(attachment)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractDocxText(bytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xmlBytes = zis.readBytes()
                    val factory = XmlPullParserFactory.newInstance()
                    factory.isNamespaceAware = false
                    val parser = factory.newPullParser()
                    parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
                    var eventType = parser.eventType
                    var inText = false
                    while (eventType != XmlPullParser.END_DOCUMENT) {
                        when (eventType) {
                            XmlPullParser.START_TAG -> {
                                val name = parser.name
                                if (name == "w:t" || name == "t") inText = true
                                if (name == "w:br" || name == "br") sb.append('\n')
                            }
                            XmlPullParser.TEXT -> {
                                if (inText) sb.append(parser.text)
                            }
                            XmlPullParser.END_TAG -> {
                                val name = parser.name
                                if (name == "w:t" || name == "t") inText = false
                                if (name == "w:p" || name == "p") sb.append('\n')
                            }
                        }
                        eventType = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }
        return sb.toString().trim()
    }

    private fun java.io.InputStream.readBytesBounded(maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("File exceeds the 15 MB limit.")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDim && h <= maxDim) return bitmap
        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
        return Bitmap.createScaledBitmap(bitmap, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
    }

    private data class FileMeta(val name: String, val sizeBytes: Long)

    private fun queryFileMeta(context: Context, uri: Uri): FileMeta {
        var name = "attachment"
        var size = 0L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx != -1) cursor.getString(nameIdx)?.let { name = it }
                if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        return FileMeta(name, size)
    }
}
