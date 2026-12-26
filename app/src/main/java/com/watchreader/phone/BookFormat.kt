package com.watchreader.phone

import com.watchreader.Book
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

internal enum class BookFormat(val extension: String, val minExclusive: Long) {
    TXT("txt", 512L), EPUB("epub", 0L), PDF("pdf", 0L);

    fun checkHeader(file: File) {
        when (this) {
            TXT -> Unit
            PDF -> {
                val header = file.inputStream().use { it.readAtMost(1024) }.toString(Charsets.ISO_8859_1)
                if (!header.contains("%PDF-")) throw IOException("文件不是有效的 PDF")
            }
            EPUB -> try {
                ZipFile(file).use { zip ->
                    if (zip.getEntry("META-INF/container.xml") == null) throw IOException("缺少 EPUB 容器")
                }
            } catch (e: IOException) {
                throw IOException("文件不是有效的 EPUB", e)
            }
        }
    }

    companion object {
        fun fromName(name: String): BookFormat? = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "txt", "text" -> TXT
            "epub" -> EPUB
            "pdf" -> PDF
            else -> null
        }

        fun fromMime(mime: String?): BookFormat? = when (mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
            "text/plain" -> TXT
            "application/epub+zip" -> EPUB
            "application/pdf" -> PDF
            else -> null
        }
    }
}

internal object PdfProgress {
    private fun base(file: File) = "pdf." + Book.cacheId(file) + "." + file.length() + "." + file.lastModified()
    fun pageKey(file: File) = base(file) + ".page"
    fun percentKey(file: File) = base(file) + ".percent"
}
/** Android 10 compatible bounded read, independent of JDK InputStream default methods. */
internal fun java.io.InputStream.readAtMost(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(minOf(limit, 8192))
    while (output.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (read < 0) break
        if (read > 0) output.write(buffer, 0, read)
    }
    return output.toByteArray()
}
