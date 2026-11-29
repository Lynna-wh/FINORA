import type {
  DebtPayoffStrategy,
  FinoraSnapshot,
  SubscriptionBill,
  SubscriptionCycle,
} from './types';
import {
  JAKARTA_TZ,
  formatDateID,
  getCurrentJakartaYearMonth,
  getMonthPeriodKey,
  getPreviousMonthYear,
  jakartaDateEndMillis,
  jakartaDateStartMillis,
} from './formatters';
import {
  computeAllAccountBalances,
  computeDebtOutstandingFromLedger,
  computeFinancialPosition,
  isActiveTransaction,
} from './financialEngine';

const DAY_MS = 24 * 3600 * 1000;

export function getJakartaDayKey(dateMillis: number): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: JAKARTA_TZ }).format(new Date(dateMillis));
}

// ============================================================================
// M16: SUBSCRIPTION & BILL MANAGER
// ============================================================================

export function computeSubscriptionCycleKey(dueMillis: number, cycle: SubscriptionCycle): string {
  if (cycle === 'MONTHLY' || cycle === 'QUARTERLY') {
    return getMonthPeriodKey(dueMillis);
  }
  if (cycle === 'YEARLY') {
    return getJakartaDayKey(dueMillis).slice(0, 4);
  }
  return getJakartaDayKey(dueMillis);
}

export function computeNextSubscriptionDueMillis(
  currentDueMillis: number,
  cycle: SubscriptionCycle,
  customIntervalDays?: number | null,
): number {
  const d = new Date(currentDueMillis);
  switch (cycle) {
    case 'WEEKLY':
      return currentDueMillis + 7 * DAY_MS;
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
      return currentDueMillis + Math.max(1, customIntervalDays ?? 30) * DAY_MS;
  }
}

export function normalizeMonthlyCostIDR(sub: SubscriptionBill): number {
  if (!sub.isActive) return 0;
  switch (sub.cycle) {
    case 'WEEKLY':
      return Math.trunc((sub.amount * 52) / 12);
    case 'MONTHLY':
      return sub.amount;
    case 'QUARTERLY':
      return Math.trunc(sub.amount / 3);
    case 'YEARLY':
      return Math.trunc(sub.amount / 12);
    case 'CUSTOM': {
      const days = Math.max(1, sub.customIntervalDays ?? 30);
      return Math.trunc((sub.amount * 30) / days);
    }
  }
}

export interface SubscriptionSummary {
  activeCount: number;
  monthlyNormalizedTotal: number;
  annualNormalizedTotal: number;
  dueSoonCount: number;
  overdueCount: number;
  unpaidCycleTotal: number;
}

export function computeSubscriptionSummary(
  subscriptions: SubscriptionBill[],
  nowMillis = Date.now(),
): SubscriptionSummary {
  let activeCount = 0;
  let monthlyNormalizedTotal = 0;
  let dueSoonCount = 0;
  let overdueCount = 0;
  let unpaidCycleTotal = 0;

  for (const sub of subscriptions) {
    if (!sub.isActive) continue;
    activeCount += 1;
    const monthly = normalizeMonthlyCostIDR(sub);
    monthlyNormalizedTotal += monthly;
    const cycleKey = computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle);
    const isPaidCurrent = sub.lastPaidCycleKey === cycleKey;
    if (!isPaidCurrent) {
      unpaidCycleTotal += sub.amount;
      if (sub.nextDueMillis < nowMillis) {
        overdueCount += 1;
      } else if (sub.nextDueMillis <= nowMillis + Math.max(1, sub.reminderDaysBefore) * DAY_MS) {
        dueSoonCount += 1;
      }
    }
  }

  return {
    activeCount,
    monthlyNormalizedTotal,
    annualNormalizedTotal: monthlyNormalizedTotal * 12,
    dueSoonCount,
    overdueCount,
    unpaidCycleTotal,
  };
}

// ============================================================================
// M17: FINANCIAL CALENDAR (AGGREGATED WITHOUT DUPLICATE LEDGER POSTINGS)
// ============================================================================

export type CalendarEventSource =
  | 'TRANSACTION'
  | 'SUBSCRIPTION'
  | 'RECURRING'
  | 'DEBT_DUE'
  | 'REMINDER'
  | 'CUSTOM_EVENT';

export interface FinancialCalendarEvent {
  id: string;
  source: CalendarEventSource;
  sourceEntityId: string;
  dateMillis: number;
  dayKey: string;
  title: string;
  amount: number | null;
  direction: 'IN' | 'OUT' | 'NEUTRAL';
  statusLabel: string;
  isProjected: boolean;
}

