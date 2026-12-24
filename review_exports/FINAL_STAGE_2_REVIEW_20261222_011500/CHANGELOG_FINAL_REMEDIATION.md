# CHANGELOG — FINAL STAGE 2 REMEDIATION

**Baseline:** `main` @ `1b9de1bd96e9de179774e1c9b586fab1bb6bc6c2` (Stage 2 uncommitted; unchanged by this round).
**Scope:** close the three independent-review findings (A: XLSX E2E, B: manifest, C: report consistency). No Stage 3 work, no schema/migration change, no commit/push/sync.

---

## Finding A — real XLSX end-to-end import test

### Root cause
`XlsxImporter.parseSharedStrings` and `parseWorksheet` obtained their parser from
`android.util.Xml.newPullParser()`. On the JVM unit-test classpath `android.util.Xml` is the
AGP *mockable* stub whose methods throw `RuntimeException("Stub!")`, so no unit test could ever
reach the XML parse path. Every existing XLSX test stopped at the ZIP/resource layer, which is
why `validArchiveWithBinaryPartsSucceedsAndRetainsOnlyXmlEntries` only proved `scanArchive`.

### Production change (1 file)
`android/app/src/main/java/com/finora/finance/export/DocumentExporters.kt`
- Dropped `import android.util.Xml`.
- Added a cached `private val xmlParserFactory: XmlPullParserFactory by lazy { XmlPullParserFactory.newInstance().apply { isNamespaceAware = false } }`
  and `internal fun newXmlPullParser()`.
- Both parse sites now use `newXmlPullParser()`.

On Android `XmlPullParserFactory.newInstance()` resolves to the platform kxml2 parser, i.e. the
same implementation `android.util.Xml` used. Behaviour is unchanged on device; the importer is
now testable off-device.

### Test dependency
`android/app/build.gradle.kts`: `testImplementation("net.sf.kxml:kxml2:2.3.0")` — the exact parser
Android ships, test scope only. The APK is unaffected (kxml2 is already part of the Android
platform, so nothing is added to the packaged app).

### New tests
`android/app/src/test/java/com/finora/finance/XlsxImportEndToEndTest.kt` (7 tests), all driving the
real `XlsxImporter.parseWorkbook` on a structurally complete workbook (`[Content_Types].xml`,
`_rels/.rels`, `xl/workbook.xml`, `xl/_rels/workbook.xml.rels`, `xl/sharedStrings.xml`,
`xl/worksheets/sheet1.xml`, plus binary media parts):

| Test | Proves |
|---|---|
| `validWorkbookWithBinaryMediaImportsEndToEnd` | Workbook imports; shared-string, numeric and inline-string cells parse to exact expected values; binary media is not a false rejection. |
| `multipleLegitimateBinaryPartsAreNotRejected` | Three binary parts (`.png`, `.jpeg`, `.emf`) still import cleanly. |
| `formulaSanitizationAppliesToImportedCellValues` | `=SUM(1+1) Belanja` → `SUM(1+1) Belanja`, `+cmd` → `cmd`; numeric cells untouched. |
| `endToEndOversizedBinaryEntryIsRejected` | 8 MiB + 4 KiB binary part rejected with the entry named. |
| `endToEndCumulativeDecompressedLimitIsRejected` | 3 × 7 MiB parts (each legal alone) rejected by the 20 MiB cumulative rule. |
| `endToEndOversizedXmlEntryIsRejected` | Oversized `xl/sharedStrings.xml` rejected. |
| `endToEndTruncatedArchiveIsRejectedSafely` | Half-truncated archive rejected as `IllegalArgumentException`. |

### Limits
All configured limits were left unchanged (10 MiB compressed, 20 MiB total, 8 MiB per entry,
128 entries, 16 sheets, 25,000 rows, 64 cells/row, 250,000 cells/sheet, 4,096 chars/cell).

---

## Finding B — complete SHA256 manifest

The previous export's `STAGE_2_MANIFEST_SHA256.txt` existed on disk but was **not packed into the
ZIP**. This export packs it.

Rules applied:
- One line per entry: `<sha256>  <relative/posix/path>`, UTF-8, `\n` separated, sorted.
- The manifest lists every ZIP entry **except itself**. A manifest that contains its own hash is
  mathematically impossible to satisfy (hash of the file depends on the hash written inside it),
  so self-listing is deliberately omitted and this exception is the only one. The manifest's own
  SHA-256 is recorded in `ZIP_SHA256.txt` outside the archive.
- The ZIP's own hash is never written inside the ZIP; it is recorded in `ZIP_SHA256.txt`.

---

## Finding C — report synchronization

`FINORA_STAGE_2_FINAL_REMEDIATION_REPORT.md` previously opened with `57/57` while the latest
evidence showed a larger number. Now:
- Executive summary, Section G, and this changelog all state **`72/72`**.
- The `57/57` figure appears exactly once, explicitly labelled *historical* (pre-XLSX-remediation baseline).
- Section G2 documents this round; Section H carries only the current APK hash with superseded hashes labelled historical.
- Instrumentation runtime is never claimed as passing.

---

## Test-count evolution

| Round | JVM tests | Suites added |
|---|---|---|
| Stage 2 baseline | 57 | — |
| XLSX decompression safety | 65 | `XlsxDecompressionSafetyTest` (8) |
| This round | **72** | `XlsxImportEndToEndTest` (7) |

Instrumentation: `49` `@Test` compiled, unchanged. Runtime still **not executed** (no device/AVD).

---

## Build command and result

```
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --no-daemon --stacktrace --console=plain
```
Exit code `0`, `BUILD SUCCESSFUL in 50s`, 72/72 JVM tests passed, 0 failed, 0 skipped, 0 errors.
