package io.legado.app.help.config

import com.google.gson.Gson
import io.legado.app.data.entities.Book
import org.junit.Assert.*
import org.junit.Test

class PerBookReadConfigTest {
    private val gson = Gson()

    @Test fun oldConfigGetsIndependentDefaults() {
        val first = gson.fromJson("{\"reverseToc\":true}", Book.ReadConfig::class.java)
        val second = gson.fromJson("{}", Book.ReadConfig::class.java)
        assertEquals("", first.changeSourceGroup)
        assertFalse(first.mangaSuperResolution)
        first.changeSourceGroup = "漫画"
        first.mangaSuperResolution = true
        assertEquals("", second.changeSourceGroup)
        assertFalse(second.mangaSuperResolution)
        assertTrue(first.reverseToc)
    }

    @Test fun bookSettingsSurviveJsonBackupAndSourceChange() {
        val config = Book.ReadConfig(changeSourceGroup = "轻小说", mangaSuperResolution = true)
        val restored = gson.fromJson(gson.toJson(config), Book.ReadConfig::class.java)
        assertEquals("轻小说", restored.changeSourceGroup)
        assertTrue(restored.mangaSuperResolution)
        val oldBook = Book(bookUrl = "old", readConfig = restored)
        val newBook = Book(bookUrl = "new")
        oldBook.migrateTo(newBook, emptyList())
        assertEquals("轻小说", newBook.config.changeSourceGroup)
        assertTrue(newBook.config.mangaSuperResolution)
    }
}
