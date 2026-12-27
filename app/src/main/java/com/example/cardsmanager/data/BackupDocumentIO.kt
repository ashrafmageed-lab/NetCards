package com.example.cardsmanager.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Bounded I/O for encrypted portable backup documents selected through Android's Storage Access Framework.
 * The selected document provider may be local storage or a cloud provider such as Google Drive.
 */
object BackupDocumentIO {
    const val MAX_BACKUP_BYTES = 14 * 1024 * 1024

    fun readEncryptedBackup(input: InputStream): String {
        val output = BoundedByteAccumulator(MAX_BACKUP_BYTES)
        val chunk = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            if (count == 0) {
                val single = input.read()
                if (single < 0) break
                output.write(single)
            } else {
                output.write(chunk, 0, count)
            }
        }
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(output.buffer, 0, output.size))
            .toString()
    }

    fun writeEncryptedBackup(output: OutputStream, encryptedJson: String) {
        val byteCount = boundedUtf8Length(encryptedJson)
        require(byteCount in 1..MAX_BACKUP_BYTES) {
            "حجم ملف النسخة الاحتياطية غير صالح"
        }
        val bytes = encryptedJson.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size == byteCount) { "تعذر حساب حجم النسخة الاحتياطية بدقة" }
        output.write(bytes)
        output.flush()
    }

    private fun boundedUtf8Length(value: String): Int {
        var total = 0
        var index = 0
        while (index < value.length) {
            val current = value[index]
            val count = when {
                current.code <= 0x7F -> 1
                current.code <= 0x7FF -> 2
                Character.isHighSurrogate(current) -> {
                    require(index + 1 < value.length && Character.isLowSurrogate(value[index + 1])) {
                        "محتوى النسخة يحتوي نص UTF-8 غير صالح"
                    }
                    index++
                    4
                }
                Character.isLowSurrogate(current) -> throw IllegalArgumentException(
                    "محتوى النسخة يحتوي نص UTF-8 غير صالح"
                )
                else -> 3
            }
            if (total > MAX_BACKUP_BYTES - count) return MAX_BACKUP_BYTES + 1
            total += count
            index++
        }
        return total
    }

    private class BoundedByteAccumulator(private val maximum: Int) {
        var buffer: ByteArray = ByteArray(8 * 1024)
            private set
        var size: Int = 0
            private set

        fun write(value: Int) {
            ensureCapacity(1)
            buffer[size++] = value.toByte()
        }

        fun write(source: ByteArray, offset: Int, length: Int) {
            require(length <= maximum - size) {
                "حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح"
            }
            ensureCapacity(length)
            source.copyInto(buffer, size, offset, offset + length)
            size += length
        }

        private fun ensureCapacity(additional: Int) {
            require(additional <= maximum - size) {
                "حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح"
            }
            val required = size + additional
            if (required <= buffer.size) return
            var capacity = buffer.size
            while (capacity < required) {
                capacity = minOf(maximum, maxOf(capacity * 2, required))
            }
            buffer = buffer.copyOf(capacity)
        }
    }
}
