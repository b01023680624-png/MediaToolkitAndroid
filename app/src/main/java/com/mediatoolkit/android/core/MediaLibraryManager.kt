package com.mediatoolkit.android.core

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LibraryMediaItem(
    val id: String,
    val name: String,
    val uri: String,
    val filePath: String,
    val sizeBytes: Long,
    val modifiedMillis: Long,
    val mimeType: String,
    val extension: String
) {
    fun formattedDate(): String {
        if (modifiedMillis <= 0L) return ""
        return SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.US).format(Date(modifiedMillis))
    }

    fun isAudioOnly(): Boolean = extension.lowercase() in setOf("m4a", "mp3", "aac", "ogg", "wav", "flac")
}

object MediaLibraryManager {

    suspend fun listMediaFiles(context: Context): List<LibraryMediaItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<LibraryMediaItem>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.DATE_MODIFIED,
                    MediaStore.Downloads.MIME_TYPE,
                    MediaStore.Downloads.RELATIVE_PATH
                )
                val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
                val selectionArgs = arrayOf("%MediaToolkit%")
                val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"

                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                    val modCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)

                    while (cursor.moveToNext()) {
                        val rowId = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: continue
                        val size = cursor.getLong(sizeCol)
                        if (size <= 0L) continue
                        val modSec = cursor.getLong(modCol)
                        val ext = name.substringAfterLast('.', "").lowercase()
                        val mime = cursor.getString(mimeCol)?.takeIf { it.isNotBlank() } ?: guessMime(ext)
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            rowId
                        )
                        results += LibraryMediaItem(
                            id = rowId.toString(),
                            name = name,
                            uri = contentUri.toString(),
                            filePath = "Downloads/MediaToolkit/$name",
                            sizeBytes = size,
                            modifiedMillis = modSec * 1000L,
                            mimeType = mime,
                            extension = ext
                        )
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "MediaToolkit"
            )
            if (dir.isDirectory) {
                dir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L }
                    ?.sortedByDescending { it.lastModified() }
                    ?.forEach { f ->
                        val ext = f.extension.lowercase()
                        results += LibraryMediaItem(
                            id = f.absolutePath,
                            name = f.name,
                            uri = "",
                            filePath = f.absolutePath,
                            sizeBytes = f.length(),
                            modifiedMillis = f.lastModified(),
                            mimeType = guessMime(ext),
                            extension = ext
                        )
                    }
            }
        }
        results
    }

    fun resolveUri(context: Context, item: LibraryMediaItem): Uri? {
        if (item.uri.isNotBlank()) return Uri.parse(item.uri)
        val f = File(item.filePath)
        if (f.isFile) {
            return try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            } catch (_: Exception) {
                Uri.fromFile(f)
            }
        }
        return null
    }

    fun openMedia(context: Context, item: LibraryMediaItem): Boolean {
        val uri = resolveUri(context, item) ?: return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType.ifBlank { guessMime(item.extension) })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shareMedia(context: Context, item: LibraryMediaItem): Boolean {
        val uri = resolveUri(context, item) ?: return false
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType.ifBlank { guessMime(item.extension) }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share ${item.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun renameMedia(context: Context, item: LibraryMediaItem, newTitle: String): Boolean =
        withContext(Dispatchers.IO) {
            val safeBase = CommandParser.sanitizeFilename(newTitle)
            if (safeBase.isBlank()) return@withContext false
            val targetName = if (item.extension.isNotBlank() && !safeBase.endsWith(".${item.extension}", true)) {
                "$safeBase.${item.extension}"
            } else {
                safeBase
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && item.uri.isNotBlank()) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, targetName)
                    }
                    val updated = context.contentResolver.update(Uri.parse(item.uri), values, null, null)
                    updated > 0
                } else {
                    val src = File(item.filePath)
                    if (!src.isFile) return@withContext false
                    val dst = File(src.parentFile, targetName)
                    src.renameTo(dst)
                }
            } catch (_: Exception) {
                false
            }
        }

    suspend fun deleteMedia(context: Context, item: LibraryMediaItem): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && item.uri.isNotBlank()) {
                    context.contentResolver.delete(Uri.parse(item.uri), null, null) > 0
                } else {
                    val f = File(item.filePath)
                    f.isFile && f.delete()
                }
            } catch (_: Exception) {
                false
            }
        }

    fun guessMime(ext: String): String = when (ext.lowercase()) {
        "mkv" -> "video/x-matroska"
        "mp4" -> "video/mp4"
        "ts" -> "video/mp2t"
        "webm" -> "video/webm"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "vtt" -> "text/vtt"
        "srt" -> "application/x-subrip"
        else -> "video/*"
    }
}
