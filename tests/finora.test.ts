import { describe, expect, it } from 'vitest';
import JSZip from 'jszip';
import { FinoraRepository } from '../src/data/database';
import {
  computeAllAccountBalances,
  computeBudgetStatuses,
  computeFinancialPosition,
  computePeriodSummary,
  findPotentialDuplicateTransactions,
  runReconciliationAudit,
} from '../src/domain/financialEngine';
import { formatIDR, getPeriodRange, parseRupiahInput } from '../src/domain/formatters';
import {
  createBackupEnvelope,
  hashPinPBKDF2,
  validateAndParseBackupEnvelope,
  verifyPinPBKDF2,
} from '../src/security/crypto';
import {
  generateFinancialPdf,
  generateFinancialXlsx,
  generateTransactionsCsv,
  parseCsvRows,
  previewCsvImport,
} from '../src/io/exporters';

describe('FINORA Financial Engine & Accounting Invariants', () => {
  it('formats and parses Indonesian Rupiah integers without floating-point errors', () => {
    expect(formatIDR(1_500_000)).toBe('Rp1.500.000');
    expect(formatIDR(-250_000)).toBe('-Rp250.000');
    expect(formatIDR(1_500_000, true)).toBe('Rp••••••');
    expect(parseRupiahInput('Rp1.500.000')).toBe(1_500_000);
    expect(parseRupiahInput('250000')).toBe(250_000);
    expect(parseRupiahInput('abc')).toBeNull();
  });

  it('verifies Master Plan v2.0 Rupiah walkthrough: transfers, virtual savings, debt, receivable & interest', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'Bank BCA',
      type: 'BANK',
      openingBalance: 10_000_000,
    });
    const { account: cash } = await repo.createAccount({
      name: 'Tunai',
      type: 'CASH',
      openingBalance: 500_000,
    });
    const { account: gopay } = await repo.createAccount({
      name: 'GoPay',
      type: 'EWALLET',
      openingBalance: 0,
    });

    // Step 1: Transfer Rp1.000.000 BCA -> GoPay
    await repo.recordTransaction({
      type: 'TRANSFER',
      amount: 1_000_000,
      accountId: bca.id,
      destinationAccountId: gopay.id,
      description: 'Top up GoPay',
    });

    // Step 2: Virtual savings goal Rp2.000.000 on BCA (must not double-count assets or create expense)
    await repo.createSavingsGoal({
      name: 'Dana Darurat',
      category: 'EMERGENCY',
      targetAmount: 10_000_000,
      linkedAccountId: bca.id,
      isVirtualAllocation: true,
    });
    const goalId = repo.getSnapshot().savingsGoals[0].id;
    await repo.contributeOrWithdrawSavings({
      goalId,
      kind: 'CONTRIBUTION',
      mode: 'VIRTUAL',
      amount: 2_000_000,
      sourceAccountId: bca.id,
      destinationAccountId: null,
    });

    let snap = repo.getSnapshot();
    let pos = computeFinancialPosition(snap);
    expect(pos.totalAssets).toBe(10_500_000);
    expect(pos.netWorth).toBe(10_500_000);

    // Step 3: Borrow Rp3.000.000 into BCA (Net Worth unchanged, Cash Flow Rp0)
    await repo.createDebtOrReceivable({
      direction: 'BORROWED',
      counterpartyName: 'Koperasi',
      principalAmount: 3_000_000,
      accountId: bca.id,
    });
    snap = repo.getSnapshot();
    pos = computeFinancialPosition(snap);
    expect(pos.totalAvailableCash).toBe(13_500_000);
    expect(pos.totalLiabilities).toBe(3_000_000);
    expect(pos.netWorth).toBe(10_500_000);

    // Step 4: Repay Rp1.000.000 principal + Rp50.000 interest
    const debtId = snap.debts[0].id;
    await repo.recordDebtPayment({
      debtId,
      principalAmount: 1_000_000,
      interestAmount: 50_000,
      accountId: bca.id,
    });

    // Step 5: Lend Rp500.000 from Cash
    await repo.createDebtOrReceivable({
      direction: 'LENT',
      counterpartyName: 'Rama',
      principalAmount: 500_000,
      accountId: cash.id,
    });

    snap = repo.getSnapshot();
    pos = computeFinancialPosition(snap);
    const lifetime = getPeriodRange('LIFETIME');
    const summary = computePeriodSummary(snap, lifetime);
    const balances = computeAllAccountBalances(snap.accounts, snap.ledgerEntries);

    expect(balances.get(bca.id)).toBe(10_950_000);
    expect(balances.get(cash.id)).toBe(0);
    expect(balances.get(gopay.id)).toBe(1_000_000);
    expect(pos.totalReceivables).toBe(500_000);
    expect(pos.totalAssets).toBe(12_450_000);
    expect(pos.totalLiabilities).toBe(2_000_000);
    expect(pos.netWorth).toBe(10_450_000);
    expect(summary.totalIncome).toBe(0);
    expect(summary.totalExpense).toBe(50_000);
    expect(summary.netCashFlow).toBe(-50_000);
    expect(runReconciliationAudit(snap).isHealthy).toBe(true);
  });

  it('enforces overdraft rules, prevents same-account transfer, and excludes transfers from budgets', async () => {
    const repo = new FinoraRepository();
    const { account: dompet } = await repo.createAccount({
      name: 'Dompet',
      type: 'CASH',
      openingBalance: 100_000,
      allowOverdraft: false,
    });
    const { account: bank } = await repo.createAccount({
      name: 'Bank',
      type: 'BANK',
      openingBalance: 500_000,
    });

    await expect(
      repo.recordTransaction({
        type: 'EXPENSE',
        amount: 150_000,
        accountId: dompet.id,
        categoryId: 'cat-exp-food',
        description: 'Overdraft attempt',
      }),
    ).rejects.toThrow();

    await expect(
      repo.recordTransaction({
        type: 'TRANSFER',
        amount: 50_000,
        accountId: dompet.id,
        destinationAccountId: dompet.id,
        description: 'Self transfer',
      }),
    ).rejects.toThrow();

    await repo.saveBudget({
      name: 'Anggaran Makanan',
      categoryId: 'cat-exp-food',
      periodType: 'MONTHLY',
      limitAmount: 200_000,
    });

    await repo.recordTransaction({
      type: 'TRANSFER',
      amount: 100_000,
      accountId: bank.id,
      destinationAccountId: dompet.id,
      description: 'Isi dompet',
    });
    await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 160_000,
      accountId: dompet.id,
      categoryId: 'cat-exp-food',
      description: 'Makan malam',
    });

    const statuses = computeBudgetStatuses(repo.getSnapshot());
    expect(statuses[0].spentAmount).toBe(160_000);
    expect(statuses[0].remainingAmount).toBe(40_000);
    expect(statuses[0].utilizationBps).toBe(8000);
    expect(statuses[0].triggeredThreshold).toBe(75);
  });
});

