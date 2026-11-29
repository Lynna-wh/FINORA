import type {
  Account,
  Budget,
  Category,
  Debt,
  FinoraSnapshot,
  LedgerEntry,
  PeriodRange,
  ReconciliationIssue,
  ReconciliationReport,
  SavingsGoal,
  Transaction,
} from './types';
import { getMonthPeriodKey, getPeriodRange, getPreviousMonthYear, getCurrentJakartaYearMonth } from './formatters';

function assertSafeIntegerAmount(amount: number, label: string): number {
  const truncated = Math.trunc(amount);
  if (!Number.isSafeInteger(truncated) || truncated < 0) {
    throw new Error(`${label} harus berupa bilangan bulat non-negatif yang valid.`);
  }
  return truncated;
}

/**
 * Generates balanced double-entry ledger rows (Debits == Credits) for any transaction.
 */
export function buildLedgerEntriesForTransaction(tx: Transaction): LedgerEntry[] {
  const amt = assertSafeIntegerAmount(tx.amount, 'Nominal transaksi');
  const base = {
    transactionId: tx.id,
    postingKey: tx.postingKey,
    dateMillis: tx.dateMillis,
    isReversed: tx.status === 'REVERSED' || tx.status === 'VOIDED',
    reversedByTxId: null,
    createdAt: tx.createdAt,
  };

  const entry = (
    suffix: string,
    side: 'DEBIT' | 'CREDIT',
    kind: LedgerEntry['kind'],
    refs: Partial<Pick<LedgerEntry, 'accountId' | 'debtId' | 'savingsGoalId' | 'categoryId'>>,
  ): LedgerEntry => ({
    id: `le-${tx.id}-${suffix}`,
    side,
    kind,
    accountId: refs.accountId ?? null,
    debtId: refs.debtId ?? null,
    savingsGoalId: refs.savingsGoalId ?? null,
    categoryId: refs.categoryId ?? null,
    amount: amt,
    ...base,
  });

  switch (tx.type) {
    case 'OPENING_BALANCE':
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId }),
        entry('cr', 'CREDIT', 'EQUITY_OPENING', { accountId: tx.accountId }),
      ];

    case 'INCOME':
    case 'RECEIVABLE_INTEREST_RECEIVED':
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'REVENUE_INCOME', { categoryId: tx.categoryId, debtId: tx.debtId }),
      ];

    case 'EXPENSE':
    case 'DEBT_INTEREST_PAID':
      return [
        entry('dr', 'DEBIT', 'EXPENSE_OUTFLOW', { categoryId: tx.categoryId, debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
      ];

    case 'REFUND':
      // Refund reverses expense outflow without inflating ordinary income
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId, categoryId: tx.categoryId }),
        entry('cr', 'CREDIT', 'EXPENSE_OUTFLOW', { categoryId: tx.categoryId }),
      ];

    case 'TRANSFER':
    case 'SAVINGS_TRANSFER':
      if (!tx.destinationAccountId || tx.destinationAccountId === tx.accountId) {
        throw new Error('Transfer memerlukan akun tujuan yang berbeda dari akun sumber.');
      }
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', {
          accountId: tx.destinationAccountId,
          savingsGoalId: tx.savingsGoalId,
        }),
        entry('cr', 'CREDIT', 'ASSET_CASH', {
          accountId: tx.accountId,
          savingsGoalId: tx.savingsGoalId,
        }),
      ];

    case 'DEBT_BORROW':
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'LIABILITY_DEBT', { debtId: tx.debtId }),
      ];

    case 'DEBT_REPAY_PRINCIPAL':
      return [
        entry('dr', 'DEBIT', 'LIABILITY_DEBT', { debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
      ];

    case 'DEBT_LEND':
      return [
        entry('dr', 'DEBIT', 'ASSET_RECEIVABLE', { debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
      ];

    case 'RECEIVABLE_REPAY_PRINCIPAL':
      return [
        entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId, debtId: tx.debtId }),
        entry('cr', 'CREDIT', 'ASSET_RECEIVABLE', { debtId: tx.debtId }),
      ];

    case 'SAVINGS_ALLOCATION':
      // Virtual allocation memo only: zero impact on ASSET_CASH or assets total
      return [
        entry('dr', 'DEBIT', 'VIRTUAL_SAVINGS_MEMO', { savingsGoalId: tx.savingsGoalId }),
        entry('cr', 'CREDIT', 'VIRTUAL_SAVINGS_MEMO', { accountId: tx.accountId }),
      ];

    case 'RECONCILIATION_ADJUSTMENT': {
      const sign = tx.adjustmentSign ?? 1;
      if (sign >= 0) {
        return [
          entry('dr', 'DEBIT', 'ASSET_CASH', { accountId: tx.accountId }),
          entry('cr', 'CREDIT', 'EQUITY_RECONCILIATION', { accountId: tx.accountId }),
        ];
      }
      return [
        entry('dr', 'DEBIT', 'EQUITY_RECONCILIATION', { accountId: tx.accountId }),
        entry('cr', 'CREDIT', 'ASSET_CASH', { accountId: tx.accountId }),
      ];
    }
  }
}

