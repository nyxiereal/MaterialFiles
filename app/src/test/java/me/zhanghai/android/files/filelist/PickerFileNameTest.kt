package me.zhanghai.android.files.filelist

import java8.nio.file.FileAlreadyExistsException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PickerFileNameTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun keepsExistingFilesAndCreatesUniqueNames() {
        val original = directory.newFile("notes.txt").apply { writeText("original") }
        directory.newFile("notes (1).txt").writeText("first copy")
        val created = createUniquePickerFile("notes.txt") { name ->
            File(directory.root, name).also {
                if (!it.createNewFile()) throw FileAlreadyExistsException(it.path)
            }
        }
        assertEquals("notes (2).txt", created.name)
        assertEquals("original", original.readText())
        assertEquals("first copy", File(directory.root, "notes (1).txt").readText())
    }

    @Test
    fun preservesCompoundExtensionsAndDotFiles() {
        for ((name, duplicate) in listOf(
            "archive.tar.gz" to "archive (1).tar.gz", ".env" to ".env (1)", "notes" to "notes (1)"
        )) {
            var first = true
            assertEquals(duplicate, createUniquePickerFile(name) { candidate ->
                if (first) {
                    first = false
                    throw FileAlreadyExistsException(candidate)
                }
                candidate
            })
        }
    }

    @Test
    fun doesNotRetryPermissionOrProviderFailures() {
        var calls = 0
        assertThrows(IOException::class.java) {
            createUniquePickerFile("notes.txt") {
                ++calls
                throw IOException("Read-only provider")
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun rejectsTraversalBeforeCallingTheProvider() {
        for (name in listOf(".", "..", "../private", "/private", "bad\u0000name", "bad\nname", "bad\\name")) {
            var called = false
            assertThrows(IllegalArgumentException::class.java) {
                createUniquePickerFile(name) { called = true }
            }
            assertFalse(called)
        }
    }
}