describe('Transaction Audit Trail, Reversal, Recurring Idempotency & Reconciliation', () => {
  it('reverses ledger entries on edit, leaves zero orphans on delete, and protects reconciled transactions', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 1_000_000,
    });

    const { transaction: tx } = await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 200_000,
      accountId: bca.id,
      categoryId: 'cat-exp-food',
      description: 'Belanja',
    });
    expect(repo.getSnapshot().accounts[0].cachedBalance).toBe(800_000);

    await repo.editTransaction(tx.id, { amount: 300_000 });
    let snap = repo.getSnapshot();
    expect(snap.accounts[0].cachedBalance).toBe(700_000);
    expect(snap.ledgerEntries.filter((le) => le.transactionId === tx.id && le.isReversed).length).toBe(2);
    expect(runReconciliationAudit(snap).isHealthy).toBe(true);

    // Reconcile lock
    await repo.toggleReconciledTransaction(tx.id);
    await expect(repo.deleteTransaction(tx.id, false)).rejects.toThrow();

    await repo.deleteTransaction(tx.id, true);
    snap = repo.getSnapshot();
    expect(snap.accounts[0].cachedBalance).toBe(1_000_000);
    expect(snap.ledgerEntries.some((le) => le.transactionId === tx.id)).toBe(false);
  });

  it('detects tampered cachedBalance and prevents duplicate recurring postings', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 2_000_000,
    });

    await repo.createRecurringTransaction({
      title: 'Langganan Internet',
      type: 'EXPENSE',
      amount: 350_000,
      accountId: bca.id,
      categoryId: 'cat-exp-communication',
      frequency: 'MONTHLY',
      nextRunMillis: Date.now() - 1000,
    });

    const firstRun = await repo.processDueRecurringTransactions();
    const secondRun = await repo.processDueRecurringTransactions();
    expect(firstRun).toBe(1);
    expect(secondRun).toBe(0);

    const dups = findPotentialDuplicateTransactions(repo.getSnapshot().transactions, {
      type: 'EXPENSE',
      amount: 350_000,
      accountId: bca.id,
      dateMillis: Date.now() - 1000,
    });
    expect(dups.length).toBe(1);

    const tampered = repo.getSnapshot();
    tampered.accounts[0].cachedBalance = 999_999;
    const audit = runReconciliationAudit(tampered);
    expect(audit.isHealthy).toBe(false);
    expect(audit.issues.some((i) => i.code === 'ACCOUNT_BALANCE_MISMATCH')).toBe(true);
  });
});

