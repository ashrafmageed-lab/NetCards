package com.example.cardsmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BackupDocumentIOTest {
    @Test
    fun readEncryptedBackup_preservesUtf8JsonExactly() {
        val source = """{"format":"netcards-encrypted-backup","ciphertext":"abc"}"""
        assertEquals(
            source,
            BackupDocumentIO.readEncryptedBackup(ByteArrayInputStream(source.toByteArray(Charsets.UTF_8)))
        )
    }

    @Test
    fun readEncryptedBackup_rejectsOversizedDocument() {
        val source = ByteArray(BackupDocumentIO.MAX_BACKUP_BYTES + 1) { 'x'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            BackupDocumentIO.readEncryptedBackup(ByteArrayInputStream(source))
        }
    }

    @Test
    fun writeEncryptedBackup_writesExactEncryptedDocument() {
        val source = """{"format":"netcards-encrypted-backup","ciphertext":"abc"}"""
        val output = ByteArrayOutputStream()
        BackupDocumentIO.writeEncryptedBackup(output, source)
        assertEquals(source, output.toString("UTF-8"))
    }

    @Test
    fun writeEncryptedBackup_rejectsEmptyDocument() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupDocumentIO.writeEncryptedBackup(ByteArrayOutputStream(), "")
        }
    }
}
