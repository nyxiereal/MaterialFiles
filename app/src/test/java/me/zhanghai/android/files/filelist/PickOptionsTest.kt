package me.zhanghai.android.files.filelist

import android.content.Intent
import android.provider.DocumentsContract
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickOptionsTest {
    @Test
    fun getContentHasOnlyTemporaryReadAccess() {
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, options(readOnly = true).resultGrantFlags(true))
    }

    @Test
    fun documentsArePersistableAndNeverPrefixGrants() {
        val flags = options().resultGrantFlags(true)
        assertTrue(flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertTrue(flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertEquals(0, flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    @Test
    fun readOnlyTreeHasPersistablePrefixReadAccess() {
        val flags = options(PickOptions.Mode.OPEN_DIRECTORY).resultGrantFlags(false)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            flags
        )
    }

    @Test
    fun internalContractsNeverOfferPersistableOrPrefixGrants() {
        val flags = options(PickOptions.Mode.OPEN_DIRECTORY, internal = true).resultGrantFlags(true)
        assertEquals(0, flags and (Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
    }

    @Test
    fun filtersFilesByMimeAndDirectoriesByPickerMode() {
        val fileOptions = options(mimeTypes = listOf("image/*".asMimeType(), MimeType.TEXT_PLAIN))
        assertTrue(fileOptions.accepts("image/png".asMimeType(), false))
        assertTrue(fileOptions.accepts(MimeType.TEXT_PLAIN, false))
        assertFalse(fileOptions.accepts(MimeType.PDF, false))
        assertFalse(fileOptions.accepts(MimeType.DIRECTORY, true))
        assertTrue(options(PickOptions.Mode.OPEN_DIRECTORY).accepts(MimeType.DIRECTORY, true))
    }

    @Test
    fun openableCategoryExcludesVirtualDocuments() {
        val flags = DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT
        assertFalse(options().accepts(MimeType.TEXT_PLAIN, false, flags))
        assertTrue(options(openable = false).accepts(MimeType.TEXT_PLAIN, false, flags))
    }

    private fun options(
        mode: PickOptions.Mode = PickOptions.Mode.OPEN_FILE,
        readOnly: Boolean = false,
        internal: Boolean = false,
        mimeTypes: List<MimeType> = listOf(MimeType.ANY),
        openable: Boolean = true
    ) = PickOptions(mode, null, readOnly, mimeTypes, false, false, internal, openableOnly = openable)
}
