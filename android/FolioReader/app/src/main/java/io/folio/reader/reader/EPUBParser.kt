package io.folio.reader.reader

import io.folio.reader.models.LocalEPUBBook
import io.folio.reader.models.LocalEPUBChapter
import io.folio.reader.models.LocalTOCItem
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.zip.ZipInputStream
import kotlin.math.max

class EPUBParserException(message: String) : IOException(message)

object EPUBParser {

    fun prepareExtractedEPUB(bookID: Long, epubFile: File, destinationDir: File): LocalEPUBBook {
        val markerFile = File(destinationDir, ".folio_extracted")
        if (!markerFile.exists()) {
            if (destinationDir.exists()) {
                destinationDir.deleteRecursively()
            }
            destinationDir.mkdirs()
            unzipSafely(epubFile, destinationDir)
            markerFile.writeText("ok")
        }

        // 1. Parse META-INF/container.xml to locate OPF package document
        val containerFile = File(destinationDir, "META-INF/container.xml")
        if (!containerFile.exists()) {
            throw EPUBParserException("Invalid EPUB: missing META-INF/container.xml")
        }
        val opfRelPath = parseContainerRootfile(containerFile)
            ?: throw EPUBParserException("Invalid EPUB: could not locate OPF package document")

        val opfFile = File(destinationDir, decodePath(opfRelPath))
        if (!opfFile.exists()) {
            throw EPUBParserException("Invalid EPUB: OPF file not found ($opfRelPath)")
        }
        val opfBaseDir = opfFile.parentFile ?: destinationDir

        // 2. Parse OPF manifest + spine
        val opf = parseOPF(opfFile)
        if (opf.spineIDRefs.isEmpty()) {
            throw EPUBParserException("This EPUB has no readable chapters in its spine")
        }

        data class RawChapter(val href: String, val file: File, val size: Long)
        val rawChapters = mutableListOf<RawChapter>()
        val hrefToSpine = mutableMapOf<String, Int>()

        for (idref in opf.spineIDRefs) {
            val item = opf.manifest[idref] ?: continue
            val cleanHref = decodePath(item.href)
            val file = File(opfBaseDir, cleanHref)
            if (!file.exists() || !file.isFile) continue
            val idx = rawChapters.size
            rawChapters.add(RawChapter(href = item.href, file = file, size = max(256L, file.length())))
            hrefToSpine[item.href] = idx
            hrefToSpine[cleanHref] = idx
        }

        if (rawChapters.isEmpty()) {
            throw EPUBParserException("This EPUB has no readable chapters in its spine")
        }

        // 3. Parse TOC (EPUB3 nav first, NCX fallback)
        var tocItems = mutableListOf<LocalTOCItem>()
        opf.navItem?.let { navItem ->
            val navFile = File(opfBaseDir, decodePath(navItem.href))
            if (navFile.exists()) {
                tocItems.addAll(
                    parseNavTOC(navFile, navFile.parentFile ?: opfBaseDir, opfBaseDir, hrefToSpine)
                )
            }
        }
        if (tocItems.isEmpty() && opf.ncxID != null) {
            opf.manifest[opf.ncxID]?.let { ncxItem ->
                val ncxFile = File(opfBaseDir, decodePath(ncxItem.href))
                if (ncxFile.exists()) {
                    tocItems.addAll(
                        parseNCX(ncxFile, ncxFile.parentFile ?: opfBaseDir, opfBaseDir, hrefToSpine)
                    )
                }
            }
        }

        val spineTitles = mutableMapOf<Int, String>()
        for (item in tocItems) {
            spineTitles.putIfAbsent(item.spineIndex, item.title)
        }

        val totalBytes = max(1.0, rawChapters.sumOf { it.size }.toDouble())
        var running = 0.0
        val chapters = rawChapters.mapIndexed { idx, ch ->
            val startPct = running / totalBytes
            running += ch.size.toDouble()
            val endPct = running / totalBytes
            val title = spineTitles[idx] ?: "Section ${idx + 1}"
            LocalEPUBChapter(
                id = idx,
                href = ch.href,
                file = ch.file,
                title = title,
                startPct = startPct,
                endPct = endPct,
            )
        }

        if (tocItems.isEmpty()) {
            tocItems = chapters.map {
                LocalTOCItem(title = it.title, spineIndex = it.id, href = it.href)
            }.toMutableList()
        }

        return LocalEPUBBook(
            bookID = bookID,
            extractedRootDir = destinationDir,
            opfBaseDir = opfBaseDir,
            chapters = chapters,
            tocItems = tocItems,
        )
    }

