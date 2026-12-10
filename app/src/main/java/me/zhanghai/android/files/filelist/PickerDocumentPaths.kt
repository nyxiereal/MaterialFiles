package me.zhanghai.android.files.filelist

import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.annotation.WorkerThread
import java8.nio.file.Path
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.contentResolver
import me.zhanghai.android.files.file.FileDocumentsProvider
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.provider.document.documentTreeUri
import me.zhanghai.android.files.provider.document.documentUri
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DocumentTree
import me.zhanghai.android.files.storage.SystemDocumentRootsLiveData
import me.zhanghai.android.files.util.asFileNameOrNull
import me.zhanghai.android.files.util.valueCompat

/** Resolves a picker hint to a directory. Provider queries must stay off the main thread. */
@WorkerThread
internal fun pickerDirectoryForDocumentUri(uri: Uri): Path? {
    // Profile selection needs a profile-aware browser and grants from that profile.
    if (uri.authority?.contains('@') == true) return null
    FileDocumentsProvider.pathForUri(uri)?.let { return it }
    if (uri.scheme != "content" || uri.authority.isNullOrEmpty()) {
        return null
    }
    val authority = uri.authority!!
    val segments = uri.pathSegments
    if (segments.size == 2 && segments[0] == "root") {
        val documentId = contentResolver.query(
            uri, arrayOf(DocumentsContract.Root.COLUMN_DOCUMENT_ID), null, null, null
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: return null
        return DocumentsContract.buildTreeDocumentUri(authority, documentId)
            .createDocumentTreeRootPath()
    }
    val isTree = DocumentsContract.isTreeUri(uri)
    if (!isTree && !DocumentsContract.isDocumentUri(application, uri)) {
        return null
    }
    val documentId = if (segments.size == 2 && isTree) {
        DocumentsContract.getTreeDocumentId(uri)
    } else {
        DocumentsContract.getDocumentId(uri)
    }
    val documentUri = if (isTree) {
        DocumentsContract.buildDocumentUriUsingTree(uri, documentId)
    } else {
        DocumentsContract.buildDocumentUri(authority, documentId)
    }
    val isDirectory = contentResolver.query(
        documentUri, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null
    )?.use { cursor ->
        cursor.moveToFirst() && cursor.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
    } ?: return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ids = runCatching {
            DocumentsContract.findDocumentPath(
                contentResolver, DocumentsContract.buildDocumentUri(authority, documentId)
            )?.path
        }.getOrNull() ?: runCatching {
            DocumentsContract.findDocumentPath(contentResolver, documentUri)?.path
        }.getOrNull()
        val directoryIds = if (isDirectory) ids else ids?.dropLast(1)
        if (!directoryIds.isNullOrEmpty()) {
            pathFromDocumentIds(authority, directoryIds)?.let { return it }
            return DocumentsContract.buildTreeDocumentUri(authority, directoryIds.last())
                .createDocumentTreeRootPath()
        }
    }
    if (isDirectory) {
        return DocumentsContract.buildTreeDocumentUri(authority, documentId)
            .createDocumentTreeRootPath()
    }
    // Providers without findDocumentPath can still open their root for a file hint.
    return contentResolver.query(
        DocumentsContract.buildRootsUri(authority),
        arrayOf(DocumentsContract.Root.COLUMN_DOCUMENT_ID), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            DocumentsContract.buildTreeDocumentUri(authority, cursor.getString(0))
                .createDocumentTreeRootPath()
        } else {
            null
        }
    }
}

private fun pathFromDocumentIds(authority: String, documentIds: List<String>): Path? {
    val roots = Settings.STORAGES.valueCompat.filterIsInstance<DocumentTree>().map { it.path } +
        SystemDocumentRootsLiveData.value.orEmpty().filter { it.authority == authority }.map { it.path }
    for (root in roots) {
        val treeUri = root.documentTreeUri
        if (treeUri.authority != authority) continue
        val rootIndex = documentIds.indexOf(DocumentsContract.getTreeDocumentId(treeUri))
        if (rootIndex == -1) continue
        val path = runCatching {
            var path = root
            for (id in documentIds.drop(rootIndex + 1)) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                val name = contentResolver.query(
                    uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
                )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                require(name?.asFileNameOrNull() != null && name != "." && name != "..")
                path = path.resolve(name!!)
            }
            require(DocumentsContract.getDocumentId(path.documentUri) == documentIds.last())
            path
        }.getOrNull()
        if (path != null) return path
    }
    return null
}
