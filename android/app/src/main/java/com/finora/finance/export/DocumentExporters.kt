package com.finora.finance.export

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.CategoryEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.FinancialEngine
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.ImportColumnMapping
import com.finora.finance.domain.model.ImportPreviewResult
import com.finora.finance.domain.model.ImportRowError
import com.finora.finance.domain.model.ImportedTransactionDraft
import com.finora.finance.domain.model.PeriodSummary
import com.finora.finance.domain.model.TransactionType
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object PdfReportGenerator {
    fun writeReport(
        output: OutputStream,
        periodLabel: String,
        summary: PeriodSummary,
        position: FinancialPosition
    ) {
        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas
        val titlePaint = Paint().apply { textSize = 18f; isFakeBoldText = true }
        val bodyPaint = Paint().apply { textSize = 11f }

        canvas.drawText("FINORA — Laporan Keuangan Pribadi", 40f, 52f, titlePaint)
        canvas.drawText("Periode: $periodLabel | Mata Uang: IDR", 40f, 74f, bodyPaint)

        val rows = listOf(
            "Total Pemasukan" to Formatters.formatIdr(summary.totalIncome),
            "Total Pengeluaran (Net)" to Formatters.formatIdr(summary.totalExpense),
            "Total Refund" to Formatters.formatIdr(summary.totalRefunds),
            "Arus Kas Bersih" to Formatters.formatIdr(summary.netCashFlow, showPlus = true),
            "Total Kas Tersedia" to Formatters.formatIdr(position.totalAvailableCash),
            "Total Aset" to Formatters.formatIdr(position.totalAssets),
            "Total Liabilitas" to Formatters.formatIdr(position.totalLiabilities),
            "Kekayaan Bersih" to Formatters.formatIdr(position.netWorth)
        )
        var y = 116f
        for ((k, v) in rows) {
            canvas.drawText(k, 40f, y, bodyPaint)
            canvas.drawText(v, 360f, y, bodyPaint)
            y += 24f
        }
        doc.finishPage(page)
        doc.writeTo(output)
        doc.close()
    }
}

object CsvExporterImporter {
    private const val MAX_CSV_ROWS = 25_000
    private const val MAX_CSV_CHARS = 10_000_000
    private val SIGNED_NUMBER_REGEX = Regex("^-?\\d+([.,]\\d+)?$")
    private val FORMULA_PREFIX_CHARS = setOf('=', '+', '-', '@', '\t', '\r')

    fun sanitizeFormulaText(raw: String): String {
        val trimmed = raw.trim()
        if (SIGNED_NUMBER_REGEX.matches(trimmed)) return trimmed
        return trimmed.dropWhile { it in FORMULA_PREFIX_CHARS }.trim()
    }

    fun neutralizeExportText(raw: String): String {
        if (raw.isEmpty()) return raw
        val first = raw.first()
        return if (first in FORMULA_PREFIX_CHARS) "'$raw" else raw
    }

