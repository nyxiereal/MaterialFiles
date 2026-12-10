package me.zhanghai.android.files.filelist

import java8.nio.file.FileAlreadyExistsException
import me.zhanghai.android.files.util.asFileNameOrNull

internal fun <T> createUniquePickerFile(name: String, create: (String) -> T): T {
    require(isValidPickerFileName(name))
    val fileName = requireNotNull(name.asFileNameOrNull())
    val extensions = fileName.extensions
    val baseName = if (fileName.baseName.isEmpty()) name else fileName.baseName
    val suffix = if (fileName.baseName.isNotEmpty() && extensions.isNotEmpty()) {
        ".$extensions"
    } else {
        ""
    }
    var count = 0
    while (true) {
        val candidate = if (count == 0) name else "$baseName ($count)$suffix"
        try {
            return create(candidate)
        } catch (e: FileAlreadyExistsException) {
            check(count < Int.MAX_VALUE)
            ++count
        }
    }
}

internal fun isValidPickerFileName(name: String): Boolean =
    name.asFileNameOrNull() != null && name != "." && name != ".." &&
        name.none { it == '\\' || it.code < 32 || it.code == 127 }
