package com.nullsora.latticeui.client.support

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission

/** Restricts the real file, verifies write denial, and restores its exact original permissions. */
internal fun <T> withReadOnlyFile(file: Path, action: () -> T): T {
    val restrict: () -> Unit
    val restore: () -> Unit
    val posix = Files.getFileAttributeView(file, PosixFileAttributeView::class.java)
    if (posix != null) {
        // Linux may also expose DOS attributes without enforcing DOS read-only on writes.
        val original = posix.readAttributes().permissions()
        val readOnly = original - setOf(PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)
        restrict = { posix.setPermissions(readOnly) }
        restore = { posix.setPermissions(original) }
    } else {
        val dos = requireNotNull(Files.getFileAttributeView(file, DosFileAttributeView::class.java)) {
            "Read-only fixture requires POSIX permissions or DOS attributes: $file"
        }
        val original = dos.readAttributes().isReadOnly
        restrict = { dos.setReadOnly(true) }
        restore = { dos.setReadOnly(original) }
    }
    try {
        restrict()
        assertFalse(Files.isWritable(file), "Read-only fixture must not be writable: $file")
        assertThrows(IOException::class.java, {
            FileChannel.open(file, StandardOpenOption.WRITE).use { }
        }, "Read-only fixture must reject an actual writable channel: $file")
        return action()
    } finally {
        restore()
    }
}
