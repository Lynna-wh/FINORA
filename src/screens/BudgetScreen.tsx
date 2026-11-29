import React, { useMemo, useState } from 'react';
import { AlertTriangle, ChevronLeft, ChevronRight, Plus, Trash2 } from 'lucide-react';
import type { BudgetPeriodType, FinoraSnapshot } from '../domain/types';
import {
  formatBasisPointsPercent,
  formatIDR,
  formatMonthYearID,
  getCurrentJakartaYearMonth,
  getPeriodRange,
  getPreviousMonthYear,
  parseRupiahInput,
} from '../domain/formatters';
import {
  computeBudgetStatuses,
  computeCategoryBreakdown,
  computePeriodSummary,
  isActiveTransaction,
} from '../domain/financialEngine';
import {
  BudgetBreakdownCard,
  BudgetGauge,
  TransactionItem,
} from '../components/DesignSystem';

export function BudgetScreen({
  snapshot,
  onSaveBudget,
  onDeleteBudget,
  onNavigateTransactions,
}: {
  snapshot: FinoraSnapshot;
  onSaveBudget: (input: {
    name: string;
    categoryId: string | null;
    periodType: BudgetPeriodType;
    limitAmount: number;
    warningThresholds: number[];
  }) => Promise<void>;
  onDeleteBudget: (id: string) => Promise<void>;
  onNavigateTransactions: () => void;
}) {
  const [selectedYM, setSelectedYM] = useState(() => getCurrentJakartaYearMonth());
  const [breakdownFilter, setBreakdownFilter] = useState<'EXPENSE' | 'BUDGET' | 'INCOME'>('EXPENSE');
  const [showAddForm, setShowAddForm] = useState(false);

  const [bName, setBName] = useState('');
  const [bCategoryId, setBCategoryId] = useState<string>('');
  const [bPeriodType, setBPeriodType] = useState<BudgetPeriodType>('MONTHLY');
  const [bLimitRaw, setBLimitRaw] = useState('');
  const [bThresholdsRaw, setBThresholdsRaw] = useState('75,90,100');
  const [formError, setFormError] = useState<string | null>(null);

  const range = useMemo(
    () => getPeriodRange('MONTH', Date.now(), 1, undefined, undefined, selectedYM),
    [selectedYM],
  );
  const prevYM = useMemo(
    () => getPreviousMonthYear(selectedYM.year, selectedYM.month),
    [selectedYM],
  );
  const prevRange = useMemo(
    () => getPeriodRange('MONTH', Date.now(), 1, undefined, undefined, prevYM),
    [prevYM],
  );

  const currentSummary = useMemo(() => computePeriodSummary(snapshot, range), [snapshot, range]);
  const prevSummary = useMemo(() => computePeriodSummary(snapshot, prevRange), [snapshot, prevRange]);

  const expenseBreakdown = useMemo(
    () => computeCategoryBreakdown(snapshot, range, 'EXPENSE'),
    [snapshot, range],
  );
  const incomeBreakdown = useMemo(
    () => computeCategoryBreakdown(snapshot, range, 'INCOME'),
    [snapshot, range],
  );
  const budgetStatuses = useMemo(
    () => computeBudgetStatuses(snapshot, selectedYM),
    [snapshot, selectedYM],
  );

  const overallBudget =
    budgetStatuses.find((b) => b.budget.categoryId === null) ?? null;
  const totalLimit =
    overallBudget?.budget.limitAmount ??
    budgetStatuses.reduce((sum, b) => sum + b.budget.limitAmount, 0);

  const displayedSegments =
    breakdownFilter === 'INCOME' ? incomeBreakdown : expenseBreakdown;

  const recentPeriodExpenses = useMemo(
    () =>
      snapshot.transactions
        .filter(
          (t) =>
            isActiveTransaction(t) &&
            (t.type === 'EXPENSE' || t.type === 'DEBT_INTEREST_PAID') &&
            t.dateMillis >= range.startMillis &&
            t.dateMillis <= range.endMillis,
        )
        .sort((a, b) => b.dateMillis - a.dateMillis)
        .slice(0, 5),
    [snapshot.transactions, range],
  );

  const accMap = useMemo(() => new Map(snapshot.accounts.map((a) => [a.id, a])), [snapshot.accounts]);
  const catMap = useMemo(
    () => new Map(snapshot.categories.map((c) => [c.id, c])),
    [snapshot.categories],
  );

  const shiftMonth = (delta: number) => {
    const d = new Date(Date.UTC(selectedYM.year, selectedYM.month - 1 + delta, 15));
    setSelectedYM({ year: d.getUTCFullYear(), month: d.getUTCMonth() + 1 });
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    const limit = parseRupiahInput(bLimitRaw);
    if (!limit || limit <= 0) {
      setFormError('Masukkan batas nominal anggaran yang valid.');
      return;
    }
    const thresholds = bThresholdsRaw
      .split(',')
      .map((s) => Number(s.trim()))
      .filter((n) => Number.isFinite(n) && n > 0 && n <= 200);

    await onSaveBudget({
      name:
        bName.trim() ||
        (bCategoryId ? catMap.get(bCategoryId)?.name ?? 'Anggaran Kategori' : 'Anggaran Bulanan'),
      categoryId: bCategoryId || null,
      periodType: bPeriodType,
      limitAmount: limit,
      warningThresholds: thresholds.length > 0 ? thresholds : [75, 90, 100],
    });
    setBName('');
    setBLimitRaw('');
    setShowAddForm(false);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Anggaran Bulanan
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Transfer dan pokok utang otomatis dikecualikan dari perhitungan anggaran
          </p>
        </div>

        <div className="flex items-center gap-2">
          <div className="flex items-center gap-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-1">
            <button
              type="button"
              onClick={() => shiftMonth(-1)}
              aria-label="Bulan sebelumnya"
              className="w-9 h-9 rounded-lg flex items-center justify-center text-[var(--text-secondary)] hover:text-[var(--text-primary)] cursor-pointer"
            >
              <ChevronLeft className="w-4 h-4" />
            </button>
            <span className="px-2 text-xs font-semibold text-[var(--text-primary)] whitespace-nowrap">
              {formatMonthYearID(selectedYM.year, selectedYM.month)}
            </span>
            <button
              type="button"
              onClick={() => shiftMonth(1)}
              aria-label="Bulan berikutnya"
              className="w-9 h-9 rounded-lg flex items-center justify-center text-[var(--text-secondary)] hover:text-[var(--text-primary)] cursor-pointer"
            >
              <ChevronRight className="w-4 h-4" />
            </button>
          </div>

          <button
            type="button"
            onClick={() => setShowAddForm((v) => !v)}
            className="min-h-[42px] px-3.5 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
          >
            <Plus className="w-4 h-4" />
            <span>Atur Anggaran</span>
          </button>
        </div>
      </div>

      {showAddForm && (
        <form
          onSubmit={handleSave}
          className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3"
        >
          <input
            type="text"
            value={bName}
            onChange={(e) => setBName(e.target.value)}
            placeholder="Nama anggaran (opsional)"
            className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          <select
            value={bCategoryId}
            onChange={(e) => setBCategoryId(e.target.value)}
            className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="">Keseluruhan Pengeluaran</option>
            {snapshot.categories
              .filter((c) => c.kind === 'EXPENSE' && c.parentId === null && !c.isArchived)
              .map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
          </select>
          <select
            value={bPeriodType}
            onChange={(e) => setBPeriodType(e.target.value as BudgetPeriodType)}
            className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="MONTHLY">Bulanan</option>
            <option value="WEEKLY">Mingguan</option>
          </select>
          <input
            type="text"
            inputMode="numeric"
            value={bLimitRaw}
            onChange={(e) => setBLimitRaw(e.target.value)}
            placeholder="Batas Rupiah (mis. 3000000)"
            className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
          />
          <div className="sm:col-span-2">
            <label className="block text-[11px] text-[var(--text-muted)] mb-1">
              Ambang Peringatan (%)
            </label>
            <input
              type="text"
              value={bThresholdsRaw}
              onChange={(e) => setBThresholdsRaw(e.target.value)}
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
            />
          </div>
          <div className="sm:col-span-2 flex items-end justify-end gap-2">
            {formError && <p className="text-xs text-[var(--expense-color)] mr-auto">{formError}</p>}
            <button
              type="button"
              onClick={() => setShowAddForm(false)}
              className="min-h-[40px] px-4 rounded-xl border border-[var(--border-subtle)] text-xs text-[var(--text-secondary)] cursor-pointer"
            >
              Batal
            </button>
            <button
              type="submit"
              className="min-h-[40px] px-4 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Simpan Anggaran
            </button>
          </div>
        </form>
      )}

      {/* Reference Screen A & B side-by-side on desktop */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <div className="lg:col-span-5">
          <BudgetGauge
            totalSpent={currentSummary.totalExpense}
            monthlyLimit={totalLimit}
            segments={expenseBreakdown}
            hideAmounts={snapshot.settings.hideAmounts}
            periodLabel={range.label}
          />
        </div>

        <div className="lg:col-span-7">
          <BudgetBreakdownCard
            totalSpent={
              breakdownFilter === 'INCOME' ? currentSummary.totalIncome : currentSummary.totalExpense
            }
            previousMonthSpent={
              breakdownFilter === 'INCOME' ? prevSummary.totalIncome : prevSummary.totalExpense
            }
            monthlyLimit={totalLimit}
            netCashFlow={currentSummary.netCashFlow}
            topCategory={displayedSegments[0] ?? null}
            segments={displayedSegments}
            activeFilter={breakdownFilter}
            onFilterChange={setBreakdownFilter}
            hideAmounts={snapshot.settings.hideAmounts}
          />
        </div>
      </div>

      {/* Category budget progress cards */}
      <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
        <h2 className="text-sm font-semibold text-[var(--text-primary)]">Daftar Target Anggaran</h2>
        {budgetStatuses.length === 0 ? (
          <p className="text-xs text-[var(--text-muted)]">
            Belum ada anggaran dibuat. Tekan "Atur Anggaran" untuk menetapkan batas pengeluaran bulanan atau per kategori.
          </p>
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {budgetStatuses.map((bs) => {
              const pctNum = Math.min(100, Math.trunc(bs.utilizationBps / 100));
              const isOver = bs.remainingAmount < 0;
              return (
                <div
                  key={bs.budget.id}
                  className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4 space-y-2.5"
                >
                  <div className="flex items-start justify-between gap-2">
                    <div>
                      <p className="text-sm font-semibold text-[var(--text-primary)]">
                        {bs.budget.name}
                      </p>
                      <p className="text-xs text-[var(--text-muted)]">
                        {bs.categoryName} · {bs.budget.periodType === 'WEEKLY' ? 'Mingguan' : 'Bulanan'}
                      </p>
                    </div>
                    <button
                      type="button"
                      onClick={() => onDeleteBudget(bs.budget.id)}
                      aria-label={`Hapus ${bs.budget.name}`}
                      className="p-2 text-[var(--text-muted)] hover:text-[var(--expense-color)] cursor-pointer"
                    >
                      <Trash2 className="w-4 h-4" />
                    </button>
                  </div>

                  <div className="h-2.5 w-full rounded-full bg-[var(--bg-surface)] overflow-hidden">
                    <div
                      className="h-full rounded-full transition-all"
                      style={{
                        width: `${pctNum}%`,
                        backgroundColor: isOver
                          ? 'var(--expense-color)'
                          : bs.triggeredThreshold && bs.triggeredThreshold >= 90
                            ? 'var(--warning-color)'
                            : bs.categoryColor,
                      }}
                    />
                  </div>

                  <div className="flex items-center justify-between text-xs tabular-nums">
                    <span className="text-[var(--text-primary)] font-medium">
                      Terpakai {formatIDR(bs.spentAmount, snapshot.settings.hideAmounts)} (
                      {formatBasisPointsPercent(bs.utilizationBps)})
                    </span>
                    <span
                      className={
                        isOver ? 'text-[var(--expense-color)] font-semibold' : 'text-[var(--text-muted)]'
                      }
                    >
                      {isOver
                        ? `Lewat ${formatIDR(Math.abs(bs.remainingAmount), snapshot.settings.hideAmounts)}`
                        : `Sisa ${formatIDR(bs.remainingAmount, snapshot.settings.hideAmounts)}`}
                    </span>
                  </div>

                  {bs.triggeredThreshold !== null && (
                    <div className="flex items-center gap-1.5 text-[11px] font-medium text-[var(--warning-color)]">
                      <AlertTriangle className="w-3.5 h-3.5" />
                      <span>Peringatan ambang {bs.triggeredThreshold}% tercapai</span>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Recent transactions below budget visualization */}
      <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">
            Pengeluaran Periode {range.label}
          </h2>
          <button
            type="button"
            onClick={onNavigateTransactions}
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline cursor-pointer"
          >
            Semua Transaksi
          </button>
        </div>
        {recentPeriodExpenses.length === 0 ? (
          <p className="text-xs text-[var(--text-muted)] py-3">
            Belum ada pengeluaran tercatat pada bulan ini.
          </p>
        ) : (
          <div className="divide-y divide-[var(--border-subtle)]">
            {recentPeriodExpenses.map((tx) => (
              <TransactionItem
                key={tx.id}
                tx={tx}
                account={accMap.get(tx.accountId)}
                category={tx.categoryId ? catMap.get(tx.categoryId) : undefined}
                hideAmounts={snapshot.settings.hideAmounts}
                onClick={onNavigateTransactions}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
