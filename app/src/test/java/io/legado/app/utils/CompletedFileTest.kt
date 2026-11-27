package io.legado.app.utils

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CompletedFileTest {
    private fun withDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("completed-file-test").toFile()
        try { block(directory) } finally { directory.deleteRecursively() }
    }

    @Test fun successfulWritePublishesCompleteFileAndLeavesNoTemporaryFile() = withDirectory { dir ->
        val file = File(dir, "image.jpg")
        CompletedFile.write(file) { it.write("complete".toByteArray()) }
        assertEquals("complete", file.readText())
        assertEquals(listOf("image.jpg"), dir.list()!!.toList())
    }

    @Test fun failedWriteDoesNotPublishPartialFile() = withDirectory { dir ->
        val file = File(dir, "backup.zip")
        try {
            CompletedFile.write(file) { it.write(byteArrayOf(1, 2)); throw IOException("full disk") }
            fail("failure expected")
        } catch (_: IOException) { }
        assertFalse(file.exists())
        assertEquals(0, dir.list()!!.size)
    }

    @Test fun failedReplacementPreservesPreviousFile() = withDirectory { dir ->
        val file = File(dir, "image.jpg").apply { writeText("previous") }
        try {
            CompletedFile.write(file) { it.write("partial".toByteArray()); throw IOException("interrupted") }
            fail("failure expected")
        } catch (_: IOException) { }
        assertEquals("previous", file.readText())
        assertEquals(listOf("image.jpg"), dir.list()!!.toList())
    }
    @Test fun completedReplacementPublishesNewContent() = withDirectory { dir ->
        val file = File(dir, "image.jpg").apply { writeText("previous") }
        CompletedFile.write(file) { it.write("new".toByteArray()) }
        assertEquals("new", file.readText())
        assertEquals(1, dir.list()!!.size)
    }

    @Test fun failedValidationPreservesPreviousFile() = withDirectory { dir ->
        val file = File(dir, "image.jpg").apply { writeText("previous") }
        try {
            CompletedFile.write(file, validate = { temporary ->
                assertEquals("invalid", temporary.readText())
                assertEquals("previous", file.readText())
                throw IOException("invalid image")
            }) { it.write("invalid".toByteArray()) }
            fail("validation failure expected")
        } catch (_: IOException) { }
        assertEquals("previous", file.readText())
        assertEquals(listOf("image.jpg"), dir.list()!!.toList())
    }
}
