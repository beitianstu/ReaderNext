package com.watchreader.phone

import com.watchreader.Book
import com.watchreader.Chapters
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.select.NodeVisitor
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.Writer
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

/** Extract local prose in EPUB spine order; never fetch resources or execute book scripts. */
internal object EpubText {
    private const val MAX_PART = 4 * 1024 * 1024
    private const val MAX_SPINE = 4096
    private const val MAX_TEXT = 8 * 1024 * 1024

    @Synchronized
    fun cachedFile(source: File, indexDir: File, onConvert: () -> Unit): File {
        val root = File(indexDir, "epub").also { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("无法创建 EPUB 缓存") }
        val prefix = Book.cacheId(source) + "-"
        val name = prefix + "v1-${source.length()}-${source.lastModified()}.txt"
        val dest = File(root, name)
        if (dest.isFile && dest.length() > 0) return dest
        onConvert()
        val temp = File.createTempFile("epub-", ".part", root)
        try {
            temp.bufferedWriter(Charsets.UTF_8).use { convert(source, it) }
            checkInterrupted()
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            root.listFiles()?.filter { it.name.startsWith(prefix) && it != dest }?.forEach { outdated ->
                File(indexDir, Book.cacheId(outdated) + ".idx").delete()
                outdated.delete()
            }
            return dest
        } finally {
            temp.delete()
        }
    }

    internal fun convert(source: File, output: Writer) {
        ZipFile(source).use { zip ->
            val container = xml(zip, "META-INF/container.xml")
            val packagePath = localPath("", container.tags("rootfile").firstOrNull()?.attr("full-path").orEmpty())
                ?: throw IOException("EPUB 缺少书籍清单")
            val opf = xml(zip, packagePath)
            val manifest = opf.tags("manifest").firstOrNull() ?: throw IOException("EPUB 缺少资源清单")
            val spine = opf.tags("spine").firstOrNull() ?: throw IOException("EPUB 缺少阅读顺序")
            val items = manifest.children().filter { it.normalName().substringAfterLast(':') == "item" }
                .associateBy { it.attr("id") }
            val sequence = spine.children().filter { it.normalName().substringAfterLast(':') == "itemref" }
            if (sequence.size > MAX_SPINE) throw IOException("EPUB 章节数超过支持上限")
            var written = 0
            var inputBytes = 0L
            var section = 0
            for (ref in sequence) {
                checkInterrupted()
                if (ref.attr("linear") == "no") continue
                val item = items[ref.attr("idref")] ?: continue
                if (item.attr("media-type") !in setOf("application/xhtml+xml", "text/html")) continue
                val path = localPath(packagePath, item.attr("href")) ?: continue
                val data = member(zip, path)
                inputBytes += data.size
                if (inputBytes > 48L * 1024 * 1024) throw IOException("EPUB 文本资源过大")
                val doc = Jsoup.parse(data.inputStream(), null, "")
                val body = doc.body()
                body.select("script,style,noscript,svg,math,iframe,object,rt,rp").remove()
                val lines = prose(body)
                if (lines.isEmpty()) continue
                val firstHeading = lines.first().takeIf { it.heading }
                val firstTitle = (firstHeading?.text ?: doc.title().trim()).take(64)
                val number = ++section
                val title = if (Chapters.scan(firstTitle).isNotEmpty()) firstTitle else
                    "第${number}章" + firstTitle.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                fun writeLine(text: String) {
                    written += text.length + 1
                    if (written > MAX_TEXT) throw IOException("EPUB 正文超过支持上限")
                    output.write(text)
                    output.write("\n")
                }
                writeLine(title.take(64).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it })
                lines.drop(if (firstHeading != null) 1 else 0).forEach { writeLine(it.text) }
                writeLine("")
            }
            if (section == 0) throw IOException("EPUB 没有可读文字；暂不支持图片版或加密 EPUB")
        }
    }

    private data class Line(val text: String, val heading: Boolean)
    private val blocks = setOf("p", "div", "section", "article", "li", "blockquote", "pre", "tr")
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val spaces = Regex("[\\s\\u00a0]+")

    private fun prose(body: Element): List<Line> {
        val result = ArrayList<Line>()
        val line = StringBuilder()
        var inHeading = false
        fun flush() {
            val text = spaces.replace(line, " ").trim()
            if (text.isNotEmpty()) result += Line(text, inHeading)
            line.setLength(0)
        }
        body.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> line.append(node.wholeText)
                    is Element -> {
                        val tag = node.normalName()
                        if (tag in blocks || tag in headings || tag == "br") flush()
                        if (tag in headings) inHeading = true
                    }
                }
            }
            override fun tail(node: Node, depth: Int) {
                if (node !is Element) return
                val tag = node.normalName()
                if (tag in blocks || tag in headings) flush()
                if (tag in headings) inHeading = false
            }
        })
        flush()
        return result
    }

    private fun Element.tags(name: String) =
        getAllElements().filter { it.normalName().substringAfterLast(':') == name }

    private fun xml(zip: ZipFile, path: String) =
        Jsoup.parse(member(zip, path).inputStream(), null, "", Parser.xmlParser())

    private fun member(zip: ZipFile, path: String): ByteArray {
        val entry = zip.getEntry(path) ?: throw IOException("EPUB 缺少阅读资源")
        if (entry.isDirectory || entry.size > MAX_PART) throw IOException("EPUB 单个资源过大或不可读")
        return zip.getInputStream(entry).use {
            it.readAtMost(MAX_PART + 1).also { bytes ->
                if (bytes.size > MAX_PART) throw IOException("EPUB 单个资源过大")
            }
        }
    }

    internal fun localPath(baseFile: String, href: String): String? {
        if (href.isBlank()) return null
        val ref = runCatching { URI(href) }.getOrNull() ?: return null
        if (ref.isAbsolute || ref.rawAuthority != null || ref.rawQuery != null) return null
        val path = ref.path ?: return null
        if (path.isEmpty() || path.startsWith('/') || '\\' in path || path.any { it.code < 32 }) return null
        val parts = ArrayDeque<String>()
        for (part in (baseFile.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.plus('/').orEmpty() + path).split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeLast()
                else -> parts.addLast(part)
            }
        }
        return parts.joinToString("/").ifEmpty { null }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("EPUB 导入已取消")
    }
}
