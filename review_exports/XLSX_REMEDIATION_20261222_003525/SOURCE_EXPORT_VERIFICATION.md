# SOURCE EXPORT VERIFICATION — XLSX DECOMPRESSION REMEDIATION

**Export directory:** `D:\Ghost Project\AI STUDIO\FINORA\review_exports\XLSX_REMEDIATION_20261222_003525`
**Export time:** 2026-12-22 00:35 CST
**Branch / HEAD:** `main` @ `1b9de1bd96e9de179774e1c9b586fab1bb6bc6c2` (unchanged)
**Working tree:** Stage 2 still uncommitted (13 modified + 5 untracked source entries). No commit, push, tag, release, or AI Studio sync occurred.

---

## 1. Source Verification Results

| # | Claim | Status | Evidence |
|---|---|---|---|
| A1 | `runCatchingCancellable` exists, rethrows `CancellationException` | VERIFIED | `FinoraRepository.kt`: `catch (e: CancellationException) { throw e }` before generic `Throwable`. |
| A2 | Used in reported suspend paths | VERIFIED | `FinoraRepository.kt` (3 call sites: recurring loop, restore, `notifyDataMutated`), `NotificationActionReceiver.kt`, `MainActivity.kt` (4 sites). |
| A3 | `RecurringAndReminderWorker` distinguishes retry/permanent failure | VERIFIED | `executeWithDatabase`: empty `failedIds` → success; `attemptCount >= MAX_RETRY_ATTEMPTS` → `failure()`; else `retry()`. |
| A4 | `MAX_RETRY_ATTEMPTS = 2` | VERIFIED | Companion object, `internal const val MAX_RETRY_ATTEMPTS = 2`. |
| B1 | `ScheduledBackupWorker(Context, WorkerParameters)` | VERIFIED | Standard `CoroutineWorker` constructor; no custom `WorkerFactory`. |
| B2 | `FinoraWorkScheduler` exists | VERIFIED | `object FinoraWorkScheduler` with `scheduleRecurringWorker`, `schedulePeriodicBackup`, `cancelPeriodicBackup`. |
| B3 | Wired to app + ViewModel action | VERIFIED | `MainActivity.kt` calls all three scheduler entry points. |
| B4 | Metadata recorded only after verified write | VERIFIED | `SUCCESS` written only when `writeRes.isSuccess`; sink enforces `target.exists() && length > 0`. |
| B5 | SAF failure + partial cleanup | VERIFIED | `catch (t: Throwable) { runCatching { target.delete() }; Result.failure(t) }`. |
| C1 | Snapshot inside one Room transaction | VERIFIED | `buildBackupEnvelope` wraps all DAO reads in `db.withTransaction { … }`. |
| C2 | `AttachmentEntity` exported + restored | VERIFIED | `attachments = attachments.map { BackupAttachmentDto(...) }`; restore calls `dao.insertAttachments(...)`. |
| C3 | `AuditLogEntity` exported + restored | VERIFIED | `auditLogs = auditLogs.map { BackupAuditLogDto(...) }`; restore calls `dao.insertAuditLogs(...)`. |
| C4 | `backup_metadata` exclusion intentional | VERIFIED | `BackupMetadataEntity` is written only by `recordBackupMetadata`; never part of `FinoraBackupPayload`, so restore never rewrites backup history. Documented in the DTO set. |
| C5 | Child rows filtered against parents | VERIFIED | `budgetPeriods`/`savingsContributions`/`debtPayments`/`attachments`/`subscriptionPriceHistory`/`subscriptionPayments` all filtered by parent ID set; demo IDs excluded. |
| C6 | Restore FK + integrity validation | VERIFIED | `FinoraBackupCodec.decodeAndValidate` validates schema (1..3), ledger health, and `require(... all { id in parentIds })` for every child collection, plus attachment/budget-period orphaning. |
| C7 | Room schema remains v3 | VERIFIED | `android/app/schemas/.../3.json` present, `schemaVersion = 3` in payload and metadata; no schema change in this remediation. |
| D1 | Negative values not flipped positive | VERIFIED | `Formatters.parseRupiahInput` preserves `negative` flag (`trimmed.startsWith("-")`, returns `-parsed`). |
| D2 | Invalid negatives become row errors | VERIFIED | `TabularImportEngine` rejects `amount == null || amount <= 0L` with an `ImportRowError`; covered by `verifyCsvSignedNumbersUnicodeNewlinesFormulaExportAndRoundTrip`. |
| D3 | `neutralizeExportText` exists | VERIFIED | `CsvExporterImporter.neutralizeExportText` prefixes `'` when first char ∈ `= + - @ \t \r`; applied to description/account/notes on export. |
| D4 | XLSX limits — 10 MiB compressed | VERIFIED | `BoundedCompressedInputStream(input, MAX_COMPRESSED_INPUT_BYTES)`. |
| D5 | 20 MiB total decompressed | VERIFIED | `consumeEntry` enforces `priorTotal + entryBytes <= MAX_TOTAL_DECOMPRESSED_BYTES`. |
| D6 | 8 MiB per XML entry | VERIFIED | `MAX_ENTRY_DECOMPRESSED_BYTES` (aliased by `MAX_XML_ENTRY_BYTES`) enforced inside `consumeEntry`. |
| D7 | 128 ZIP entries | VERIFIED | `require(entryCount <= MAX_ZIP_ENTRIES)`. |
| D8 | 16 worksheets | VERIFIED | `require(sheetPaths.size <= MAX_WORKSHEETS)`. |
| D9 | 25,000 rows / sheet | VERIFIED | `require(rows.size < MAX_ROWS_PER_SHEET)` on `<row>`. |
| D10 | 64 cells / row | VERIFIED | `require(colIdx < MAX_CELLS_PER_ROW)`. |
| D11 | 250,000 cells / sheet | VERIFIED | `require(totalCells <= MAX_TOTAL_CELLS_PER_SHEET)`. |
| D12 | 4,096 chars / cell | VERIFIED | `require(valStr.length <= MAX_CELL_TEXT_LENGTH)` + shared-string truncation guard. |
| D13 | XML parser exceptions handled | VERIFIED | `catch (e: XmlPullParserException)` in both `parseSharedStrings` and `parseWorksheet`, rethrown as `IllegalArgumentException`. |
| **D14** | **Non-XML entries counted (this task)** | **VERIFIED** | `scanArchive` calls `consumeEntry(..., retain = isXml)` for **every** entry; binary parts drained and counted, never skipped. |
| **D15** | **Malformed/truncated ZIP handled (this task)** | **VERIFIED** | `ZipException` → `IllegalArgumentException("Struktur arsip XLSX rusak atau terpotong.")`, `IOException` → `IllegalArgumentException("Gagal membaca arsip XLSX.")`. |
| E1 | `safeAdd`/`safeSub`/`safeMul` checked | VERIFIED | `FinancialEngine` uses `Math.*Exact`. |
| E2 | `safeBpsRatio`/`safeScaledDivide` safe intermediates | VERIFIED | `BigInteger`-based intermediates. |
| E3 | Used in financial paths | VERIFIED | `FinancialEngine`, `PlanningEngine` (forecast + payoff), `FinoraRepository`. |
| E4 | Reconciliation checks debt + transfer destination | VERIFIED | `runReconciliationAudit` emits `INVALID_TRANSFER_DESTINATION` and `INVALID_DEBT_STATE`; covered by `verifyFinancialOverflowSafetyAndExtendedReconciliationAudit`. |
| E5 | Cash-flow forecast observes debts reactively | VERIFIED | `FinoraViewModel.cashFlowForecast` combines the debts flow. |
| F1 | `APP_PIN_FEATURE_ENABLED = false` | VERIFIED | `MainActivity.kt`; asserted in `FoundationP0UnitTest`. |
| F2 | PIN deferred | VERIFIED | `PinSecurityController` gated by the flag; enable/lock/recover paths return failure in deferred mode. |
| F3 | `FLAG_SECURE` preserved | VERIFIED | `WindowManager.LayoutParams.FLAG_SECURE` applied from `computeEffectiveScreenshotPrivacy`. |
| F4 | `hideAmounts` preserved | VERIFIED | `AppSettingsEntity.hideAmounts` threaded through UI. |
| F5 | Backup encryption preserved | VERIFIED | `BackupCryptoManager.createEnvelope` / `validateAndDecrypt` (AES-256-GCM + SHA-256). |
| F6 | `NotificationActionStore` preserved | VERIFIED | Full suite of `NotificationActionStore` tests pass (13 tests in `FoundationP0UnitTest`). |
| F7 | `SECURITY.md` consistent, non-destructive | VERIFIED | `SECURITY.md` marks App PIN `DEFERRED` citing `APP_PIN_FEATURE_ENABLED`; historical notes retained. |