export function isActiveTransaction(tx: Transaction): boolean {
  return tx.status !== 'REVERSED' && tx.status !== 'VOIDED';
}

/**
 * Computes an account's exact balance from active ledger entries up to an optional timestamp.
 */
export function computeAccountBalanceFromLedger(
  accountId: string,
  ledgerEntries: LedgerEntry[],
  upToMillis?: number,
): number {
  let balance = 0;
  for (const le of ledgerEntries) {
    if (le.isReversed) continue;
    if (le.kind !== 'ASSET_CASH' || le.accountId !== accountId) continue;
    if (upToMillis !== undefined && le.dateMillis > upToMillis) continue;
    balance += le.side === 'DEBIT' ? le.amount : -le.amount;
  }
  return balance;
}

export function computeAllAccountBalances(
  accounts: Account[],
  ledgerEntries: LedgerEntry[],
  upToMillis?: number,
): Map<string, number> {
  const balances = new Map<string, number>();
  for (const acc of accounts) {
    balances.set(acc.id, 0);
  }
  for (const le of ledgerEntries) {
    if (le.isReversed || le.kind !== 'ASSET_CASH' || !le.accountId) continue;
    if (upToMillis !== undefined && le.dateMillis > upToMillis) continue;
    const prev = balances.get(le.accountId) ?? 0;
    balances.set(le.accountId, prev + (le.side === 'DEBIT' ? le.amount : -le.amount));
  }
  return balances;
}

export function computeDebtOutstandingFromLedger(
  debt: Debt,
  ledgerEntries: LedgerEntry[],
): { principalPaid: number; outstanding: number } {
  let issued = 0;
  let repaid = 0;
  for (const le of ledgerEntries) {
    if (le.isReversed || le.debtId !== debt.id) continue;
    if (debt.direction === 'BORROWED' && le.kind === 'LIABILITY_DEBT') {
      if (le.side === 'CREDIT') issued += le.amount;
      else repaid += le.amount;
    } else if (debt.direction === 'LENT' && le.kind === 'ASSET_RECEIVABLE') {
      if (le.side === 'DEBIT') issued += le.amount;
      else repaid += le.amount;
    }
  }
  const basePrincipal = issued > 0 ? issued : debt.principalAmount;
  const principalPaid = issued > 0 ? repaid : debt.paidPrincipalAmount;
  return {
    principalPaid,
    outstanding: Math.max(0, basePrincipal - principalPaid),
  };
}

export interface PeriodSummary {
  range: PeriodRange;
  totalIncome: number;
  totalExpense: number;
  grossExpense: number;
  totalRefunds: number;
  netCashFlow: number;
  incomingTransfers: number;
  outgoingTransfers: number;
  savingsRateBps: number; // 0..10000+ (in basis points, e.g. 2500 = 25%)
  averageDailyExpense: number;
  transactionCount: number;
}

