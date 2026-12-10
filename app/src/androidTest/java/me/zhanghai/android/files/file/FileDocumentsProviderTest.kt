package me.zhanghai.android.files.file

import android.Manifest
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.provider.document.documentUri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class FileDocumentsProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var provider: FileDocumentsProvider
    private lateinit var directory: File
    private lateinit var directoryId: String

    @Before
    fun setUp() {
        provider = newProvider()
        directory = File(Environment.getExternalStorageDirectory(), "MaterialFiles-provider-test-${UUID.randomUUID()}")
        check(directory.mkdir()) { "Tests require write access to shared storage" }
        directoryId = id(path(directory))
    }

    @After
    fun tearDown() {
        if (::directoryId.isInitialized && directory.exists()) provider.deleteDocument(directoryId)
        if (::provider.isInitialized) provider.shutdown()
    }

    @Test
    fun documentUrisAreOpaqueAndSurviveProviderRecreation() {
        val uri = FileDocumentsProvider.documentUri(path(directory))
        assertEquals(FileDocumentsProvider.AUTHORITY, uri.authority)
        assertTrue(DocumentsProviderChecks.isValidId(DocumentsContract.getDocumentId(uri)))
        assertFalse(uri.toString().contains(directory.name))
        val secondProvider = newProvider()
        try {
            secondProvider.queryDocument(directoryId, null).use {
                assertTrue(it.moveToFirst())
                assertEquals(directory.name, it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)))
            }
            assertEquals(uri, FileDocumentsProvider.documentUri(path(directory)))
        } finally {
            secondProvider.shutdown()
        }
    }

    @Test
    fun createOpenAppendRenameAndDeletePreserveIds() {
        val fileId = provider.createDocument(directoryId, "text/plain", "note.txt")
        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(fileId, "w", null)).use {
            it.write("first".toByteArray())
        }
        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(fileId, "wa", null)).use {
            it.write(" second".toByteArray())
        }
        ParcelFileDescriptor.AutoCloseInputStream(provider.openDocument(fileId, "r", null)).use {
            assertEquals("first second", it.bufferedReader().readText())
        }
        assertNull(provider.renameDocument(fileId, "renamed.txt"))
        assertEquals(fileId, id(path(File(directory, "renamed.txt"))))
        assertTrue(provider.isChildDocument(directoryId, fileId))
        provider.deleteDocument(fileId)
        assertNull(FileDocumentsProvider.pathForUri(ownUri(fileId)))
        expectNotFound { provider.queryDocument(fileId, null) }
    }

    @Test
    fun directoryRenameUpdatesDescendantIdsAndFindDocumentPath() {
        val parentId = provider.createDocument(directoryId, Document.MIME_TYPE_DIR, "parent")
        val childId = provider.createDocument(parentId, "text/plain", "child.txt")
        provider.renameDocument(parentId, "renamed")
        assertEquals(childId, id(path(File(directory, "renamed/child.txt"))))
        val result = provider.findDocumentPath(directoryId, childId)
        assertNull(result.rootId)
        assertEquals(listOf(directoryId, parentId, childId), result.path)
        provider.deleteDocument(parentId)
        assertNull(FileDocumentsProvider.pathForUri(ownUri(childId)))
    }

    @Test
    fun childChecksRejectSiblingPrefixesAndForgedTreeUris() {
        val parentId = provider.createDocument(directoryId, Document.MIME_TYPE_DIR, "parent")
        val siblingId = provider.createDocument(directoryId, Document.MIME_TYPE_DIR, "parent-other")
        assertFalse(provider.isChildDocument(parentId, siblingId))
        assertFalse(provider.isChildDocument(parentId, parentId))
        val tree = FileDocumentsProvider.treeUri(path(File(directory, "parent")))
        assertNull(FileDocumentsProvider.pathForUri(DocumentsContract.buildDocumentUriUsingTree(tree, siblingId)))
        assertEquals(path(File(directory, "parent")), FileDocumentsProvider.pathForUri(tree))
    }

    @Test
    fun rootsCanBeBrowsedButCannotBeRenamedDeletedOrGrantedAsLocalTrees() {
        val root = path(Environment.getExternalStorageDirectory())
        assertTrue(FileDocumentsProvider.canBrowse(root))
        assertFalse(FileDocumentsProvider.canSelect(root, true))
        assertFalse(FileDocumentsProvider.canSelect(root, false))
        val rootId = id(root)
        expectNotFound { provider.renameDocument(rootId, "renamed") }
        expectNotFound { provider.deleteDocument(rootId) }
        expectNotFound { FileDocumentsProvider.treeUri(root) }
        provider.queryDocument(rootId, arrayOf(Document.COLUMN_FLAGS)).use {
            assertTrue(it.moveToFirst())
            val flags = it.getInt(0)
            assertTrue(flags and Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE != 0)
            assertEquals(0, flags and (Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME))
        }
    }

    @Test
    fun upstreamTreesKeepTheirProviderAndResolveBeforeRootsLoad() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.MANAGE_DOCUMENTS)
        try {
            val tree = DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents", "primary:${directory.name}"
            )
            val root = tree.createDocumentTreeRootPath()
            assertTrue(FileDocumentsProvider.canBrowse(root))
            assertTrue(FileDocumentsProvider.canSelect(root, true))
            assertEquals(tree, FileDocumentsProvider.treeUri(root))
            val uri = DocumentsContract.createDocument(
                context.contentResolver, root.documentUri, "text/plain", "upstream.txt"
            )!!
            val file = root.resolve("upstream.txt")
            assertTrue(FileDocumentsProvider.canSelect(file, false))
            assertEquals(uri, FileDocumentsProvider.documentUri(file))
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test
    fun fileOnlyProvidersAllowFilesWithoutAdvertisingFolderGrants() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.MANAGE_DOCUMENTS)
        try {
            val root = DocumentsContract.buildTreeDocumentUri(
                "me.zhanghai.android.files.tests.file_only", "root"
            ).createDocumentTreeRootPath()
            assertTrue(FileDocumentsProvider.canBrowse(root))
            assertFalse(FileDocumentsProvider.canSelect(root, true))
            val file = root.resolve("legacy.txt")
            assertTrue(FileDocumentsProvider.canSelect(file, false))
            val uri = FileDocumentsProvider.documentUri(file)
            assertEquals("file", DocumentsContract.getDocumentId(uri))
            assertFalse(DocumentsContract.isTreeUri(uri))
            context.contentResolver.openInputStream(uri)!!.bufferedReader().use {
                assertEquals("legacy", it.readText())
            }
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test
    fun idsFilenamesAndPrivatePathsAreValidated() {
        for (name in listOf("../escape", "/data", "a/b", "a\\b", ".", "..", "a\u0000b")) {
            expectNotFound { provider.createDocument(directoryId, "text/plain", name) }
            expectNotFound { provider.renameDocument(directoryId, name) }
        }
        for (documentId in listOf("../private", "file:///data", UUID.randomUUID().toString())) {
            expectNotFound { provider.queryDocument(documentId, null) }
        }
        assertNull(FileDocumentsProvider.pathForUri(Uri.parse("content://another.provider/document/$directoryId")))
        assertFalse(FileDocumentsProvider.canBrowse(path(context.filesDir)))
        assertFalse(FileDocumentsProvider.canBrowse(Paths.get("/")))
        for (child in listOf("Android/data", "Android/obb", "Android/sandbox")) {
            val restricted = path(File(Environment.getExternalStorageDirectory(), child))
            assertFalse(FileDocumentsProvider.canBrowse(restricted))
            assertFalse(FileDocumentsProvider.canSelect(restricted, true))
            expectNotFound { FileDocumentsProvider.documentUri(restricted) }
        }
    }

    @Test
    fun childMetadataHonorsProjectionAndCancellationStopsOpen() {
        val fileId = provider.createDocument(directoryId, "text/plain", "note.txt")
        provider.queryChildDocuments(directoryId, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE), sortOrder = null).use {
            assertEquals(2, it.columnCount)
            assertTrue(it.moveToFirst())
            assertEquals(fileId, it.getString(0))
            assertEquals("text/plain", it.getString(1))
            assertFalse(it.moveToNext())
        }
        expectNotFound { provider.openDocument(fileId, "r", CancellationSignal().apply { cancel() }) }
        assertNotNull(FileDocumentsProvider.pathForUri(ownUri(fileId)))
    }

    private fun newProvider() = FileDocumentsProvider().apply {
        attachInfo(this@FileDocumentsProviderTest.context, ProviderInfo().apply {
            authority = FileDocumentsProvider.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
    }

    private fun path(file: File): Path = Paths.get(file.canonicalPath)

    private fun id(path: Path): String = DocumentsContract.getDocumentId(FileDocumentsProvider.documentUri(path))

    private fun ownUri(id: String): Uri = DocumentsContract.buildDocumentUri(FileDocumentsProvider.AUTHORITY, id)

    private fun expectNotFound(block: () -> Any?) {
        try {
            block()
            fail("Expected FileNotFoundException")
        } catch (_: FileNotFoundException) {
        }
    }
}
