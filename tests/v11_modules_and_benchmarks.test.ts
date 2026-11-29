import { describe, expect, it } from 'vitest';
import { FinoraRepository } from '../src/data/database';
import {
  computeAllAccountBalances,
  computeBudgetStatuses,
  computeCategoryBreakdown,
  computeFinancialPosition,
  computeMonthlyTrend,
  computePeriodSummary,
  runReconciliationAudit,
} from '../src/domain/financialEngine';
import {
  buildFinancialCalendarEvents,
  computeCashFlowForecast,
  computeEmergencyFundStatus,
  computeNetWorthHistorySeries,
  computeSubscriptionCycleKey,
  computeSubscriptionSummary,
  globalSearchAllModules,
  simulateDebtPayoffPlan,
} from '../src/domain/planningEngine';
import { getPeriodRange } from '../src/domain/formatters';
import {
  generateFinancialPdf,
  generateFinancialXlsx,
  generateTransactionsCsv,
  parseXlsxWorkbook,
  previewTabularImport,
} from '../src/io/exporters';
import type { FinoraSnapshot } from '../src/domain/types';

describe('FINORA v1.1 — Refund Accounting Invariants (M02/M05/M08/M09)', () => {
  it('supports partial and full refunds, deducts net expense & budgets without inflating income, and blocks over-refund', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA Utama',
      type: 'BANK',
      openingBalance: 2_000_000,
    });

    await repo.saveBudget({
      name: 'Anggaran Makanan',
      categoryId: 'cat-exp-food',
      periodType: 'MONTHLY',
      limitAmount: 500_000,
    });

    const { transaction: expTx } = await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 300_000,
      accountId: bca.id,
      categoryId: 'cat-exp-food',
      description: 'Belanja Groceries',
    });

    // Partial refund Rp120.000
    await repo.recordRefund({
      parentTransactionId: expTx.id,
      amount: 120_000,
      accountId: bca.id,
      notes: 'Item kosong dikembalikan',
    });

    // Second partial refund Rp180.000 (total = Rp300.000 full refund)
    await repo.recordRefund({
      parentTransactionId: expTx.id,
      amount: 180_000,
      accountId: bca.id,
      notes: 'Sisa pengembalian dana',
    });

    // Over-refund Rp1 must reject
    await expect(
      repo.recordRefund({
        parentTransactionId: expTx.id,
        amount: 1,
        accountId: bca.id,
      }),
    ).rejects.toThrow();

    const snap = repo.getSnapshot();
    const summary = computePeriodSummary(snap, getPeriodRange('LIFETIME'));
    const budgets = computeBudgetStatuses(snap);
    const expenseCat = computeCategoryBreakdown(snap, getPeriodRange('LIFETIME'), 'EXPENSE');
    const audit = runReconciliationAudit(snap);

    expect(snap.accounts[0].cachedBalance).toBe(2_000_000);
    expect(summary.totalIncome).toBe(0); // Refunds must NEVER inflate ordinary income
    expect(summary.grossExpense).toBe(300_000);
    expect(summary.totalRefunds).toBe(300_000);
    expect(summary.totalExpense).toBe(0);
    expect(budgets[0].spentAmount).toBe(0);
    expect(expenseCat.length).toBe(0);
    expect(audit.isHealthy).toBe(true);
  });
});

