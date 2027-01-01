package com.rimermike.virus.core

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * Read-only, temporary content access to immutable copies created for an
 * explicitly approved external handoff (Sharesheet or Android package installer).
 */
class ApprovedShareFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File? {
        val segments = uri.pathSegments
        if (segments.size != 2) return null
        val token = segments[0]
        if (!token.matches(Regex("[A-Za-z0-9-]{1,80}"))) return null
        val root = File(requireNotNull(context).cacheDir, SHARE_DIRECTORY).canonicalFile
        val file = File(root, token).canonicalFile
        return file.takeIf { it.parentFile == root && it.isFile }
    }

    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment.orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolve(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        cursor.addRow(columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> uri.lastPathSegment
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        })
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "Approved share files are read-only." }
        val file = resolve(uri) ?: throw java.io.FileNotFoundException("Approved share file not found.")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read-only provider.")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only provider.")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only provider.")

    companion object {
        const val SHARE_DIRECTORY = "virus-approved-shares"
    }
}
