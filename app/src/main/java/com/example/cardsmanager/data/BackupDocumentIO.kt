package com.example.cardsmanager.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Bounded I/O for encrypted portable backup documents selected through Android's Storage Access Framework.
 * The selected document provider may be local storage or a cloud provider such as Google Drive.
 */
object BackupDocumentIO {
    const val MAX_BACKUP_BYTES = 14 * 1024 * 1024

    fun readEncryptedBackup(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_BACKUP_BYTES) { "حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح" }
            output.write(buffer, 0, count)
        }
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(output.toByteArray()))
            .toString()
    }

    fun writeEncryptedBackup(output: OutputStream, encryptedJson: String) {
        val bytes = encryptedJson.toByteArray(StandardCharsets.UTF_8)
        require(bytes.isNotEmpty() && bytes.size <= MAX_BACKUP_BYTES) {
            "حجم ملف النسخة الاحتياطية غير صالح"
        }
        output.write(bytes)
        output.flush()
    }
}
