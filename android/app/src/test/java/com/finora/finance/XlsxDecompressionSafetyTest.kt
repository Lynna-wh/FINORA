package com.finora.finance

import com.finora.finance.export.CsvExporterImporter
import com.finora.finance.export.XlsxImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Regression tests for XLSX ZIP decompression accounting.
 *
 * These exercise [XlsxImporter.scanArchive], the real resource-enforcement path of the importer
 * (every entry, XML or binary, is drained and counted there). XML parsing itself is not reached
 * in these cases because resource rejection happens first, which keeps the tests deterministic on
 * the JVM without Android's `android.util.Xml` parser.
 */
class XlsxDecompressionSafetyTest {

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

    private fun scanFailure(bytes: ByteArray): Throwable? =
        runCatching { XlsxImporter.scanArchive(ByteArrayInputStream(bytes)) }.exceptionOrNull()

    // ---- 1. Oversized non-XML entry ---------------------------------------

    @Test
    fun oversizedBinaryEntryIsRejectedByPerEntryLimit() {
        val bytes = zipOf(
            listOf(
                "xl/workbook.xml" to "<workbook/>".toByteArray(),
                "xl/media/image1.bin" to filler(XlsxImporter.MAX_ENTRY_DECOMPRESSED_BYTES + 1024)
            )
        )
        val failure = scanFailure(bytes)
        assertTrue("Oversized binary entry must be rejected", failure is IllegalArgumentException)
        assertTrue(
            "Rejection must name the offending entry",
            failure!!.message.orEmpty().contains("xl/media/image1.bin")
        )
    }

    // ---- 2. Multiple non-XML entries breaching the cumulative budget ------

    @Test
    fun cumulativeBinaryEntriesCannotBypassTotalDecompressedLimit() {
        // Three 7.5 MiB parts: each under the 8 MiB per-entry cap, but 22.5 MiB together
        // exceeds the 20 MiB cumulative cap. Skipping non-XML entries would let this pass.
        val part = filler(7 * 1024 * 1024 + 512 * 1024)
        val bytes = zipOf(
            listOf(
                "xl/workbook.xml" to "<workbook/>".toByteArray(),
                "media/a.bin" to part,
                "media/b.bin" to part,
                "media/c.bin" to part
            )
        )
        val failure = scanFailure(bytes)
        assertTrue("Cumulative limit must reject many binary parts", failure is IllegalArgumentException)
        assertTrue(
            "Rejection must reference the cumulative limit",
            failure!!.message.orEmpty().contains("Total ukuran")
        )
    }

    // ---- 3. Oversized XML entry -------------------------------------------

    @Test
    fun oversizedXmlEntryIsRejectedByPerEntryLimit() {
        val bytes = zipOf(
            listOf(
                "xl/workbook.xml" to "<workbook/>".toByteArray(),
                "xl/sharedStrings.xml" to filler(XlsxImporter.MAX_ENTRY_DECOMPRESSED_BYTES + 2048)
            )
        )
        val failure = scanFailure(bytes)
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message.orEmpty().contains("xl/sharedStrings.xml"))
    }

    // ---- 4. Total decompressed content over 20 MiB ------------------------

    @Test
    fun xmlAndBinaryPartsCombinedCannotExceedTotalDecompressedLimit() {
        // 6 MiB XML + 7.5 MiB + 7.5 MiB binary = 21 MiB. Every part is individually under the
        // 8 MiB per-entry cap, so only the cumulative 20 MiB rule can reject this archive.
        val part = filler(7 * 1024 * 1024 + 512 * 1024)
        val bytes = zipOf(
            listOf(
                "xl/workbook.xml" to filler(6 * 1024 * 1024),
                "xl/media/a.bin" to part,
                "xl/media/b.bin" to part
            )
        )
        val failure = scanFailure(bytes)
        assertTrue("Combined XML+binary must respect the 20 MiB cap", failure is IllegalArgumentException)
        assertTrue(
            "Rejection must reference the cumulative limit, got: ${failure?.message}",
            failure!!.message.orEmpty().contains("Total ukuran")
        )
    }

    // ---- 5. ZIP entry-count cap -------------------------------------------

    @Test
    fun entryCountCapIsEnforcedRegardlessOfEntryKind() {
        val entries = (0..XlsxImporter.MAX_ZIP_ENTRIES).map { "e_$it.bin" to byteArrayOf(1) }
        val failure = scanFailure(zipOf(entries))
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message.orEmpty().contains("terlalu banyak entri"))
    }

    // ---- 6. Valid XLSX with legitimate binary entries still works ---------

    @Test
    fun validArchiveWithBinaryPartsSucceedsAndRetainsOnlyXmlEntries() {
        val bytes = zipOf(
            listOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "xl/workbook.xml" to "<workbook/>".toByteArray(),
                "xl/worksheets/sheet1.xml" to "<worksheet/>".toByteArray(),
                "xl/media/image1.png" to filler(256 * 1024),
                "docProps/thumbnail.jpeg" to filler(64 * 1024),
                "customXml/item1.dat" to filler(32 * 1024)
            )
        )
        val scanned = XlsxImporter.scanArchive(ByteArrayInputStream(bytes))
        assertEquals(
            setOf("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml"),
            scanned.keys
        )
        assertFalse(scanned.containsKey("xl/media/image1.png"))
        assertFalse(scanned.containsKey("customXml/item1.dat"))
    }

    // ---- 7. Malformed / truncated archive ---------------------------------

    @Test
    fun truncatedArchiveFailsSafelyWithoutEscapingNonIllegalArgumentErrors() {
        val whole = zipOf(
            listOf(
                "xl/workbook.xml" to filler(32 * 1024),
                "xl/worksheets/sheet1.xml" to filler(32 * 1024)
            )
        )
        val truncated = whole.copyOf(whole.size / 2)
        val failure = scanFailure(truncated)
        assertTrue("Truncated ZIP must be rejected", failure != null)
        assertTrue(
            "ZIP/IO faults must surface as IllegalArgumentException, not raw ZipException",
            failure is IllegalArgumentException
        )
    }

    // ---- 8. Formula sanitization unchanged by this remediation -----------

    @Test
    fun formulaSanitizationBehaviourIsPreserved() {
        assertEquals("SUM(1+1)", CsvExporterImporter.sanitizeFormulaText("=SUM(1+1)"))
        assertEquals("cmd", CsvExporterImporter.sanitizeFormulaText("+cmd"))
        assertEquals("-50000", CsvExporterImporter.sanitizeFormulaText("-50000"))
        assertEquals("'=1+1", CsvExporterImporter.neutralizeExportText("=1+1"))
        assertEquals("aman", CsvExporterImporter.neutralizeExportText("aman"))
    }
}