export function buildFinancialCalendarEvents(
  snapshot: FinoraSnapshot,
  startMillis: number,
  endMillis: number,
): FinancialCalendarEvent[] {
  const events: FinancialCalendarEvent[] = [];

  // 1. Actual ledger transactions
  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    if (tx.dateMillis < startMillis || tx.dateMillis > endMillis) continue;
    let direction: 'IN' | 'OUT' | 'NEUTRAL' = 'NEUTRAL';
    if (
      tx.type === 'INCOME' ||
      tx.type === 'RECEIVABLE_INTEREST_RECEIVED' ||
      tx.type === 'REFUND' ||
      tx.type === 'RECEIVABLE_REPAY_PRINCIPAL'
    ) {
      direction = 'IN';
    } else if (
      tx.type === 'EXPENSE' ||
      tx.type === 'DEBT_INTEREST_PAID' ||
      tx.type === 'DEBT_REPAY_PRINCIPAL' ||
      tx.type === 'DEBT_LEND'
    ) {
      direction = 'OUT';
    }
    events.push({
      id: `cal-tx-${tx.id}`,
      source: 'TRANSACTION',
      sourceEntityId: tx.id,
      dateMillis: tx.dateMillis,
      dayKey: getJakartaDayKey(tx.dateMillis),
      title: tx.description,
      amount: tx.amount,
      direction,
      statusLabel: tx.type === 'REFUND' ? 'Refund Tercatat' : 'Tercatat',
      isProjected: false,
    });
  }

  // 2. Active subscriptions & bills (projected occurrences inside range)
  for (const sub of snapshot.subscriptions) {
    if (!sub.isActive) continue;
    let cursor = sub.nextDueMillis;
    let guard = 0;
    while (cursor <= endMillis && guard < 24) {
      guard += 1;
      if (cursor >= startMillis) {
        const ck = computeSubscriptionCycleKey(cursor, sub.cycle);
        const isPaid = sub.lastPaidCycleKey === ck;
        events.push({
          id: `cal-sub-${sub.id}-${ck}`,
          source: 'SUBSCRIPTION',
          sourceEntityId: sub.id,
          dateMillis: cursor,
          dayKey: getJakartaDayKey(cursor),
          title: `Tagihan: ${sub.name}`,
          amount: sub.amount,
          direction: 'OUT',
          statusLabel: isPaid ? 'Lunas' : 'Jatuh Tempo',
          isProjected: !isPaid,
        });
      }
      cursor = computeNextSubscriptionDueMillis(cursor, sub.cycle, sub.customIntervalDays);
    }
  }

  // 3. Active recurring templates (only future scheduled runs not yet posted)
  for (const rec of snapshot.recurringTransactions) {
    if (!rec.isActive) continue;
    if (rec.nextRunMillis >= startMillis && rec.nextRunMillis <= endMillis) {
      events.push({
        id: `cal-rec-${rec.id}`,
        source: 'RECURRING',
        sourceEntityId: rec.id,
        dateMillis: rec.nextRunMillis,
        dayKey: getJakartaDayKey(rec.nextRunMillis),
        title: `Jadwal Berulang: ${rec.title}`,
        amount: rec.amount,
        direction: rec.type === 'INCOME' ? 'IN' : rec.type === 'EXPENSE' ? 'OUT' : 'NEUTRAL',
        statusLabel: 'Terjadwal',
        isProjected: true,
      });
    }
  }

  // 4. Active debts & receivables due dates
  for (const debt of snapshot.debts) {
    if (debt.isSettled || !debt.dueDateMillis) continue;
    if (debt.dueDateMillis < startMillis || debt.dueDateMillis > endMillis) continue;
    const { outstanding } = computeDebtOutstandingFromLedger(debt, snapshot.ledgerEntries);
    if (outstanding <= 0) continue;
    events.push({
      id: `cal-debt-${debt.id}`,
      source: 'DEBT_DUE',
      sourceEntityId: debt.id,
      dateMillis: debt.dueDateMillis,
      dayKey: getJakartaDayKey(debt.dueDateMillis),
      title:
        debt.direction === 'BORROWED'
          ? `Jatuh Tempo Utang: ${debt.counterpartyName}`
          : `Jatuh Tempo Piutang: ${debt.counterpartyName}`,
      amount: outstanding,
      direction: debt.direction === 'BORROWED' ? 'OUT' : 'IN',
      statusLabel: 'Jatuh Tempo',
      isProjected: true,
    });
  }

  // 5. Reminders
  for (const rem of snapshot.reminders) {
    if (!rem.isEnabled) continue;
    if (rem.dueDateMillis < startMillis || rem.dueDateMillis > endMillis) continue;
    events.push({
      id: `cal-rem-${rem.id}`,
      source: 'REMINDER',
      sourceEntityId: rem.id,
      dateMillis: rem.dueDateMillis,
      dayKey: getJakartaDayKey(rem.dueDateMillis),
      title: rem.title,
      amount: rem.amount,
      direction: 'NEUTRAL',
      statusLabel: rem.isCompleted ? 'Selesai' : 'Pengingat',
      isProjected: !rem.isCompleted,
    });
  }

  // 6. Custom calendar events
  for (const ce of snapshot.calendarEvents) {
    if (ce.dateMillis < startMillis || ce.dateMillis > endMillis) continue;
    events.push({
      id: `cal-custom-${ce.id}`,
      source: 'CUSTOM_EVENT',
      sourceEntityId: ce.id,
      dateMillis: ce.dateMillis,
      dayKey: getJakartaDayKey(ce.dateMillis),
      title: ce.title,
      amount: ce.amount,
      direction: ce.kind === 'INCOME_EXPECTED' ? 'IN' : ce.kind === 'BILL_PLAN' ? 'OUT' : 'NEUTRAL',
      statusLabel: ce.isCompleted ? 'Selesai' : 'Rencana Kalender',
      isProjected: !ce.isCompleted,
    });
  }

  return events.sort((a, b) => a.dateMillis - b.dateMillis);
}