export function computePeriodSummary(
  snapshot: FinoraSnapshot,
  range: PeriodRange,
): PeriodSummary {
  let totalIncome = 0;
  let grossExpense = 0;
  let totalRefunds = 0;
  let incomingTransfers = 0;
  let outgoingTransfers = 0;
  let transactionCount = 0;

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    if (tx.dateMillis < range.startMillis || tx.dateMillis > range.endMillis) continue;
    transactionCount += 1;

    if (tx.type === 'INCOME' || tx.type === 'RECEIVABLE_INTEREST_RECEIVED') {
      totalIncome += tx.amount;
    } else if (tx.type === 'EXPENSE' || tx.type === 'DEBT_INTEREST_PAID') {
      grossExpense += tx.amount;
    } else if (tx.type === 'REFUND') {
      totalRefunds += tx.amount;
    } else if (tx.type === 'TRANSFER' || tx.type === 'SAVINGS_TRANSFER') {
      outgoingTransfers += tx.amount;
      incomingTransfers += tx.amount;
    }
  }

  const totalExpense = grossExpense - totalRefunds;
  const netCashFlow = totalIncome - totalExpense;
  const savingsRateBps =
    totalIncome > 0 ? Math.trunc((netCashFlow * 10_000) / totalIncome) : 0;

  const days = Math.max(
    1,
    Math.ceil((Math.min(range.endMillis, Date.now()) - range.startMillis) / (24 * 3600 * 1000)),
  );
  const averageDailyExpense = Math.trunc(Math.max(0, totalExpense) / days);

  return {
    range,
    totalIncome,
    totalExpense,
    grossExpense,
    totalRefunds,
    netCashFlow,
    incomingTransfers,
    outgoingTransfers,
    savingsRateBps,
    averageDailyExpense,
    transactionCount,
  };
}

export interface FinancialPosition {
  totalAvailableCash: number; // active & non-archived liquid accounts
  totalOwnedAccountBalances: number; // all owned accounts (including inactive/archived non-zero)
  totalReceivables: number;
  totalAssets: number; // owned balances + receivables (never virtual savings!)
  totalLiabilities: number; // borrowed outstanding principal
  netWorth: number; // totalAssets - totalLiabilities
  totalSavingsGoalsAllocated: number;
}

export function computeFinancialPosition(
  snapshot: FinoraSnapshot,
  upToMillis?: number,
): FinancialPosition {
  const balances = computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries, upToMillis);
  let totalAvailableCash = 0;
  let totalOwnedAccountBalances = 0;

  for (const acc of snapshot.accounts) {
    const bal = balances.get(acc.id) ?? 0;
    totalOwnedAccountBalances += bal;
    if (acc.isActive && !acc.isArchived) {
      totalAvailableCash += bal;
    }
  }

  let totalReceivables = 0;
  let totalLiabilities = 0;
  for (const debt of snapshot.debts) {
    const { outstanding } = computeDebtOutstandingFromLedger(debt, snapshot.ledgerEntries);
    if (debt.direction === 'LENT') {
      totalReceivables += outstanding;
    } else {
      totalLiabilities += outstanding;
    }
  }

  const totalAssets = totalOwnedAccountBalances + totalReceivables;
  const netWorth = totalAssets - totalLiabilities;
  const totalSavingsGoalsAllocated = snapshot.savingsGoals.reduce(
    (sum, g) => sum + Math.max(0, g.currentAmount),
    0,
  );

  return {
    totalAvailableCash,
    totalOwnedAccountBalances,
    totalReceivables,
    totalAssets,
    totalLiabilities,
    netWorth,
    totalSavingsGoalsAllocated,
  };
}

export interface CategoryBreakdownItem {
  categoryId: string;
  categoryName: string;
  color: string;
  icon: string;
  amount: number;
  percentageBps: number;
  transactionCount: number;
}

