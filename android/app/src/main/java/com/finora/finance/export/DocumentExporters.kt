package com.finora.finance.export

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.util.Xml
import com.finora.finance.data.local.AccountEntity
import com.finora.finance.data.local.TransactionEntity
import com.finora.finance.domain.engine.Formatters
import com.finora.finance.domain.model.FinancialPosition
import com.finora.finance.domain.model.PeriodSummary
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.io.OutputStream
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
    fun sanitizeFormulaText(raw: String): String {
        val trimmed = raw.trim()
        return trimmed.dropWhile { it == '=' || it == '+' || it == '-' || it == '@' }.trim()
    }

    fun exportTransactions(output: OutputStream, transactions: List<TransactionEntity>) {
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("Tanggal,Tipe,Deskripsi,Akun,Nominal IDR,Status,Catatan")
            for (tx in transactions) {
                writer.appendLine(
                    listOf(
                        Formatters.formatDateId(tx.dateMillis, "yyyy-MM-dd"),
                        tx.type.name,
                        escape(tx.description),
                        tx.accountId,
                        tx.amount.toString(),
                        tx.status.name,
                        escape(tx.notes)
                    ).joinToString(",")
                )
            }
        }
    }

    private fun escape(s: String): String =
        if (s.contains(',') || s.contains('"') || s.contains('\n')) {
            "\"${s.replace("\"", "\"\"")}\""
        } else s
}

object XlsxExporter {
    fun exportWorkbook(
        output: OutputStream,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>
    ) {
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
                transactions.map { listOf(Formatters.formatDateId(it.dateMillis, "yyyy-MM-dd"), it.type.name, it.description, it.amount) }
            put("xl/worksheets/sheet1.xml", sheetXml(accRows))
            put("xl/worksheets/sheet2.xml", sheetXml(txRows))
        }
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
 * Offline OpenXML (.xlsx) parser using ZipInputStream + XmlPullParser with row limits and formula sanitization.
 */
object XlsxImporter {
    private const val MAX_ROWS_PER_SHEET = 25_000

    data class SheetData(val name: String, val rows: List<List<String>>)

    fun parseWorkbook(input: InputStream): List<SheetData> {
        val xmlEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".xml", ignoreCase = true)) {
                    xmlEntries[entry.name] = zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        require(xmlEntries.containsKey("xl/workbook.xml")) {
            "Berkas XLSX tidak memiliki xl/workbook.xml yang valid."
        }
        val sharedStrings = xmlEntries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val sheetPaths = xmlEntries.keys.filter { it.startsWith("xl/worksheets/sheet") }.sorted()
        return sheetPaths.mapIndexed { idx, path ->
            val rows = parseWorksheet(xmlEntries[path]!!, sharedStrings)
            SheetData("Sheet ${idx + 1}", rows)
        }
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val list = mutableListOf<String>()
        val parser = Xml.newPullParser().apply { setInput(bytes.inputStream(), "UTF-8") }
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
                        sb.append(parser.nextText())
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
        return list
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = Xml.newPullParser().apply { setInput(bytes.inputStream(), "UTF-8") }
        var currentRow = mutableListOf<String>()
        var cellType = ""
        var cellRef = "A1"
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && rows.size < MAX_ROWS_PER_SHEET) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> currentRow = mutableListOf()
                    "c" -> {
                        cellRef = parser.getAttributeValue(null, "r") ?: "A1"
                        cellType = parser.getAttributeValue(null, "t") ?: ""
                    }
                    "v", "t" -> {
                        val raw = parser.nextText()
                        val valStr = if (cellType == "s") sharedStrings.getOrElse(raw.toIntOrNull() ?: -1) { "" } else raw
                        val colIdx = colRefToIndex(cellRef)
                        while (currentRow.size <= colIdx) currentRow.add("")
                        currentRow[colIdx] = CsvExporterImporter.sanitizeFormulaText(valStr)
                    }
                }
                XmlPullParser.END_TAG -> if (parser.name == "row" && currentRow.any { it.isNotEmpty() }) {
                    rows.add(currentRow)
                }
            }
            event = parser.next()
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