// ============================================================================
// M18: EMERGENCY FUND PLANNER
// ============================================================================

export interface EmergencyFundStatus {
  targetMonths: number;
  monthlyEssentialExpense: number;
  targetFundAmount: number;
  currentFundAmount: number;
  deficitAmount: number;
  progressBps: number;
  monthsCovered: number; // integer tenths or float-free integer? We expose bps/tenths cleanly
  monthsCoveredTenths: number; // e.g. 35 = 3,5 bulan
  suggestedMonthlyContribution: number;
  estimatedMonthsToTarget: number | null;
  hasSufficientExpenseData: boolean;
  essentialMonthsSampled: number;
}

export function computeEmergencyFundStatus(
  snapshot: FinoraSnapshot,
  nowMillis = Date.now(),
): EmergencyFundStatus {
  const cfg = snapshot.emergencyFundConfig;
  const essentialSet = new Set(cfg.essentialCategoryIds);

  // Sample up to last 3 calendar months of actual essential spending (minus refunds)
  const ym = getCurrentJakartaYearMonth(nowMillis);
  const m1 = ym;
  const m2 = getPreviousMonthYear(m1.year, m1.month);
  const m3 = getPreviousMonthYear(m2.year, m2.month);
  const monthRanges = [m3, m2, m1].map((item) => {
    const lastDay = new Date(Date.UTC(item.year, item.month, 0)).getUTCDate();
    return {
      key: `${item.year}-${String(item.month).padStart(2, '0')}`,
      start: jakartaDateStartMillis(item.year, item.month, 1),
      end: jakartaDateEndMillis(item.year, item.month, lastDay),
      total: 0,
      hasActivity: false,
    };
  });

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    if (tx.type !== 'EXPENSE' && tx.type !== 'REFUND') continue;
    if (essentialSet.size > 0 && tx.categoryId && !essentialSet.has(tx.categoryId)) continue;
    if (essentialSet.size > 0 && !tx.categoryId) continue;

    for (const mr of monthRanges) {
      if (tx.dateMillis >= mr.start && tx.dateMillis <= mr.end) {
        mr.total += tx.type === 'REFUND' ? -tx.amount : tx.amount;
        mr.hasActivity = true;
        break;
      }
    }
  }

  const activeMonths = monthRanges.filter((m) => m.hasActivity && m.total > 0);
  const essentialMonthsSampled = activeMonths.length;
  const monthlyEssentialExpense =
    essentialMonthsSampled > 0
      ? Math.trunc(activeMonths.reduce((s, m) => s + Math.max(0, m.total), 0) / essentialMonthsSampled)
      : 0;

  const targetMonths = Math.max(1, Math.trunc(cfg.targetMonths || 6));
  const targetFundAmount = monthlyEssentialExpense * targetMonths;

  let currentFundAmount = 0;
  if (cfg.linkedGoalId) {
    const goal = snapshot.savingsGoals.find((g) => g.id === cfg.linkedGoalId);
    currentFundAmount = goal ? Math.max(0, goal.currentAmount) : 0;
  } else {
    currentFundAmount = snapshot.savingsGoals
      .filter((g) => g.category === 'EMERGENCY')
      .reduce((sum, g) => sum + Math.max(0, g.currentAmount), 0);
  }

  const deficitAmount = Math.max(0, targetFundAmount - currentFundAmount);
  const progressBps =
    targetFundAmount > 0
      ? Math.min(10_000, Math.trunc((currentFundAmount * 10_000) / targetFundAmount))
      : 0;
  const monthsCoveredTenths =
    monthlyEssentialExpense > 0
      ? Math.trunc((currentFundAmount * 10) / monthlyEssentialExpense)
      : 0;

  const suggestedMonthlyContribution =
    cfg.monthlyTargetContribution && cfg.monthlyTargetContribution > 0
      ? cfg.monthlyTargetContribution
      : deficitAmount > 0
        ? Math.ceil(deficitAmount / 12)
        : 0;

  const estimatedMonthsToTarget =
    deficitAmount === 0
      ? 0
      : suggestedMonthlyContribution > 0
        ? Math.ceil(deficitAmount / suggestedMonthlyContribution)
        : null;

  return {
    targetMonths,
    monthlyEssentialExpense,
    targetFundAmount,
    currentFundAmount,
    deficitAmount,
    progressBps,
    monthsCovered: monthsCoveredTenths / 10,
    monthsCoveredTenths,
    suggestedMonthlyContribution,
    estimatedMonthsToTarget,
    hasSufficientExpenseData: essentialMonthsSampled > 0 && monthlyEssentialExpense > 0,
    essentialMonthsSampled,
  };
}

// ============================================================================
// M19: CASH FLOW FORECAST ENGINE
// ============================================================================