export function computeCategoryBreakdown(
  snapshot: FinoraSnapshot,
  range: PeriodRange,
  kind: 'EXPENSE' | 'INCOME',
): CategoryBreakdownItem[] {
  const catMap = new Map<string, Category>();
  for (const c of snapshot.categories) {
    catMap.set(c.id, c);
  }

  const totals = new Map<string, { amount: number; count: number }>();

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    if (tx.dateMillis < range.startMillis || tx.dateMillis > range.endMillis) continue;
    if (kind === 'EXPENSE') {
      if (tx.type === 'EXPENSE' || tx.type === 'DEBT_INTEREST_PAID') {
        const catId = tx.categoryId ?? 'cat-exp-other';
        const prev = totals.get(catId) ?? { amount: 0, count: 0 };
        totals.set(catId, { amount: prev.amount + tx.amount, count: prev.count + 1 });
      } else if (tx.type === 'REFUND') {
        const catId = tx.categoryId ?? 'cat-exp-other';
        const prev = totals.get(catId) ?? { amount: 0, count: 0 };
        totals.set(catId, { amount: prev.amount - tx.amount, count: prev.count + 1 });
      }
    } else {
      if (tx.type === 'INCOME' || tx.type === 'RECEIVABLE_INTEREST_RECEIVED') {
        const catId = tx.categoryId ?? 'cat-inc-other';
        const prev = totals.get(catId) ?? { amount: 0, count: 0 };
        totals.set(catId, { amount: prev.amount + tx.amount, count: prev.count + 1 });
      }
    }
  }

  let grandTotal = 0;
  const normalizedTotals = new Map<string, { amount: number; count: number }>();
  for (const [categoryId, stat] of totals.entries()) {
    const netAmt = Math.max(0, stat.amount);
    if (netAmt > 0) {
      normalizedTotals.set(categoryId, { amount: netAmt, count: stat.count });
      grandTotal += netAmt;
    }
  }

  const items: CategoryBreakdownItem[] = [];
  for (const [categoryId, stat] of normalizedTotals.entries()) {
    const cat = catMap.get(categoryId);
    items.push({
      categoryId,
      categoryName: cat?.name ?? 'Lainnya',
      color: cat?.color ?? '#64748B',
      icon: cat?.icon ?? 'Tag',
      amount: stat.amount,
      percentageBps: grandTotal > 0 ? Math.trunc((stat.amount * 10_000) / grandTotal) : 0,
      transactionCount: stat.count,
    });
  }

  return items.sort((a, b) => b.amount - a.amount);
}

export interface BudgetStatus {
  budget: Budget;
  categoryName: string;
  categoryColor: string;
  range: PeriodRange;
  spentAmount: number;
  remainingAmount: number;
  utilizationBps: number; // e.g., 7500 = 75%
  triggeredThreshold: number | null;
}

export function computeBudgetStatuses(
  snapshot: FinoraSnapshot,
  yearMonth?: { year: number; month: number },
): BudgetStatus[] {
  const now = Date.now();
  const ym = yearMonth ?? getCurrentJakartaYearMonth(now);
  const catMap = new Map(snapshot.categories.map((c) => [c.id, c]));

  return snapshot.budgets
    .filter((b) => b.isActive)
    .map((budget) => {
      let range: PeriodRange;
      if (budget.periodType === 'WEEKLY') {
        range = getPeriodRange('WEEK', now, snapshot.settings.firstDayOfWeek);
      } else if (
        budget.periodType === 'CUSTOM' &&
        budget.startDateMillis !== null &&
        budget.endDateMillis !== null
      ) {
        range = getPeriodRange('CUSTOM', now, 1, budget.startDateMillis, budget.endDateMillis);
      } else {
        range = getPeriodRange('MONTH', now, 1, undefined, undefined, ym);
      }

      let rawSpent = 0;
      for (const tx of snapshot.transactions) {
        if (!isActiveTransaction(tx)) continue;
        if (tx.dateMillis < range.startMillis || tx.dateMillis > range.endMillis) continue;
        // Transfers, loan principals, receivable principals, and virtual savings NEVER count as budget spending
        if (tx.type !== 'EXPENSE' && tx.type !== 'DEBT_INTEREST_PAID' && tx.type !== 'REFUND') {
          continue;
        }
        if (budget.categoryId !== null && tx.categoryId !== budget.categoryId) continue;
        rawSpent += tx.type === 'REFUND' ? -tx.amount : tx.amount;
      }
      const spentAmount = Math.max(0, rawSpent);

      const remainingAmount = budget.limitAmount - spentAmount;
      const utilizationBps =
        budget.limitAmount > 0
          ? Math.trunc((spentAmount * 10_000) / budget.limitAmount)
          : 0;
      const pct = utilizationBps / 100;
      const sortedThresholds = [...budget.warningThresholds].sort((a, b) => b - a);
      const triggeredThreshold = sortedThresholds.find((t) => pct >= t) ?? null;
      const cat = budget.categoryId ? catMap.get(budget.categoryId) : null;

      return {
        budget,
        categoryName: cat?.name ?? 'Semua Pengeluaran',
        categoryColor: cat?.color ?? '#7C5CFF',
        range,
        spentAmount,
        remainingAmount,
        utilizationBps,
        triggeredThreshold,
      };
    });
}