    fun parseCsv(input: InputStream): List<List<String>> {
        val reader = input.bufferedReader(Charsets.UTF_8)
        val sb = StringBuilder()
        val buf = CharArray(8192)
        var total = 0
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            total += n
            require(total <= MAX_CSV_CHARS) {
                "Ukuran berkas CSV melebihi batas maksimum ($MAX_CSV_CHARS karakter)."
            }
            sb.append(buf, 0, n)
        }
        val content = sb.toString()
        if (content.isBlank()) return emptyList()
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < content.length && rows.size < MAX_CSV_ROWS) {
            val ch = content[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < content.length && content[i + 1] == '"') {
                            cell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' -> {
                    currentRow += cell.toString().trim()
                    cell.setLength(0)
                }
                ch == '\r' -> Unit
                ch == '\n' -> {
                    currentRow += cell.toString().trim()
                    cell.setLength(0)
                    if (currentRow.any { it.isNotEmpty() }) {
                        rows += currentRow.toList()
                    }
                    currentRow.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += cell.toString().trim()
            if (currentRow.any { it.isNotEmpty() } && rows.size < MAX_CSV_ROWS) {
                rows += currentRow.toList()
            }
        }
        return rows
    }

    /**
     * Exports only ACTIVE transactions (status is not REVERSED/VOIDED). A voided or reversed row must
     * never leave the app as an ordinary row: re-importing such a file would resurrect it as POSTED.
     * The "Akun" column uses the account name when [accountNames] knows the id, otherwise the raw id.
     * Returns the number of data rows written.
     */
    fun exportTransactions(
        output: OutputStream,
        transactions: List<TransactionEntity>,
        accountNames: Map<String, String> = emptyMap()
    ): Int {
        val rows = transactions.filter { FinancialEngine.isActive(it) }
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("Tanggal,Tipe,Deskripsi,Akun,Nominal IDR,Status,Catatan")
            for (tx in rows) {
                writer.appendLine(
                    listOf(
                        Formatters.formatDateId(tx.dateMillis, "yyyy-MM-dd"),
                        tx.type.name,
                        escape(neutralizeExportText(tx.description)),
                        escape(neutralizeExportText(accountNames[tx.accountId] ?: tx.accountId)),
                        tx.amount.toString(),
                        tx.status.name,
                        escape(neutralizeExportText(tx.notes))
                    ).joinToString(",")
                )
            }
        }
        return rows.size
    }

    private fun escape(s: String): String =
        if (s.contains(',') || s.contains('"') || s.contains('\n') || s.contains('\r')) {
            "\"${s.replace("\"", "\"\"")}\""
        } else s
}

object XlsxExporter {
    fun exportWorkbook(
        output: OutputStream,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>
    ): Int {
        // Active transactions only (same rule as CSV): voided/reversed rows must not be re-importable.
        val activeTransactions = transactions.filter { FinancialEngine.isActive(it) }
        ZipOutputStream(output).use { zip ->
            fun put(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                  <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                </Types>""".trimIndent()
            )
            put(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""".trimIndent()
            )
            put(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="Akun" sheetId="1" r:id="rId1"/>
                    <sheet name="Transaksi" sheetId="2" r:id="rId2"/>
                  </sheets>
                </workbook>""".trimIndent()
            )
            put(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                </Relationships>""".trimIndent()
            )
            val accRows = listOf(listOf("Akun", "Tipe", "Saldo IDR")) +
                accounts.map { listOf(it.name, it.type.name, it.cachedBalance) }
            val txRows = listOf(listOf("Tanggal", "Tipe", "Deskripsi", "Nominal IDR")) +
                activeTransactions.map { listOf(Formatters.formatDateId(it.dateMillis, "yyyy-MM-dd"), it.type.name, it.description, it.amount) }
            put("xl/worksheets/sheet1.xml", sheetXml(accRows))
            put("xl/worksheets/sheet2.xml", sheetXml(txRows))
        }
        return activeTransactions.size
    }