export type ForecastSourceKind =
  | 'CONFIRMED_SCHEDULED'
  | 'ESTIMATED_AVERAGE'
  | 'HYPOTHETICAL_SIMULATION';

export interface CashFlowForecastPoint {
  dayIndex: number;
  dayKey: string;
  dateLabel: string;
  projectedBalance: number;
  scheduledInflow: number;
  scheduledOutflow: number;
  estimatedVariableOutflow: number;
  hypotheticalDelta: number;
  sourceNotes: string[];
  hasDeficitWarning: boolean;
}

export interface CashFlowForecastResult {
  startingCashBalance: number;
  endingProjectedBalance: number;
  minimumProjectedBalance: number;
  minimumBalanceDateLabel: string;
  totalProjectedInflow: number;
  totalProjectedOutflow: number;
  deficitDayCount: number;
  lowBalanceThreshold: number;
  lowBalanceAlertCount: number;
  points: CashFlowForecastPoint[];
}

export function computeCashFlowForecast(
  snapshot: FinoraSnapshot,
  options: {
    horizonDays?: number;
    includeEstimatedVariableExpense?: boolean;
    lowBalanceThreshold?: number;
    hypotheticalMonthlyExtraIncome?: number;
    hypotheticalDailyExtraExpense?: number;
    nowMillis?: number;
  } = {},
): CashFlowForecastResult {
  const nowMillis = options.nowMillis ?? Date.now();
  const horizonDays = Math.min(365, Math.max(1, Math.trunc(options.horizonDays ?? 30)));
  const includeEstimated = options.includeEstimatedVariableExpense ?? true;
  const lowBalanceThreshold = Math.max(0, Math.trunc(options.lowBalanceThreshold ?? 500_000));
  const extraMonthlyIncome = Math.trunc(options.hypotheticalMonthlyExtraIncome ?? 0);
  const extraDailyExpense = Math.trunc(options.hypotheticalDailyExtraExpense ?? 0);

  const pos = computeFinancialPosition(snapshot);
  const startingCashBalance = pos.totalAvailableCash;

  // Compute historical 30-day average daily variable expense (excluding transfers & fixed bills)
  let estimatedDailyExpense = 0;
  if (includeEstimated) {
    const thirtyDaysAgo = nowMillis - 30 * DAY_MS;
    let total30d = 0;
    for (const tx of snapshot.transactions) {
      if (!isActiveTransaction(tx)) continue;
      if (tx.dateMillis < thirtyDaysAgo || tx.dateMillis > nowMillis) continue;
      if (tx.subscriptionBillId || tx.recurringId) continue;
      if (tx.type === 'EXPENSE' || tx.type === 'DEBT_INTEREST_PAID') total30d += tx.amount;
      else if (tx.type === 'REFUND') total30d -= tx.amount;
    }
    estimatedDailyExpense = Math.max(0, Math.trunc(total30d / 30));
  }

  // Bucket confirmed scheduled items per Jakarta dayKey over horizon
  const endMillis = nowMillis + horizonDays * DAY_MS;
  const scheduledInByDay = new Map<string, number>();
  const scheduledOutByDay = new Map<string, number>();
  const notesByDay = new Map<string, string[]>();

  const addBucket = (dayKey: string, delta: number, note: string) => {
    if (delta > 0) {
      scheduledInByDay.set(dayKey, (scheduledInByDay.get(dayKey) ?? 0) + delta);
    } else if (delta < 0) {
      scheduledOutByDay.set(dayKey, (scheduledOutByDay.get(dayKey) ?? 0) + Math.abs(delta));
    }
    const list = notesByDay.get(dayKey) ?? [];
    list.push(note);
    notesByDay.set(dayKey, list);
  };

  // Active subscriptions (confirmed scheduled)
  for (const sub of snapshot.subscriptions) {
    if (!sub.isActive) continue;
    let cursor = sub.nextDueMillis;
    let guard = 0;
    while (cursor <= endMillis && guard < 60) {
      guard += 1;
      if (cursor >= nowMillis) {
        const ck = computeSubscriptionCycleKey(cursor, sub.cycle);
        if (sub.lastPaidCycleKey !== ck) {
          addBucket(getJakartaDayKey(cursor), -sub.amount, `Tagihan ${sub.name}`);
        }
      }
      cursor = computeNextSubscriptionDueMillis(cursor, sub.cycle, sub.customIntervalDays);
    }
  }

  // Active recurring transactions (excluding internal transfers!)
  for (const rec of snapshot.recurringTransactions) {
    if (!rec.isActive || rec.type === 'TRANSFER') continue;
    let cursor = rec.nextRunMillis;
    let guard = 0;
    while (cursor <= endMillis && guard < 60) {
      guard += 1;
      if (cursor >= nowMillis) {
        addBucket(
          getJakartaDayKey(cursor),
          rec.type === 'INCOME' ? rec.amount : -rec.amount,
          `Rutin ${rec.title}`,
        );
      }
      // advance cursor
      const d = new Date(cursor);
      if (rec.frequency === 'DAILY') cursor += DAY_MS;
      else if (rec.frequency === 'WEEKLY') cursor += 7 * DAY_MS;
      else if (rec.frequency === 'MONTHLY') {
        d.setUTCMonth(d.getUTCMonth() + 1);
        cursor = d.getTime();
      } else if (rec.frequency === 'QUARTERLY') {
        d.setUTCMonth(d.getUTCMonth() + 3);
        cursor = d.getTime();
      } else if (rec.frequency === 'YEARLY') {
        d.setUTCFullYear(d.getUTCFullYear() + 1);
        cursor = d.getTime();
      } else {
        cursor += Math.max(1, rec.customIntervalDays ?? 30) * DAY_MS;
      }
    }
  }

  // Upcoming debt payments (BORROWED outflows / LENT inflows with dueDate inside horizon)
  for (const debt of snapshot.debts) {
    if (debt.isSettled || !debt.dueDateMillis) continue;
    if (debt.dueDateMillis < nowMillis || debt.dueDateMillis > endMillis) continue;
    const { outstanding } = computeDebtOutstandingFromLedger(debt, snapshot.ledgerEntries);
    if (outstanding <= 0) continue;
    const installmentAmt = debt.minimumMonthlyPayment
      ? Math.min(outstanding, debt.minimumMonthlyPayment)
      : outstanding;
    addBucket(
      getJakartaDayKey(debt.dueDateMillis),
      debt.direction === 'BORROWED' ? -installmentAmt : installmentAmt,
      debt.direction === 'BORROWED'
        ? `Cicilan ${debt.counterpartyName}`
        : `Pelunasan ${debt.counterpartyName}`,
    );
  }

  // Expected income/bill custom calendar events
  for (const ce of snapshot.calendarEvents) {
    if (ce.isCompleted || !ce.amount || ce.kind === 'NOTE') continue;
    if (ce.dateMillis < nowMillis || ce.dateMillis > endMillis) continue;
    addBucket(
      getJakartaDayKey(ce.dateMillis),
      ce.kind === 'INCOME_EXPECTED' ? ce.amount : -ce.amount,
      ce.title,
    );
  }

  const points: CashFlowForecastPoint[] = [];
  let running = startingCashBalance;
  let minimumProjectedBalance = startingCashBalance;
  let minimumBalanceDateLabel = formatDateID(nowMillis, 'DD MMM YYYY');
  let totalProjectedInflow = 0;
  let totalProjectedOutflow = 0;
  let deficitDayCount = 0;
  let lowBalanceAlertCount = 0;

  for (let i = 1; i <= horizonDays; i++) {
    const dayMillis = nowMillis + i * DAY_MS;
    const dayKey = getJakartaDayKey(dayMillis);
    const dateLabel = formatDateID(dayMillis, 'DD MMM YYYY');
    const scheduledInflow = scheduledInByDay.get(dayKey) ?? 0;
    const scheduledOutflow = scheduledOutByDay.get(dayKey) ?? 0;
    const monthlyHypotheticalIn = i % 30 === 0 ? extraMonthlyIncome : 0;
    const hypotheticalDelta = monthlyHypotheticalIn - extraDailyExpense;

    running =
      running +
      scheduledInflow -
      scheduledOutflow -
      estimatedDailyExpense +
      hypotheticalDelta;

    totalProjectedInflow += scheduledInflow + monthlyHypotheticalIn;
    totalProjectedOutflow += scheduledOutflow + estimatedDailyExpense + extraDailyExpense;

    if (running < minimumProjectedBalance) {
      minimumProjectedBalance = running;
      minimumBalanceDateLabel = dateLabel;
    }
    const hasDeficit = running < 0;
    if (hasDeficit) deficitDayCount += 1;
    if (running < lowBalanceThreshold) lowBalanceAlertCount += 1;

    points.push({
      dayIndex: i,
      dayKey,
      dateLabel,
      projectedBalance: running,
      scheduledInflow,
      scheduledOutflow,
      estimatedVariableOutflow: estimatedDailyExpense,
      hypotheticalDelta,
      sourceNotes: notesByDay.get(dayKey) ?? [],
      hasDeficitWarning: hasDeficit || running < lowBalanceThreshold,
    });
  }

  return {
    startingCashBalance,
    endingProjectedBalance: running,
    minimumProjectedBalance,
    minimumBalanceDateLabel,
    totalProjectedInflow,
    totalProjectedOutflow,
    deficitDayCount,
    lowBalanceThreshold,
    lowBalanceAlertCount,
    points,
  };
}

