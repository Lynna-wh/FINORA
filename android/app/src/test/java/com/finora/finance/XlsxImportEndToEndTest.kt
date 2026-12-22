package com.finora.finance

import com.finora.finance.export.XlsxImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * End-to-end tests of the production XLSX importer (`XlsxImporter.parseWorkbook`).
 *
 * Unlike the resource-boundary suite, these build a real OpenXML workbook (content types,
 * package relationships, workbook + relationships, shared strings, a populated worksheet and
 * a legitimate binary media part) and parse it through the exact code path used by the app.
 * The JVM test runtime uses kxml2 — the same XmlPullParser implementation Android ships —
 * so no production code is stubbed and no Robolectric is needed.
 */
class XlsxImportEndToEndTest {

    private fun zipOf(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun filler(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    private fun imported(bytes: ByteArray) =
        XlsxImporter.parseWorkbook(ByteArrayInputStream(bytes))

    private fun expectRejected(bytes: ByteArray, messageHint: String? = null) {
        try {
            imported(bytes)
            fail("Production importer should have rejected this archive")
        } catch (e: IllegalArgumentException) {
            if (messageHint != null) {
                assertTrue(
                    "Expected rejection mentioning '$messageHint', got: ${e.message}",
                    e.message.orEmpty().contains(messageHint)
                )
            }
        }
    }

    /** A minimal but structurally complete XLSX package with a real worksheet. */
    private fun validWorkbook(
        binaryParts: List<Pair<String, ByteArray>> = listOf(
            "xl/media/image1.png" to filler(4096)
        )
    ): ByteArray {
        val entries = mutableListOf<Pair<String, ByteArray>>()

        entries += "[Content_Types].xml" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Default Extension="png" ContentType="image/png"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
              <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
              <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
            </Types>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += "_rels/.rels" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += "xl/workbook.xml" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets>
            </workbook>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += "xl/_rels/workbook.xml.rels" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
            </Relationships>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += "xl/sharedStrings.xml" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="3" uniqueCount="3">
              <si><t>Nama</t></si>
              <si><t>Jumlah</t></si>
              <si><t>Gaji</t></si>
            </sst>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += "xl/worksheets/sheet1.xml" to """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                  <c r="B1" t="s"><v>1</v></c>
                </row>
                <row r="2">
                  <c r="A2" t="s"><v>2</v></c>
                  <c r="B2" t="n"><v>12000000</v></c>
                </row>
                <row r="3">
                  <c r="A3" t="inlineStr"><is><t>=SUM(1+1) Belanja</t></is></c>
                  <c r="B3" t="inlineStr"><is><t>+cmd</t></is></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        entries += binaryParts
        return zipOf(entries)
    }

    // ---- Successful end-to-end import with legitimate binary parts --------

    @Test
    fun validWorkbookWithBinaryMediaImportsEndToEnd() {
        val sheets = imported(validWorkbook())
        assertEquals(1, sheets.size)
        val rows = sheets[0].rows
        assertEquals(3, rows.size)
        assertEquals(listOf("Nama", "Jumlah"), rows[0])
        assertEquals(listOf("Gaji", "12000000"), rows[1])
        assertEquals(listOf("SUM(1+1) Belanja", "cmd"), rows[2])
    }

    @Test
    fun multipleLegitimateBinaryPartsAreNotRejected() {
        val bytes = validWorkbook(
            listOf(
                "xl/media/image1.png" to filler(64 * 1024),
                "xl/media/image2.jpeg" to filler(128 * 1024),
                "docProps/thumbnail.emf" to filler(16 * 1024)
            )
        )
        val sheets = imported(bytes)
        assertEquals(1, sheets.size)
        assertEquals(3, sheets[0].rows.size)
        assertEquals("Gaji", sheets[0].rows[1][0])
    }

    @Test
    fun formulaSanitizationAppliesToImportedCellValues() {
        val sheets = imported(validWorkbook())
        val desc = sheets[0].rows[2][0]
        val notes = sheets[0].rows[2][1]
        assertEquals("SUM(1+1) Belanja", desc)
        assertEquals("cmd", notes)
        assertTrue(!desc.startsWith("="))
        assertTrue(!notes.startsWith("+"))
        // numeric cells must remain untouched
        assertEquals("12000000", sheets[0].rows[1][1])
    }

    // ---- Negative end-to-end cases through the production importer --------

    @Test
    fun endToEndOversizedBinaryEntryIsRejected() {
        val bytes = validWorkbook(
            listOf("xl/media/huge.bin" to filler(XlsxImporter.MAX_ENTRY_DECOMPRESSED_BYTES + 4096))
        )
        expectRejected(bytes, "xl/media/huge.bin")
    }

    @Test
    fun endToEndCumulativeDecompressedLimitIsRejected() {
        // 3 x 7 MiB = 21 MiB; every part individually under the 8 MiB cap.
        val part = filler(7 * 1024 * 1024)
        val bytes = validWorkbook(
            listOf("media/a.bin" to part, "media/b.bin" to part, "media/c.bin" to part)
        )
        expectRejected(bytes, "Total ukuran")
    }

    @Test
    fun endToEndOversizedXmlEntryIsRejected() {
        // A structurally valid package whose sharedStrings part exceeds the per-entry cap.
        val entries = listOf(
            "[Content_Types].xml" to "<Types/>".toByteArray(),
            "xl/workbook.xml" to "<workbook/>".toByteArray(),
            "xl/sharedStrings.xml" to filler(XlsxImporter.MAX_ENTRY_DECOMPRESSED_BYTES + 2048)
        )
        expectRejected(zipOf(entries), "xl/sharedStrings.xml")
    }

    @Test
    fun endToEndTruncatedArchiveIsRejectedSafely() {
        val full = validWorkbook()
        expectRejected(full.copyOf(full.size / 2))
    }
}