export interface MonthlyTrendPoint {
  periodKey: string;
  label: string;
  income: number;
  expense: number;
  netCashFlow: number;
}

export function computeMonthlyTrend(
  snapshot: FinoraSnapshot,
  monthsBack = 6,
  anchorYearMonth?: { year: number; month: number },
): MonthlyTrendPoint[] {
  let cursor = anchorYearMonth ?? getCurrentJakartaYearMonth();
  const months: Array<{ year: number; month: number; range: PeriodRange; key: string; label: string }> = [];
  for (let i = 0; i < monthsBack; i++) {
    const range = getPeriodRange('MONTH', Date.now(), 1, undefined, undefined, cursor);
    const shortLabel = new Intl.DateTimeFormat('id-ID', {
      month: 'short',
    }).format(new Date(Date.UTC(cursor.year, cursor.month - 1, 15)));
    months.unshift({
      year: cursor.year,
      month: cursor.month,
      range,
      key: `${cursor.year}-${String(cursor.month).padStart(2, '0')}`,
      label: shortLabel,
    });
    cursor = getPreviousMonthYear(cursor.year, cursor.month);
  }

  const buckets = months.map((m) => ({
    periodKey: m.key,
    label: m.label,
    start: m.range.startMillis,
    end: m.range.endMillis,
    income: 0,
    expense: 0,
  }));
  const minStart = buckets[0]?.start ?? 0;
  const maxEnd = buckets[buckets.length - 1]?.end ?? 0;

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    if (tx.dateMillis < minStart || tx.dateMillis > maxEnd) continue;
    const isInc = tx.type === 'INCOME' || tx.type === 'RECEIVABLE_INTEREST_RECEIVED';
    const isExp = tx.type === 'EXPENSE' || tx.type === 'DEBT_INTEREST_PAID';
    const isRef = tx.type === 'REFUND';
    if (!isInc && !isExp && !isRef) continue;
    for (const b of buckets) {
      if (tx.dateMillis >= b.start && tx.dateMillis <= b.end) {
        if (isInc) b.income += tx.amount;
        else if (isExp) b.expense += tx.amount;
        else if (isRef) b.expense -= tx.amount;
        break;
      }
    }
  }

  return buckets.map((b) => ({
    periodKey: b.periodKey,
    label: b.label,
    income: b.income,
    expense: b.expense,
    netCashFlow: b.income - b.expense,
  }));
}

export interface FinancialInsight {
  id: string;
  tone: 'positive' | 'warning' | 'neutral';
  title: string;
  detail: string;
}

