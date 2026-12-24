# REMEDIATION_CHANGELOG — XLSX DECOMPRESSION SAFETY

**Scope:** Stage 2 targeted remediation only. No Stage 3 work, no schema/migration change, no
unrelated refactor, no commit/push/sync.

**Baseline:** `main` @ `1b9de1bd96e9de179774e1c9b586fab1bb6bc6c2` (unchanged; Stage 2 remains uncommitted).

---

## 1. Root cause

`XlsxImporter.parseWorkbook` read only entries ending in `.xml`. Non-XML entries were skipped by
`nextEntry` without ever being drained, so:

- Their decompressed bytes were never counted against the 20 MiB cumulative budget.
- They were never checked against any per-entry cap.
- An attacker could park an arbitrarily large `xl/media/*.bin` (or many mid-size parts) inside a
  small (<10 MiB compressed) archive and inflate unbounded memory/CPU before any XML rule applied.

The per-entry (8 MiB) and cumulative (20 MiB) limits therefore only protected the XML subset.

## 2. Changes (2 files)

### `android/app/src/main/java/com/finora/finance/export/DocumentExporters.kt`

| Change | Detail |
|---|---|
| New constant | `MAX_ENTRY_DECOMPRESSED_BYTES = 8 * 1024 * 1024` — applies to **every** entry, XML or binary. `MAX_XML_ENTRY_BYTES` is now an alias of it, so the XML rule is unchanged. |
| Loop rewritten | `parseWorkbook`'s ZIP loop moved into new `internal fun scanArchive(input): Map<String, ByteArray>`. Every entry is passed to `consumeEntry(...)` regardless of type. |
| `readBoundedEntryBytes` → `consumeEntry` | Signature now `consumeEntry(zip, entryName, priorTotal, retain): DrainedEntry`. It always reads the entry to EOF through an 8 KiB buffer, always enforces both limits, and only allocates a `ByteArrayOutputStream` when `retain = true` (XML). Binary entries are counted and discarded instead of being buffered. |
| Return type | New `private class DrainedEntry(bytes: ByteArray?, decompressedBytes: Long)` so the caller accumulates `totalDecompressed` for all entries, not just retained XML. |
| Failure mapping | `ZipException` → `IllegalArgumentException("Struktur arsip XLSX rusak atau terpotong.")`; `IOException` → `IllegalArgumentException("Gagal membaca arsip XLSX.")`; existing `IllegalArgumentException` rethrown untouched. Raw ZIP/IO faults no longer escape the importer. |
| Retained behaviour | XML parsing, `MAX_ZIP_ENTRIES`, `MAX_WORKSHEETS`, rows/cols/cells/text caps, `sanitizeFormulaText`, and row-error reporting are untouched. |

### `android/app/src/test/java/com/finora/finance/XlsxDecompressionSafetyTest.kt` (new, 8 tests)

Exercises the real enforcement path (`scanArchive`), not an isolated helper:

1. `oversizedBinaryEntryIsRejectedByPerEntryLimit` — 8 MiB+1 KiB `xl/media/image1.bin`.
2. `cumulativeBinaryEntriesCannotBypassTotalDecompressedLimit` — three 7.5 MiB binaries (22.5 MiB).
3. `oversizedXmlEntryIsRejectedByPerEntryLimit` — 8 MiB+2 KiB `xl/sharedStrings.xml`.
4. `xmlAndBinaryPartsCombinedCannotExceedTotalDecompressedLimit` — 6 MiB XML + 2×7.5 MiB binary.
5. `entryCountCapIsEnforcedRegardlessOfEntryKind` — 129 binary entries.
6. `validArchiveWithBinaryPartsSucceedsAndRetainsOnlyXmlEntries` — legitimate `.png`/`.jpeg`/`.dat` accepted; only XML retained.
7. `truncatedArchiveFailsSafelyWithoutEscapingNonIllegalArgumentErrors` — archive cut in half still fails as `IllegalArgumentException`.
8. `formulaSanitizationBehaviourIsPreserved` — `sanitizeFormulaText` / `neutralizeExportText` unchanged.

`scanArchive` is used directly because XML parsing depends on `android.util.Xml`, which is not
available on plain JVM unit tests (no Robolectric in this project). Rejection happens before any
XML parsing, so these tests are deterministic and cover the resource logic exactly.

## 3. Test evidence delta

| | Before | After |
|---|---|---|
| JVM unit tests | 57 passed | **65 passed, 0 failed, 0 skipped, 0 errors** |
| New suite | — | `XlsxDecompressionSafetyTest` 8/8 |
| Instrumentation | 49 `@Test` compiled | 49 `@Test` compiled (unchanged) |
| Instrumentation runtime | not executed (no device/AVD) | not executed (no device/AVD) |

Difference explained: 57 + 8 new XLSX regression tests = 65. No existing test was removed,
weakened, or ignored.

## 4. Verification commands actually run

```
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --no-daemon --console=plain
```

- Run 1 (after implementation, before fixture fix): `BUILD FAILED`, 65 tests / 1 failed —
  `xmlAndBinaryPartsCombinedCannotExceedTotalDecompressedLimit` used a 16 MiB part, which tripped
  the per-entry cap before the cumulative rule could be observed. Fixture corrected to 2×7.5 MiB.
- Run 2 (final): `BUILD SUCCESSFUL in 28s`, exit code `0`, 65/65 passed.

`connectedDebugAndroidTest` was **not** run: `adb devices -l` reports no attached device or AVD.

## 5. APK

Rebuilt by `:app:assembleDebug` as part of the run above.

- size: `22,550,342` bytes
- sha256: `42f91c787689cdcbda46fc4eaa322c923fd16e635194af0b5dce9d8c8eb99996`
- `com.finora.finance`, versionCode `2`, versionName `1.1.0`, minSdk `26`, targetSdk `35`
- no `android.permission.INTERNET`

This supersedes the pre-remediation APK hash `0c945f4f...`. The binary is not packed into the
source ZIP; only `APK_VERIFICATION.txt` accompanies it.
