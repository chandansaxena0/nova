package com.nova.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Document Generation & File Management Engine:
 * Supports creating, previewing, listing, saving, and sharing real PDF, DOCX, XLSX, PPTX, TXT, and MD files.
 * Office Open XML (DOCX/XLSX/PPTX) builders are pure-JVM so unit tests can verify their archive structure.
 */
object DocumentGenerator {

    enum class DocFormat(val ext: String, val mime: String, val label: String) {
        PDF("pdf", "application/pdf", "PDF"),
        DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "DOCX"),
        XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "XLSX"),
        PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "PPTX"),
        TXT("txt", "text/plain", "TXT"),
        MD("md", "text/markdown", "Markdown")
    }

    data class GeneratedFile(
        val file: File,
        val format: DocFormat,
        val title: String,
        val preview: String,
        val bytesCount: Long
    )

    fun docsDir(context: Context): File = File(context.filesDir, "nova_docs").apply { mkdirs() }

    fun listGeneratedFiles(context: Context): List<File> =
        docsDir(context).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()

    fun detectFormat(raw: String): DocFormat {
        val l = raw.lowercase(Locale.ROOT)
        return when {
            l.contains("xlsx") || l.contains("excel") || l.contains("spreadsheet") -> DocFormat.XLSX
            l.contains("pptx") || l.contains("ppt") || l.contains("powerpoint") || l.contains("presentation") || l.contains("slides") -> DocFormat.PPTX
            l.contains("docx") || l.contains("word doc") || l.contains("word file") -> DocFormat.DOCX
            l.contains("markdown") || Regex("\\bmd\\b").containsMatchIn(l) -> DocFormat.MD
            l.contains("txt") || l.contains("text file") -> DocFormat.TXT
            else -> DocFormat.PDF
        }
    }

    fun generateFromTopicOrBody(
        context: Context,
        titleHint: String,
        bodyOrTopic: String,
        format: DocFormat,
        useAiToExpand: Boolean = true
    ): GeneratedFile {
        val cleanTitle = titleHint.trim().ifEmpty { "Nova Document" }.take(64)
        val content = if (useAiToExpand && bodyOrTopic.length < 220 && PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
            val prompt = when (format) {
                DocFormat.XLSX -> "Create a clean pipe-separated spreadsheet table (first row = headers, 6-10 rows) about: $bodyOrTopic. Output ONLY rows using '|' separators, no code fences."
                DocFormat.PPTX -> "Create a 5-slide presentation outline about: $bodyOrTopic. Separate slides with '---' and start each slide with 'Slide Title:' followed by 3 concise bullet lines."
                DocFormat.MD -> "Write a structured Markdown document with # headings and clear sections about: $bodyOrTopic."
                else -> "Write a clear, well-structured multi-section document about: $bodyOrTopic. Include short section headings and concise factual paragraphs."
            }
            val aiDraft = GeminiClient.askWithAgentPrompt(
                context,
                "You are Nova's Document Author. Produce clean, well-organized content matching the requested format.",
                prompt,
                keepContext = false,
                maxTokens = 1200,
                task = AiTaskType.REASONING
            )
            if (aiDraft.isNotBlank() && !aiDraft.startsWith("No AI key") && !aiDraft.contains("error:", true)) aiDraft else bodyOrTopic
        } else {
            bodyOrTopic.ifBlank { cleanTitle }
        }

        val slug = cleanTitle.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "nova_doc" }.take(32)
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(docsDir(context), "${slug}_${ts}.${format.ext}")

        when (format) {
            DocFormat.PDF -> writePdfFile(outFile, cleanTitle, content)
            DocFormat.DOCX -> outFile.writeBytes(buildDocxBytes(cleanTitle, content))
            DocFormat.XLSX -> outFile.writeBytes(buildXlsxBytes(cleanTitle, parseRowsForSheet(content)))
            DocFormat.PPTX -> outFile.writeBytes(buildPptxBytes(cleanTitle, parseSlidesForDeck(cleanTitle, content)))
            DocFormat.TXT -> outFile.writeText(buildPlainText(cleanTitle, content), Charsets.UTF_8)
            DocFormat.MD -> outFile.writeText(buildMarkdownText(cleanTitle, content), Charsets.UTF_8)
        }

        return GeneratedFile(
            file = outFile,
            format = format,
            title = cleanTitle,
            preview = content.take(360),
            bytesCount = outFile.length()
        )
    }

    fun shareFile(context: Context, file: File): Boolean = runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = when (file.extension.lowercase(Locale.ROOT)) {
            "pdf" -> DocFormat.PDF.mime
            "docx" -> DocFormat.DOCX.mime
            "xlsx" -> DocFormat.XLSX.mime
            "pptx" -> DocFormat.PPTX.mime
            "md" -> DocFormat.MD.mime
            else -> DocFormat.TXT.mime
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    fun openFileExternal(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = when (file.extension.lowercase(Locale.ROOT)) {
            "pdf" -> DocFormat.PDF.mime
            "docx" -> DocFormat.DOCX.mime
            "xlsx" -> DocFormat.XLSX.mime
            "pptx" -> DocFormat.PPTX.mime
            "md" -> "text/plain"
            else -> "text/plain"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    // ------------------------------------------------------------------ PDF Writer (Android PdfDocument)

    private fun writePdfFile(outFile: File, title: String, content: String) {
        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val marginX = 48f
        val maxWidth = pageWidth - marginX * 2f

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(44, 59, 49)
            textSize = 18f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(94, 94, 92)
            textSize = 10f
            typeface = Typeface.SANS_SERIF
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 18, 18)
            textSize = 11.5f
            typeface = Typeface.SANS_SERIF
        }
        val linePaint = Paint().apply {
            color = Color.rgb(220, 218, 214)
            strokeWidth = 1f
        }

        var pageNum = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create())
        var canvas = page.canvas
        var y = 56f

        canvas.drawText(title.take(65), marginX, y, titlePaint)
        y += 18f
        val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.ENGLISH).format(Date())
        canvas.drawText("Generated by Nova AI · $dateStr", marginX, y, metaPaint)
        y += 10f
        canvas.drawLine(marginX, y, pageWidth - marginX, y, linePaint)
        y += 22f

        val wrapped = wrapLines(content, bodyPaint, maxWidth)
        for (line in wrapped) {
            if (y > pageHeight - 54f) {
                canvas.drawText("Page $pageNum", pageWidth - marginX - 42f, pageHeight - 26f, metaPaint)
                doc.finishPage(page)
                pageNum++
                page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create())
                canvas = page.canvas
                y = 52f
            }
            if (line.isBlank()) {
                y += 10f
            } else {
                canvas.drawText(line, marginX, y, bodyPaint)
                y += 16f
            }
        }
        canvas.drawText("Page $pageNum", pageWidth - marginX - 42f, pageHeight - 26f, metaPaint)
        doc.finishPage(page)

        FileOutputStream(outFile).use { fos -> doc.writeTo(fos) }
        doc.close()
    }

    private fun wrapLines(text: String, paint: TextPaint, maxWidth: Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.replace("\r\n", "\n").lines()) {
            val trimmed = para.trim()
            if (trimmed.isEmpty()) {
                out.add("")
                continue
            }
            val words = trimmed.split(Regex("\\s+"))
            var cur = StringBuilder()
            for (w in words) {
                val cand = if (cur.isEmpty()) w else "${cur} $w"
                if (paint.measureText(cand) <= maxWidth) {
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(w)
                } else {
                    if (cur.isNotEmpty()) out.add(cur.toString())
                    cur = StringBuilder(w)
                }
            }
            if (cur.isNotEmpty()) out.add(cur.toString())
        }
        return out
    }

    // ------------------------------------------------------------------ Pure-JVM OOXML Builders (DOCX / XLSX / PPTX / TXT / MD)

    fun buildPlainText(title: String, body: String): String =
        "$title\n${"=".repeat(title.length.coerceIn(4, 48))}\n\n${body.trim()}\n"

    fun buildMarkdownText(title: String, body: String): String =
        if (body.trimStart().startsWith("#")) body.trim() + "\n"
        else "# $title\n\n${body.trim()}\n"

    fun buildDocxBytes(title: String, body: String): ByteArray {
        val baos = ByteArrayOutputStream()
        val paras = listOf(title, "") + body.replace("\r\n", "\n").lines()
        val docBody = buildString {
            paras.forEachIndexed { idx, line ->
                val esc = xmlEscape(line)
                if (idx == 0) {
                    append("<w:p><w:r><w:rPr><w:b/><w:sz w:val=\"32\"/></w:rPr><w:t xml:space=\"preserve\">$esc</w:t></w:r></w:p>")
                } else {
                    append("<w:p><w:r><w:t xml:space=\"preserve\">$esc</w:t></w:r></w:p>")
                }
            }
        }
        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body>$docBody<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body>
</w:document>"""

        ZipOutputStream(baos).use { zip ->
            writeZipEntry(
                zip, "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""
            )
            writeZipEntry(
                zip, "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
            )
            writeZipEntry(
                zip, "word/_rels/document.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
            )
            writeZipEntry(zip, "word/document.xml", documentXml)
        }
        return baos.toByteArray()
    }

    fun parseRowsForSheet(raw: String): List<List<String>> {
        val lines = raw.replace("\r\n", "\n").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return listOf(listOf("Item", "Value"))
        return lines.map { line ->
            val clean = line.trim('|')
            when {
                clean.contains('|') -> clean.split('|').map { it.trim() }
                clean.contains(',') -> clean.split(',').map { it.trim() }
                clean.contains('\t') -> clean.split('\t').map { it.trim() }
                else -> listOf(clean)
            }
        }
    }

    fun buildXlsxBytes(sheetTitle: String, rows: List<List<String>>): ByteArray {
        val strings = ArrayList<String>()
        val strIndex = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = strIndex.getOrPut(s) {
            strings.add(s)
            strings.lastIndex
        }

        val sheetRowsXml = buildString {
            rows.forEachIndexed { rIdx, cols ->
                val rowNum = rIdx + 1
                append("<row r=\"$rowNum\">")
                cols.forEachIndexed { cIdx, cellVal ->
                    val ref = "${colName(cIdx)}$rowNum"
                    val numVal = cellVal.toDoubleOrNull()?.takeIf { it.isFinite() }
                    val looksNumeric = numVal != null && (!cellVal.startsWith("0") || cellVal.startsWith("0.") || cellVal == "0")
                    if (looksNumeric) {
                        append("<c r=\"$ref\"><v>$cellVal</v></c>")
                    } else {
                        val sId = intern(cellVal)
                        append("<c r=\"$ref\" t=\"s\"><v>$sId</v></c>")
                    }
                }
                append("</row>")
            }
        }

        val sharedStringsXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${strings.size}" uniqueCount="${strings.size}">""")
            strings.forEach { s -> append("<si><t xml:space=\"preserve\">${xmlEscape(s)}</t></si>") }
            append("</sst>")
        }

        val worksheetXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<sheetData>$sheetRowsXml</sheetData>
