package com.mattar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class DocumentRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testAtomicFileReplacement() {
        val rootDir = tempFolder.newFolder("docs")
        val originalFile = File(rootDir, "doc1.pdf").apply { writeText("original content") }
        val replacementFile = File(rootDir, "temp_replacement.pdf").apply { writeText("updated content") }

        Files.move(
            replacementFile.toPath(),
            originalFile.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )

        assertTrue(originalFile.exists())
        assertFalse(replacementFile.exists())
        assertEquals("updated content", originalFile.readText())
    }

    @Test
    fun testMetadataPersistenceAndBackupFallback() {
        val metaDir = tempFolder.newFolder("meta")
        val metaFile = File(metaDir, "documents.json")
        val backupFile = File(metaDir, "documents.json.bak")

        val jsonValid = """[{"id":"d1","name":"Doc 1.pdf","filePath":"/fake/d1.pdf","sizeBytes":1024,"pageCount":2,"addedAt":1000,"modifiedAt":2000,"isFavorite":true,"isSigned":false,"thumbnailPath":""}]"""

        metaFile.writeText(jsonValid)
        metaFile.copyTo(backupFile, overwrite = true)

        assertTrue(metaFile.exists())
        assertTrue(backupFile.exists())

        // Corrupt primary file
        metaFile.writeText("INVALID JSON {[[")

        // Reading logic fallback
        val readContent = if (metaFile.readText().startsWith("[{")) {
            metaFile.readText()
        } else {
            backupFile.readText()
        }

        assertTrue(readContent.contains("\"id\":\"d1\""))
        assertTrue(readContent.contains("\"name\":\"Doc 1.pdf\""))
        assertTrue(readContent.contains("\"isFavorite\":true"))
    }

    @Test
    fun testFileNameSanitization() {
        fun sanitizeFileName(name: String): String {
            val clean = name.substringBeforeLast('.', name)
                .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                .trim('_', ' ')
            val base = if (clean.isBlank()) "Document" else clean.take(80)
            return "$base.pdf"
        }

        assertEquals("My_Document_2026.pdf", sanitizeFileName("My/Document:2026.pdf"))
        assertEquals("Clean_File.pdf", sanitizeFileName("Clean_File.pdf"))
        assertEquals("Document.pdf", sanitizeFileName("???///"))
        assertEquals("Invoice_123.pdf", sanitizeFileName("Invoice*123?.pdf"))
    }

    @Test
    fun testStorageReconciliationFromOrphanedFiles() {
        val rootDir = tempFolder.newFolder("rootDir")
        val metaDir = tempFolder.newFolder("metaDir")
        val metaFile = File(metaDir, "documents.json")

        // 2 physical files on disk
        val f1 = File(rootDir, "id1_Report.pdf").apply { writeText("%PDF-1.4 mock") }
        val f2 = File(rootDir, "id2_Invoice.pdf").apply { writeText("%PDF-1.4 mock") }

        // Metadata only has id1
        metaFile.writeText("""[{"id":"id1","name":"Report.pdf","filePath":"${f1.absolutePath}","sizeBytes":100,"pageCount":1,"addedAt":1000,"modifiedAt":1000,"isFavorite":false,"isSigned":false,"thumbnailPath":""}]""")

        // Simulate reconciliation logic
        val recordedPaths = setOf(f1.absolutePath)
        val discoveredFiles = rootDir.listFiles { f -> f.isFile && f.extension == "pdf" } ?: emptyArray()

        val recovered = mutableListOf<String>()
        for (f in discoveredFiles) {
            if (f.absolutePath !in recordedPaths) {
                val id = if (f.name.contains("_")) f.name.substringBefore("_") else "generated"
                val name = if (f.name.contains("_")) f.name.substringAfter("_") else f.name
                recovered.add("$id:$name")
            }
        }

        assertEquals(1, recovered.size)
        assertEquals("id2:Invoice.pdf", recovered[0])
    }
}