describe('FINORA v1.1 — Modules M16, M17, M18, M19, M20, M21, M14 & M23', () => {
  it('M16 & M23: creates subscriptions, records price change history, enforces idempotent Mark as Paid & 24h Snooze', async () => {
    const repo = new FinoraRepository();
    const { account: bank } = await repo.createAccount({
      name: 'Mandiri',
      type: 'BANK',
      openingBalance: 1_000_000,
    });

    const dueNow = Date.now() + 2 * 24 * 3600 * 1000;
    const { subscription } = await repo.createSubscriptionBill({
      name: 'Biznet Fiber',
      kind: 'UTILITY',
      amount: 350_000,
      cycle: 'MONTHLY',
      accountId: bank.id,
      categoryId: 'cat-exp-bills',
      nextDueMillis: dueNow,
      reminderDaysBefore: 3,
    });

    // Update tariff and ensure price history is preserved
    await repo.updateSubscriptionBill(subscription.id, { amount: 399_000 }, 'Upgrade kecepatan 150Mbps');
    let snap = repo.getSnapshot();
    expect(snap.subscriptionHistory.length).toBe(1);
    expect(snap.subscriptionHistory[0].oldAmount).toBe(350_000);
    expect(snap.subscriptionHistory[0].newAmount).toBe(399_000);

    const summaryBefore = computeSubscriptionSummary(snap.subscriptions);
    expect(summaryBefore.activeCount).toBe(1);
    expect(summaryBefore.dueSoonCount).toBe(1);
    expect(summaryBefore.monthlyNormalizedTotal).toBe(399_000);

    // Snooze 24h via notification action (M23)
    await repo.snoozeNotificationTarget('SUBSCRIPTION', subscription.id, 24);
    snap = repo.getSnapshot();
    expect(snap.subscriptions[0].nextDueMillis).toBe(dueNow + 24 * 3600 * 1000);

    // Mark as Paid via notification action
    const cycleBeforePay = computeSubscriptionCycleKey(snap.subscriptions[0].nextDueMillis, 'MONTHLY');
    await repo.markSubscriptionPaid(subscription.id, { fromNotificationAction: true });
    snap = repo.getSnapshot();
    expect(snap.accounts[0].cachedBalance).toBe(601_000);
    expect(snap.subscriptions[0].lastPaidCycleKey).toBe(cycleBeforePay);
    expect(snap.subscriptionPayments.length).toBe(1);
    expect(snap.auditLogs[0].action).toBe('NOTIFICATION_ACTION');

    // Re-marking same cycleKey must throw if cycle is unchanged; verify forced duplicate postingKey rejection too
    await repo.updateSubscriptionBill(subscription.id, { nextDueMillis: dueNow + 24 * 3600 * 1000 });
    await expect(
      repo.markSubscriptionPaid(subscription.id, { fromNotificationAction: true }),
    ).rejects.toThrow();
    expect(runReconciliationAudit(repo.getSnapshot()).isHealthy).toBe(true);
  });

  it('M17: aggregates transactions, subscriptions, recurring, debt due dates, reminders, and custom events without ledger mutation', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 5_000_000,
    });
    const now = Date.now();
    const tomorrow = now + 24 * 3600 * 1000;

    await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 75_000,
      accountId: bca.id,
      categoryId: 'cat-exp-food',
      description: 'Makan Siang',
      dateMillis: now,
    });
    await repo.createSubscriptionBill({
      name: 'Spotify',
      kind: 'SUBSCRIPTION',
      amount: 54_990,
      cycle: 'MONTHLY',
      accountId: bca.id,
      nextDueMillis: tomorrow,
    });
    await repo.createRecurringTransaction({
      title: 'Gaji Freelance',
      type: 'INCOME',
      amount: 2_500_000,
      accountId: bca.id,
      categoryId: 'cat-inc-freelance',
      frequency: 'MONTHLY',
      nextRunMillis: tomorrow,
    });
    await repo.createDebtOrReceivable({
      direction: 'BORROWED',
      counterpartyName: 'Budi',
      principalAmount: 1_000_000,
      accountId: bca.id,
      dueDateMillis: tomorrow,
    });
    await repo.createReminder({
      title: 'Bayar Pajak',
      kind: 'CUSTOM',
      dueDateMillis: tomorrow,
    });
    await repo.createCalendarCustomEvent({
      title: 'Bonus Proyek',
      dateMillis: tomorrow,
      amount: 1_500_000,
      kind: 'INCOME_EXPECTED',
    });

    const snapBefore = repo.getSnapshot();
    const events = buildFinancialCalendarEvents(snapBefore, now - 3600 * 1000, now + 10 * 24 * 3600 * 1000);
    const sources = new Set(events.map((e) => e.source));

    expect(sources.has('TRANSACTION')).toBe(true);
    expect(sources.has('SUBSCRIPTION')).toBe(true);
    expect(sources.has('RECURRING')).toBe(true);
    expect(sources.has('DEBT_DUE')).toBe(true);
    expect(sources.has('REMINDER')).toBe(true);
    expect(sources.has('CUSTOM_EVENT')).toBe(true);

    // Calendar projection must never alter balances or ledger entries
    const snapAfter = repo.getSnapshot();
    expect(snapAfter.ledgerEntries.length).toBe(snapBefore.ledgerEntries.length);
    expect(snapAfter.accounts[0].cachedBalance).toBe(5_925_000);
  });

  it('M18: calculates emergency fund target from selected essential categories (minus refunds) & goal progress', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 10_000_000,
    });

    const { transaction: foodTx } = await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 2_000_000,
      accountId: bca.id,
      categoryId: 'cat-exp-food',
      description: 'Belanja Pokok Bulanan',
    });
    await repo.recordRefund({
      parentTransactionId: foodTx.id,
      amount: 500_000,
      accountId: bca.id,
    });
    // Non-essential entertainment expense should not inflate essential calculation when only food is selected
    await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 1_000_000,
      accountId: bca.id,
      categoryId: 'cat-exp-entertainment',
      description: 'Tiket Konser',
    });

    await repo.createSavingsGoal({
      name: 'Dana Darurat Keluarga',
      category: 'EMERGENCY',
      targetAmount: 9_000_000,
      linkedAccountId: bca.id,
      isVirtualAllocation: true,
    });
    const goalId = repo.getSnapshot().savingsGoals[0].id;
    await repo.contributeOrWithdrawSavings({
      goalId,
      kind: 'CONTRIBUTION',
      mode: 'VIRTUAL',
      amount: 3_000_000,
      sourceAccountId: bca.id,
      destinationAccountId: null,
    });
    await repo.updateEmergencyFundConfig({
      targetMonths: 6,
      essentialCategoryIds: ['cat-exp-food'],
      linkedGoalId: goalId,
      monthlyTargetContribution: 1_000_000,
    });

    const status = computeEmergencyFundStatus(repo.getSnapshot());
    expect(status.monthlyEssentialExpense).toBe(1_500_000);
    expect(status.targetFundAmount).toBe(9_000_000);
    expect(status.currentFundAmount).toBe(3_000_000);
    expect(status.deficitAmount).toBe(6_000_000);
    expect(status.monthsCoveredTenths).toBe(20); // 2.0 months covered
    expect(status.estimatedMonthsToTarget).toBe(6);
  });

  it('M19: forecasts cash flow across 7/30/60/90 days, excludes internal transfers, and warns on deficits', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 1_000_000,
    });
    const { account: gopay } = await repo.createAccount({
      name: 'GoPay',
      type: 'EWALLET',
      openingBalance: 0,
    });

    const now = Date.now();
    // Internal recurring transfer must NOT reduce projected total cash
    await repo.createRecurringTransaction({
      title: 'Topup Rutin GoPay',
      type: 'TRANSFER',
      amount: 500_000,
      accountId: bca.id,
      destinationAccountId: gopay.id,
      frequency: 'WEEKLY',
      nextRunMillis: now + 2 * 24 * 3600 * 1000,
    });
    // Heavy bill on day 5 creates negative cash deficit
    await repo.createSubscriptionBill({
      name: 'Sewa Apartemen',
      kind: 'RENT',
      amount: 1_500_000,
      cycle: 'MONTHLY',
      accountId: bca.id,
      nextDueMillis: now + 5 * 24 * 3600 * 1000,
    });

    const forecast7 = computeCashFlowForecast(repo.getSnapshot(), {
      horizonDays: 7,
      includeEstimatedVariableExpense: false,
      lowBalanceThreshold: 300_000,
      nowMillis: now,
    });
    const forecast90 = computeCashFlowForecast(repo.getSnapshot(), {
      horizonDays: 90,
      includeEstimatedVariableExpense: false,
      nowMillis: now,
    });

    expect(forecast7.startingCashBalance).toBe(1_000_000);
    expect(forecast7.endingProjectedBalance).toBe(-500_000);
    expect(forecast7.deficitDayCount).toBeGreaterThan(0);
    expect(forecast90.points.length).toBe(90);
  });

  it('M20: captures net worth snapshots and flags stored snapshots stale on backdated transactions', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 8_000_000,
    });

    const now = Date.now();
    await repo.captureNetWorthSnapshot(now - 32 * 24 * 3600 * 1000);
    let series = computeNetWorthHistorySeries(repo.getSnapshot(), 'MONTHLY', now);
    expect(series.length).toBe(6);
    expect(series[series.length - 1].kind).toBe('CURRENT');
    expect(series.some((p) => p.kind === 'ACTUAL' && !p.isStale)).toBe(true);

    // Backdated expense prior to captured snapshot must mark it stale
    await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 500_000,
      accountId: bca.id,
      categoryId: 'cat-exp-food',
      description: 'Transaksi Mundur',
      dateMillis: now - 40 * 24 * 3600 * 1000,
    });

    series = computeNetWorthHistorySeries(repo.getSnapshot(), 'MONTHLY', now);
    expect(series.some((p) => p.kind === 'ACTUAL' && p.isStale)).toBe(true);
    expect(series[series.length - 1].netWorth).toBe(7_500_000);
  });

  it('M21 & M14: compares Snowball vs Avalanche vs Custom payoff plans without mutating ledger and searches all modules', async () => {
    const repo = new FinoraRepository();
    const { account: bca } = await repo.createAccount({
      name: 'BCA',
      type: 'BANK',
      openingBalance: 20_000_000,
    });

    await repo.createDebtOrReceivable({
      direction: 'BORROWED',
      counterpartyName: 'Kartu Kredit Alpha',
      principalAmount: 4_000_000,
      annualInterestRateBps: 2400, // 24% APR
      minimumMonthlyPayment: 400_000,
      payoffPriorityOrder: 2,
      accountId: bca.id,
    });
    await repo.createDebtOrReceivable({
      direction: 'BORROWED',
      counterpartyName: 'Pinjaman Teman Beta',
      principalAmount: 1_200_000,
      annualInterestRateBps: 0,
      minimumMonthlyPayment: 200_000,
      payoffPriorityOrder: 1,
      accountId: bca.id,
    });

    const snapBefore = repo.getSnapshot();
    const avalanche = simulateDebtPayoffPlan(snapBefore, {
      strategy: 'AVALANCHE',
      extraMonthlyPayment: 500_000,
    });
    const snowball = simulateDebtPayoffPlan(snapBefore, {
      strategy: 'SNOWBALL',
      extraMonthlyPayment: 500_000,
    });

    expect(avalanche.payoffOrder[0].counterpartyName).toBe('Kartu Kredit Alpha');
    expect(snowball.payoffOrder[0].counterpartyName).toBe('Pinjaman Teman Beta');
    expect(avalanche.totalInterestPaid).toBeLessThanOrEqual(snowball.totalInterestPaid);
    expect(avalanche.interestSaved).toBeGreaterThan(0);

    // Simulation must be strictly read-only
    expect(repo.getSnapshot().ledgerEntries.length).toBe(snapBefore.ledgerEntries.length);

    // M14 Global search hits across modules
    await repo.createSubscriptionBill({
      name: 'Alpha Cloud',
      kind: 'SUBSCRIPTION',
      amount: 99_000,
      cycle: 'MONTHLY',
      accountId: bca.id,
      nextDueMillis: Date.now() + 86400000,
    });
    const hits = globalSearchAllModules(repo.getSnapshot(), 'Alpha');
    expect(hits.some((h) => h.moduleLabel === 'Utang')).toBe(true);
    expect(hits.some((h) => h.moduleLabel === 'Langganan & Tagihan')).toBe(true);
  });

  it('M10: round-trips offline XLSX export -> parseXlsxWorkbook -> previewTabularImport with formula sanitization & corrupt ZIP rejection', async () => {
    const repo = new FinoraRepository();
    const { account: acc } = await repo.createAccount({
      name: 'Bank BCA',
      type: 'BANK',
      openingBalance: 3_000_000,
    });
    await repo.recordTransaction({
      type: 'EXPENSE',
      amount: 125_000,
      accountId: acc.id,
      categoryId: 'cat-exp-food',
      description: 'Makan Malam',
    });

    const snap = repo.getSnapshot();
    const xlsxBytes = await generateFinancialXlsx(snap, getPeriodRange('LIFETIME'));
    const sheets = await parseXlsxWorkbook(xlsxBytes);
    expect(sheets.length).toBe(5);
    const txSheet = sheets.find((s) => s.name === 'Transaksi');
    expect(txSheet).toBeDefined();
    expect(txSheet!.rows.length).toBeGreaterThanOrEqual(2);

    // Verify CSV/XLSX formula-injection sanitization
    const maliciousRows = [
      ['Tanggal', 'Tipe', 'Deskripsi', 'Kategori', 'Akun', 'Tujuan', 'Nominal', 'Status', 'Catatan'],
      ['2026-11-28', 'EXPENSE', '=SUM(1+1)', 'Makanan & Minuman', 'Bank BCA', '-', '45000', 'POSTED', '+cmd|calc'],
    ];
    const preview = previewTabularImport(
      maliciousRows,
      true,
      {
        dateCol: 0,
        typeCol: 1,
        descriptionCol: 2,
        categoryCol: 3,
        accountCol: 4,
        amountCol: 6,
        notesCol: 8,
      },
      snap,
      acc.id,
    );
    expect(preview[0].valid).toBe(true);
    expect(preview[0].parsed?.description).toBe('SUM(1+1)');
    expect(preview[0].parsed?.notes).toBe('cmd|calc');

    // Corrupt ZIP bytes must throw descriptive Indonesian error
    await expect(parseXlsxWorkbook(new Uint8Array([1, 2, 3, 4, 5]))).rejects.toThrow(/XLSX tidak valid/i);
  });
});