// ============================================================================
// M20: NET WORTH HISTORY SERIES
// ============================================================================

export interface NetWorthHistoryPoint {
  periodKey: string;
  label: string;
  timestamp: number;
  totalCash: number;
  totalReceivables: number;
  totalAssets: number;
  totalLiabilities: number;
  netWorth: number;
  kind: 'ACTUAL' | 'RECONSTRUCTED_ESTIMATE' | 'CURRENT';
  isStale: boolean;
}

export function computeNetWorthHistorySeries(
  snapshot: FinoraSnapshot,
  granularity: 'MONTHLY' | 'QUARTERLY' | 'YEARLY' = 'MONTHLY',
  nowMillis = Date.now(),
): NetWorthHistoryPoint[] {
  const storedByPeriod = new Map(snapshot.netWorthSnapshots.map((s) => [s.periodKey, s]));

  const ym = getCurrentJakartaYearMonth(nowMillis);
  const periods: Array<{ periodKey: string; label: string; endMillis: number }> = [];

  if (granularity === 'MONTHLY') {
    let cursor = ym;
    for (let i = 0; i < 6; i++) {
      const lastDay = new Date(Date.UTC(cursor.year, cursor.month, 0)).getUTCDate();
      const endMillis =
        i === 0
          ? nowMillis
          : jakartaDateEndMillis(cursor.year, cursor.month, lastDay);
      const label = new Intl.DateTimeFormat('id-ID', { month: 'short', year: '2-digit' }).format(
        new Date(Date.UTC(cursor.year, cursor.month - 1, 15)),
      );
      periods.unshift({
        periodKey: `${cursor.year}-${String(cursor.month).padStart(2, '0')}`,
        label,
        endMillis,
      });
      cursor = getPreviousMonthYear(cursor.year, cursor.month);
    }
  } else if (granularity === 'QUARTERLY') {
    let year = ym.year;
    let q = Math.floor((ym.month - 1) / 3) + 1;
    for (let i = 0; i < 4; i++) {
      const endMonth = q * 3;
      const lastDay = new Date(Date.UTC(year, endMonth, 0)).getUTCDate();
      periods.unshift({
        periodKey: `${year}-Q${q}`,
        label: `Q${q} ${String(year).slice(-2)}`,
        endMillis: i === 0 ? nowMillis : jakartaDateEndMillis(year, endMonth, lastDay),
      });
      q -= 1;
      if (q === 0) {
        q = 4;
        year -= 1;
      }
    }
  } else {
    for (let i = 2; i >= 0; i--) {
      const yr = ym.year - i;
      periods.push({
        periodKey: String(yr),
        label: String(yr),
        endMillis: i === 0 ? nowMillis : jakartaDateEndMillis(yr, 12, 31),
      });
    }
  }

  return periods.map((p, index) => {
    const isCurrent = index === periods.length - 1;
    if (isCurrent) {
      const pos = computeFinancialPosition(snapshot);
      return {
        periodKey: p.periodKey,
        label: `${p.label} (Kini)`,
        timestamp: nowMillis,
        totalCash: pos.totalOwnedAccountBalances,
        totalReceivables: pos.totalReceivables,
        totalAssets: pos.totalAssets,
        totalLiabilities: pos.totalLiabilities,
        netWorth: pos.netWorth,
        kind: 'CURRENT',
        isStale: false,
      };
    }

    const stored = storedByPeriod.get(p.periodKey);
    if (stored) {
      const hasBackdatedMutation = snapshot.transactions.some(
        (tx) => tx.dateMillis <= stored.timestamp && tx.updatedAt > stored.timestamp,
      );
      const stale = stored.isStale || hasBackdatedMutation;
      return {
        periodKey: stored.periodKey,
        label: p.label,
        timestamp: stored.timestamp,
        totalCash: stored.totalCash,
        totalReceivables: stored.totalReceivables,
        totalAssets: stored.totalAssets,
        totalLiabilities: stored.totalLiabilities,
        netWorth: stored.netWorth,
        kind: stored.kind,
        isStale: stale,
      };
    }

    // Reconstruct conservatively from active ledger entries up to p.endMillis
    const balances = computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries, p.endMillis);
    let totalCash = 0;
    for (const acc of snapshot.accounts) {
      if (acc.createdAt <= p.endMillis) {
        totalCash += balances.get(acc.id) ?? 0;
      }
    }

    let totalReceivables = 0;
    let totalLiabilities = 0;
    for (const le of snapshot.ledgerEntries) {
      if (le.isReversed || le.dateMillis > p.endMillis) continue;
      if (le.kind === 'ASSET_RECEIVABLE') {
        totalReceivables += le.side === 'DEBIT' ? le.amount : -le.amount;
      } else if (le.kind === 'LIABILITY_DEBT') {
        totalLiabilities += le.side === 'CREDIT' ? le.amount : -le.amount;
      }
    }
    totalReceivables = Math.max(0, totalReceivables);
    totalLiabilities = Math.max(0, totalLiabilities);
    const totalAssets = totalCash + totalReceivables;

    return {
      periodKey: p.periodKey,
      label: p.label,
      timestamp: p.endMillis,
      totalCash,
      totalReceivables,
      totalAssets,
      totalLiabilities,
      netWorth: totalAssets - totalLiabilities,
      kind: 'RECONSTRUCTED_ESTIMATE',
      isStale: false,
    };
  });
}

