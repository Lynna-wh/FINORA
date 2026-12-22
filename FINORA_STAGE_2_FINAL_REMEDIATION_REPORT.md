# FINORA — Stage 2 Final Remediation & Readiness Report

## A. Final Status

**`STAGE 2 COMPLETE — READY FOR PRE-STAGE 3 REVIEW`**

All five remediation priorities, state management fixes, security/documentation alignment items, and the two subsequent XLSX remediation rounds have been implemented, built, and verified against deterministic JVM unit tests (`72/72` passing across seven suites), instrumentation compilation (`49` `@Test` methods compiled), and a fresh native Android debug APK. Local `connectedDebugAndroidTest` runtime execution remains unexecuted due to the absence of an emulator AVD or attached Android device (`adb devices -l` empty) and is explicitly reported in Sections G and I.

---

## B. Repository State

- **Repository Root:** `D:\Ghost Project\AI STUDIO\FINORA` (`android\` Gradle root)
- **Active Branch:** `main` (`origin` = `https://github.com/Lynna-wh/FINORA.git`)
- **Starting HEAD (Stage 1 Baseline):** `1b9de1bd96e9de179774e1c9b586fab1bb6bc6c2`
- **Final HEAD:** `1b9de1bd96e9de179774e1c9b586fab1bb6bc6c2` *(no commit, push, tag, release, or AI Studio sync performed)*
- **Working Tree Status:** Modified and untracked Stage 2 remediation changes only (plus existing `review_exports/` directory from the prior read-only export).
- **Modified Tracked Files (`13`):**
  - `FINORA_WALKTHROUGH.md` (append-only)
  - `SECURITY.md`
  - `android/app/src/androidTest/java/com/finora/finance/FinoraDatabaseTest.kt`
  - `android/app/src/main/java/com/finora/finance/MainActivity.kt`
  - `android/app/src/main/java/com/finora/finance/data/local/FinoraDatabase.kt`
  - `android/app/src/main/java/com/finora/finance/data/repository/FinoraRepository.kt`
  - `android/app/src/main/java/com/finora/finance/domain/engine/FinancialEngine.kt`
  - `android/app/src/main/java/com/finora/finance/domain/engine/Formatters.kt`
  - `android/app/src/main/java/com/finora/finance/domain/engine/PlanningEngine.kt`
  - `android/app/src/main/java/com/finora/finance/domain/model/Models.kt`
  - `android/app/src/main/java/com/finora/finance/export/DocumentExporters.kt`
  - `android/app/src/main/java/com/finora/finance/notification/NotificationActionReceiver.kt`
  - `android/app/src/main/java/com/finora/finance/worker/FinoraWorkers.kt`
- **Added Untracked Files (`4`):**
  - `android/app/src/main/java/com/finora/finance/data/local/FinoraPreferencesStore.kt`
  - `android/app/src/main/java/com/finora/finance/data/repository/FinoraBackupCodec.kt`
  - `android/app/src/test/java/com/finora/finance/Stage2DomainAndDataUnitTest.kt`
  - `FINORA_STAGE_2_FINAL_REMEDIATION_REPORT.md`
- **Deleted Files:** None (`0`).
- **Room Schema (`3.json`):** Unchanged (`version = 3`, `MIGRATION_1_2`, `MIGRATION_2_3` preserved; zero destructive migrations).

---

## C. Remediation Matrix

| Priority | Original Defect | Affected File & Function | Root Cause | Code Change | Regression Test | Execution Result | Remaining Risk |
|---|---|---|---|---|---|---|---|
| **P1: Cancellation & Workers** | `runCatching` in suspend paths swallowed `CancellationException`; `RecurringAndReminderWorker` always returned `Result.success()` even on failure | `FinoraRepository.kt` (`processDueRecurringTransactions`, `restoreBackupEnvelope`, `notifyDataMutated`), `FinoraWorkers.kt` (`RecurringAndReminderWorker`), `NotificationActionReceiver.kt`, `MainActivity.kt` (`drainPendingNotificationsIfUnlocked`) | Kotlin stdlib `runCatching` catches `Throwable` including `CancellationException`; worker discarded `failedIds` and exceptions | Added `runCatchingCancellable` rethrowing `CancellationException`; `RecurringAndReminderWorker` returns bounded `Result.retry()` (`MAX_RETRY_ATTEMPTS = 2`) then `Result.failure()`, returning `Result.failure()` if DB unavailable | `Stage2DomainAndDataUnitTest.verifyBackupCodecCompletenessFkRejectionAndCancellableHelper` (JVM); `FinoraDatabaseTest.testScheduledBackupWorkerLifecycleFailureRetryAndCancellation` (`androidTest`) | JVM unit test **PASS**; `androidTest` **COMPILED** | `androidTest` runtime pending emulator/device |
| **P2: Scheduled Backup** | `ScheduledBackupWorker` constructor `(Context, WorkerParameters, FinoraDatabase)` crashed default `WorkerFactory`; no WorkManager scheduling path; metadata recorded `"SUCCESS"` before SAF write & didn't verify/clean failed writes | `FinoraWorkers.kt` (`ScheduledBackupWorker`, `FinoraWorkScheduler`, `SafBackupDestinationSink`), `MainActivity.kt` (`FinoraApp.onCreate`, `FinoraViewModel.setScheduledBackupAction`) | Custom constructor incompatible with WorkManager; `exportBackupEnvelope` wrote metadata eagerly; no `enqueueUniquePeriodicWork` caller | Standard `(Context, WorkerParameters)` constructor + `FinoraWorkScheduler` (`ExistingPeriodicWorkPolicy.UPDATE`/`KEEP`); separated `buildBackupEnvelope` from `recordBackupMetadata`; verified `target.exists() && target.length() > 0` before `"SUCCESS"`, deletes partial file & records `"FAILED"`/`"PERMISSION_REVOKED"` | `FinoraDatabaseTest.testScheduledBackupWorkerLifecycleFailureRetryAndCancellation` (`TestListenableWorkerBuilder`, `WorkManagerTestInitHelper`, revoked/failing/ok/cancelled sinks) | `androidTest` **COMPILED** (includes real `WorkManager` registration & worker construction) | Runtime SAF `DocumentFile` I/O tested via `BackupDestinationSink` seam; device SAF integration requires instrumentation |
| **P3: Backup Consistency & Completeness** | `exportBackupEnvelope` read tables outside a transaction; `AttachmentEntity` & `AuditLogEntity` missing; demo `BudgetPeriodEntity` leaked; FK pre-validation missing for child tables | `FinoraRepository.kt` (`buildBackupEnvelope`, `restoreBackupEnvelope`), `FinoraBackupCodec.kt` (`FinoraBackupPayload`, `decodeAndValidate`), `FinoraDatabase.kt` (`getAllAttachments`, `insertAttachments`, `deleteAllAuditLogs`, `insertAuditLogs`) | Non-transactional sequential DAO calls; partial DTO schema; incomplete FK checks | Wrapped entire snapshot read in `db.withTransaction`; filtered `budgetPeriods`, `savingsContributions`, `debtPayments`, `attachments` against parent non-demo IDs; added `attachments` & `auditLogs` export/restore; added pre-restore FK/bounds checks for all child tables | `Stage2DomainAndDataUnitTest.verifyBackupCodecCompletenessFkRejectionAndCancellableHelper`; `FinoraDatabaseTest.testXlsxResourceBoundsAndBackupEntityCompletenessWithAttachmentsAndDemoFilter` | JVM unit tests **PASS**; `androidTest` **COMPILED** | Attachment binary content at OS `localUri` is device-local; metadata survives restore |
| **P4: CSV Sanitization & XLSX Bounds** | `parseCsv` ran `sanitizeFormulaText` on every cell, flipping `-50000` -> `50000`; `exportTransactions` didn't neutralize formula prefixes on text; `XlsxImporter` used unbounded `zip.readBytes()` | `DocumentExporters.kt` (`CsvExporterImporter`, `XlsxImporter`, `TabularImportEngine`), `Formatters.kt` (`parseRupiahInput`) | `dropWhile { it == '-' }` stripped negative signs on amounts; missing ZIP/XML bounds | Preserved signed numbers (`-50000`, `-Rp 75.000`) through parsing so invalid negative amounts are reported row-by-row; added `neutralizeExportText` on text export columns; enforced `XlsxImporter` limits (`10MB` compressed, `20MB` decompressed, `8MB`/XML, `128` entries, `16` sheets, `25k` rows, `64` cols/row, `250k` cells/sheet, `4096` chars/cell) & caught `XmlPullParserException` | `Stage2DomainAndDataUnitTest.verifyCsvSignedNumbersUnicodeNewlinesFormulaExportAndRoundTrip` + XLSX ZIP entry limit check; `FinoraDatabaseTest.testXlsxResourceBoundsAndBackupEntityCompletenessWithAttachmentsAndDemoFilter` | JVM unit tests **PASS**; `androidTest` **COMPILED** | XML pull-parser bounds live in `androidTest` (needs device/emulator for runtime) |
| **P5: Financial Integrity & Overflow** | `Long` `+`/`-`/`*` and `amount * 10_000L` bps calculations could silently overflow; `runReconciliationAudit` omitted debt state & transfer destination checks; `cashFlowForecast` read `debts.value` non-reactively | `FinancialEngine.kt`, `PlanningEngine.kt`, `FinoraRepository.kt` (`computeCashDelta`, `validateRefundParentInTransaction`, `runIntegrityAndReconciliation`), `MainActivity.kt` (`cashFlowForecast`) | Unchecked `Long` operators; missing `BigInteger` intermediate scaling; 5-arg `combine` omitted `debts` flow | Added `safeAdd`, `safeSub`, `safeMul` (`Math.*Exact`), `safeBpsRatio`, `safeScaledDivide` (`BigInteger` intermediate); extended `runReconciliationAudit` inside `db.withTransaction` with `debts` & transfer-destination checks; included `debts` in reactive `combine` | `Stage2DomainAndDataUnitTest.verifyFinancialOverflowSafetyAndExtendedReconciliationAudit`, `verifyCategoryBreakdownMonthlyTrendAndBudgetEvaluationWithRefundAndTransferExclusion`, `verifySingleFlightMutationExecutorPreventsDuplicateTapsAndPropagatesCancellation` | JVM unit tests **PASS** | Extreme overflow throws `ArithmeticException` surfaced safely by `SingleFlightMutationExecutor` |
| **Sec 6: Security & Docs** | Legacy `SECURITY.md` still described App PIN as active, conflicting with `SECURITY_PRIVACY.md` (`APP_PIN_FEATURE_ENABLED = false`) | `SECURITY.md` | P0 doc predated PIN-deferral decision | Added non-destructive release policy header clarifying App PIN is deferred (`APP_PIN_FEATURE_ENABLED = false`) while active protections remain enabled | Source verification (`APP_PIN_FEATURE_ENABLED = false` at `MainActivity.kt:233`) | Verified on source | None |

---

## D. Backup Coverage Matrix (All 22 Room Entities)

| # | Table / Entity | Exported | Restored | Intentionally Excluded | Pre-Restore Validation & Notes |
|---|---|---|---|---|---|
| 1 | `accounts` (`AccountEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Ledger reconciliation & balance match checked |
| 2 | `categories` (`CategoryEntity`) | Yes | Yes | — | Fallback to default categories if empty |
| 3 | `transactions` (`TransactionEntity`) | Yes (`!isDemo`, valid account) | Yes | Demo rows | Account FK, transfer destination, posting key uniqueness, refund limit checked |
| 4 | `ledger_entries` (`LedgerEntryEntity`) | Yes (by exported `txIds`) | Yes | Demo rows | Balanced DR=CR, no orphans, no overflow |
| 5 | `budgets` (`BudgetEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Positive limits |
| 6 | `budget_periods` (`BudgetPeriodEntity`) | Yes (filtered by `budgetIds`) | Yes | Orphan/demo periods | `budgetId in budgetIds`, non-negative amounts |
| 7 | `savings_goals` (`SavingsGoalEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Snapshot consistent |
| 8 | `savings_contributions` (`SavingsContributionEntity`) | Yes (filtered by `goalIds`) | Yes | Demo/orphan rows | `goalId in goalIds && amount > 0` |
| 9 | `debts` (`DebtEntity`) | Yes (`!isDemo`, valid account) | Yes | Demo rows | `accountId in accountIds`, `0 <= paid <= principal` |
| 10 | `debt_payments` (`DebtPaymentEntity`) | Yes (filtered by `debtIds`) | Yes | Demo/orphan rows | `debtId in debtIds`, `accountId in accountIds`, non-negative |
| 11 | `recurring_transactions` (`RecurringTransactionEntity`) | Yes (`!isDemo`, valid account) | Yes | Demo rows | Account/destination FKs & positive amount |
| 12 | `reminders` (`ReminderEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Preserved |
| 13 | `attachments` (`AttachmentEntity`) | Yes (metadata by `txIds`) | Yes (metadata) | Binary file bytes at `localUri` | `transactionId in txIds && sizeBytes >= 0`; binary files remain OS-managed |
| 14 | `app_settings` (`AppSettingsEntity`) | Yes (non-PIN prefs) | Yes (non-destructive) | Deferred PIN/biometric flags | Existing local PIN/biometric flags preserved untouched |
| 15 | `backup_metadata` (`BackupMetadataEntity`) | No | No | **Intentionally excluded** | Device-local backup execution log; overwritten only locally with new export/restore events |
| 16 | `audit_logs` (`AuditLogEntity`) | Yes | Yes + `BACKUP_RESTORE` log | — | Preserves audit trail without secrets/passphrases |
| 17 | `subscriptions` (`SubscriptionBillEntity`) | Yes (`!isDemo`, valid account) | Yes | Demo rows | `accountId in accountIds && amount > 0` |
| 18 | `subscription_price_history` (`SubscriptionPriceHistoryEntity`) | Yes (filtered by `subIds`) | Yes | Demo/orphan rows | `subscriptionId in subIds` |
| 19 | `subscription_payments` (`SubscriptionPaymentEntity`) | Yes (filtered by `subIds`) | Yes | Demo/orphan rows | `subscriptionId in subIds && accountId in accountIds` |
| 20 | `calendar_custom_events` (`CalendarCustomEventEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Preserved |
| 21 | `emergency_fund_config` (`EmergencyFundConfigEntity`) | Yes | Yes | — | Falls back to default config if absent |
| 22 | `net_worth_snapshots` (`NetWorthSnapshotEntity`) | Yes (`!isDemo`) | Yes | Demo rows | Preserved |

---

## E. Financial Integrity Matrix

- **Transfers:** Atomic debit/credit across accounts; excluded from income, expense, net cash flow, and net worth double-counting; destination FK != source validated (`INVALID_TRANSFER_DESTINATION`).
- **Refunds:** Full and multiple partial refunds supported; over-refund blocked via `FinancialEngine.safeAdd` + parent status/type guard; excluded from income; reconciled against gross expenses.
- **Debt:** Principal (`DEBT_REPAY_PRINCIPAL` / `RECEIVABLE_REPAY_PRINCIPAL`) separated from interest/fees (`DEBT_INTEREST_PAID` / `RECEIVABLE_INTEREST_RECEIVED`); overpayment rejected (`paidPrincipalAmount <= principalAmount`).
- **Recurring Transactions:** Month-end clamping (`Jan 31 -> Feb 28/29 -> Mar 31` via `anchorDayOfMonth`) on `Asia/Jakarta`; idempotent posting keys (`rec:{id}:{periodKey}`); bounded retry in worker.
- **Account Balances & Atomicity:** Derived from double-entry ledger inside `db.withTransaction`; archived/inactive guards enforced; overdraft guard enforced unless `allowOverdraft = true`.
- **Overflow & Reconciliation:** Checked `Long` math (`Math.addExact`/`subtractExact`/`multiplyExact`) + `BigInteger` intermediate scaling for bps/interest; `runIntegrityAndReconciliation()` runs inside `db.withTransaction` across accounts, transactions, ledger entries, and debts.

---

## F. Security Matrix

- **App PIN Deferred:** `APP_PIN_FEATURE_ENABLED = false` (`MainActivity.kt:233`); zero PIN activation/lock/recovery/gated navigation; `SECURITY.md` aligned with `SECURITY_PRIVACY.md`.
- **`FLAG_SECURE` & `hideAmounts`:** Preserved and active (`MainActivity.kt`).
- **Notification Security:** `NotificationActionReceiver` `android:exported="false"`; `PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE`; `NotificationActionStore` idempotency; `runCatchingCancellable`.
- **Backup Crypto & Restore Safety:** AES-256-GCM + PBKDF2 + SHA-256 (`BackupCryptoManager`); full pre-validation before destructive DB replacement; explicit `confirmReplaceExisting = true` required; failed restore leaves existing database untouched.
- **Privacy & Offline:** Zero `android.permission.INTERNET`, zero telemetry/ads/analytics SDKs; no financial amounts or keys logged in backup error metadata.

---

## G. Testing Evidence

- **Command Executed (`D:\Ghost Project\AI STUDIO\FINORA\android`):**
  `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --no-daemon --stacktrace --console=plain`
  -> **Exit Code `0` (`BUILD SUCCESSFUL` in `50s`)** — final run after the XLSX E2E remediation.
- **JVM Unit Tests (`:app:testDebugUnitTest`) — `72/72` PASSED (`0` failed, `0` skipped, `0` errors):**
  - `com.finora.finance.DesignSystemTokenTest`: `3` tests (`3` passed, `0` failed, `0` skipped)
  - `com.finora.finance.FinancialEngineTest`: `5` tests (`5` passed, `0` failed, `0` skipped)
  - `com.finora.finance.FoundationP0UnitTest`: `34` tests (`34` passed, `0` failed, `0` skipped)
  - `com.finora.finance.PlanningAndSecurityUnitTest`: `6` tests (`6` passed, `0` failed, `0` skipped)
  - `com.finora.finance.Stage2DomainAndDataUnitTest`: `9` tests (`9` passed, `0` failed, `0` skipped)
  - `com.finora.finance.XlsxDecompressionSafetyTest`: `8` tests (`8` passed, `0` failed, `0` skipped) — *added in the XLSX decompression remediation*
  - `com.finora.finance.XlsxImportEndToEndTest`: `7` tests (`7` passed, `0` failed, `0` skipped) — *added in the final XLSX E2E remediation*
- **Historical note:** the earlier Stage 2 baseline run reported `57/57` (the five suites above, before the 15 XLSX tests existed). That figure is superseded by the `72/72` result and is retained only as history.
- **Instrumentation Compilation (`:app:compileDebugAndroidTestKotlin`):** **PASS** (`49 @Test` across 5 files: `FinoraDatabaseTest`: `27`, `FinoraComposeUiTest`: `13`, `FinoraWidgetAndNotificationTest`: `7`, `FinoraPinLockScreenUiTest`: `1`, `FinoraAndroidPerformanceTest`: `1`).
- **Instrumentation Runtime (`:app:connectedDebugAndroidTest`):** **NOT EXECUTED** (`adb devices -l` returned `List of devices attached` empty; no local AVD or USB Android device available).

---

## G2. Final XLSX Remediation (this round)

Three independent-review findings were closed. Full detail in
`review_exports/FINAL_STAGE_2_REVIEW_*/CHANGELOG_FINAL_REMEDIATION.md`.

1. **Finding A — real end-to-end XLSX import test.** The importer previously called
   `android.util.Xml.newPullParser()`, which is a throwing stub on the JVM, so no test could reach
   the XML parse path. Production now resolves its parser through a cached
   `XmlPullParserFactory` (`XlsxImporter.newXmlPullParser()`), which is the platform kxml2
   implementation on Android and the same implementation on the JVM test classpath
   (`net.sf.kxml:kxml2:2.3.0`, test scope only — the APK is unaffected).
   `XlsxImportEndToEndTest` now builds a structurally complete workbook (`[Content_Types].xml`,
   `_rels/.rels`, `xl/workbook.xml`, `xl/_rels/workbook.xml.rels`, `xl/sharedStrings.xml`,
   `xl/worksheets/sheet1.xml`, plus real binary media parts) and asserts parsed cell values through
   `XlsxImporter.parseWorkbook`, including shared-string, numeric and inline-string cells, formula
   sanitization, legitimate binary parts, and negative resource cases end-to-end.
2. **Finding B — manifest inside the archive.** `STAGE_2_MANIFEST_SHA256.txt` is now packaged in the
   ZIP and lists every other entry.
3. **Finding C — report consistency.** This document, the export verification report and the
   changelog now all state `72/72`.

---

## H. APK Evidence

- **Path:** `D:\Ghost Project\AI STUDIO\FINORA\android\app\build\outputs\apk\debug\app-debug.apk`
- **Size:** `22,550,726` bytes
- **SHA-256:** `63e20db11f5ff0e1db597f12a3ef75abe017afffcc270a2e97ac0022bdbccc0c`
- **Superseded hashes (historical):** `0c945f4f…62b7eb` (Stage 2 baseline), `42f91c78…b99996` (XLSX decompression fix). Only the hash above corresponds to the current APK.
- **Package Metadata (`aapt2 dump badging`):**
  - `package`: `com.finora.finance`
  - `versionCode`: `2`
  - `versionName`: `1.1.0`
  - `minSdk` (`sdkVersion`): `26`
  - `targetSdk` (`targetSdkVersion`): `35`
  - `INTERNET` permission: **Absent** (offline-first verified).

---

## I. Remaining Issues & Limitations

1. **Instrumentation Runtime Pending:** The `49` `@Test` instrumentation tests (including the new `WorkManagerTestInitHelper` / `TestListenableWorkerBuilder` / `XlsxImporter` XML & `AttachmentEntity` Room tests in `FinoraDatabaseTest.kt`) compiled cleanly but have not been executed on a live Android runtime because no emulator or physical device is attached locally.
2. **XLSX E2E Coverage Boundary:** `XlsxImportEndToEndTest` drives the real `XlsxImporter.parseWorkbook` path, including XML parsing, on the JVM using kxml2. It does not cover `android.util.Xml`-specific behaviour, which no longer exists in the importer, nor `ContentResolver`/SAF stream sources, which remain instrumentation-only.
3. **Stage 3 UI Screens Deferred by Design:** CRUD UI composables (`budget`, `reports`, `subscriptions`, `import/backup` flows) and Glance widget palette updates remain untouched until Stage 3 approval.
4. **Uncommitted Working Tree:** Changes reside locally pending user pre-Stage 3 review and explicit commit/push authorization.

---

**STOPPING — AWAITING USER APPROVAL FOR PRE-STAGE 3 REVIEW.**
