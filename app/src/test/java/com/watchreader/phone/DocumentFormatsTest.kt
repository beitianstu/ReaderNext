package com.watchreader.phone

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.StringWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentFormatsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun epubUsesSpineOrderPreservesParagraphsAndSkipsActiveContent() {
        val file = sampleEpub()
        val out = StringWriter()
        EpubText.convert(file, out)
        assertEquals("第1章 开始\n甲乙丙 & 丁\n下一行\n\nChapter II\n第二段\n\n", out.toString())
        val index = temp.newFolder()
        var conversions = 0
        val first = EpubText.cachedFile(file, index) { conversions++ }
        val second = EpubText.cachedFile(file, index) { conversions++ }
        assertEquals(first, second)
        assertEquals(1, conversions)
        assertTrue(first.readText().contains("甲乙丙"))
    }

    @Test fun importRetainsExtensionsAndRejectsBrokenHeadersWithoutLeavingFiles() {
        val dir = temp.newFolder()
        assertEquals("我的书.EPUB", LibraryFiles.safeName("../我的书.EPUB", "application/octet-stream"))
        assertEquals("稿件.pdf", LibraryFiles.safeName("稿件", "application/pdf"))
        assertEquals(96, LibraryFiles.safeName("长".repeat(120) + ".epub").length)
        val epub = sampleEpub()
        assertEquals("书.epub", epub.inputStream().use { LibraryFiles.importFrom(it, dir, "书.epub") })
        assertThrows(IOException::class.java) {
            LibraryFiles.importFrom(ByteArrayInputStream("not a PDF".toByteArray()), dir, "坏.pdf")
        }
        assertEquals(listOf("书.epub"), dir.list()?.toList())
    }

    @Test fun epubReferencesStayInsideTheArchive() {
        assertEquals("Text/我的书.xhtml", EpubText.localPath("OPS/content.opf", "../Text/%E6%88%91%E7%9A%84%E4%B9%A6.xhtml#n"))
        assertNull(EpubText.localPath("OPS/content.opf", "%2e%2e/%2e%2e/external"))
        assertNull(EpubText.localPath("OPS/content.opf", "https://example.com/book"))
        assertNull(EpubText.localPath("OPS/content.opf", "//example.com/book"))
    }

    private fun sampleEpub(): File = temp.newFile().apply {
        val entries = mapOf(
            "META-INF/container.xml" to """<ocf:container xmlns:ocf="urn:oasis:names:tc:opendocument:xmlns:container"><ocf:rootfiles><ocf:rootfile full-path="OPS/content.opf"/></ocf:rootfiles></ocf:container>""",
            "OPS/content.opf" to """<package><manifest>
                <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>
                <item id="a" href="a%20file.xhtml" media-type="text/html"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="a"/><itemref idref="nav" linear="no"/><itemref idref="b"/></spine></package>""",
            "OPS/a file.xhtml" to "<html><body><h1>开始</h1><p>甲<strong>乙</strong>丙 &amp; 丁<br/>下一行</p><script>不要读</script></body></html>",
            "OPS/b.xhtml" to "<html><body><h2>Chapter II</h2><div>第二段</div></body></html>",
            "OPS/nav.xhtml" to "<html><body><p>不要读</p></body></html>",
        )
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, body) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}