// ============================================================================
// M21: DEBT PAYOFF PLANNER (READ-ONLY SIMULATION)
// ============================================================================

export interface DebtPayoffOrderItem {
  debtId: string;
  counterpartyName: string;
  startingBalance: number;
  annualInterestRateBps: number;
  minimumMonthlyPayment: number;
  payoffMonthIndex: number;
  totalInterestPaid: number;
}

export interface DebtPayoffPlanResult {
  strategy: DebtPayoffStrategy;
  activeDebtCount: number;
  totalStartingPrincipal: number;
  monthlyBudgetUsed: number;
  monthsToDebtFree: number;
  totalInterestPaid: number;
  baselineMonthsMinimumOnly: number;
  baselineInterestMinimumOnly: number;
  interestSaved: number;
  monthsSaved: number;
  payoffOrder: DebtPayoffOrderItem[];
  truncatedAtMaxMonths: boolean;
}

function runPayoffSimulationCore(
  debtsInput: Array<{
    id: string;
    name: string;
    balance: number;
    rateBps: number;
    minPayment: number;
    priorityOrder: number;
  }>,
  strategy: DebtPayoffStrategy,
  extraMonthlyPayment: number,
  customOrderIds?: string[],
): {
  months: number;
  totalInterest: number;
  items: DebtPayoffOrderItem[];
  truncated: boolean;
} {
  if (debtsInput.length === 0) {
    return { months: 0, totalInterest: 0, items: [], truncated: false };
  }

  const customRank = new Map<string, number>();
  (customOrderIds ?? []).forEach((id, idx) => customRank.set(id, idx));

  const sorted = [...debtsInput].sort((a, b) => {
    if (strategy === 'SNOWBALL') {
      if (a.balance !== b.balance) return a.balance - b.balance;
      return b.rateBps - a.rateBps;
    }
    if (strategy === 'AVALANCHE') {
      if (a.rateBps !== b.rateBps) return b.rateBps - a.rateBps;
      return a.balance - b.balance;
    }
    const rA = customRank.get(a.id) ?? a.priorityOrder;
    const rB = customRank.get(b.id) ?? b.priorityOrder;
    return rA - rB;
  });

  const state = sorted.map((d) => ({
    ...d,
    remaining: d.balance,
    interestAccrued: 0,
    paidOffMonth: 0,
  }));

  let month = 0;
  let totalInterest = 0;
  const MAX_MONTHS = 360;

  while (state.some((d) => d.remaining > 0) && month < MAX_MONTHS) {
    month += 1;
    let rolledExtra = Math.max(0, extraMonthlyPayment);

    // 1. Accrue monthly interest (integer IDR) and apply minimum payments
    for (const d of state) {
      if (d.remaining <= 0) {
        rolledExtra += d.minPayment;
        continue;
      }
      const monthlyInterest =
        d.rateBps > 0 ? Math.trunc((d.remaining * d.rateBps) / (12 * 10_000)) : 0;
      d.interestAccrued += monthlyInterest;
      totalInterest += monthlyInterest;
      const due = d.remaining + monthlyInterest;
      const pay = Math.min(due, d.minPayment);
      d.remaining = due - pay;
      if (d.remaining === 0 && d.paidOffMonth === 0) {
        d.paidOffMonth = month;
        rolledExtra += Math.max(0, d.minPayment - pay);
      }
    }

    // 2. Apply snowball/avalanche/custom extra payment cascade
    for (const d of state) {
      if (rolledExtra <= 0) break;
      if (d.remaining <= 0) continue;
      const extraPay = Math.min(d.remaining, rolledExtra);
      d.remaining -= extraPay;
      rolledExtra -= extraPay;
      if (d.remaining === 0 && d.paidOffMonth === 0) {
        d.paidOffMonth = month;
      }
    }
  }

  return {
    months: month,
    totalInterest,
    truncated: state.some((d) => d.remaining > 0),
    items: state.map((d) => ({
      debtId: d.id,
      counterpartyName: d.name,
      startingBalance: d.balance,
      annualInterestRateBps: d.rateBps,
      minimumMonthlyPayment: d.minPayment,
      payoffMonthIndex: d.paidOffMonth || month,
      totalInterestPaid: d.interestAccrued,
    })),
  };
}