export function generateHonestInsights(
  snapshot: FinoraSnapshot,
  yearMonth?: { year: number; month: number },
): FinancialInsight[] {
  const ym = yearMonth ?? getCurrentJakartaYearMonth();
  const currentRange = getPeriodRange('MONTH', Date.now(), 1, undefined, undefined, ym);
  const currentSummary = computePeriodSummary(snapshot, currentRange);

  if (currentSummary.transactionCount < 2) {
    return [
      {
        id: 'insight-insufficient',
        tone: 'neutral',
        title: 'Data belum mencukupi untuk analisis tren',
        detail:
          'Catat minimal beberapa transaksi pemasukan atau pengeluaran pada periode ini agar FINORA dapat menghitung rasio tabungan dan perbandingan bulanan secara akurat.',
      },
    ];
  }

  const insights: FinancialInsight[] = [];
  const prevYm = getPreviousMonthYear(ym.year, ym.month);
  const prevRange = getPeriodRange('MONTH', Date.now(), 1, undefined, undefined, prevYm);
  const prevSummary = computePeriodSummary(snapshot, prevRange);

  if (prevSummary.totalExpense > 0 && currentSummary.totalExpense > 0) {
    const delta = currentSummary.totalExpense - prevSummary.totalExpense;
    const pct = Math.abs(Math.trunc((delta * 100) / prevSummary.totalExpense));
    insights.push({
      id: 'insight-mom-expense',
      tone: delta <= 0 ? 'positive' : 'warning',
      title:
        delta <= 0
          ? `Pengeluaran turun ${pct}% dibanding bulan lalu`
          : `Pengeluaran naik ${pct}% dibanding bulan lalu`,
      detail:
        delta <= 0
          ? 'Disiplin belanja membaik pada periode berjalan berdasarkan perbandingan buku besar antarbulan.'
          : 'Tinjau kategori pengeluaran terbesar Anda agar tetap berada di dalam batas anggaran.',
    });
  } else {
    insights.push({
      id: 'insight-no-prev',
      tone: 'neutral',
      title: 'Belum ada data pembanding bulan sebelumnya',
      detail: 'Perbandingan antarbulan akan otomatis muncul setelah dua bulan memiliki catatan transaksi.',
    });
  }

  if (currentSummary.totalIncome > 0) {
    const savingsPct = Math.trunc(currentSummary.savingsRateBps / 100);
    insights.push({
      id: 'insight-savings-rate',
      tone: savingsPct >= 20 ? 'positive' : savingsPct >= 0 ? 'neutral' : 'warning',
      title: `Rasio arus kas bersih ${savingsPct}%`,
      detail:
        savingsPct >= 20
          ? 'Porsi surplus pemasukan di atas 20% memberi ruang sehat untuk dana darurat dan target tabungan.'
          : savingsPct >= 0
            ? 'Arus kas masih positif; tingkatkan selisih pemasukan dan pengeluaran untuk mempercepat tabungan.'
            : 'Pengeluaran melebihi pemasukan periode ini sehingga menggerus saldo kas.',
    });
  }

  const breakdowns = computeCategoryBreakdown(snapshot, currentRange, 'EXPENSE');
  if (breakdowns.length > 0) {
    const top = breakdowns[0];
    insights.push({
      id: 'insight-top-cat',
      tone: 'neutral',
      title: `Kategori terbesar: ${top.categoryName}`,
      detail: `Menyumbang ${Math.trunc(top.percentageBps / 100)}% dari total pengeluaran periode ini (${top.transactionCount} transaksi).`,
    });
  }

  return insights;
}

/**
 * Audits accounts, transactions, and ledger entries for balance mismatches,
 * orphaned entries, unbalanced postings, duplicate posting keys, and invalid account links.
 */
export function runReconciliationAudit(snapshot: FinoraSnapshot): ReconciliationReport {
  const issues: ReconciliationIssue[] = [];
  const accountIds = new Set(snapshot.accounts.map((a) => a.id));
  const txMap = new Map(snapshot.transactions.map((t) => [t.id, t]));
  const ledgerByTx = new Map<string, LedgerEntry[]>();
  const seenPostingKeys = new Set<string>();

  for (const tx of snapshot.transactions) {
    if (!accountIds.has(tx.accountId)) {
      issues.push({
        id: `issue-acc-${tx.id}`,
        severity: 'HIGH',
        code: 'INVALID_ACCOUNT_LINK',
        entityId: tx.id,
        description: `Transaksi "${tx.description}" merujuk ke akun yang tidak ditemukan (${tx.accountId}).`,
      });
    }
    if (tx.destinationAccountId && !accountIds.has(tx.destinationAccountId)) {
      issues.push({
        id: `issue-dest-${tx.id}`,
        severity: 'HIGH',
        code: 'INVALID_ACCOUNT_LINK',
        entityId: tx.id,
        description: `Transaksi "${tx.description}" merujuk ke akun tujuan yang tidak ditemukan (${tx.destinationAccountId}).`,
      });
    }
    if (isActiveTransaction(tx)) {
      if (seenPostingKeys.has(tx.postingKey)) {
        issues.push({
          id: `issue-dup-${tx.id}`,
          severity: 'HIGH',
          code: 'DUPLICATE_POSTING_KEY',
          entityId: tx.id,
          description: `Kunci posting duplikat terdeteksi (${tx.postingKey}) pada "${tx.description}".`,
        });
      }
      seenPostingKeys.add(tx.postingKey);
    }
  }

  for (const le of snapshot.ledgerEntries) {
    if (!txMap.has(le.transactionId)) {
      issues.push({
        id: `issue-orphan-${le.id}`,
        severity: 'HIGH',
        code: 'ORPHANED_LEDGER_ENTRY',
        entityId: le.id,
        description: `Entri buku besar ${le.id} tidak memiliki transaksi induk (${le.transactionId}).`,
      });
    }
    const list = ledgerByTx.get(le.transactionId) ?? [];
    list.push(le);
    ledgerByTx.set(le.transactionId, list);
  }

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    const entries = (ledgerByTx.get(tx.id) ?? []).filter((e) => !e.isReversed);
    if (entries.length === 0) {
      issues.push({
        id: `issue-nole-${tx.id}`,
        severity: 'HIGH',
        code: 'MISSING_LEDGER_ENTRIES',
        entityId: tx.id,
        description: `Transaksi aktif "${tx.description}" tidak memiliki entri buku besar.`,
      });
      continue;
    }
    const dr = entries.filter((e) => e.side === 'DEBIT').reduce((s, e) => s + e.amount, 0);
    const cr = entries.filter((e) => e.side === 'CREDIT').reduce((s, e) => s + e.amount, 0);
    if (dr !== cr) {
      issues.push({
        id: `issue-unbal-${tx.id}`,
        severity: 'HIGH',
        code: 'UNBALANCED_TRANSACTION_LEDGER',
        entityId: tx.id,
        description: `Entri buku besar transaksi "${tx.description}" tidak seimbang (Debit ${dr} vs Kredit ${cr}).`,
        expectedValue: dr,
        actualValue: cr,
      });
    }
  }

  const ledgerBalances = computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries);
  for (const acc of snapshot.accounts) {
    const derived = ledgerBalances.get(acc.id) ?? 0;
    if (acc.cachedBalance !== derived) {
      issues.push({
        id: `issue-bal-${acc.id}`,
        severity: 'HIGH',
        code: 'ACCOUNT_BALANCE_MISMATCH',
        entityId: acc.id,
        description: `Saldo tersimpan akun "${acc.name}" berbeda dengan jumlah buku besar.`,
        expectedValue: derived,
        actualValue: acc.cachedBalance,
      });
    }
  }

  return {
    checkedAt: Date.now(),
    isHealthy: issues.length === 0,
    totalAccountsChecked: snapshot.accounts.length,
    totalTransactionsChecked: snapshot.transactions.length,
    totalLedgerEntriesChecked: snapshot.ledgerEntries.length,
    issues,
  };
}