// ============================================================================
// EXPLICIT SCALE BENCHMARKS: 1,000 / 10,000 / 50,000 TRANSACTIONS
// ============================================================================

function buildSyntheticSnapshot(txCount: number): FinoraSnapshot {
  const repo = new FinoraRepository();
  const base = repo.getSnapshot();
  const now = Date.now();
  const acc1 = {
    id: 'bench-acc-1',
    name: 'Bank BCA Bench',
    type: 'BANK' as const,
    openingBalance: 1_000_000_000,
    cachedBalance: 1_000_000_000,
    currency: 'IDR',
    description: '',
    icon: 'Wallet',
    color: '#7C5CFF',
    isActive: true,
    isArchived: false,
    allowOverdraft: true,
    createdAt: now - 365 * 24 * 3600 * 1000,
    updatedAt: now,
  };
  base.accounts.push(acc1);

  base.budgets.push({
    id: 'bench-bgt-1',
    name: 'Anggaran Makanan Bench',
    categoryId: 'cat-exp-food',
    periodType: 'MONTHLY',
    limitAmount: 50_000_000,
    startDateMillis: null,
    endDateMillis: null,
    warningThresholds: [75, 90, 100],
    isActive: true,
    createdAt: now,
    updatedAt: now,
  });

  base.subscriptions.push({
    id: 'bench-sub-1',
    name: 'Internet Bench',
    kind: 'UTILITY',
    amount: 400_000,
    cycle: 'MONTHLY',
    customIntervalDays: null,
    accountId: acc1.id,
    categoryId: 'cat-exp-bills',
    nextDueMillis: now + 5 * 24 * 3600 * 1000,
    reminderDaysBefore: 3,
    lastPaidCycleKey: null,
    isAutoReminderEnabled: true,
    isActive: true,
    notes: '',
    createdAt: now,
    updatedAt: now,
  });

  const cats = ['cat-exp-food', 'cat-exp-transport', 'cat-exp-bills', 'cat-inc-salary'];
  for (let i = 0; i < txCount; i++) {
    const isInc = i % 10 === 0;
    const isRef = !isInc && i % 25 === 0;
    const type = isInc ? 'INCOME' : isRef ? 'REFUND' : 'EXPENSE';
    const amt = isInc ? 250_000 : 20_000 + (i % 400);
    const txId = `btx-${i}`;
    const dMillis = now - (i % 180) * 12 * 3600 * 1000;
    base.transactions.push({
      id: txId,
      type,
      status: 'POSTED',
      amount: amt,
      accountId: acc1.id,
      destinationAccountId: null,
      categoryId: isInc ? 'cat-inc-salary' : cats[i % 3],
      subcategoryId: null,
      debtId: null,
      savingsGoalId: null,
      sourceName: '',
      description: `Transaksi Skala #${i}`,
      notes: i % 5 === 0 ? 'rutin' : '',
      dateMillis: dMillis,
      attachmentId: null,
      recurringId: null,
      postingKey: `bench:${i}`,
      reconciledAt: null,
      createdAt: now,
      updatedAt: now,
    });
    base.ledgerEntries.push(
      {
        id: `ble-${i}-a`,
        transactionId: txId,
        postingKey: `bench:${i}`,
        side: isInc || isRef ? 'DEBIT' : 'CREDIT',
        kind: 'ASSET_CASH',
        accountId: acc1.id,
        debtId: null,
        savingsGoalId: null,
        categoryId: null,
        amount: amt,
        dateMillis: dMillis,
        isReversed: false,
        reversedByTxId: null,
        createdAt: now,
      },
      {
        id: `ble-${i}-b`,
        transactionId: txId,
        postingKey: `bench:${i}`,
        side: isInc || isRef ? 'CREDIT' : 'DEBIT',
        kind: isInc ? 'REVENUE_INCOME' : 'EXPENSE_OUTFLOW',
        accountId: null,
        debtId: null,
        savingsGoalId: null,
        categoryId: isInc ? 'cat-inc-salary' : cats[i % 3],
        amount: amt,
        dateMillis: dMillis,
        isReversed: false,
        reversedByTxId: null,
        createdAt: now,
      },
    );
  }
  return base;
}

