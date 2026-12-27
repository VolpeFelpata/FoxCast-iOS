package com.foxcast.app

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

object SubtitleHelper {

    fun loadAsVttFromUri(context: Context, uri: Uri): String? {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val isZip = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

        val rawText = if (isZip) {
            extractSubtitleFromZip(bytes) ?: return null
        } else {
            decodeSmart(bytes)
        }
        return toWebVtt(rawText)
    }

    private fun extractSubtitleFromZip(zipBytes: ByteArray): String? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase()
                if (!entry.isDirectory && (name.endsWith(".srt") || name.endsWith(".vtt"))) {
                    return decodeSmart(zis.readBytes())
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    fun decodeSmart(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) {
            String(bytes, Charset.forName("windows-1252"))
        } else {
            utf8.removePrefix("\uFEFF")
        }
    }

    fun toWebVtt(input: String): String {
        val normalized = input.replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.startsWith("WEBVTT")) return normalized

        // Converte i timestamp SRT (00:00:01,500) in VTT (00:00:01.500)
        val body = normalized.replace(Regex("(\\d{2}:\\d{2}:\\d{2}),(\\d{3})"), "$1.$2")
        return "WEBVTT\n\n$body"
    }
}