</worksheet>"""

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="${xmlEscape(sheetTitle.take(28).ifEmpty { "Sheet1" })}" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            writeZipEntry(
                zip, "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
</Types>"""
            )
            writeZipEntry(
                zip, "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""
            )
            writeZipEntry(
                zip, "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
</Relationships>"""
            )
            writeZipEntry(zip, "xl/workbook.xml", workbookXml)
            writeZipEntry(zip, "xl/sharedStrings.xml", sharedStringsXml)
            writeZipEntry(zip, "xl/worksheets/sheet1.xml", worksheetXml)
        }
        return baos.toByteArray()
    }

    data class SlideSpec(val title: String, val bullets: List<String>)

    fun parseSlidesForDeck(defaultTitle: String, raw: String): List<SlideSpec> {
        val blocks = raw.split(Regex("(?m)^---+$")).map { it.trim() }.filter { it.isNotEmpty() }
        if (blocks.size >= 2) {
            return blocks.mapIndexed { idx, blk ->
                val lines = blk.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val first = lines.firstOrNull()?.replace(Regex("(?i)^slide\\s*\\d*\\s*[:\\-]\\s*"), "")
                    ?.replace(Regex("(?i)^slide\\s+title\\s*:\\s*"), "")
                    ?.trim() ?: "Slide ${idx + 1}"
                val bullets = lines.drop(1).map { it.trimStart('-', '*', '•', ' ') }.filter { it.isNotEmpty() }
                SlideSpec(first, if (bullets.isEmpty()) listOf(blk.take(240)) else bullets)
            }
        }
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return listOf(SlideSpec(defaultTitle, listOf("Created by Nova AI")))
        return lines.chunked(4).mapIndexed { idx, chunk ->
            SlideSpec(if (idx == 0) defaultTitle else "$defaultTitle (${idx + 1})", chunk)
        }
    }

    fun buildPptxBytes(deckTitle: String, slidesInput: List<SlideSpec>): ByteArray {
        val slides = if (slidesInput.isEmpty()) listOf(SlideSpec(deckTitle, listOf("Generated by Nova"))) else slidesInput.take(20)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            val overrides = StringBuilder()
                .append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
                .append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
                .append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
            slides.indices.forEach { i ->
                overrides.append("""<Override PartName="/ppt/slides/slide${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
            }

            writeZipEntry(
                zip, "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
$overrides
</Types>"""
            )
            writeZipEntry(
                zip, "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""
            )

            val sldIdLst = slides.indices.joinToString("") { i ->
                """<p:sldId id="${256 + i}" r:id="rId${i + 2}"/>"""
            }
            writeZipEntry(
                zip, "ppt/presentation.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
<p:sldIdLst>$sldIdLst</p:sldIdLst>
<p:sldSz cx="9144000" cy="6858000" type="screen4x3"/>
<p:notesSz cx="6858000" cy="9144000"/>
</p:presentation>"""
            )

            val presRels = buildString {
                append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
                slides.indices.forEach { i ->
                    append("""<Relationship Id="rId${i + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide${i + 1}.xml"/>""")
                }
            }
            writeZipEntry(
                zip, "ppt/_rels/presentation.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>"""
            )

            writeZipEntry(
                zip, "ppt/slideMasters/slideMaster1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""
            )
            writeZipEntry(
                zip, "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""
            )
            writeZipEntry(
                zip, "ppt/slideLayouts/slideLayout1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
</p:sldLayout>"""
            )
            writeZipEntry(
                zip, "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>"""
            )

            slides.forEachIndexed { idx, slide ->
                val bulletParas = slide.bullets.joinToString("") { b ->
                    """<a:p><a:r><a:rPr lang="en-US" sz="2000"/><a:t>• ${xmlEscape(b)}</a:t></a:r></a:p>"""
                }
                val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree>
<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
<p:sp>
<p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr/></p:nvSpPr>
<p:spPr><a:xfrm><a:off x="457200" y="365125"/><a:ext cx="8229600" cy="914400"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="3200" b="1"/><a:t>${xmlEscape(slide.title)}</a:t></a:r></a:p></p:txBody>
</p:sp>
<p:sp>
<p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr/></p:nvSpPr>
<p:spPr><a:xfrm><a:off x="457200" y="1463040"/><a:ext cx="8229600" cy="4754880"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
<p:txBody><a:bodyPr/><a:lstStyle/>$bulletParas</p:txBody>
</p:sp>
</p:spTree></p:cSld>
</p:sld>"""
                writeZipEntry(zip, "ppt/slides/slide${idx + 1}.xml", slideXml)
                writeZipEntry(
                    zip, "ppt/slides/_rels/slide${idx + 1}.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""
                )
            }
        }
        return baos.toByteArray()
    }

    private fun colName(index: Int): String {
        var i = index
        val sb = StringBuilder()
        while (i >= 0) {
            sb.insert(0, ('A' + (i % 26)))
            i = (i / 26) - 1
        }
        return sb.toString()
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