describe('Security, Encrypted Backup, CSV Import/Export, XLSX, PDF & Demo Isolation', () => {
  it('hashes PIN with PBKDF2-SHA256 and validates encrypted AES-256-GCM backups', async () => {
    const { hashBase64, saltBase64 } = await hashPinPBKDF2('482910');
    expect(hashBase64).not.toContain('482910');
    expect(await verifyPinPBKDF2('482910', hashBase64, saltBase64)).toBe(true);
    expect(await verifyPinPBKDF2('000000', hashBase64, saltBase64)).toBe(false);

    const repo = new FinoraRepository();
    await repo.loadDemoData();
    const snap = repo.getSnapshot();

    const envelope = await createBackupEnvelope(snap, 'SandiKuat#2026');
    expect(envelope.encrypted).toBe(true);
    const raw = JSON.stringify(envelope);

    const wrongPass = await validateAndParseBackupEnvelope(raw, 'SalahSandi');
    expect(wrongPass.valid).toBe(false);

    const ok = await validateAndParseBackupEnvelope(raw, 'SandiKuat#2026');
    expect(ok.valid).toBe(true);
    expect(ok.snapshot?.accounts.length).toBe(snap.accounts.length);

    // Tamper checksum
    const tamperedEnv = { ...envelope, checksumSha256: 'deadbeef' };
    const tamperedRes = await validateAndParseBackupEnvelope(JSON.stringify(tamperedEnv), 'SandiKuat#2026');
    expect(tamperedRes.valid).toBe(false);
  });

  it('exports valid CSV, multi-sheet XLSX, PDF, previews CSV import errors, and isolates demo data', async () => {
    const repo = new FinoraRepository();
    await repo.createAccount({
      name: 'Rekening Asli',
      type: 'BANK',
      openingBalance: 1_000_000,
    });
    await repo.loadDemoData();
    expect(repo.getSnapshot().accounts.length).toBe(5);

    await repo.clearDemoData();
    expect(repo.getSnapshot().accounts.length).toBe(1);
    expect(repo.getSnapshot().accounts[0].name).toBe('Rekening Asli');

    const snap = repo.getSnapshot();
    const range = getPeriodRange('LIFETIME');
    const csv = generateTransactionsCsv(snap, range);
    expect(csv).toContain('OPENING_BALANCE');

    const xlsxBytes = await generateFinancialXlsx(snap, range);
    const zip = await JSZip.loadAsync(xlsxBytes);
    expect(zip.file('xl/workbook.xml')).not.toBeNull();
    expect(zip.file('xl/worksheets/sheet5.xml')).not.toBeNull();

    const pdfBytes = generateFinancialPdf(snap, range);
    const pdfHeader = new TextDecoder().decode(pdfBytes.slice(0, 5));
    expect(pdfHeader).toBe('%PDF-');

    const rows = parseCsvRows(
      'Tanggal,Tipe,Deskripsi,Kategori,Akun,Nominal\n2026-11-29,Pengeluaran,Kopi,Makanan,Rekening Asli,25000\nBAD_DATE,Pengeluaran,Rusak,Makanan,Rekening Asli,abc',
    );
    const preview = previewCsvImport(
      rows,
      true,
      {
        dateCol: 0,
        typeCol: 1,
        descriptionCol: 2,
        categoryCol: 3,
        accountCol: 4,
        amountCol: 5,
        notesCol: -1,
      },
      snap,
      snap.accounts[0].id,
    );
    expect(preview[0].valid).toBe(true);
    expect(preview[0].parsed?.amount).toBe(25_000);
    expect(preview[1].valid).toBe(false);
  });

  it('handles 10,000+ transactions efficiently within performance budget', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA Scale Test',
      type: 'BANK',
      openingBalance: 500_000_000,
    });

    const snap = repo.getSnapshot();
    const baseTime = Date.now();
    for (let i = 0; i < 10_000; i++) {
      const txId = `scale-tx-${i}`;
      const amt = 10_000 + (i % 500);
      snap.transactions.push({
        id: txId,
        type: 'EXPENSE',
        status: 'POSTED',
        amount: amt,
        accountId: bca.id,
        destinationAccountId: null,
        categoryId: 'cat-exp-food',
        subcategoryId: null,
        debtId: null,
        savingsGoalId: null,
        sourceName: '',
        description: `Transaksi #${i}`,
        notes: '',
        dateMillis: baseTime - i * 60_000,
        attachmentId: null,
        recurringId: null,
        postingKey: `scale:${i}`,
        reconciledAt: null,
        createdAt: baseTime,
        updatedAt: baseTime,
      });
      snap.ledgerEntries.push(
        {
          id: `le-${txId}-dr`,
          transactionId: txId,
          postingKey: `scale:${i}`,
          side: 'DEBIT',
          kind: 'EXPENSE_OUTFLOW',
          accountId: null,
          debtId: null,
          savingsGoalId: null,
          categoryId: 'cat-exp-food',
          amount: amt,
          dateMillis: baseTime - i * 60_000,
          isReversed: false,
          reversedByTxId: null,
          createdAt: baseTime,
        },
        {
          id: `le-${txId}-cr`,
          transactionId: txId,
          postingKey: `scale:${i}`,
          side: 'CREDIT',
          kind: 'ASSET_CASH',
          accountId: bca.id,
          debtId: null,
          savingsGoalId: null,
          categoryId: null,
          amount: amt,
          dateMillis: baseTime - i * 60_000,
          isReversed: false,
          reversedByTxId: null,
          createdAt: baseTime,
        },
      );
    }

    const start = performance.now();
    const balances = computeAllAccountBalances(snap.accounts, snap.ledgerEntries);
    snap.accounts[0].cachedBalance = balances.get(bca.id) ?? 0;
    const summary = computePeriodSummary(snap, getPeriodRange('LIFETIME'));
    const audit = runReconciliationAudit(snap);
    const elapsedMs = performance.now() - start;

    expect(summary.transactionCount).toBe(10_001);
    expect(audit.isHealthy).toBe(true);
    expect(elapsedMs).toBeLessThan(1500);
  });
});
