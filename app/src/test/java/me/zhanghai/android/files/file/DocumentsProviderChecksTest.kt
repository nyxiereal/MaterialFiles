package me.zhanghai.android.files.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.UUID

class DocumentsProviderChecksTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun namesRejectTraversalAndBothPathSeparators() {
        for (name in listOf("", ".", "..", "../private", "/data", "a/b", "a\\b", "a\u0000b", "a\nb")) {
            assertFalse(name, DocumentsProviderChecks.isValidName(name))
        }
        for (name in listOf("photo.jpg", ".nomedia", "a..b", "a%2Fb", "日本語.txt")) {
            assertTrue(name, DocumentsProviderChecks.isValidName(name))
        }
    }

    @Test
    fun idsAcceptOnlyOpaqueUuidValues() {
        assertTrue(DocumentsProviderChecks.isValidId(UUID.randomUUID().toString()))
        for (id in listOf("", "../private", "file:///data/private", "primary:Download", "a/b",
            "00000000-0000-0000-0000-000000000000/..")) {
            assertFalse(id, DocumentsProviderChecks.isValidId(id))
        }
    }

    @Test
    fun canonicalContainmentRejectsSiblingPrefixesAndTraversal() {
        val root = temporaryFolder.newFolder("shared")
        val sibling = temporaryFolder.newFolder("shared-private")
        assertNull(DocumentsProviderChecks.relativeSegments(sibling, root))
        assertNull(DocumentsProviderChecks.relativeSegments(File(root, "../shared-private"), root))
        assertEquals(emptyList<String>(), DocumentsProviderChecks.relativeSegments(root, root))
        assertEquals(listOf("Pictures", "photo.jpg"),
            DocumentsProviderChecks.relativeSegments(File(root, "Pictures/photo.jpg"), root))
    }

    @Test
    fun canonicalContainmentRejectsSymlinkEscapes() {
        val root = temporaryFolder.newFolder("shared")
        val privateDirectory = temporaryFolder.newFolder("private")
        val link = File(root, "link")
        Files.createSymbolicLink(link.toPath(), privateDirectory.toPath())
        assertNull(DocumentsProviderChecks.relativeSegments(File(link, "secret.txt"), root))
    }

    @Test
    fun canonicalContainmentResolvesAliasesInsideSharedStorage() {
        val root = temporaryFolder.newFolder("shared")
        val pictures = File(root, "Pictures").apply { mkdir() }
        val link = File(root, "alias")
        Files.createSymbolicLink(link.toPath(), pictures.toPath())
        assertEquals(listOf("Pictures", "photo.jpg"),
            DocumentsProviderChecks.relativeSegments(File(link, "photo.jpg"), root))
    }

    @Test
    fun privateAndroidDirectoriesAreBlockedByWholeSegment() {
        for (directory in listOf("data", "obb", "sandbox", "DATA")) {
            assertTrue(DocumentsProviderChecks.isRestricted(listOf("Android", directory)))
            assertTrue(DocumentsProviderChecks.isRestricted(listOf("android", directory, "package")))
        }
        for (relative in listOf(listOf("Android"), listOf("Android", "media"),
            listOf("Android", "database"), listOf("Pictures", "Android", "data"))) {
            assertFalse(DocumentsProviderChecks.isRestricted(relative))
        }
    }

    @Test
    fun rootsDownloadAndAndroidCannotBeSelectedAsLocalTrees() {
        for (relative in listOf(emptyList(), listOf("Download"), listOf("DOWNLOAD"), listOf("Android"))) {
            assertTrue(DocumentsProviderChecks.blocksLocalTree(relative))
        }
        for (relative in listOf(listOf("Downloads"), listOf("Download", "child"), listOf("Android", "media"))) {
            assertFalse(DocumentsProviderChecks.blocksLocalTree(relative))
        }
    }
}