export function simulateDebtPayoffPlan(
  snapshot: FinoraSnapshot,
  options: {
    strategy: DebtPayoffStrategy;
    extraMonthlyPayment?: number;
    customOrderIds?: string[];
  },
): DebtPayoffPlanResult {
  const activeDebts = snapshot.debts
    .filter((d) => d.direction === 'BORROWED' && !d.isSettled)
    .map((d, idx) => {
      const { outstanding } = computeDebtOutstandingFromLedger(d, snapshot.ledgerEntries);
      const minPay =
        d.minimumMonthlyPayment && d.minimumMonthlyPayment > 0
          ? d.minimumMonthlyPayment
          : Math.max(
              50_000,
              Math.ceil(outstanding / Math.max(1, d.installmentCount ?? 6)),
            );
      return {
        id: d.id,
        name: d.counterpartyName,
        balance: outstanding,
        rateBps: Math.max(0, d.annualInterestRateBps ?? 0),
        minPayment: Math.min(outstanding, minPay),
        priorityOrder: d.payoffPriorityOrder ?? idx + 1,
      };
    })
    .filter((d) => d.balance > 0);

  const totalStartingPrincipal = activeDebts.reduce((s, d) => s + d.balance, 0);
  const sumMinPayments = activeDebts.reduce((s, d) => s + d.minPayment, 0);
  const extra = Math.max(0, Math.trunc(options.extraMonthlyPayment ?? 0));

  const baseline = runPayoffSimulationCore(activeDebts, options.strategy, 0, options.customOrderIds);
  const simulated = runPayoffSimulationCore(
    activeDebts,
    options.strategy,
    extra,
    options.customOrderIds,
  );

  return {
    strategy: options.strategy,
    activeDebtCount: activeDebts.length,
    totalStartingPrincipal,
    monthlyBudgetUsed: sumMinPayments + extra,
    monthsToDebtFree: simulated.months,
    totalInterestPaid: simulated.totalInterest,
    baselineMonthsMinimumOnly: baseline.months,
    baselineInterestMinimumOnly: baseline.totalInterest,
    interestSaved: Math.max(0, baseline.totalInterest - simulated.totalInterest),
    monthsSaved: Math.max(0, baseline.months - simulated.months),
    payoffOrder: simulated.items,
    truncatedAtMaxMonths: simulated.truncated,
  };
}