/**
 * Checks for soft duplicate transaction warnings (same account, amount, type, and same Jakarta day).
 */
export function findPotentialDuplicateTransactions(
  transactions: Transaction[],
  candidate: {
    type: Transaction['type'];
    amount: number;
    accountId: string;
    dateMillis: number;
    excludeId?: string;
  },
): Transaction[] {
  const dayKey = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Jakarta' }).format(
    new Date(candidate.dateMillis),
  );
  return transactions.filter((tx) => {
    if (!isActiveTransaction(tx)) return false;
    if (candidate.excludeId && tx.id === candidate.excludeId) return false;
    if (tx.type !== candidate.type || tx.amount !== candidate.amount || tx.accountId !== candidate.accountId) {
      return false;
    }
    const txDay = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Jakarta' }).format(
      new Date(tx.dateMillis),
    );
    return txDay === dayKey;
  });
}

export function computeNextRecurringMillis(
  currentMillis: number,
  frequency: FinoraSnapshot['recurringTransactions'][number]['frequency'],
  customIntervalDays?: number | null,
): number {
  const d = new Date(currentMillis);
  switch (frequency) {
    case 'DAILY':
      return currentMillis + 24 * 3600 * 1000;
    case 'WEEKLY':
      return currentMillis + 7 * 24 * 3600 * 1000;
    case 'MONTHLY':
      d.setUTCMonth(d.getUTCMonth() + 1);
      return d.getTime();
    case 'QUARTERLY':
      d.setUTCMonth(d.getUTCMonth() + 3);
      return d.getTime();
    case 'YEARLY':
      d.setUTCFullYear(d.getUTCFullYear() + 1);
      return d.getTime();
    case 'CUSTOM':
      return currentMillis + Math.max(1, customIntervalDays ?? 30) * 24 * 3600 * 1000;
  }
}

export function computeRecurringPeriodKey(
  runMillis: number,
  frequency: FinoraSnapshot['recurringTransactions'][number]['frequency'],
): string {
  if (frequency === 'MONTHLY' || frequency === 'QUARTERLY') {
    return getMonthPeriodKey(runMillis);
  }
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Jakarta' }).format(new Date(runMillis));
}