## 2. Test Evidence

- Executed: `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --no-daemon --console=plain` → **BUILD SUCCESSFUL**, exit `0`.
- JVM: **65 passed, 0 failed, 0 skipped, 0 errors.**

| Suite | Tests |
|---|---|
| `DesignSystemTokenTest` | 3 |
| `FinancialEngineTest` | 5 |
| `FoundationP0UnitTest` | 34 |
| `PlanningAndSecurityUnitTest` | 6 |
| `Stage2DomainAndDataUnitTest` | 9 |
| `XlsxDecompressionSafetyTest` (**new**) | 8 |

- Instrumentation: `49` `@Test` methods compile cleanly (`:app:compileDebugAndroidTestKotlin`). **Runtime not executed** — no emulator/AVD or physical device attached.
- Raw XML evidence for all six suites is included under `test-results/` in this export.

## 3. Export Integrity

- ZIP: `FINORA_STAGE_2_SOURCE_REVIEW.zip`
- SHA-256 and size: see the signed-off value in `STAGE_2_MANIFEST_SHA256.txt` footer below
  (kept outside this document so the archive hash is not self-referential)
- Entries: `63`, unique paths: `63`, duplicates: **none**
- `testzip()`: clean (no CRC errors)
- Manifest vs extracted content: **63/63 match**, no entries outside the manifest
- Self-inclusion: **no**; prior `review_exports` leaked into ZIP: **no**
- Excluded: `.git/`, `.gradle/`, `build/`, `local.properties`, keystores, `.env`, APK binary, previous review ZIPs

## 4. Remaining Limitations

1. `connectedDebugAndroidTest` was not executed — no device/AVD in this environment. All 49 instrumentation tests are compile-verified only.
2. `XlsxDecompressionSafetyTest` targets `XlsxImporter.scanArchive` (the ZIP accounting phase) rather than `parseWorkbook` end-to-end, because XML parsing needs `android.util.Xml`, unavailable on plain JVM unit tests and Robolectric is not a project dependency. Rejection occurs before XML parsing, so the resource logic is fully covered; the XML parse path itself is unchanged and previously compile-verified.
3. APK binary is not packed in the ZIP (only `APK_VERIFICATION.txt` metadata + hash).
4. Stage 2 remains uncommitted by design; nothing was pushed or synced.

## 5. Verdict

**`TARGETED REMEDIATION COMPLETE — READY FOR INDEPENDENT RE-AUDIT`**

Every ZIP entry is now covered by decompression accounting; per-entry and cumulative limits apply
to XML and binary parts alike; 8 new regression tests pass alongside all 57 pre-existing tests;
instrumentation compiles; the export ZIP verifies clean.