    private fun sheetXml(rows: List<List<Any>>): String {
        val body = rows.mapIndexed { rIdx, cols ->
            val cells = cols.mapIndexed { cIdx, v ->
                val ref = "${('A' + cIdx)}${rIdx + 1}"
                if (v is Number) "<c r=\"$ref\" t=\"n\"><v>$v</v></c>"
                else "<c r=\"$ref\" t=\"inlineStr\"><is><t>${v.toString().replace("&", "&amp;").replace("<", "&lt;")}</t></is></c>"
            }.joinToString("")
            "<row r=\"${rIdx + 1}\">$cells</row>"
        }.joinToString("")
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$body</sheetData></worksheet>"""
    }
}

/**
 * Offline OpenXML (.xlsx) parser using ZipInputStream + XmlPullParser with strict ZIP-bomb,
 * memory, XML, row, cell, and text bounds plus formula sanitization.
 *
 * Chosen Android-safe limits:
 * - Compressed input: 10 MiB; Total decompressed XML: 20 MiB; Per-entry XML: 8 MiB
 * - ZIP entries: 128; Worksheets: 16; Rows/sheet: 25,000; Cells/row: 64; Cells/sheet: 250,000; Text/cell: 4,096 chars
 */
object XlsxImporter {
    internal const val MAX_COMPRESSED_INPUT_BYTES = 10L * 1024L * 1024L
    internal const val MAX_TOTAL_DECOMPRESSED_BYTES = 20L * 1024L * 1024L
    /** Applied to EVERY entry (XML or binary) so non-XML parts cannot bypass the budget. */
    internal const val MAX_ENTRY_DECOMPRESSED_BYTES = 8 * 1024 * 1024
    internal const val MAX_XML_ENTRY_BYTES = MAX_ENTRY_DECOMPRESSED_BYTES
    internal const val MAX_ZIP_ENTRIES = 128
    internal const val MAX_WORKSHEETS = 16
    internal const val MAX_ROWS_PER_SHEET = 25_000
    internal const val MAX_CELLS_PER_ROW = 64
    internal const val MAX_TOTAL_CELLS_PER_SHEET = 250_000
    internal const val MAX_CELL_TEXT_LENGTH = 4_096

    /**
     * Platform XmlPullParser via the standard factory. On Android this resolves to the
     * platform kxml2 implementation; on the JVM unit-test classpath kxml2 supplies the same
     * parser, so the real import pipeline is end-to-end testable without Robolectric.
     */
    private val xmlParserFactory: XmlPullParserFactory by lazy {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
    }

    internal fun newXmlPullParser(): org.xmlpull.v1.XmlPullParser = xmlParserFactory.newPullParser()

    data class SheetData(val name: String, val rows: List<List<String>>)

    private class BoundedCompressedInputStream(
        delegate: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(delegate) {
        private var bytesRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                bytesRead++
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("Ukuran berkas XLSX terkompresi melebihi batas ${maxBytes / (1024 * 1024)} MB.")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                bytesRead += n
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("Ukuran berkas XLSX terkompresi melebihi batas ${maxBytes / (1024 * 1024)} MB.")
                }
            }
            return n
        }
    }

    /**
     * ZIP accounting phase: drains EVERY entry through the same bounded path and returns the
     * retained XML entries. Split out so the resource-enforcement logic is exercised directly.
     */
    internal fun scanArchive(input: InputStream): Map<String, ByteArray> {
        val xmlEntries = mutableMapOf<String, ByteArray>()
        var totalDecompressed = 0L
        val boundedInput = BoundedCompressedInputStream(input, MAX_COMPRESSED_INPUT_BYTES)

        try {
            ZipInputStream(boundedInput).use { zip ->
                var entryCount = 0
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount++
                    require(entryCount <= MAX_ZIP_ENTRIES) {
                        "Arsip XLSX memiliki terlalu banyak entri (maksimal $MAX_ZIP_ENTRIES)."
                    }
                    val name = entry.name
                    val retain = !entry.isDirectory && (name.endsWith(".xml", ignoreCase = true) || name.endsWith(".rels", ignoreCase = true))
                    // EVERY entry (XML, binary, media, directory) is drained through this same
                    // byte-accounting path, so non-XML parts cannot bypass the per-entry or
                    // cumulative decompression limits.
                    val drained = consumeEntry(zip, name, totalDecompressed, retain)
                    totalDecompressed += drained.decompressedBytes
                    drained.bytes?.let { xmlEntries[name] = it }
                    entry = zip.nextEntry
                }
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: java.util.zip.ZipException) {
            throw IllegalArgumentException("Struktur arsip XLSX rusak atau terpotong.", e)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Gagal membaca arsip XLSX.", e)
        }
        return xmlEntries
    }

    
    
    
    private const val REL_TYPE_WORKSHEET = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"

    fun parseWorkbook(input: InputStream): List<SheetData> {
        val xmlEntries = scanArchive(input)
        require(xmlEntries.containsKey("xl/workbook.xml")) {
            "Struktur workbook XLSX tidak ditemukan (xl/workbook.xml hilang)."
        }
        val relsBytes = xmlEntries["xl/_rels/workbook.xml.rels"]
        requireNotNull(relsBytes) {
            "Struktur relasi workbook XLSX tidak ditemukan (xl/_rels/workbook.xml.rels hilang)."
        }

        val sheetPaths = parseSheetPathsFromRels(xmlEntries["xl/workbook.xml"]!!, relsBytes)

        require(sheetPaths.isNotEmpty()) {
            "Workbook XLSX tidak memiliki lembar kerja."
        }
        require(sheetPaths.size <= MAX_WORKSHEETS) {
            "Jumlah lembar kerja XLSX melebihi batas maksimum ($MAX_WORKSHEETS)."
        }
        val sharedStrings = xmlEntries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        return sheetPaths.mapIndexed { idx, path ->
            val bytes = xmlEntries[path] ?: throw IllegalArgumentException("Berkas lembar kerja tidak ditemukan: $path")
            val rows = parseWorksheet(bytes, sharedStrings)
            SheetData("Sheet ${idx + 1}", rows)
        }
    }

    private fun parseSheetPathsFromRels(workbookXml: ByteArray, relsXml: ByteArray): List<String> {
        val rels = mutableMapOf<String, Pair<String, String>>() // id -> (target, type)
        try {
            val parser = newXmlPullParser()
            parser.setInput(relsXml.inputStream(), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")
                    val type = parser.getAttributeValue(null, "Type")
                    val targetMode = parser.getAttributeValue(null, "TargetMode")

                    if (id != null) {
                        require(!type.isNullOrBlank()) {
                            "Tipe relasi tidak boleh null atau kosong untuk ID: $id"
                        }
                        requireNotNull(target) { "Target relasi tidak boleh null untuk ID: $id" }
                        require(targetMode != "External") {
                            "Target lembar kerja eksternal tidak diizinkan: $target"
                        }
                        require(!target.contains("..")) {
                            "Path traversal terdeteksi pada target relasi: $target"
                        }
                        val resolved = if (target.startsWith("/")) {
                            target.removePrefix("/")
                        } else if (target.startsWith("xl/")) {
                            target
                        } else {
                            "xl/$target"
                        }
                        require(!rels.containsKey(id)) {
                            "ID relasi duplikat terdeteksi: $id"
                        }
                        rels[id] = Pair(resolved, type!!)
                    }
                }
                event = parser.next()
            }
        } catch (e: XmlPullParserException) {
            throw IllegalArgumentException("XML relasi workbook XLSX tidak valid atau rusak.", e)
        }

        val paths = mutableListOf<String>()
        try {
            val wbParser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            wbParser.setInput(workbookXml.inputStream(), "UTF-8")
            var event = wbParser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && wbParser.name == "sheet") {
                    var rId: String? = wbParser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    if (rId == null) {
                        for (i in 0 until wbParser.attributeCount) {
                            val name = wbParser.getAttributeName(i)
                            if (name == "id" || name == "r:id" || name.endsWith(":id")) {
                                rId = wbParser.getAttributeValue(i)
                                break
                            }
                        }
                    }
                    require(!rId.isNullOrBlank()) {
                        "Atribut r:id tidak ditemukan pada entri sheet."
                    }
                    val relPair = rels[rId]
                    requireNotNull(relPair) {
                        "Relasi worksheet tidak ditemukan untuk ID: $rId"
                    }
                    val (path, type) = relPair
                    require(type == REL_TYPE_WORKSHEET) {
                        "Tipe relasi tidak valid atau bukan worksheet untuk ID $rId: $type"
                    }
                    paths.add(path)
                }
                event = wbParser.next()
            }
        } catch (e: XmlPullParserException) {
            throw IllegalArgumentException("XML workbook XLSX tidak valid atau rusak.", e)
        }

        return paths
    }

    private class DrainedEntry(val bytes: ByteArray?, val decompressedBytes: Long)

    /**
     * Drains one ZIP entry while enforcing BOTH the per-entry and cumulative decompression limits.
     * Bytes are counted whether or not they are retained, so binary/media entries are fully
     * accounted for instead of being skipped for free.
     */
    private fun consumeEntry(
        zip: ZipInputStream,
        entryName: String,
        priorTotalDecompressed: Long,
        retain: Boolean
    ): DrainedEntry {
        val out = if (retain) ByteArrayOutputStream() else null
        val buffer = ByteArray(8192)
        var entryBytes = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            entryBytes += read
            require(entryBytes <= MAX_ENTRY_DECOMPRESSED_BYTES) {
                "Entri '$entryName' melebihi batas ukuran aman (${MAX_ENTRY_DECOMPRESSED_BYTES / (1024 * 1024)} MB)."
            }
            require(priorTotalDecompressed + entryBytes <= MAX_TOTAL_DECOMPRESSED_BYTES) {
                "Total ukuran terkompresi-terbuka XLSX melebihi batas aman (${MAX_TOTAL_DECOMPRESSED_BYTES / (1024 * 1024)} MB)."
            }
            out?.write(buffer, 0, read)
        }
        return DrainedEntry(out?.toByteArray(), entryBytes)
    }
    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val list = mutableListOf<String>()
        try {
            val parser = newXmlPullParser().apply { setInput(bytes.inputStream(), "UTF-8") }
            var inSi = false
            val sb = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "si") {
                            inSi = true
                            sb.setLength(0)
                        } else if (inSi && parser.name == "t") {
                            val text = parser.nextText()
                            if (sb.length + text.length <= MAX_CELL_TEXT_LENGTH) {
                                sb.append(text)
                            } else {
                                sb.append(text.take((MAX_CELL_TEXT_LENGTH - sb.length).coerceAtLeast(0)))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "si") {
                            list += sb.toString()
                            inSi = false
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: XmlPullParserException) {
            throw IllegalArgumentException("XML sharedStrings pada berkas XLSX tidak valid atau rusak.", e)
        }
        return list
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        try {
            val parser = newXmlPullParser().apply { setInput(bytes.inputStream(), "UTF-8") }
            var currentRow = mutableListOf<String>()
            var cellType = ""
            var cellRef = "A1"
            var totalCells = 0
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "row" -> {
                            require(rows.size < MAX_ROWS_PER_SHEET) {
                                "Jumlah baris pada lembar XLSX melebihi batas ($MAX_ROWS_PER_SHEET)."
                            }
                            currentRow = mutableListOf()
                        }
                        "c" -> {
                            cellRef = parser.getAttributeValue(null, "r") ?: "A1"
                            cellType = parser.getAttributeValue(null, "t") ?: ""
                        }
                        "v", "t" -> {
                            val raw = parser.nextText()
                            val valStr = if (cellType == "s") {
                                sharedStrings.getOrElse(raw.toIntOrNull() ?: -1) { "" }
                            } else {
                                raw
                            }
                            require(valStr.length <= MAX_CELL_TEXT_LENGTH) {
                                "Teks sel XLSX melebihi batas maksimum ($MAX_CELL_TEXT_LENGTH karakter)."
                            }
                            val colIdx = colRefToIndex(cellRef)
                            require(colIdx < MAX_CELLS_PER_ROW) {
                                "Jumlah kolom pada baris XLSX melebihi batas ($MAX_CELLS_PER_ROW)."
                            }
                            totalCells++
                            require(totalCells <= MAX_TOTAL_CELLS_PER_SHEET) {
                                "Total sel pada lembar XLSX melebihi batas ($MAX_TOTAL_CELLS_PER_SHEET)."
                            }
                            while (currentRow.size <= colIdx) currentRow.add("")
                            currentRow[colIdx] = if (cellType == "s" || cellType == "inlineStr" || cellType == "str") {
                                CsvExporterImporter.sanitizeFormulaText(valStr)
                            } else {
                                valStr.trim()
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "row" && currentRow.any { it.isNotEmpty() }) {
                        rows.add(currentRow)
                    }
                }
                event = parser.next()
            }
        } catch (e: XmlPullParserException) {
            throw IllegalArgumentException("XML worksheet pada berkas XLSX tidak valid atau rusak.", e)
        }
        return rows
    }

    private fun colRefToIndex(ref: String): Int {
        var idx = 0
        for (ch in ref.uppercase()) {
            if (ch !in 'A'..'Z') break
            idx = idx * 26 + (ch - 'A' + 1)
        }
        return (idx - 1).coerceAtLeast(0)
    }
}

/**
 * Pure deterministic CSV/XLSX column-mapping, validation, duplicate detection, and preview engine.
 * Invalid rows are always surfaced in [ImportPreviewResult.errorRows] and never silently discarded.
 */
object TabularImportEngine {
    private val DATE_FORMATS = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("dd/MM/yyyy"),
        DateTimeFormatter.ofPattern("dd-MM-yyyy")
    )
    private val EXCEL_EPOCH = LocalDate.of(1899, 12, 30)

    /**
     * Only self-contained ledger types can be imported. Types that must be linked to a debt,
     * savings goal, parent transaction or second account (debt/receivable principal, savings,
     * refund, transfer, opening balance, reconciliation) would create cash movements without the
     * record they belong to, so they are rejected per row instead of being silently imported.
     */
    val IMPORTABLE_TYPES: Set<TransactionType> = setOf(
        TransactionType.INCOME,
        TransactionType.EXPENSE,
        TransactionType.DEBT_INTEREST_PAID,
        TransactionType.RECEIVABLE_INTEREST_RECEIVED
    )

    /**
     * Picks the sheet rows to import from a parsed workbook: the first sheet whose header row has
     * both a date-like and an amount-like column; falls back to the first sheet (previous behaviour).
     * Needed because the app's own XLSX export lists the accounts sheet first.
     */
    fun pickTransactionSheetRows(sheets: List<List<List<String>>>): List<List<String>> {
        fun hasAny(header: List<String>, vararg names: String) =
            header.any { cell -> names.any { cell.trim().lowercase().contains(it) } }
        val match = sheets.firstOrNull { rows ->
            val header = rows.firstOrNull() ?: return@firstOrNull false
            hasAny(header, "tanggal", "date") && hasAny(header, "nominal", "amount", "jumlah")
        }
        return match ?: sheets.firstOrNull() ?: emptyList()
    }

    fun previewImport(
        rows: List<List<String>>,
        mapping: ImportColumnMapping,
        existingTransactions: List<TransactionEntity>,
        existingCategories: List<CategoryEntity> = emptyList()
    ): ImportPreviewResult {
        if (rows.isEmpty()) return ImportPreviewResult(emptyList(), emptyList(), emptyList())

        val existingSignatures = existingTransactions
            .filter { FinancialEngine.isActive(it) }
            .mapTo(HashSet()) { buildSignature(it.dateMillis, it.type, it.amount, it.description) }
        val seenInBatch = HashSet<String>()
        val categoryByName = existingCategories.associateBy { it.name.trim().lowercase() }

        val valid = mutableListOf<ImportedTransactionDraft>()
        val duplicates = mutableListOf<ImportedTransactionDraft>()
        val errors = mutableListOf<ImportRowError>()

        val startIdx = if (mapping.hasHeaderRow) 1 else 0
        for (idx in startIdx until rows.size) {
            val row = rows[idx]
            val rowNum = idx + 1
            val rawDate = row.getOrNull(mapping.dateColumn).orEmpty()
            val rawType = row.getOrNull(mapping.typeColumn).orEmpty()
            val rawDesc = CsvExporterImporter.sanitizeFormulaText(row.getOrNull(mapping.descriptionColumn).orEmpty())
            val rawAmount = row.getOrNull(mapping.amountColumn).orEmpty()
            val rawCat = mapping.categoryColumn?.let {
                CsvExporterImporter.sanitizeFormulaText(row.getOrNull(it).orEmpty())
            }.orEmpty()
            val rawNotes = mapping.notesColumn?.let {
                CsvExporterImporter.sanitizeFormulaText(row.getOrNull(it).orEmpty())
            }.orEmpty()

            val dateMillis = parseFlexibleDateMillis(rawDate)
            if (dateMillis == null) {
                errors += ImportRowError(rowNum, "Format tanggal tidak valid: '$rawDate'", row.joinToString(" | "))
                continue
            }
            val rawStatus = mapping.statusColumn?.let { row.getOrNull(it).orEmpty() }.orEmpty().trim().uppercase()
            if (rawStatus == "VOIDED" || rawStatus == "REVERSED") {
                errors += ImportRowError(rowNum, "Baris berstatus $rawStatus tidak diimpor.", row.joinToString(" | "))
                continue
            }
            val type = parseTransactionType(rawType)
            if (type == null || type !in IMPORTABLE_TYPES) {
                errors += ImportRowError(rowNum, "Tipe transaksi tidak didukung untuk impor: '$rawType'", row.joinToString(" | "))
                continue
            }
            if (rawDesc.isBlank()) {
                errors += ImportRowError(rowNum, "Deskripsi wajib diisi.", row.joinToString(" | "))
                continue
            }
            val amount = Formatters.parseRupiahInput(rawAmount)
            if (amount == null || amount <= 0L) {
                errors += ImportRowError(rowNum, "Nominal IDR tidak valid atau <= 0: '$rawAmount'", row.joinToString(" | "))
                continue
            }

            val resolvedCategoryId = if (rawCat.isNotEmpty()) {
                categoryByName[rawCat.lowercase()]?.id ?: rawCat.takeIf { id -> existingCategories.any { it.id == id } }
            } else null

            val sig = buildSignature(dateMillis, type, amount, rawDesc)
            val isDup = sig in existingSignatures || !seenInBatch.add(sig)
            val draft = ImportedTransactionDraft(
                rowNumber = rowNum,
                dateMillis = dateMillis,
                type = type,
                description = rawDesc,
                amount = amount,
                categoryId = resolvedCategoryId,
                notes = rawNotes,
                dedupSignature = sig,
                isDuplicate = isDup
            )
            if (isDup) duplicates += draft else valid += draft
        }

        return ImportPreviewResult(valid, duplicates, errors)
    }

    internal fun parseFlexibleDateMillis(raw: String): Long? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val serialDays = clean.toDoubleOrNull()
        if (serialDays != null && serialDays in 20_000.0..100_000.0) {
            return EXCEL_EPOCH.plusDays(serialDays.toLong())
                .atStartOfDay(Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
        }
        for (fmt in DATE_FORMATS) {
            val parsed = runCatching { LocalDate.parse(clean, fmt) }.getOrNull()
            if (parsed != null) {
                return parsed.atStartOfDay(Formatters.JAKARTA_ZONE).toInstant().toEpochMilli()
            }
        }
        return null
    }

    private fun parseTransactionType(raw: String): TransactionType? = when (raw.trim().uppercase()) {
        "INCOME", "PEMASUKAN", "MASUK" -> TransactionType.INCOME
        "EXPENSE", "PENGELUARAN", "KELUAR" -> TransactionType.EXPENSE
        "DEBT_INTEREST_PAID", "BUNGA_UTANG" -> TransactionType.DEBT_INTEREST_PAID
        "RECEIVABLE_INTEREST_RECEIVED", "BUNGA_PIUTANG" -> TransactionType.RECEIVABLE_INTEREST_RECEIVED
        else -> runCatching { TransactionType.valueOf(raw.trim().uppercase()) }.getOrNull()
    }

    private fun buildSignature(dateMillis: Long, type: TransactionType, amount: Long, description: String): String {
        val dayKey = Formatters.formatDateId(dateMillis, "yyyy-MM-dd")
        return "$dayKey|${type.name}|$amount|${description.trim().lowercase()}"
    }
}
