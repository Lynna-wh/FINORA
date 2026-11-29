import React, { useMemo, useState } from 'react';
import { ArrowRight, Calendar, Landmark, PiggyBank, Repeat, Scale, Shield, Smartphone } from 'lucide-react';
import type { FinoraSnapshot, PeriodPreset } from '../domain/types';
import {
  formatIDR,
  getCurrentJakartaYearMonth,
  getPeriodRange,
  jakartaDateStartMillis,
} from '../domain/formatters';
import {
  computeAllAccountBalances,
  computeBudgetStatuses,
  computeCategoryBreakdown,
  computeFinancialPosition,
  computeMonthlyTrend,
  computePeriodSummary,
  generateHonestInsights,
  isActiveTransaction,
} from '../domain/financialEngine';
import {
  AccountCard,
  BalanceCard,
  BudgetGauge,
  DebtSummaryCard,
  FinanceSummaryCard,
  FinancialChart,
  FinancialInsightCard,
  NavTab,
  PeriodSelector,
  SavingsGoalCard,
  TransactionItem,
} from '../components/DesignSystem';

export function HomeScreen({
  snapshot,
  onNavigate,
  onOpenQuickAction,
  onToggleHideAmounts,
  onLoadDemoData,
}: {
  snapshot: FinoraSnapshot;
  onNavigate: (tab: NavTab) => void;
  onOpenQuickAction: () => void;
  onToggleHideAmounts: () => void;
  onLoadDemoData: () => Promise<void>;
}) {
  const [periodPreset, setPeriodPreset] = useState<PeriodPreset>('MONTH');
  const [customStart, setCustomStart] = useState('');
  const [customEnd, setCustomEnd] = useState('');

  const hideAmounts = snapshot.settings.hideAmounts;

  const customStartMillis = useMemo(() => {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(customStart);
    return m ? jakartaDateStartMillis(Number(m[1]), Number(m[2]), Number(m[3])) : undefined;
  }, [customStart]);

  const customEndMillis = useMemo(() => {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(customEnd);
    return m
      ? jakartaDateStartMillis(Number(m[1]), Number(m[2]), Number(m[3])) + 24 * 3600 * 1000 - 1
      : undefined;
  }, [customEnd]);

  const range = useMemo(
    () =>
      getPeriodRange(
        periodPreset,
        Date.now(),
        snapshot.settings.firstDayOfWeek,
        customStartMillis,
        customEndMillis,
      ),
    [periodPreset, snapshot.settings.firstDayOfWeek, customStartMillis, customEndMillis],
  );

  const position = useMemo(() => computeFinancialPosition(snapshot), [snapshot]);
  const summary = useMemo(() => computePeriodSummary(snapshot, range), [snapshot, range]);
  const balances = useMemo(
    () => computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries),
    [snapshot.accounts, snapshot.ledgerEntries],
  );
  const expenseSegments = useMemo(
    () => computeCategoryBreakdown(snapshot, range, 'EXPENSE'),
    [snapshot, range],
  );
  const trend = useMemo(() => computeMonthlyTrend(snapshot, 6), [snapshot]);
  const budgetStatuses = useMemo(
    () => computeBudgetStatuses(snapshot, getCurrentJakartaYearMonth()),
    [snapshot],
  );
  const insights = useMemo(() => generateHonestInsights(snapshot), [snapshot]);

  const overallBudget =
    budgetStatuses.find((b) => b.budget.categoryId === null) ?? budgetStatuses[0] ?? null;

  const recentTxs = useMemo(
    () =>
      snapshot.transactions
        .filter((t) => isActiveTransaction(t))
        .sort((a, b) => b.dateMillis - a.dateMillis)
        .slice(0, 6),
    [snapshot.transactions],
  );

  const accMap = useMemo(() => new Map(snapshot.accounts.map((a) => [a.id, a])), [snapshot.accounts]);
  const catMap = useMemo(
    () => new Map(snapshot.categories.map((c) => [c.id, c])),
    [snapshot.categories],
  );

  const hasTransactions = snapshot.transactions.length > 0;
  const activeAccounts = snapshot.accounts.filter((a) => !a.isArchived);

  return (
    <div className="space-y-6">
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Ringkasan Keuangan
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Periode aktif: {range.label} · Zona waktu Asia/Jakarta
          </p>
        </div>
        <PeriodSelector
          value={periodPreset}
          onChange={setPeriodPreset}
          presets={['TODAY', 'WEEK', 'MONTH', 'QUARTER', 'YEAR', 'CUSTOM']}
        />
      </div>

      {periodPreset === 'CUSTOM' && (
        <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
          <div>
            <label className="block text-xs text-[var(--text-muted)] mb-1">Tanggal Mulai</label>
            <input
              type="date"
              value={customStart}
              onChange={(e) => setCustomStart(e.target.value)}
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            />
          </div>
          <div>
            <label className="block text-xs text-[var(--text-muted)] mb-1">Tanggal Akhir</label>
            <input
              type="date"
              value={customEnd}
              onChange={(e) => setCustomEnd(e.target.value)}
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            />
          </div>
        </div>
      )}

      {!hasTransactions && (
        <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 sm:p-6 flex flex-col sm:flex-row sm:items-center justify-between gap-4">
          <div className="space-y-1">
            <p className="text-base font-bold text-[var(--text-primary)]">
              Belum ada catatan transaksi di perangkat ini
            </p>
            <p className="text-xs text-[var(--text-secondary)] max-w-xl leading-relaxed">
              Mulai catat pemasukan atau pengeluaran pertama Anda, atau muat data demo Indonesia sementara untuk melihat grafik dan simulasi laporan secara langsung.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={onLoadDemoData}
              className="min-h-[42px] px-4 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)] text-xs font-semibold text-[var(--text-primary)] hover:border-[var(--accent-primary)] cursor-pointer"
            >
              Muat Data Demo
            </button>
            <button
              type="button"
              onClick={onOpenQuickAction}
              className="min-h-[42px] px-4 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Catat Transaksi Pertama
            </button>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5 items-stretch">
        <div className="lg:col-span-7 flex flex-col gap-5">
          <BalanceCard
            availableCash={position.totalAvailableCash}
            netWorth={position.netWorth}
            totalAssets={position.totalAssets}
            totalLiabilities={position.totalLiabilities}
            hideAmounts={hideAmounts}
            onToggleHide={onToggleHideAmounts}
            onOpenAccounts={() => onNavigate('accounts')}
          />

          <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
            <FinanceSummaryCard
              label="Total Pemasukan"
              value={formatIDR(summary.totalIncome, hideAmounts, true)}
              sublabel={range.label}
              tone="income"
            />
            <FinanceSummaryCard
              label="Total Pengeluaran"
              value={formatIDR(-summary.totalExpense, hideAmounts)}
              sublabel={`Rata-rata ${formatIDR(summary.averageDailyExpense, hideAmounts)}/hari`}
              tone="expense"
            />
            <FinanceSummaryCard
              label="Arus Kas Bersih"
              value={formatIDR(summary.netCashFlow, hideAmounts, true)}
              sublabel={
                summary.totalIncome > 0
                  ? `Rasio tabungan ${Math.trunc(summary.savingsRateBps / 100)}%`
                  : 'Transfer dikecualikan'
              }
              tone={summary.netCashFlow >= 0 ? 'income' : 'expense'}
            />
          </div>

          <FinancialChart data={trend} hideAmounts={hideAmounts} />
        </div>

        <div className="lg:col-span-5 flex flex-col gap-5">
          <BudgetGauge
            totalSpent={overallBudget ? overallBudget.spentAmount : summary.totalExpense}
            monthlyLimit={overallBudget ? overallBudget.budget.limitAmount : 0}
            segments={expenseSegments}
            hideAmounts={hideAmounts}
            periodLabel={range.label}
          />

          <div className="space-y-3">
            <div className="flex items-center justify-between">
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Wawasan Keuangan</h2>
              <button
                type="button"
                onClick={() => onNavigate('reports')}
                className="text-xs font-medium text-[var(--accent-primary)] hover:underline flex items-center gap-1 cursor-pointer"
              >
                <span>Laporan</span>
                <ArrowRight className="w-3.5 h-3.5" />
              </button>
            </div>
            <div className="space-y-2.5">
              {insights.slice(0, 2).map((ins) => (
                <FinancialInsightCard key={ins.id} insight={ins} />
              ))}
            </div>
          </div>
        </div>
      </div>

      {/* Quick access modules: Accounts, Savings, Debts */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
        <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <Landmark className="w-4 h-4 text-[var(--accent-primary)]" />
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Dompet & Akun</h2>
            </div>
            <button
              type="button"
              onClick={() => onNavigate('accounts')}
              className="text-xs font-medium text-[var(--accent-primary)] hover:underline cursor-pointer"
            >
              Kelola
            </button>
          </div>
          {activeAccounts.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)]">Belum ada akun tercatat.</p>
          ) : (
            <div className="grid grid-cols-1 gap-2.5">
              {activeAccounts.slice(0, 2).map((acc) => (
                <AccountCard
                  key={acc.id}
                  account={acc}
                  balance={balances.get(acc.id) ?? 0}
                  hideAmounts={hideAmounts}
                  onClick={() => onNavigate('accounts')}
                />
              ))}
            </div>
          )}
        </div>

        <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <PiggyBank className="w-4 h-4 text-[var(--income-color)]" />
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Target Tabungan</h2>
            </div>
            <button
              type="button"
              onClick={() => onNavigate('savings')}
              className="text-xs font-medium text-[var(--accent-primary)] hover:underline cursor-pointer"
            >
              Semua
            </button>
          </div>
          {snapshot.savingsGoals.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)]">
              Belum ada target tabungan. Buat dana darurat atau target pembelian.
            </p>
          ) : (
            <div className="space-y-2.5">
              {snapshot.savingsGoals.slice(0, 2).map((goal) => (
                <SavingsGoalCard
                  key={goal.id}
                  goal={goal}
                  hideAmounts={hideAmounts}
                  onManage={() => onNavigate('savings')}
                />
              ))}
            </div>
          )}
        </div>

        <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <Scale className="w-4 h-4 text-[var(--warning-color)]" />
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Utang & Piutang</h2>
            </div>
            <button
              type="button"
              onClick={() => onNavigate('debts')}
              className="text-xs font-medium text-[var(--accent-primary)] hover:underline cursor-pointer"
            >
              Kelola
            </button>
          </div>
          {snapshot.debts.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)]">
              Belum ada catatan utang atau piutang aktif.
            </p>
          ) : (
            <div className="space-y-2.5">
              {snapshot.debts.slice(0, 2).map((d) => (
                <DebtSummaryCard
                  key={d.id}
                  debt={d}
                  hideAmounts={hideAmounts}
                  onPay={() => onNavigate('debts')}
                />
              ))}
            </div>
          )}
        </div>
      </div>

      {/* v1.1 Planning & Android Companion Quick Access */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
        <button
          type="button"
          onClick={() => onNavigate('subscriptions')}
          className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] hover:border-[var(--accent-primary)] p-4 text-left space-y-1.5 cursor-pointer transition-colors"
        >
          <Repeat className="w-4 h-4 text-[var(--accent-primary)]" />
          <p className="text-xs font-bold text-[var(--text-primary)]">Langganan & Tagihan</p>
          <p className="text-[11px] text-[var(--text-muted)]">
            {snapshot.subscriptions.filter((s) => s.isActive).length} tagihan aktif
          </p>
        </button>

        <button
          type="button"
          onClick={() => onNavigate('calendar')}
          className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] hover:border-[var(--accent-primary)] p-4 text-left space-y-1.5 cursor-pointer transition-colors"
        >
          <Calendar className="w-4 h-4 text-[var(--income-color)]" />
          <p className="text-xs font-bold text-[var(--text-primary)]">Kalender Finansial</p>
          <p className="text-[11px] text-[var(--text-muted)]">Jadwal & jatuh tempo</p>
        </button>

        <button
          type="button"
          onClick={() => onNavigate('planning')}
          className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] hover:border-[var(--accent-primary)] p-4 text-left space-y-1.5 cursor-pointer transition-colors"
        >
          <Shield className="w-4 h-4 text-[var(--warning-color)]" />
          <p className="text-xs font-bold text-[var(--text-primary)]">Dana Darurat & Forecast</p>
          <p className="text-[11px] text-[var(--text-muted)]">Target & riwayat net worth</p>
        </button>

        <button
          type="button"
          onClick={() => onNavigate('widgets')}
          className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] hover:border-[var(--accent-primary)] p-4 text-left space-y-1.5 cursor-pointer transition-colors"
        >
          <Smartphone className="w-4 h-4 text-[var(--accent-primary)]" />
          <p className="text-xs font-bold text-[var(--text-primary)]">Widget & Notifikasi</p>
          <p className="text-[11px] text-[var(--text-muted)]">Simulasi Glance & aksi</p>
        </button>
      </div>

      {/* Recent transactions */}
      <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">Transaksi Terbaru</h2>
          <button
            type="button"
            onClick={() => onNavigate('transactions')}
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline cursor-pointer"
          >
            Lihat Semua
          </button>
        </div>

        {recentTxs.length === 0 ? (
          <p className="text-xs text-[var(--text-muted)] py-4 text-center">
            Belum ada transaksi tercatat.
          </p>
        ) : (
          <div className="divide-y divide-[var(--border-subtle)]">
            {recentTxs.map((tx) => (
              <TransactionItem
                key={tx.id}
                tx={tx}
                account={accMap.get(tx.accountId)}
                destinationAccount={
                  tx.destinationAccountId ? accMap.get(tx.destinationAccountId) : undefined
                }
                category={tx.categoryId ? catMap.get(tx.categoryId) : undefined}
                hideAmounts={hideAmounts}
                onClick={() => onNavigate('transactions')}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
