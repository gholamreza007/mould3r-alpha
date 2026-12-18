package com.mould3r.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Copies a SAF document into app-private storage so the native geometry
 * engine can later consume a normal filesystem path instead of a content URI.
 */
object ModelDocumentCache {
    data class CachedModel(
        val displayName: String,
        val file: File,
        val sizeBytes: Long
    )

    private val supportedExtensions = setOf("step", "stp", "stl", "obj")

    @Throws(IOException::class)
    fun copyToCache(context: Context, uri: Uri): CachedModel {
        val resolver = context.contentResolver
        val displayName = resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else null
        } ?: uri.lastPathSegment ?: "model"

        val extension = displayName.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
        if (extension !in supportedExtensions) {
            throw IOException("Unsupported model format. Choose STEP, STP, STL or OBJ.")
        }

        val modelDirectory = File(context.cacheDir, "models")
        if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
            throw IOException("Could not create model cache directory.")
        }

        val target = File(modelDirectory, "${UUID.randomUUID()}.$extension")
        try {
            val input = resolver.openInputStream(uri)
                ?: throw IOException("Android could not open the selected document.")
            input.use { source ->
                target.outputStream().buffered().use { destination ->
                    source.copyTo(destination)
                }
            }
        } catch (error: Exception) {
            target.delete()
            if (error is IOException) throw error
            throw IOException("Could not copy the selected model.", error)
        }

        return CachedModel(displayName, target, target.length())
    }
}
