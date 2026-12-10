package me.zhanghai.android.files.filelist

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.AccessMode
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.app.contentResolver
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.file.FileDocumentsProvider
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.common.checkAccess
import me.zhanghai.android.files.provider.common.createFile
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.document.DocumentFileAttributes
import me.zhanghai.android.files.provider.document.documentUri
import me.zhanghai.android.files.provider.document.documentTreeUri
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import me.zhanghai.android.files.storage.SystemDocumentRootsLiveData
import me.zhanghai.android.files.util.asFileNameOrNull
import me.zhanghai.android.files.util.create
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.getParcelableExtraSafe
import java.io.IOException
import java.net.URI

internal class PickerViewModel : ViewModel() {
    data class Capabilities(
        val directory: Path,
        val directoryName: String,
        val selectable: Set<Path>,
        val browsable: Set<Path>,
        val writableDirectories: Set<Path>,
        val canSelectDirectory: Boolean,
        val canCreate: Boolean
    )

    val capabilities = MutableLiveData<Capabilities?>()
    val initialPath = MutableLiveData<Path?>()
    val navigation = MutableLiveData<Pair<Path, Boolean>?>()
    val result = MutableLiveData<Intent?>()
    val error = MutableLiveData<Exception?>()
    val busy = MutableLiveData(false)
    private var capabilitiesJob: Job? = null
    private var initialPathJob: Job? = null
    private var navigationJob: Job? = null
    private var completionJob: Job? = null
    private var initialPathRequested = false

