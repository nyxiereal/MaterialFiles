/*
 * Copyright (c) 2026 Material Files contributors
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import androidx.annotation.RequiresApi
import java8.nio.file.AccessMode
import java8.nio.file.FileVisitResult
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.SimpleFileVisitor
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.contentResolver
import me.zhanghai.android.files.app.storageManager
import me.zhanghai.android.files.compat.directoryCompat
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.stateCompat
import me.zhanghai.android.files.compat.storageVolumesCompat
import me.zhanghai.android.files.provider.common.AndroidFileTypeDetector
import me.zhanghai.android.files.provider.common.checkAccess
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.createFile
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.document.DocumentPath
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.provider.document.documentUri
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DocumentTree
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.PrimaryStorageVolume
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.SystemDocumentRootsLiveData
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.util.UUID

class FileDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor = providerCall {
        MatrixCursor(projection ?: ROOT_PROJECTION).apply cursor@ {
            for (root in supportedRoots()) {
                val id = idForPath(root.path)
                var flags = Root.FLAG_SUPPORTS_IS_CHILD
                if (root.path.isLinuxPath) flags = flags or Root.FLAG_LOCAL_ONLY
                if (canWrite(root.path, root)) flags = flags or Root.FLAG_SUPPORTS_CREATE
                newRow().apply {
                    put(this@cursor, Root.COLUMN_ROOT_ID, id)
                    put(this@cursor, Root.COLUMN_DOCUMENT_ID, id)
                    put(this@cursor, Root.COLUMN_TITLE, root.title)
                    put(this@cursor, Root.COLUMN_FLAGS, flags)
                    put(this@cursor, Root.COLUMN_ICON, root.icon)
                    put(this@cursor, Root.COLUMN_MIME_TYPES, "*/*")
                }
            }
            setNotificationUri(contentResolver, DocumentsContract.buildRootsUri(AUTHORITY))
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        providerCall {
            val path = pathForId(documentId)
            MatrixCursor(projection ?: DOCUMENT_PROJECTION).apply {
                addDocument(path, documentId)
                setNotificationUri(contentResolver, ownDocumentUri(documentId))
            }
        }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = providerCall {
        val parent = pathForId(parentDocumentId)
        requireDirectory(parent)
        val paths = mutableListOf<Path>()
        parent.newDirectoryStream().use { children ->
            for (child in children) {
                try {
                    paths.add(providerCall { validatedPath(child) })
                } catch (e: FileNotFoundException) {
                    continue
                }
            }
        }
        val ids = idsForPaths(paths)
        MatrixCursor(projection ?: DOCUMENT_PROJECTION).apply {
            for (index in paths.indices) {
                try {
                    addDocument(paths[index], ids[index])
                } catch (e: IOException) {
                    continue
                }
            }
            setNotificationUri(contentResolver, childrenUri(parentDocumentId))
        }
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor = providerCall(signal) {
        require(mode in setOf("r", "w", "wt", "wa", "rw", "rwt")) { "Unsupported mode" }
        val path = pathForId(documentId)
        require(path.readAttributes(BasicFileAttributes::class.java).isRegularFile) {
            "Document is not a regular file"
        }
        if (mode != "r") require(canWrite(path)) { "Document is read-only" }
        val descriptor = contentResolver.openFileDescriptor(path.fileProviderUri, mode, signal)
            ?: throw FileNotFoundException("Could not open document")
        try {
            signal?.throwIfCanceled()
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
        descriptor
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String = providerCall {
        require(DocumentsProviderChecks.isValidName(displayName)) { "Invalid display name" }
        val parent = pathForId(parentDocumentId)
        requireDirectory(parent)
        require(canWrite(parent)) { "Directory is read-only" }
        val path = parent.resolve(displayName)
        // Validate the parent before creation. An existing target must never be replaced.
        require(path.parent == parent) { "Invalid child path" }
        requireAllowedLocalTarget(path)
        if (mimeType == Document.MIME_TYPE_DIR) path.createDirectory() else path.createFile()
        val id = idForPath(validatedPath(path))
        notifyChanged(parentDocumentId)
        id
    }

    override fun renameDocument(documentId: String, displayName: String): String? = providerCall {
        require(DocumentsProviderChecks.isValidName(displayName)) { "Invalid display name" }
        val path = pathForId(documentId)
        requireMutable(path)
        val parent = path.parent ?: throw FileNotFoundException("Document has no parent")
        require(canWrite(parent)) { "Directory is read-only" }
        val target = parent.resolve(displayName)
        require(target.parent == parent) { "Invalid child path" }
        requireAllowedLocalTarget(target)
        if (path == target) return@providerCall null
        synchronized(idLock) {
            path.moveTo(target)
            val editor = documentIds.edit()
            for ((key, value) in documentIds.all) {
                if (!key.startsWith(ID_PREFIX) || value !is String) continue
                val oldPath = Paths.get(URI(value))
                if (isWithin(oldPath, path)) {
                    val newPath = target.resolve(path.relativize(oldPath))
                    editor.putString(key, newPath.toUri().toString())
                }
            }
            check(editor.commit()) { "Could not persist renamed document IDs" }
        }
        notifyChanged(idForPath(parent), documentId)
        null
    }

    override fun deleteDocument(documentId: String) = providerCall {
        val path = pathForId(documentId)
        requireMutable(path)
        val parent = path.parent ?: throw FileNotFoundException("Document has no parent")
        require(canWrite(parent)) { "Directory is read-only" }
        // Revoke IDs first so a partial failure cannot grant access to a later replacement file.
        val revokedIds = synchronized(idLock) {
            val ids = documentIds.all.filter { (key, value) ->
                key.startsWith(ID_PREFIX) && value is String
                    && isWithin(Paths.get(URI(value)), path)
            }.keys.map { it.removePrefix(ID_PREFIX) }
            val editor = documentIds.edit()
            ids.forEach { editor.remove(ID_PREFIX + it) }
            check(editor.commit()) { "Could not remove document IDs" }
            ids
        }
        revokedIds.forEach { revokeDocumentPermission(it) }
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                directory: Path,
                attributes: BasicFileAttributes
            ): FileVisitResult {
                requireMutable(validatedPath(directory))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                // Unlink symlinks without following their targets.
                if (attributes.isSymbolicLink) validatedPath(file.parent) else validatedPath(file)
                file.delete()
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, exception: IOException?): FileVisitResult {
                if (exception != null) throw exception
                directory.delete()
                return FileVisitResult.CONTINUE
            }
        })
        notifyChanged(idForPath(parent), documentId)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        providerCall {
            val parent = pathForId(parentDocumentId)
            val path = pathForId(documentId)
            parent != path && isWithin(path, parent)
        }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun findDocumentPath(
        parentDocumentId: String?,
        childDocumentId: String
    ): DocumentsContract.Path = providerCall {
        val child = pathForId(childDocumentId)
        val parent = parentDocumentId?.let { pathForId(it) } ?: rootFor(child).path
        require(isWithin(child, parent)) { "Document is outside parent" }
        val ids = mutableListOf(childDocumentId)
        var path = child
        while (path != parent) {
            path = path.parent ?: throw FileNotFoundException("Document is outside parent")
            ids.add(0, idForPath(path))
        }
        DocumentsContract.Path(if (parentDocumentId == null) idForPath(parent) else null, ids)
    }

    private fun MatrixCursor.addDocument(path: Path, documentId: String) {
        val attributes = path.readAttributes(BasicFileAttributes::class.java)
        val root = rootFor(path)
        var flags = 0
        if (attributes.isDirectory) {
            if (canWrite(path, root)) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            if (blocksTree(path, root)) flags = flags or Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE
        } else if (attributes.isRegularFile && canWrite(path, root)) {
            flags = flags or Document.FLAG_SUPPORTS_WRITE
        }
        if (!isProtected(path) && path.parent?.let { canWrite(it, root) } == true) {
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        newRow().apply {
            put(this@addDocument, Document.COLUMN_DOCUMENT_ID, documentId)
            put(this@addDocument, Document.COLUMN_DISPLAY_NAME,
                if (path == root.path) root.title else path.fileName.toString())
            put(this@addDocument, Document.COLUMN_MIME_TYPE,
                AndroidFileTypeDetector.getMimeType(path, attributes))
            put(this@addDocument, Document.COLUMN_FLAGS, flags)
            put(this@addDocument, Document.COLUMN_SIZE, if (attributes.isDirectory) null else attributes.size())
            put(this@addDocument, Document.COLUMN_LAST_MODIFIED, attributes.lastModifiedTime().toMillis())
        }
    }

    private fun notifyChanged(parentId: String, documentId: String? = null) {
        contentResolver.notifyChange(childrenUri(parentId), null)
        contentResolver.notifyChange(ownDocumentUri(parentId), null)
        documentId?.let { contentResolver.notifyChange(ownDocumentUri(it), null) }
    }

    companion object {
        const val AUTHORITY = BuildConfig.APPLICATION_ID + ".documents"
        private const val ID_PREFIX = "document."
        private val idLock = Any()
        private val documentIds by lazy {
            application.getSharedPreferences("documents_provider_ids", Context.MODE_PRIVATE)
        }
        private val ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS,
            Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES
        )
        private val DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
        )

        fun documentUri(path: Path): Uri = providerCall {
            if (path is DocumentPath) {
                validateUpstream(path)
                path.documentUri
            } else {
                ownDocumentUri(idForPath(validatedPath(path)))
            }
        }

        fun treeUri(path: Path): Uri = providerCall {
            require(canSelect(path, true)) { "Directory cannot be selected as a tree" }
            if (path is DocumentPath) {
                val uri = path.documentUri
                DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getDocumentId(uri))
            } else {
                DocumentsContract.buildTreeDocumentUri(AUTHORITY, idForPath(validatedPath(path)))
            }
        }

        fun pathForUri(uri: Uri): Path? {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != AUTHORITY
                || uri.query != null || uri.fragment != null) return null
            return try {
                providerCall {
                    val segments = uri.pathSegments
                    when {
                        segments.size == 2 && segments[0] == "document" -> pathForId(segments[1])
                        segments.size == 2 && segments[0] == "tree" -> pathForId(segments[1])
                        segments.size == 4 && segments[0] == "tree" && segments[2] == "document" -> {
                            val tree = pathForId(segments[1])
                            pathForId(segments[3]).also {
                                require(isWithin(it, tree)) { "Document is outside tree" }
                            }
                        }
                        else -> null
                    }
                }
            } catch (e: FileNotFoundException) {
                null
            }
        }

        fun canSelect(path: Path, tree: Boolean): Boolean = try {
            providerCall {
                if (path is DocumentPath) {
                    val (mimeType, flags) = validateUpstream(path, tree)
                    if (tree) {
                        mimeType == Document.MIME_TYPE_DIR
                            && flags and Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE == 0
                    } else {
                        mimeType != Document.MIME_TYPE_DIR
                    }
                } else {
                    val validated = validatedPath(path)
                    val attributes = validated.readAttributes(BasicFileAttributes::class.java)
                    if (tree) attributes.isDirectory && !blocksTree(validated, rootFor(validated))
                    else attributes.isRegularFile
                }
            }
        } catch (e: FileNotFoundException) {
            false
        }

        fun canBrowse(path: Path): Boolean = try {
            providerCall {
                if (path is DocumentPath) {
                    validateUpstream(path).first == Document.MIME_TYPE_DIR
                } else {
                    validatedPath(path).readAttributes(BasicFileAttributes::class.java).isDirectory
                }
            }
        } catch (e: FileNotFoundException) {
            false
        }

        private data class StorageRoot(
            val path: Path,
            val title: String,
            val icon: Int,
            val readOnly: Boolean = false
        )

        private fun supportedRoots(): List<StorageRoot> {
            val storages = Settings.STORAGES.valueCompat
            val primary = storages.filterIsInstance<PrimaryStorageVolume>().firstOrNull()
            val roots = storageManager.storageVolumesCompat.mapNotNull { volume ->
                if (volume.stateCompat != Environment.MEDIA_MOUNTED
                    && volume.stateCompat != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
                val file = volume.directoryCompat?.canonicalFile ?: return@mapNotNull null
                if (file.parent == null) return@mapNotNull null
                StorageRoot(
                    Paths.get(file.path),
                    if (volume.isPrimaryCompat) primary?.customName
                        ?: volume.getDescriptionCompat(application) else volume.getDescriptionCompat(application),
                    R.drawable.sd_card_icon_white_24dp,
                    volume.stateCompat == Environment.MEDIA_MOUNTED_READ_ONLY
                )
            }.toMutableList()
            for (storage in storages) {
                if (storage !is SftpServer && storage !is SmbServer && storage !is FtpServer
                    && storage !is WebDavServer) continue
                val path = storage.path?.toAbsolutePath()?.normalize() ?: continue
                roots += StorageRoot(path, storage.getName(application), storage.iconRes)
            }
            return roots.distinctBy { it.path }
        }

        private fun validatedPath(path: Path): Path {
            require(path.isAbsolute && path == path.normalize()) { "Invalid document path" }
            require((0 until path.nameCount).all {
                DocumentsProviderChecks.isValidName(path.getName(it).toString())
            }) { "Invalid path name" }
            val roots = supportedRoots()
            val validated = if (path.isLinuxPath) {
                val file = path.toFile().canonicalFile
                val root = roots.firstOrNull { it.path.isLinuxPath
                    && DocumentsProviderChecks.relativeSegments(file, it.path.toFile()) != null }
                    ?: throw FileNotFoundException("Path is outside shared storage")
                val relative = DocumentsProviderChecks.relativeSegments(file, root.path.toFile())!!
                require(!DocumentsProviderChecks.isRestricted(relative)) { "Restricted storage path" }
                require(!path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isSymbolicLink) {
                    "Symbolic links cannot be granted"
                }
                Paths.get(file.path)
            } else {
                require(roots.any { !it.path.isLinuxPath && isWithin(path, it.path) }) {
                    "Path is outside configured storage"
                }
                var ancestor: Path? = path
                while (ancestor != null) {
                    require(!ancestor.readAttributes(BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS).isSymbolicLink) { "Symbolic links cannot be granted" }
                    ancestor = ancestor.parent
                }
                path
            }
            val attributes = validated.readAttributes(BasicFileAttributes::class.java)
            require(attributes.isDirectory || attributes.isRegularFile) { "Unsupported document type" }
            return validated
        }

        private fun requireAllowedLocalTarget(path: Path) {
            if (!path.isLinuxPath) return
            val root = rootFor(path)
            val relative = DocumentsProviderChecks.relativeSegments(path.toFile(), root.path.toFile())
                ?: throw FileNotFoundException("Path is outside shared storage")
            require(!DocumentsProviderChecks.isRestricted(relative)) { "Restricted storage path" }
        }

        private fun rootFor(path: Path): StorageRoot = supportedRoots()
            .filter { isWithin(path, it.path) }.maxByOrNull { it.path.nameCount }
            ?: throw FileNotFoundException("Storage is no longer available")

        private fun isWithin(path: Path, parent: Path): Boolean =
            path.fileSystem == parent.fileSystem && path.startsWith(parent)

        private fun isProtected(path: Path): Boolean =
            supportedRoots().any { isWithin(it.path, path) }
                || path.isLinuxPath && rootFor(path).path.relativize(path).toString().equals("Android", true)

        private fun requireMutable(path: Path) {
            require(!isProtected(path)) { "Storage roots and protected directories cannot be changed" }
        }

        private fun requireDirectory(path: Path) {
            require(path.readAttributes(BasicFileAttributes::class.java).isDirectory) { "Not a directory" }
        }

        private fun canWrite(path: Path, root: StorageRoot = rootFor(path)): Boolean {
            if (root.readOnly || path.fileSystem.isReadOnly) return false
            return try {
                path.checkAccess(AccessMode.WRITE)
                true
            } catch (e: UnsupportedOperationException) {
                // FTP and WebDAV implement writes but cannot check permissions in advance.
                path.fileSystem.provider().scheme in setOf("ftp", "ftps", "ftpes", "webdav", "webdavs")
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
        }

        private fun blocksTree(path: Path, root: StorageRoot): Boolean {
            if (!path.isLinuxPath) return false
            val relative = DocumentsProviderChecks.relativeSegments(path.toFile(), root.path.toFile())
                ?: throw FileNotFoundException("Path is outside shared storage")
            if (relative.isEmpty()) {
                // ExternalStorageProvider distinguishes USB roots from restricted storage roots.
                return !runCatching {
                    val volume = storageManager.storageVolumesCompat.first {
                        it.directoryCompat?.canonicalFile == path.toFile().canonicalFile
                    }
                    val tree = volume.documentTreeUri
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree.value, tree.documentId)
                    contentResolver.query(uri, arrayOf(Document.COLUMN_FLAGS), null, null, null)
                        ?.use { cursor -> cursor.moveToFirst()
                            && cursor.getInt(0) and Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE == 0 }
                        ?: false
                }.getOrDefault(false)
            }
            return DocumentsProviderChecks.blocksLocalTree(relative)
        }

        private fun validateUpstream(path: DocumentPath, tree: Boolean = false): Pair<String, Int> {
            require(path.isAbsolute && path == path.normalize()
                && (0 until path.nameCount).all {
                    DocumentsProviderChecks.isValidName(path.getName(it).toString())
                }) { "Invalid document path" }
            val roots = Settings.STORAGES.valueCompat.filterIsInstance<DocumentTree>()
                .map { it.path as DocumentPath }.toMutableList()
            val authority = path.treeUri.authority
                ?: throw FileNotFoundException("Document provider has no authority")
            require('@' !in authority && authority != AUTHORITY) { "Invalid document provider" }
            val systemManager = application.checkSelfPermission(Manifest.permission.MANAGE_DOCUMENTS) ==
                PackageManager.PERMISSION_GRANTED
            if (systemManager) {
                roots += SystemDocumentRootsLiveData.value.orEmpty().filter { root ->
                    val provider = application.packageManager.resolveContentProvider(root.authority, 0)
                    provider?.exported == true
                        && provider.grantUriPermissions
                        && provider.readPermission == Manifest.permission.MANAGE_DOCUMENTS
                        && provider.writePermission == Manifest.permission.MANAGE_DOCUMENTS
                }.map { it.path as DocumentPath }
                if (SystemDocumentRootsLiveData.value.orEmpty().none { it.authority == authority }) {
                    val manager = application.packageManager
                    val provider = manager.resolveContentProvider(authority, 0)
                    val trusted = provider?.exported == true && provider.grantUriPermissions
                        && provider.readPermission == Manifest.permission.MANAGE_DOCUMENTS
                        && provider.writePermission == Manifest.permission.MANAGE_DOCUMENTS
                        && manager.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), 0)
                            .any { it.providerInfo?.name == provider.name
                                && it.providerInfo?.packageName == provider.packageName }
                    if (trusted) {
                        contentResolver.query(DocumentsContract.buildRootsUri(authority),
                            arrayOf(Root.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
                            while (cursor.moveToNext()) {
                                val id = cursor.getString(0) ?: continue
                                roots += DocumentsContract.buildTreeDocumentUri(authority, id)
                                    .createDocumentTreeRootPath() as DocumentPath
                            }
                        }
                    }
                }
            }
            val allowedRoots = roots.filter { it.treeUri.authority == path.treeUri.authority }
            require(allowedRoots.isNotEmpty()) { "Path is outside configured storage" }
            val uri = path.documentUri
            require(uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority != AUTHORITY) {
                "Invalid upstream document provider"
            }
            if (uri.authority == "com.android.externalstorage.documents") {
                val relative = DocumentsContract.getDocumentId(uri).substringAfter(':', "")
                    .split('/').filter { it.isNotEmpty() }
                require(!DocumentsProviderChecks.isRestricted(relative)) { "Restricted storage path" }
            }
            val containingRoots = allowedRoots.filter { root ->
                val rootUri = root.documentUri
                // Path resolution enumerates each child under this declared root.
                isWithin(path, root)
                    || DocumentsContract.getDocumentId(uri) == DocumentsContract.getDocumentId(rootUri)
                    || runCatching {
                        DocumentsContract.isChildDocument(contentResolver, rootUri, uri)
                    }.getOrDefault(false)
            }
            require(containingRoots.isNotEmpty()) { "Document is outside upstream tree" }
            if (tree && systemManager) {
                val rootIds = containingRoots.map { DocumentsContract.getDocumentId(it.documentUri) }.toSet()
                val supportsTree = contentResolver.query(DocumentsContract.buildRootsUri(authority),
                    arrayOf(Root.COLUMN_DOCUMENT_ID, Root.COLUMN_FLAGS), null, null, null)?.use { cursor ->
                    var supported = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(0) in rootIds &&
                            (cursor.getInt(1) and Root.FLAG_SUPPORTS_IS_CHILD) != 0) {
                            supported = true
                            break
                        }
                    }
                    supported
                } ?: false
                require(supportsTree) { "Provider does not support directory grants" }
            }
            return contentResolver.query(uri, arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS),
                null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) throw FileNotFoundException("Document is no longer available")
                cursor.getString(0) to cursor.getInt(1)
            } ?: throw FileNotFoundException("Could not query upstream document")
        }

        private fun idForPath(path: Path): String = idsForPaths(listOf(path)).single()

        private fun idsForPaths(paths: List<Path>): List<String> = synchronized(idLock) {
            val existing = documentIds.all.entries.mapNotNull { (key, value) ->
                if (key.startsWith(ID_PREFIX) && value is String) {
                    value to key.removePrefix(ID_PREFIX)
                } else null
            }.toMap().toMutableMap()
            val editor = documentIds.edit()
            var changed = false
            val ids = paths.map { path ->
                val value = path.toUri().toString()
                existing[value] ?: UUID.randomUUID().toString().also { id ->
                    existing[value] = id
                    editor.putString(ID_PREFIX + id, value)
                    changed = true
                }
            }
            // A listing persists all new IDs in one write before exposing its cursor.
            if (changed) check(editor.commit()) { "Could not persist document IDs" }
            ids
        }

        private fun pathForId(documentId: String): Path {
            require(DocumentsProviderChecks.isValidId(documentId)) { "Invalid document ID" }
            val value = documentIds.getString(ID_PREFIX + documentId, null)
                ?: throw FileNotFoundException("Unknown document ID")
            return validatedPath(Paths.get(URI(value)))
        }

        private fun ownDocumentUri(id: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, id)

        private fun childrenUri(id: String): Uri = DocumentsContract.buildChildDocumentsUri(AUTHORITY, id)

        private fun MatrixCursor.RowBuilder.put(cursor: MatrixCursor, column: String, value: Any?) {
            if (cursor.getColumnIndex(column) != -1) add(column, value)
        }

        private inline fun <T> providerCall(signal: CancellationSignal? = null, block: () -> T): T {
            val identity = Binder.clearCallingIdentity()
            try {
                signal?.throwIfCanceled()
                return block()
            } catch (e: FileNotFoundException) {
                throw e
            } catch (e: Exception) {
                throw FileNotFoundException(e.message ?: "Document operation failed").apply { initCause(e) }
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }
    }
}

internal object DocumentsProviderChecks {
    fun isValidName(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".."
        && name.none { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }

    fun isValidId(id: String): Boolean =
        id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))

    fun relativeSegments(file: File, root: File): List<String>? {
        val pathSegments = file.canonicalPath.split(File.separatorChar)
        val rootSegments = root.canonicalPath.split(File.separatorChar)
        return if (pathSegments.take(rootSegments.size) == rootSegments) {
            pathSegments.drop(rootSegments.size)
        } else null
    }

    fun isRestricted(relative: List<String>): Boolean = relative.size >= 2
        && relative[0].equals("Android", true)
        && relative[1].lowercase() in setOf("data", "obb", "sandbox")

    fun blocksLocalTree(relative: List<String>): Boolean = relative.isEmpty()
        || relative.size == 1 && (relative[0].equals("Download", true)
            || relative[0].equals("Android", true))
}
