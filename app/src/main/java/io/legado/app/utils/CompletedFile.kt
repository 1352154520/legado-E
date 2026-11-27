package io.legado.app.utils

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publish only a fully written file, preserving the previous file on failure. */
object CompletedFile {
    fun write(target: File, validate: (File) -> Unit = {}, writer: (OutputStream) -> Unit) {
        val parent = target.absoluteFile.parentFile ?: throw IOException("Missing parent directory")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Cannot create $parent")
        }
        val temporary = File.createTempFile("completed-", ".partial", parent)
        try {
            FileOutputStream(temporary).use(writer)
            validate(temporary)
            Files.move(temporary.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
