package com.finora.finance

import com.finora.finance.export.XlsxImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Suite of 13 focused tests verifying strict OpenXML XLSX relationship validation.
 */
class XlsxStrictValidationTest {

    private fun createXlsxZip(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private val validWbXml = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <sheets><sheet name="S1" sheetId="1" r:id="rId1"/></sheets>
        </workbook>
    """.trimIndent()

    private val validRelsXml = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
        </Relationships>
    """.trimIndent()

    private val validSheetXml = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData><row r="1"><c r="A1"><v>100</v></c></row></sheetData>
        </worksheet>
    """.trimIndent()

    // 1. Missing workbook relationship file
    @Test
    fun test1_MissingWorkbookRelationshipFile() {
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Struktur relasi workbook XLSX tidak ditemukan"))
    }

    // 2. Missing relationship ID on a workbook sheet
    @Test
    fun test2_MissingRelationshipIdOnWorkbookSheet() {
        val wbXmlNoId = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheets><sheet name="S1" sheetId="1"/></sheets>
            </workbook>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to wbXmlNoId, "xl/_rels/workbook.xml.rels" to validRelsXml))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Atribut r:id tidak ditemukan"))
    }

    // 3. Unmapped relationship ID
    @Test
    fun test3_UnmappedRelationshipId() {
        val wbXmlWrongId = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="S1" sheetId="1" r:id="rId99"/></sheets>
            </workbook>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to wbXmlWrongId, "xl/_rels/workbook.xml.rels" to validRelsXml))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Relasi worksheet tidak ditemukan untuk ID: rId99"))
    }

    // 4. Missing relationship Type
    @Test
    fun test4_MissingRelationshipType() {
        val relsNoType = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml, "xl/_rels/workbook.xml.rels" to relsNoType))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull("Exception should not be null", ex)
        assertTrue("Exception should be IllegalArgumentException, got ${ex?.javaClass?.name}", ex is IllegalArgumentException)
        assertTrue("Message was: '${ex!!.message}'", ex!!.message!!.contains("Tipe relasi"))
    }

    // 5. Wrong relationship Type
    @Test
    fun test5_WrongRelationshipType() {
        val relsWrongType = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml, "xl/_rels/workbook.xml.rels" to relsWrongType))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Tipe relasi tidak valid"))
    }

    // 6. External target
    @Test
    fun test6_ExternalTarget() {
        val relsExternal = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="http://evil.com/sheet.xml" TargetMode="External"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml, "xl/_rels/workbook.xml.rels" to relsExternal))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Target lembar kerja eksternal tidak diizinkan"))
    }

    // 7. Relative worksheet target
    @Test
    fun test7_RelativeWorksheetTarget() {
        val zip = createXlsxZip(mapOf(
            "xl/workbook.xml" to validWbXml,
            "xl/_rels/workbook.xml.rels" to validRelsXml,
            "xl/worksheets/sheet1.xml" to validSheetXml
        ))
        val sheets = XlsxImporter.parseWorkbook(ByteArrayInputStream(zip))
        assertEquals(1, sheets.size)
        assertEquals(listOf(listOf("100")), sheets[0].rows)
    }

    // 8. Absolute package target
    @Test
    fun test8_AbsolutePackageTarget() {
        val relsAbs = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="/xl/worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf(
            "xl/workbook.xml" to validWbXml,
            "xl/_rels/workbook.xml.rels" to relsAbs,
            "xl/worksheets/sheet1.xml" to validSheetXml
        ))
        val sheets = XlsxImporter.parseWorkbook(ByteArrayInputStream(zip))
        assertEquals(1, sheets.size)
    }

    // 9. Path traversal
    @Test
    fun test9_PathTraversal() {
        val relsTraversal = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="../outside.xml"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml, "xl/_rels/workbook.xml.rels" to relsTraversal))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Path traversal terdeteksi"))
    }

    // 10. Missing worksheet ZIP entry
    @Test
    fun test10_MissingWorksheetZipEntry() {
        val zip = createXlsxZip(mapOf("xl/workbook.xml" to validWbXml, "xl/_rels/workbook.xml.rels" to validRelsXml))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Berkas lembar kerja tidak ditemukan"))
    }

    // 11. Malformed worksheet XML
    @Test
    fun test11_MalformedWorksheetXml() {
        val zip = createXlsxZip(mapOf(
            "xl/workbook.xml" to validWbXml,
            "xl/_rels/workbook.xml.rels" to validRelsXml,
            "xl/worksheets/sheet1.xml" to "<worksheet><unclosed"
        ))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("tidak valid atau rusak"))
    }

    // 12. Duplicate or ambiguous relationships
    @Test
    fun test12_DuplicateOrAmbiguousRelationships() {
        val relsDup = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
            </Relationships>
        """.trimIndent()
        val zip = createXlsxZip(mapOf(
            "xl/workbook.xml" to validWbXml,
            "xl/_rels/workbook.xml.rels" to relsDup,
            "xl/worksheets/sheet1.xml" to validSheetXml,
            "xl/worksheets/sheet2.xml" to validSheetXml
        ))
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("ID relasi duplikat"))
    }

    // 13. Excessive worksheet count and resource limits
    @Test
    fun test13_ExcessiveWorksheetCountAndResourceLimits() {
        val wbSheetsSb = StringBuilder("<sheets>")
        val relsSb = StringBuilder("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        val entries = mutableMapOf<String, String>()

        for (i in 1..17) {
            wbSheetsSb.append("""<sheet name="S$i" sheetId="$i" r:id="rId$i"/>""")
            relsSb.append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
            entries["xl/worksheets/sheet$i.xml"] = validSheetXml
        }
        wbSheetsSb.append("</sheets>")
        relsSb.append("</Relationships>")

        val wbXml17 = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                $wbSheetsSb
            </workbook>
        """.trimIndent()

        entries["xl/workbook.xml"] = wbXml17
        entries["xl/_rels/workbook.xml.rels"] = relsSb.toString()

        val zip = createXlsxZip(entries)
        val ex = runCatching { XlsxImporter.parseWorkbook(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
        assertTrue(ex!!.message!!.contains("Jumlah lembar kerja XLSX melebihi batas maksimum"))
    }
}
