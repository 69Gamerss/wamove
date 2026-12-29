package app.wamove.storage

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/** Behaves like Android's storage provider: ids are paths, clashes get a new name, delete is recursive. */
class FakeStorageProvider : DocumentsProvider() {
    private fun file(id: String) = File(root, id.removePrefix("primary:"))

    private fun id(file: File) = "primary:" + file.relativeTo(root).invariantSeparatorsPath

    private fun existing(id: String) = file(id).also { if (!it.exists()) throw FileNotFoundException("Missing file for $id") }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: emptyArray())

    override fun queryDocument(documentId: String, projection: Array<out String>) =
        MatrixCursor(projection).apply { addRow(row(existing(documentId), projection)) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>, sortOrder: String?) =
        MatrixCursor(projection).apply { existing(parentDocumentId).listFiles()!!.forEach { addRow(row(it, projection)) } }

    private fun row(file: File, projection: Array<out String>): List<Any?> = projection.map {
        when (it) {
            Document.COLUMN_DOCUMENT_ID -> id(file)
            Document.COLUMN_DISPLAY_NAME -> file.name
            Document.COLUMN_MIME_TYPE -> if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
            Document.COLUMN_SIZE -> file.length()
            Document.COLUMN_LAST_MODIFIED -> file.lastModified()
            else -> null
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        documentId == parentDocumentId || documentId.startsWith("$parentDocumentId/")

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = existing(parentDocumentId)
        val file = generateSequence(0) { it + 1 }
            .map { File(parent, if (it == 0) displayName else "$displayName ($it)") }.first { !it.exists() }
        check(if (mimeType == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile())
        return id(file)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val target = File(existing(documentId).parentFile, displayName)
        check(file(documentId).renameTo(target))
        return id(target)
    }

    override fun deleteDocument(documentId: String) {
        check(existing(documentId).deleteRecursively())
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(existing(documentId), ParcelFileDescriptor.parseMode(mode))

    companion object {
        lateinit var root: File

        fun install(storage: File) {
            root = storage
            Robolectric.buildContentProvider(FakeStorageProvider::class.java).create(
                ProviderInfo().apply {
                    authority = SafTree.STORAGE_AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
                },
            )
        }
    }
}
