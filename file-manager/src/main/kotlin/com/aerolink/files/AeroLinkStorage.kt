package com.aerolink.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.aerolink.protocol.AirDropConstants
import com.aerolink.protocol.SafeFileName
import java.io.InputStream

data class StoredFileResult(
    val displayName: String,
    val contentUri: Uri,
    val bytesWritten: Long,
    val relativePath: String,
)

/**
 * Persists received AirDrop files safely into `Downloads/AeroLink` using Android's
 * scoped MediaStore API (`IS_PENDING` atomic publish on API 29+).
 * Never executes received files and enforces storage/size budgets.
 */
class AeroLinkStorage(
    private val context: Context,
    private val subFolder: String = "AeroLink",
) {
    val relativePath: String
        get() = "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/"

    val displayLocation: String
        get() = "Downloads/$subFolder"

    fun availableStorageBytes(): Long = runCatching {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val stat = StatFs(dir.absolutePath)
        stat.availableBytes
    }.getOrDefault(0L)

    /**
     * Computes maximum allowed bytes for a single upload transfer based on user limit
     * and free-space safety margin (30% of free space, reserving >= 1 GiB free).
     */
    fun computeReceiveBudgetBytes(userMaxBytes: Long = AirDropConstants.DEFAULT_MAX_TRANSFER_BYTES): Long {
        val free = availableStorageBytes()
        if (free <= AirDropConstants.MIN_FREE_SPACE_BYTES) {
            return (free / 4L).coerceAtLeast(10L * 1024L * 1024L)
        }
        val percentCap = ((free - AirDropConstants.MIN_FREE_SPACE_BYTES) *
            AirDropConstants.DEFAULT_MAX_RECEIVE_PERCENT) / 100L
        return minOf(userMaxBytes, percentCap).coerceAtLeast(1024L)
    }

    fun saveStream(
        sanitizedName: String,
        mimeType: String,
        data: InputStream,
        maxBytes: Long,
        onBytesWritten: (Long) -> Unit,
    ): StoredFileResult {
        val finalName = SafeFileName.uniqueName(sanitizedName) { candidate ->
            existsInDownloads(candidate)
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, finalName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create MediaStore entry for $finalName")

        var totalWritten = 0L
        try {
            resolver.openOutputStream(uri)?.use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = data.read(buf)
                    if (n < 0) break
                    if (n.toLong() > maxBytes - totalWritten) {
                        throw IllegalStateException("File exceeds maximum allowed transfer size")
                    }
                    out.write(buf, 0, n)
                    totalWritten += n
                    onBytesWritten(totalWritten)
                }
                out.flush()
            } ?: throw IllegalStateException("Unable to open MediaStore output stream")

            val publish = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)

            return StoredFileResult(
                displayName = finalName,
                contentUri = uri,
                bytesWritten = totalWritten,
                relativePath = relativePath,
            )
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun existsInDownloads(displayName: String): Boolean {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?"
        val args = arrayOf(displayName, relativePath)
        return runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    companion object {
        fun mimeTypeForFile(filename: String): String = when (filename.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "webp" -> "image/webp"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "txt", "md", "log" -> "text/plain"
            "html", "htm" -> "text/html"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return "%.1f KB".format(kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return "%.1f MB".format(mb)
            return "%.2f GB".format(mb / 1024.0)
        }
    }
}