// ============================================================================
// M14: EXPANDED GLOBAL SEARCH ACROSS ALL 23 MODULES
// ============================================================================

export type GlobalSearchTargetTab =
  | 'transactions'
  | 'accounts'
  | 'budget'
  | 'savings'
  | 'debts'
  | 'subscriptions';

export interface GlobalSearchHit {
  id: string;
  moduleLabel: string;
  targetTab: GlobalSearchTargetTab;
  title: string;
  subtitle: string;
  amount: number | null;
}

export function globalSearchAllModules(snapshot: FinoraSnapshot, rawQuery: string): GlobalSearchHit[] {
  const q = rawQuery.trim().toLowerCase();
  if (!q) return [];
  const hits: GlobalSearchHit[] = [];
  const accMap = new Map(snapshot.accounts.map((a) => [a.id, a.name]));
  const catMap = new Map(snapshot.categories.map((c) => [c.id, c.name]));

  for (const tx of snapshot.transactions) {
    if (!isActiveTransaction(tx)) continue;
    const accName = accMap.get(tx.accountId) ?? '';
    const catName = tx.categoryId ? catMap.get(tx.categoryId) ?? '' : '';
    const hay = `${tx.description} ${tx.notes} ${tx.sourceName} ${accName} ${catName} ${tx.amount}`.toLowerCase();
    if (hay.includes(q)) {
      hits.push({
        id: `hit-tx-${tx.id}`,
        moduleLabel: 'Transaksi',
        targetTab: 'transactions',
        title: tx.description,
        subtitle: `${formatDateID(tx.dateMillis)} · ${accName}${catName ? ` · ${catName}` : ''}`,
        amount: tx.amount,
      });
    }
    if (hits.length >= 25) break;
  }

  for (const acc of snapshot.accounts) {
    if (`${acc.name} ${acc.type} ${acc.description}`.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-acc-${acc.id}`,
        moduleLabel: 'Dompet & Akun',
        targetTab: 'accounts',
        title: acc.name,
        subtitle: `${acc.type} · ${acc.isArchived ? 'Diarsipkan' : 'Aktif'}`,
        amount: acc.cachedBalance,
      });
    }
  }

  for (const cat of snapshot.categories) {
    if (cat.name.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-cat-${cat.id}`,
        moduleLabel: 'Kategori',
        targetTab: 'accounts',
        title: cat.name,
        subtitle: cat.kind === 'INCOME' ? 'Kategori Pemasukan' : 'Kategori Pengeluaran',
        amount: null,
      });
    }
  }

  for (const b of snapshot.budgets) {
    if (b.name.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-bgt-${b.id}`,
        moduleLabel: 'Anggaran',
        targetTab: 'budget',
        title: b.name,
        subtitle: `Batas ${b.periodType}`,
        amount: b.limitAmount,
      });
    }
  }

  for (const g of snapshot.savingsGoals) {
    if (`${g.name} ${g.notes} ${g.category}`.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-sav-${g.id}`,
        moduleLabel: 'Tabungan',
        targetTab: 'savings',
        title: g.name,
        subtitle: `Terkumpul dari target`,
        amount: g.currentAmount,
      });
    }
  }

  for (const d of snapshot.debts) {
    if (`${d.counterpartyName} ${d.notes} ${d.counterpartyContact}`.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-debt-${d.id}`,
        moduleLabel: d.direction === 'BORROWED' ? 'Utang' : 'Piutang',
        targetTab: 'debts',
        title: d.counterpartyName,
        subtitle: d.isSettled ? 'Lunas' : 'Aktif',
        amount: Math.max(0, d.principalAmount - d.paidPrincipalAmount),
      });
    }
  }

  for (const sub of snapshot.subscriptions) {
    if (`${sub.name} ${sub.kind} ${sub.notes}`.toLowerCase().includes(q)) {
      hits.push({
        id: `hit-sub-${sub.id}`,
        moduleLabel: 'Langganan & Tagihan',
        targetTab: 'subscriptions',
        title: sub.name,
        subtitle: `${sub.kind} · Siklus ${sub.cycle}`,
        amount: sub.amount,
      });
    }
  }

  return hits.slice(0, 40);
}
