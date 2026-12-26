package com.example.cardsmanager.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

object TextFiles {
    private const val MAX_IMPORT_BYTES = 10 * 1024 * 1024
    private const val READ_BUFFER_BYTES = 8 * 1024

    fun readTextFromUri(context: Context, uri: Uri): String {
        val bytes = ByteArrayOutputStream()
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            val buffer = ByteArray(READ_BUFFER_BYTES)
            var total = 0
            while (true) {
                val count = inputStream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_IMPORT_BYTES) {
                    "حجم ملف الاستيراد يتجاوز الحد المسموح (10 ميجابايت)"
                }
                bytes.write(buffer, 0, count)
            }
        } ?: throw IllegalArgumentException("تعذر فتح ملف الاستيراد")

        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }
}