describe('FINORA Scale & Performance Benchmarks (1,000 / 10,000 / 50,000 transactions)', () => {
  for (const N of [1_000, 10_000, 50_000] as const) {
    it(`benchmarks all core queries & planning engines at N=${N.toLocaleString('en-US')} transactions`, async () => {
      const heapBeforeMb = process.memoryUsage().heapUsed / (1024 * 1024);

      const tCreate0 = performance.now();
      const snap = buildSyntheticSnapshot(N);
      const tCreateMs = performance.now() - tCreate0;

      const tSearch0 = performance.now();
      const searchHits = globalSearchAllModules(snap, '#99');
      const filteredSorted = snap.transactions
        .filter((t) => t.type === 'EXPENSE' && t.description.includes('#'))
        .sort((a, b) => b.dateMillis - a.dateMillis)
        .slice(0, 100);
      const tSearchMs = performance.now() - tSearch0;

      const lifetime = getPeriodRange('LIFETIME');
      const tDash0 = performance.now();
      const summary = computePeriodSummary(snap, lifetime);
      const position = computeFinancialPosition(snap);
      const tDashMs = performance.now() - tDash0;

      const tCat0 = performance.now();
      const catBreak = computeCategoryBreakdown(snap, lifetime, 'EXPENSE');
      const trend = computeMonthlyTrend(snap, 6);
      const tCatMs = performance.now() - tCat0;

      const tBgt0 = performance.now();
      const budgets = computeBudgetStatuses(snap);
      const tBgtMs = performance.now() - tBgt0;

      const tBal0 = performance.now();
      const balances = computeAllAccountBalances(snap.accounts, snap.ledgerEntries);
      snap.accounts[0].cachedBalance = balances.get('bench-acc-1') ?? 0;
      const audit = runReconciliationAudit(snap);
      const tBalMs = performance.now() - tBal0;

      const tCash0 = performance.now();
      const forecast = computeCashFlowForecast(snap, { horizonDays: 90 });
      const tCashMs = performance.now() - tCash0;

      const tNw0 = performance.now();
      const nw = computeNetWorthHistorySeries(snap, 'MONTHLY');
      const tNwMs = performance.now() - tNw0;

      const tRep0 = performance.now();
      const csv = generateTransactionsCsv(snap, lifetime);
      const pdf = generateFinancialPdf(snap, lifetime);
      const tRepMs = performance.now() - tRep0;

      const tRec0 = performance.now();
      const repo = new FinoraRepository(snap);
      const recProcessed = await repo.processDueRecurringTransactions();
      const tRecMs = performance.now() - tRec0;

      const heapAfterMb = process.memoryUsage().heapUsed / (1024 * 1024);
      const heapDeltaMb = Math.max(0, heapAfterMb - heapBeforeMb);

      console.info(
        `[FINORA-BENCH N=${N}] create=${tCreateMs.toFixed(1)}ms | search=${tSearchMs.toFixed(1)}ms | dashboard=${tDashMs.toFixed(1)}ms | catTrend=${tCatMs.toFixed(1)}ms | budgets=${tBgtMs.toFixed(1)}ms | balances+audit=${tBalMs.toFixed(1)}ms | forecast90d=${tCashMs.toFixed(1)}ms | netWorth=${tNwMs.toFixed(1)}ms | csv+pdf=${tRepMs.toFixed(1)}ms | recurring=${tRecMs.toFixed(1)}ms | heapDelta=${heapDeltaMb.toFixed(1)}MB`,
      );

      expect(summary.transactionCount).toBe(N);
      expect(searchHits.length).toBeGreaterThan(0);
      expect(filteredSorted.length).toBeGreaterThan(0);
      expect(position.totalAssets).toBeDefined();
      expect(catBreak.length).toBeGreaterThan(0);
      expect(trend.length).toBe(6);
      expect(budgets.length).toBe(1);
      expect(audit.isHealthy).toBe(true);
      expect(forecast.points.length).toBe(90);
      expect(nw.length).toBe(6);
      expect(csv.length).toBeGreaterThan(100);
      expect(pdf.length).toBeGreaterThan(500);
      expect(recProcessed).toBe(0);
    }, 30_000);
  }
});