    private fun unzipSafely(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zis ->
            var entry = zis.nextEntry
            val buffer = ByteArray(8192)
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalDest) && canonicalOut != destDir.canonicalPath) {
                    throw EPUBParserException("Blocked unsafe zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var read: Int
                        while (zis.read(buffer).also { read = it } != -1) {
                            fos.write(buffer, 0, read)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun decodePath(raw: String): String =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    private fun newXmlParser(file: File): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        return factory.newPullParser().apply {
            setInput(FileInputStream(file).buffered(), null)
        }
    }

    private fun localName(tag: String?): String =
        tag?.substringAfterLast(':').orEmpty()

    private fun attr(parser: XmlPullParser, name: String): String? {
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i) == name) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    private fun parseContainerRootfile(file: File): String? = runCatching {
        val parser = newXmlParser(file)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && localName(parser.name) == "rootfile") {
                val path = attr(parser, "full-path")
                if (!path.isNullOrBlank()) return@runCatching path
            }
            event = parser.next()
        }
        null
    }.getOrNull()

    private data class OPFManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String,
    )

    private data class OPFResult(
        val manifest: Map<String, OPFManifestItem>,
        val spineIDRefs: List<String>,
        val ncxID: String?,
        val navItem: OPFManifestItem?,
    )

    private fun parseOPF(file: File): OPFResult {
        val manifest = mutableMapOf<String, OPFManifestItem>()
        val spineIDRefs = mutableListOf<String>()
        var ncxID: String? = null
        var navItem: OPFManifestItem? = null

        runCatching {
            val parser = newXmlParser(file)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (localName(parser.name)) {
                        "item" -> {
                            val id = attr(parser, "id")
                            val href = attr(parser, "href")
                            if (!id.isNullOrBlank() && !href.isNullOrBlank()) {
                                val props = attr(parser, "properties").orEmpty()
                                val item = OPFManifestItem(
                                    id = id,
                                    href = href,
                                    mediaType = attr(parser, "media-type").orEmpty(),
                                    properties = props,
                                )
                                manifest[id] = item
                                if (props.split(' ').contains("nav")) {
                                    navItem = item
                                }
                            }
                        }
                        "spine" -> {
                            ncxID = attr(parser, "toc")
                        }
                        "itemref" -> {
                            attr(parser, "idref")?.takeIf { it.isNotBlank() }?.let {
                                spineIDRefs.add(it)
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return OPFResult(manifest, spineIDRefs, ncxID, navItem)
    }

    private fun parseNCX(
        file: File,
        ncxBaseDir: File,
        opfBaseDir: File,
        hrefToSpine: Map<String, Int>,
    ): List<LocalTOCItem> {
        val items = mutableListOf<LocalTOCItem>()
        runCatching {
            val parser = newXmlParser(file)
            var inNavLabel = false
            var inText = false
            val titleBuf = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (localName(parser.name)) {
                            "navLabel" -> {
                                inNavLabel = true
                                titleBuf.clear()
                            }
                            "text" -> if (inNavLabel) inText = true
                            "content" -> {
                                val src = attr(parser, "src")
                                if (!src.isNullOrBlank()) {
                                    val fileOnly = src.substringBefore('#')
                                    resolveSpine(fileOnly, ncxBaseDir, opfBaseDir, hrefToSpine)?.let { idx ->
                                        val title = titleBuf.toString().trim().ifEmpty { "Chapter ${idx + 1}" }
                                        items.add(LocalTOCItem(title = title, spineIndex = idx, href = fileOnly))
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inText) titleBuf.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        when (localName(parser.name)) {
                            "text" -> inText = false
                            "navLabel" -> inNavLabel = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return items
    }

    private fun parseNavTOC(
        file: File,
        navBaseDir: File,
        opfBaseDir: File,
        hrefToSpine: Map<String, Int>,
    ): List<LocalTOCItem> {
        val items = mutableListOf<LocalTOCItem>()
        runCatching {
            val parser = newXmlParser(file)
            var inTocNav = false
            var inLink = false
            var currentHref = ""
            val titleBuf = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val local = localName(parser.name)
                        if (local == "nav") {
                            val epubType = attr(parser, "epub:type") ?: attr(parser, "type") ?: ""
                            if (epubType.isEmpty() || epubType.contains("toc")) {
                                inTocNav = true
                            }
                        } else if (inTocNav && local == "a") {
                            val href = attr(parser, "href")
                            if (!href.isNullOrBlank()) {
                                inLink = true
                                currentHref = href
                                titleBuf.clear()
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inLink) titleBuf.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        val local = localName(parser.name)
                        if (local == "a" && inLink) {
                            inLink = false
                            val fileOnly = currentHref.substringBefore('#')
                            resolveSpine(fileOnly, navBaseDir, opfBaseDir, hrefToSpine)?.let { idx ->
                                val title = titleBuf.toString().trim().ifEmpty { "Chapter ${idx + 1}" }
                                items.add(LocalTOCItem(title = title, spineIndex = idx, href = fileOnly))
                            }
                        } else if (local == "nav") {
                            inTocNav = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return items
    }

    private fun resolveSpine(
        src: String,
        baseDir: File,
        opfBaseDir: File,
        map: Map<String, Int>,
    ): Int? {
        val decoded = decodePath(src)
        map[src]?.let { return it }
        map[decoded]?.let { return it }
        val resolved = runCatching { File(baseDir, decoded).canonicalPath }.getOrNull() ?: return null
        val opfPath = runCatching { opfBaseDir.canonicalPath }.getOrNull() ?: return null
        if (resolved.startsWith(opfPath)) {
            val rel = resolved.removePrefix(opfPath).trimStart(File.separatorChar)
                .replace(File.separatorChar, '/')
            return map[rel]
        }
        return null
    }
}
