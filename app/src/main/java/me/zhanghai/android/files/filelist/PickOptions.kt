/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import android.provider.DocumentsContract
import me.zhanghai.android.files.file.MimeType

class PickOptions(
    val mode: Mode,
    val fileName: String?,
    val readOnly: Boolean,
    val mimeTypes: List<MimeType>,
    val localOnly: Boolean,
    val allowMultiple: Boolean,
    val isInternal: Boolean = false,
    val title: CharSequence? = null,
    val openableOnly: Boolean = true
) {
    internal fun accepts(mimeType: MimeType, isDirectory: Boolean, documentFlags: Int = 0): Boolean {
        if (openableOnly && documentFlags and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT != 0) {
            return false
        }
        return when (mode) {
            Mode.OPEN_FILE, Mode.CREATE_FILE ->
                !isDirectory && mimeTypes.any { it.match(mimeType) }
            Mode.OPEN_DIRECTORY -> isDirectory
        }
    }

    internal fun resultGrantFlags(writable: Boolean): Int {
        var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (!readOnly && writable) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (!isInternal && !readOnly) {
            flags = flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (mode == Mode.OPEN_DIRECTORY) flags = flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        }
        return flags
    }

    enum class Mode {
        OPEN_FILE,
        CREATE_FILE,
        OPEN_DIRECTORY
    }
}
