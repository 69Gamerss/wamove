package app.wamove.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.wamove.core.Entry
import app.wamove.core.StorageTree
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Access through the folder the user picked in Android's own folder picker. */
class SafTree(private val resolver: ContentResolver, private val treeUri: Uri) : StorageTree {
    // Android's storage provider names every document "volume:path", for example "primary:Android/media".
    private val pickedId = DocumentsContract.getTreeDocumentId(treeUri)
    private val pickedPath = pickedId.substringAfter(':', missingDelimiterValue = "")
    private val onMainStorage = treeUri.authority == STORAGE_AUTHORITY && pickedId.startsWith("primary:")

    /** The provider deletes folders together with everything in them. */
    override val refusesToDeleteFullFolders = false

    override fun reaches(path: String) =
        onMainStorage && (pickedPath.isEmpty() || path == pickedPath || path.startsWith("$pickedPath/"))

    private fun uri(path: String): Uri {
        if (!reaches(path)) throw IOException("Outside the picked folder")
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, "primary:$path")
    }

    override fun stat(path: String): Entry? {
        // The folders above the picked one exist, but only the picker may look at them.
        if (onMainStorage && pickedPath.startsWith("$path/")) return Entry(path.substringAfterLast('/'), true, 0, 0)
        if (!reaches(path)) return null
        return query(uri(path))?.firstOrNull()
    }

    override fun list(path: String): List<Entry>? =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(uri(path))))

    /** Null when the provider refuses or the document does not exist. */
    private fun query(uri: Uri): List<Entry>? = try {
        resolver.query(uri, COLUMNS, Bundle.EMPTY, null)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(Entry(rows.getString(0), rows.getString(1) == Document.MIME_TYPE_DIR, rows.getLong(2), rows.getLong(3)))
                }
            }
        }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }

    override fun openRead(path: String): InputStream =
        resolver.openInputStream(uri(path)) ?: throw IOException("The provider did not open the file")

    override fun createFolder(path: String) =
        reaches(path.substringBeforeLast('/')) && create(path, Document.MIME_TYPE_DIR) != null

    override fun createFile(path: String): OutputStream {
        val file = create(path, "application/octet-stream") ?: throw IOException("The provider did not create the file")
        return resolver.openOutputStream(file) ?: throw IOException("The provider did not open the new file")
    }

    override fun openAppend(path: String): OutputStream =
        resolver.openOutputStream(uri(path), "wa") ?: throw IOException("The provider did not open the file")

    /** On a name clash the provider picks another name by itself. That copy is removed and the call fails. */
    private fun create(path: String, type: String): Uri? {
        val created = DocumentsContract.createDocument(resolver, uri(path.substringBeforeLast('/')), type, path.substringAfterLast('/'))
            ?: return null
        if (DocumentsContract.getDocumentId(created) == "primary:$path") return created
        DocumentsContract.deleteDocument(resolver, created)
        return null
    }

    override fun rename(path: String, newName: String) = DocumentsContract.renameDocument(resolver, uri(path), newName) != null

    override fun move(from: String, to: String) = false

    override fun setModified(path: String, millis: Long) = false

    override fun deleteFile(path: String) =
        stat(path)?.isDirectory == false && DocumentsContract.deleteDocument(resolver, uri(path))

    override fun deleteEmptyFolder(path: String) =
        list(path)?.isEmpty() == true && DocumentsContract.deleteDocument(resolver, uri(path))

    override fun freeBytes(): Long? = null

    companion object {
        const val STORAGE_AUTHORITY = "com.android.externalstorage.documents"

        /** Where the picker should open. */
        val START: Uri = DocumentsContract.buildDocumentUri(STORAGE_AUTHORITY, "primary:Android/media")

        private val COLUMNS = arrayOf(
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