    fun resolveInitialPath(
        intent: Intent, options: PickOptions, fallback: Path, restoredPathUri: String? = null
    ) {
        if (initialPathRequested) return
        initialPathRequested = true
        initialPathJob = viewModelScope.launch {
            val path = withContext(Dispatchers.IO) {
                try {
                    val uri = intent.getParcelableExtraSafe<Uri>(
                        DocumentsContractCompat.EXTRA_INITIAL_URI
                    ) ?: intent.data
                    val restoredPath = restoredPathUri?.let {
                        runCatching { java8.nio.file.Paths.get(URI(it)) }.getOrNull()
                    }
                    var path = restoredPath ?: uri?.let { pickerDirectoryForDocumentUri(it) }
                        ?: intent.extraPath
                        ?: return@withContext null
                    if (!path.isDirectory()) path = path.parent ?: return@withContext null
                    if (!canBrowse(path, options)) return@withContext null
                    path
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
            initialPath.value = path ?: fallback
        }
    }

    fun cancelInitialPath() {
        initialPathJob?.cancel()
        initialPath.value = null
    }

    fun navigateTo(path: Path, reset: Boolean, options: PickOptions) {
        cancelInitialPath()
        completionJob?.cancel()
        navigationJob?.cancel()
        navigationJob = viewModelScope.launch {
            if (withContext(Dispatchers.IO) { canBrowse(path, options) }) {
                navigation.value = path to reset
            } else {
                error.value = IOException("Directory cannot be opened")
            }
        }
    }

    fun updateCapabilities(directory: Path, files: List<FileItem>, options: PickOptions) {
        capabilitiesJob?.cancel()
        capabilities.value = null
        capabilitiesJob = viewModelScope.launch {
            capabilities.value = withContext(Dispatchers.IO) {
                val selectable = mutableSetOf<Path>()
                val browsable = mutableSetOf<Path>()
                val writableDirectories = mutableSetOf<Path>()
                for (file in files) {
                    ensureActive()
                    if (file.attributes.isDirectory && canBrowse(file.path, options)) {
                        browsable.add(file.path)
                        if (runCatching { canWrite(file.path, file.attributes, true) }.getOrDefault(false)) {
                            writableDirectories.add(file.path)
                        }
                    }
                    if (matches(file, options) && isAllowed(
                            file.path, options, options.mode == PickOptions.Mode.OPEN_DIRECTORY
                        )) {
                        selectable.add(file.path)
                    }
                }
                val canWrite = canBrowse(directory, options) && runCatching {
                    val attributes = directory.readAttributes(BasicFileAttributes::class.java)
                    attributes.isDirectory && canWrite(directory, attributes, true)
                }.getOrDefault(false)
                if (canWrite) writableDirectories.add(directory)
                val directoryName = if (directory.isDocumentPath && directory.fileName == null) {
                    runCatching {
                        contentResolver.query(
                            directory.documentUri,
                            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
                        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull() ?: directory.name
                } else {
                    directory.name
                }
                Capabilities(
                    directory, directoryName, selectable, browsable, writableDirectories,
                    isAllowed(directory, options, true),
                    canWrite
                )
            }
        }
    }

    fun pick(paths: List<Path>, options: PickOptions, allowWrite: Boolean = true) {
        complete { createResult(paths, options, allowWrite = allowWrite) }
    }

    fun createDocument(directory: Path, name: String, options: PickOptions) {
        complete { created ->
            check(canBrowse(directory, options))
            check(canWrite(directory, directory.readAttributes(BasicFileAttributes::class.java), true))
            val path = createUniquePickerFile(name) { candidate ->
                val path = directory.resolve(candidate)
                if (directory.isDocumentPath) {
                    if (DocumentResolver.exists(path as DocumentResolver.Path)) {
                        throw FileAlreadyExistsException(path.toString())
                    }
                    val mimeType = options.mimeTypes.singleOrNull()
                        ?.takeUnless { it.type == "*" || it.subtype == "*" } ?: MimeType.GENERIC
                    val uri = DocumentsContract.createDocument(
                        contentResolver, directory.documentUri, mimeType.value, candidate
                    ) ?: throw IOException("Provider did not create the document")
                    created.uri = uri
                    val displayName = contentResolver.query(
                        uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
                    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    require(displayName?.asFileNameOrNull() != null)
                    require(displayName != "." && displayName != "..")
                    directory.resolve(displayName!!)
                } else {
                    path.createFile().also { created.path = it }
                }
            }
            createResult(listOf(path), options, true)
        }
    }

    private fun complete(action: (CreatedDocument) -> Intent) {
        if (busy.value == true || result.value != null) return
        busy.value = true
        completionJob = viewModelScope.launch {
            val created = CreatedDocument()
            var delivered = false
            try {
                val intent = withContext(Dispatchers.IO) { action(created) }
                result.value = intent
                delivered = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = e
            } finally {
                if (!delivered) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching {
                            created.uri?.let { DocumentsContract.deleteDocument(contentResolver, it) }
                                ?: created.path?.deleteIfExists()
                        }
                    }
                }
                busy.value = false
            }
        }
    }

    private fun createResult(
        paths: List<Path>, options: PickOptions, created: Boolean = false, allowWrite: Boolean = true
    ): Intent {
        require(paths.isNotEmpty() && (options.allowMultiple || paths.size == 1))
        if (options.isInternal) {
            return Intent().apply {
                if (paths.size == 1) {
                    data = paths.single().fileProviderUri
                    extraPath = paths.single()
                } else {
                    clipData = ClipData::class.create(
                        null, options.mimeTypes.map { it.value },
                        paths.map { ClipData.Item(it.fileProviderUri) }
                    )
                    extraPathList = paths
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val tree = options.mode == PickOptions.Mode.OPEN_DIRECTORY
        val files = paths.map { path ->
            check(isAllowed(path, options, tree))
            path.loadFileItem().also {
                check(if (created) !it.attributes.isDirectory else matches(it, options))
            }
        }
        val uris = paths.map {
            when {
                options.readOnly -> it.fileProviderUri
                tree -> FileDocumentsProvider.treeUri(it)
                else -> FileDocumentsProvider.documentUri(it)
            }
        }
        return Intent().apply {
            if (uris.size == 1) {
                data = uris.single()
            } else {
                clipData = ClipData::class.create(
                    null, files.map { it.mimeType.value }, uris.map { ClipData.Item(it) }
                )
            }
            addFlags(options.resultGrantFlags(
                allowWrite && files.all { canWrite(it.path, it.attributes, false) }
            ))
        }
    }

    private class CreatedDocument(var path: Path? = null, var uri: Uri? = null)

    companion object {
        fun matches(file: FileItem, options: PickOptions): Boolean {
            val flags = (file.attributes as? DocumentFileAttributes)?.flags() ?: 0
            return options.accepts(file.mimeType, file.attributes.isDirectory, flags)
        }

        private fun isAllowed(path: Path, options: PickOptions, tree: Boolean): Boolean =
            try {
                isCurrentProfile(path) && (!options.localOnly || isLocal(path)) &&
                    (options.isInternal || FileDocumentsProvider.canSelect(path, tree))
            } catch (e: Exception) {
                false
            }

        private fun canBrowse(path: Path, options: PickOptions): Boolean = try {
            isCurrentProfile(path) && (!options.localOnly || isLocal(path)) &&
                (options.isInternal || FileDocumentsProvider.canBrowse(path))
        } catch (e: Exception) {
            false
        }

        private fun isCurrentProfile(path: Path): Boolean =
            !path.isDocumentPath || path.documentTreeUri.authority?.contains('@') != true

        private fun isLocal(path: Path): Boolean = path.isLocalPath ||
            path.isDocumentPath && SystemDocumentRootsLiveData.value.orEmpty().any {
                it.localOnly && it.path.documentTreeUri == path.documentTreeUri
            }

        private fun canWrite(
            path: Path, attributes: BasicFileAttributes, create: Boolean
        ): Boolean {
            if (path.fileSystem.isReadOnly) return false
            if (attributes is DocumentFileAttributes) {
                val flags = attributes.flags()
                return flags and (if (create || attributes.isDirectory) {
                    DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                } else {
                    DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                }) != 0
            }
            return try {
                path.checkAccess(AccessMode.WRITE)
                true
            } catch (e: UnsupportedOperationException) {
                path.fileSystem.provider().scheme in setOf("ftp", "ftps", "ftpes", "webdav", "webdavs")
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
        }
    }
}
