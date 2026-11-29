import React from 'react';
import {
  ArrowDownLeft,
  ArrowLeftRight,
  ArrowUpRight,
  BarChart3,
  ChevronRight,
  Home,
  Lock,
  PieChart,
  Plus,
  Receipt,
  User,
  Wallet,
} from 'lucide-react';
import type {
  Account,
  Category,
  Debt,
  PeriodPreset,
  SavingsGoal,
  Transaction,
} from '../domain/types';
import type {
  CategoryBreakdownItem,
  FinancialInsight,
  MonthlyTrendPoint,
} from '../domain/financialEngine';
import {
  formatBasisPointsPercent,
  formatCompactIDR,
  formatDateID,
  formatIDR,
} from '../domain/formatters';

export type NavTab =
  | 'home'
  | 'transactions'
  | 'budget'
  | 'reports'
  | 'profile'
  | 'accounts'
  | 'savings'
  | 'debts'
  | 'subscriptions'
  | 'calendar'
  | 'planning'
  | 'widgets';

export function FinanceSummaryCard({
  label,
  value,
  sublabel,
  tone = 'neutral',
  actionLabel,
  onAction,
}: {
  label: string;
  value: string;
  sublabel?: string;
  tone?: 'neutral' | 'income' | 'expense' | 'accent';
  actionLabel?: string;
  onAction?: () => void;
}) {
  const valueColor =
    tone === 'income'
      ? 'text-[var(--income-color)]'
      : tone === 'expense'
        ? 'text-[var(--expense-color)]'
        : tone === 'accent'
          ? 'text-[var(--accent-primary)]'
          : 'text-[var(--text-primary)]';

  return (
    <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 flex flex-col justify-between gap-2">
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-medium text-[var(--text-muted)] truncate">{label}</span>
        {actionLabel && onAction && (
          <button
            type="button"
            onClick={onAction}
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline whitespace-nowrap shrink-0 cursor-pointer"
          >
            {actionLabel}
          </button>
        )}
      </div>
      <div className={`text-lg sm:text-xl font-bold tabular-nums tracking-tight ${valueColor}`}>
        {value}
      </div>
      {sublabel && (
        <p className="text-xs text-[var(--text-muted)] leading-snug">{sublabel}</p>
      )}
    </div>
  );
}

export function BalanceCard({
  availableCash,
  netWorth,
  totalAssets,
  totalLiabilities,
  hideAmounts,
  onToggleHide,
  onOpenAccounts,
}: {
  availableCash: number;
  netWorth: number;
  totalAssets: number;
  totalLiabilities: number;
  hideAmounts: boolean;
  onToggleHide: () => void;
  onOpenAccounts: () => void;
}) {
  return (
    <section
      aria-label="Ringkasan Saldo dan Kekayaan Bersih"
      className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 sm:p-6 relative overflow-hidden"
    >
      <div
        aria-hidden="true"
        className="pointer-events-none absolute -top-20 -right-16 w-56 h-56 rounded-full bg-[#7C5CFF]/15 blur-3xl"
      />
      <div className="relative flex flex-col gap-5">
        <div className="flex items-start justify-between gap-3">
          <div>
            <p className="text-xs font-medium text-[var(--text-muted)]">
              Total Saldo Tersedia (Akun Aktif)
            </p>
            <p className="mt-1.5 text-2xl sm:text-3xl font-extrabold tabular-nums tracking-tight text-[var(--text-primary)]">
              {formatIDR(availableCash, hideAmounts)}
            </p>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={onToggleHide}
              className="min-h-[40px] px-3 py-1.5 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              {hideAmounts ? 'Tampilkan' : 'Sembunyikan'}
            </button>
            <button
              type="button"
              onClick={onOpenAccounts}
              className="min-h-[40px] px-3 py-1.5 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] text-white text-xs font-semibold transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              Dompet
            </button>
          </div>
        </div>

        <div className="pt-4 border-t border-[var(--border-subtle)] grid grid-cols-3 gap-3">
          <div>
            <p className="text-[11px] text-[var(--text-muted)]">Total Aset</p>
            <p className="mt-0.5 text-sm sm:text-base font-semibold tabular-nums text-[var(--text-primary)]">
              {formatIDR(totalAssets, hideAmounts)}
            </p>
          </div>
          <div>
            <p className="text-[11px] text-[var(--text-muted)]">Total Liabilitas</p>
            <p className="mt-0.5 text-sm sm:text-base font-semibold tabular-nums text-[var(--expense-color)]">
              {formatIDR(totalLiabilities, hideAmounts)}
            </p>
          </div>
          <div>
            <p className="text-[11px] text-[var(--text-muted)]">Kekayaan Bersih</p>
            <p className="mt-0.5 text-sm sm:text-base font-semibold tabular-nums text-[var(--income-color)]">
              {formatIDR(netWorth, hideAmounts)}
            </p>
          </div>
        </div>
      </div>
    </section>
  );
}

/**
 * Reference Screen A: Semicircular Budget Gauge calculated from real transactions.
 */
export function BudgetGauge({
  totalSpent,
  monthlyLimit,
  segments,
  hideAmounts,
  periodLabel,
}: {
  totalSpent: number;
  monthlyLimit: number;
  segments: CategoryBreakdownItem[];
  hideAmounts: boolean;
  periodLabel: string;
}) {
  const radius = 112;
  const strokeWidth = 22;
  const cx = 140;
  const cy = 132;
  const halfCircumference = Math.PI * radius;

  const denominator = Math.max(monthlyLimit, totalSpent, 1);
  const utilizationPct =
    monthlyLimit > 0 ? Math.trunc((totalSpent * 100) / monthlyLimit) : 0;

  let accumulatedFraction = 0;
  const arcs = segments
    .filter((s) => s.amount > 0)
    .slice(0, 7)
    .map((seg) => {
      const fraction = Math.min(1 - accumulatedFraction, seg.amount / denominator);
      const length = Math.max(0, fraction * halfCircumference);
      const offset = accumulatedFraction * halfCircumference;
      accumulatedFraction += fraction;
      return {
        ...seg,
        length,
        offset,
      };
    });

  return (
    <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 sm:p-6 flex flex-col items-center">
      <div className="w-full flex items-center justify-between text-xs text-[var(--text-muted)] mb-2">
        <span>Pengukur Anggaran · {periodLabel}</span>
        <span className="tabular-nums font-medium text-[var(--text-secondary)]">
          {monthlyLimit > 0 ? `${utilizationPct}% terpakai` : 'Batas belum diatur'}
        </span>
      </div>

      <div className="relative w-full max-w-[300px] aspect-[280/160] flex items-end justify-center">
        <svg viewBox="0 0 280 156" className="w-full h-full overflow-visible" role="img" aria-label="Pengukur Anggaran Bulanan">
          {/* Background semicircle track */}
          <path
            d={`M ${cx - radius} ${cy} A ${radius} ${radius} 0 0 1 ${cx + radius} ${cy}`}
            fill="none"
            stroke="var(--bg-surface-elevated)"
            strokeWidth={strokeWidth}
            strokeLinecap="round"
          />
          {arcs.map((arc) => (
            <path
              key={arc.categoryId}
              d={`M ${cx - radius} ${cy} A ${radius} ${radius} 0 0 1 ${cx + radius} ${cy}`}
              fill="none"
              stroke={arc.color}
              strokeWidth={strokeWidth}
              strokeDasharray={`${arc.length} ${halfCircumference * 2}`}
              strokeDashoffset={-arc.offset}
              strokeLinecap="butt"
            />
          ))}
        </svg>

        <div className="absolute bottom-2 inset-x-0 text-center px-4">
          <p className="text-[11px] font-medium text-[var(--text-muted)]">Total Pengeluaran</p>
          <p className="mt-0.5 text-xl sm:text-2xl font-extrabold tabular-nums text-[var(--text-primary)]">
            {formatIDR(totalSpent, hideAmounts)}
          </p>
          <p className="mt-0.5 text-xs text-[var(--text-muted)] tabular-nums">
            {monthlyLimit > 0
              ? `Batas ${formatIDR(monthlyLimit, hideAmounts)}`
              : 'Tetapkan batas anggaran bulanan'}
          </p>
        </div>
      </div>

      <CategoryLegend items={segments.slice(0, 6)} hideAmounts={hideAmounts} />
    </div>
  );
}

export function CategoryLegend({
  items,
  hideAmounts,
}: {
  items: CategoryBreakdownItem[];
  hideAmounts: boolean;
}) {
  if (items.length === 0) {
    return (
      <p className="mt-4 text-xs text-[var(--text-muted)] text-center">
        Belum ada kategori pengeluaran tercatat pada periode ini.
      </p>
    );
  }
  return (
    <div className="mt-4 w-full grid grid-cols-2 sm:grid-cols-3 gap-x-4 gap-y-2.5 pt-4 border-t border-[var(--border-subtle)]">
      {items.map((item) => (
        <div key={item.categoryId} className="flex items-center justify-between gap-2 min-w-0">
          <div className="flex items-center gap-2 min-w-0">
            <span
              aria-hidden="true"
              className="w-2.5 h-2.5 rounded-sm shrink-0"
              style={{ backgroundColor: item.color }}
            />
            <span className="text-xs text-[var(--text-secondary)] truncate">{item.categoryName}</span>
          </div>
          <span className="text-xs font-medium tabular-nums text-[var(--text-primary)] shrink-0">
            {formatCompactIDR(item.amount, hideAmounts)}
          </span>
        </div>
      ))}
    </div>
  );
}

/**
 * Reference Screen B: Budgeting Breakdown Card with horizontal distribution & MoM comparison.
 */
export function BudgetBreakdownCard({
  totalSpent,
  previousMonthSpent,
  monthlyLimit,
  netCashFlow,
  topCategory,
  segments,
  activeFilter,
  onFilterChange,
  hideAmounts,
}: {
  totalSpent: number;
  previousMonthSpent: number;
  monthlyLimit: number;
  netCashFlow: number;
  topCategory: CategoryBreakdownItem | null;
  segments: CategoryBreakdownItem[];
  activeFilter: 'EXPENSE' | 'BUDGET' | 'INCOME';
  onFilterChange: (next: 'EXPENSE' | 'BUDGET' | 'INCOME') => void;
  hideAmounts: boolean;
}) {
  const hasPrev = previousMonthSpent > 0;
  const deltaPct = hasPrev
    ? Math.trunc(((totalSpent - previousMonthSpent) * 100) / previousMonthSpent)
    : null;

  return (
    <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 sm:p-6 space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p className="text-xs text-[var(--text-muted)]">Ringkasan Distribusi</p>
          <p className="mt-0.5 text-xl font-bold tabular-nums text-[var(--text-primary)]">
            {formatIDR(totalSpent, hideAmounts)}
          </p>
          <p className="mt-1 text-xs text-[var(--text-muted)]">
            {deltaPct === null
              ? 'Belum ada data pembanding bulan lalu'
              : deltaPct <= 0
                ? `${Math.abs(deltaPct)}% lebih hemat dari bulan lalu`
                : `${deltaPct}% lebih tinggi dari bulan lalu`}
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface-elevated)]">
          {(
            [
              ['EXPENSE', 'Pengeluaran'],
              ['BUDGET', 'Anggaran'],
              ['INCOME', 'Pemasukan'],
            ] as const
          ).map(([key, label]) => (
            <button
              key={key}
              type="button"
              onClick={() => onFilterChange(key)}
              className={`px-3 py-1.5 rounded-lg text-xs font-medium transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                activeFilter === key
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)]'
              }`}
            >
              {label}
            </button>
          ))}
        </div>
      </div>

      {/* Colored horizontal distribution bar */}
      <div className="space-y-2">
        <div className="h-3 w-full rounded-full overflow-hidden bg-[var(--bg-surface-elevated)] flex">
          {segments.length === 0 ? (
            <div className="h-full w-full bg-[var(--bg-surface-elevated)]" />
          ) : (
            segments.map((seg) => (
              <div
                key={seg.categoryId}
                style={{
                  width: `${Math.max(2, seg.percentageBps / 100)}%`,
                  backgroundColor: seg.color,
                }}
                title={`${seg.categoryName}: ${formatBasisPointsPercent(seg.percentageBps)}`}
              />
            ))
          )}
        </div>
        <div className="flex flex-wrap items-center justify-between text-xs text-[var(--text-muted)] gap-2">
          <span>
            Kategori Terbesar:{' '}
            <strong className="font-medium text-[var(--text-primary)]">
              {topCategory ? topCategory.categoryName : 'Belum ada data'}
            </strong>
          </span>
          <span className="tabular-nums">
            Batas Bulanan:{' '}
            <strong className="font-medium text-[var(--text-primary)]">
              {monthlyLimit > 0 ? formatIDR(monthlyLimit, hideAmounts) : 'Belum diatur'}
            </strong>
          </span>
        </div>
      </div>

      <div className="pt-4 border-t border-[var(--border-subtle)] flex items-center justify-between text-xs">
        <span className="text-[var(--text-muted)]">Arus Kas Bersih Periode</span>
        <span
          className={`font-semibold tabular-nums ${
            netCashFlow >= 0 ? 'text-[var(--income-color)]' : 'text-[var(--expense-color)]'
          }`}
        >
          {formatIDR(netCashFlow, hideAmounts, true)}
        </span>
      </div>
    </div>
  );
}

export function TransactionItem({
  tx,
  account,
  destinationAccount,
  category,
  hideAmounts,
  onClick,
}: {
  tx: Transaction;
  account?: Account;
  destinationAccount?: Account;
  category?: Category;
  hideAmounts: boolean;
  onClick?: () => void;
}) {
  const isIncome = tx.type === 'INCOME' || tx.type === 'RECEIVABLE_INTEREST_RECEIVED';
  const isRefund = tx.type === 'REFUND';
  const isTransfer = tx.type === 'TRANSFER' || tx.type === 'SAVINGS_TRANSFER';
  const isVirtual = tx.type === 'SAVINGS_ALLOCATION';
  const isNeutralDebt =
    tx.type === 'DEBT_BORROW' ||
    tx.type === 'DEBT_REPAY_PRINCIPAL' ||
    tx.type === 'DEBT_LEND' ||
    tx.type === 'RECEIVABLE_REPAY_PRINCIPAL' ||
    tx.type === 'OPENING_BALANCE';

  const colorClass =
    isIncome || isRefund
      ? 'text-[var(--income-color)]'
      : isTransfer || isVirtual || isNeutralDebt
        ? 'text-[var(--transfer-color)]'
        : 'text-[var(--expense-color)]';

  const prefix =
    isIncome || isRefund
      ? '+'
      : isTransfer ||
          isVirtual ||
          tx.type === 'OPENING_BALANCE' ||
          tx.type === 'DEBT_BORROW' ||
          tx.type === 'RECEIVABLE_REPAY_PRINCIPAL'
        ? ''
        : '-';

  const typeLabel =
    tx.type === 'TRANSFER' || tx.type === 'SAVINGS_TRANSFER'
      ? `${account?.name ?? 'Akun'} -> ${destinationAccount?.name ?? 'Tujuan'}`
      : isRefund
        ? `Refund · ${category?.name ?? 'Pengembalian Dana'}`
        : category?.name ?? (tx.sourceName || tx.type);

  return (
    <button
      type="button"
      onClick={onClick}
      className="w-full min-h-[56px] py-3 px-3 rounded-xl hover:bg-[var(--bg-surface-elevated)] transition-colors flex items-center justify-between gap-3 text-left cursor-pointer"
    >
      <div className="flex items-center gap-3 min-w-0">
        <div
          className="w-10 h-10 rounded-xl flex items-center justify-center shrink-0 border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)]"
          style={{ color: category?.color ?? 'var(--accent-primary)' }}
        >
          {isTransfer ? (
            <ArrowLeftRight className="w-4 h-4" />
          ) : isIncome || isRefund ? (
            <ArrowDownLeft className="w-4 h-4 text-[var(--income-color)]" />
          ) : (
            <ArrowUpRight className="w-4 h-4 text-[var(--expense-color)]" />
          )}
        </div>
        <div className="min-w-0">
          <div className="flex items-center gap-1.5">
            <p className="text-sm font-medium text-[var(--text-primary)] truncate">
              {tx.description}
            </p>
            {tx.status === 'RECONCILED' && (
              <Lock className="w-3 h-3 text-[var(--accent-primary)] shrink-0" aria-label="Terkunci rekonsiliasi" />
            )}
          </div>
          <div className="flex items-center gap-1.5 text-xs text-[var(--text-muted)] truncate">
            <span className="truncate">{typeLabel}</span>
            <span aria-hidden="true">·</span>
            <span className="shrink-0">{account?.name ?? '-'}</span>
            <span aria-hidden="true">·</span>
            <span className="shrink-0 tabular-nums">{formatDateID(tx.dateMillis)}</span>
          </div>
        </div>
      </div>

      <div className="flex items-center gap-1.5 shrink-0">
        <span className={`text-sm font-semibold tabular-nums ${colorClass}`}>
          {hideAmounts ? 'Rp••••••' : `${prefix}${formatIDR(tx.amount)}`}
        </span>
        <ChevronRight className="w-4 h-4 text-[var(--text-muted)]" />
      </div>
    </button>
  );
}

/**
 * Interactive SVG Income vs Expense & Historical Financial Chart.
 */
export function FinancialChart({
  data,
  hideAmounts,
  title = 'Arus Kas Historis (6 Bulan)',
}: {
  data: MonthlyTrendPoint[];
  hideAmounts: boolean;
  title?: string;
}) {
  const maxVal = Math.max(1, ...data.flatMap((d) => [d.income, d.expense]));
  const hasAnyData = data.some((d) => d.income > 0 || d.expense > 0);

  return (
    <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 sm:p-6">
      <div className="flex flex-wrap items-center justify-between gap-2 mb-4">
        <h3 className="text-sm font-semibold text-[var(--text-primary)]">{title}</h3>
        <div className="flex items-center gap-4 text-xs text-[var(--text-muted)]">
          <span className="flex items-center gap-1.5">
            <span className="w-2.5 h-2.5 rounded-sm bg-[var(--income-color)]" />
            Pemasukan
          </span>
          <span className="flex items-center gap-1.5">
            <span className="w-2.5 h-2.5 rounded-sm bg-[var(--expense-color)]" />
            Pengeluaran
          </span>
        </div>
      </div>

      {!hasAnyData ? (
        <div className="h-44 flex flex-col items-center justify-center text-center px-4 rounded-2xl bg-[var(--bg-surface-elevated)]/60">
          <p className="text-xs font-medium text-[var(--text-secondary)]">
            Belum ada riwayat pemasukan atau pengeluaran
          </p>
          <p className="mt-1 text-xs text-[var(--text-muted)]">
            Grafik historis otomatis tergambar saat transaksi tercatat.
          </p>
        </div>
      ) : (
        <div className="grid grid-cols-6 gap-2 sm:gap-4 items-end h-44 pt-4">
          {data.map((pt) => {
            const incHeight = Math.round((pt.income / maxVal) * 100);
            const expHeight = Math.round((pt.expense / maxVal) * 100);
            return (
              <div key={pt.periodKey} className="h-full flex flex-col justify-end items-center gap-2 group">
                <div className="w-full flex-1 flex items-end justify-center gap-1.5 px-1">
                  <div
                    className="w-2.5 sm:w-3.5 rounded-t-md bg-[var(--income-color)] transition-opacity group-hover:opacity-90"
                    style={{ height: `${pt.income > 0 ? Math.max(6, incHeight) : 0}%` }}
                    title={`Pemasukan ${pt.label}: ${formatIDR(pt.income, hideAmounts)}`}
                  />
                  <div
                    className="w-2.5 sm:w-3.5 rounded-t-md bg-[var(--expense-color)] transition-opacity group-hover:opacity-90"
                    style={{ height: `${pt.expense > 0 ? Math.max(6, expHeight) : 0}%` }}
                    title={`Pengeluaran ${pt.label}: ${formatIDR(pt.expense, hideAmounts)}`}
                  />
                </div>
                <span className="text-[11px] font-medium text-[var(--text-muted)]">{pt.label}</span>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

export function PeriodSelector({
  value,
  onChange,
  presets = ['TODAY', 'WEEK', 'MONTH', 'QUARTER', 'YEAR', 'LIFETIME'],
}: {
  value: PeriodPreset;
  onChange: (p: PeriodPreset) => void;
  presets?: PeriodPreset[];
}) {
  const labels: Record<PeriodPreset, string> = {
    TODAY: 'Hari Ini',
    WEEK: 'Minggu',
    MONTH: 'Bulan',
    QUARTER: 'Kuartal',
    HALF_YEAR: 'Semester',
    YEAR: 'Tahun',
    LIFETIME: 'Semua',
    CUSTOM: 'Kustom',
  };

  return (
    <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] overflow-x-auto">
      {presets.map((preset) => (
        <button
          key={preset}
          type="button"
          onClick={() => onChange(preset)}
          className={`min-h-[36px] px-3 py-1 rounded-lg text-xs font-medium transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
            value === preset
              ? 'bg-[var(--accent-primary)] text-white'
              : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)]'
          }`}
        >
          {labels[preset]}
        </button>
      ))}
    </div>
  );
}

export function AccountCard({
  account,
  balance,
  hideAmounts,
  onClick,
}: {
  account: Account;
  balance: number;
  hideAmounts: boolean;
  onClick?: () => void;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] hover:border-[var(--border-strong)] p-4 text-left transition-colors flex flex-col justify-between gap-3 cursor-pointer"
    >
      <div className="flex items-center justify-between gap-2 w-full">
        <div className="flex items-center gap-2.5 min-w-0">
          <div
            className="w-9 h-9 rounded-xl flex items-center justify-center text-white shrink-0"
            style={{ backgroundColor: account.color }}
          >
            <Wallet className="w-4 h-4" />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold text-[var(--text-primary)] truncate">
              {account.name}
            </p>
            <p className="text-[11px] text-[var(--text-muted)]">
              {account.type}
              {account.isArchived ? ' · Diarsipkan' : !account.isActive ? ' · Nonaktif' : ''}
            </p>
          </div>
        </div>
      </div>

      <p
        className={`text-base font-bold tabular-nums ${
          balance < 0 ? 'text-[var(--expense-color)]' : 'text-[var(--text-primary)]'
        }`}
      >
        {formatIDR(balance, hideAmounts)}
      </p>
    </button>
  );
}

export function SavingsGoalCard({
  goal,
  hideAmounts,
  onManage,
}: {
  goal: SavingsGoal;
  hideAmounts: boolean;
  onManage?: () => void;
}) {
  const pct =
    goal.targetAmount > 0
      ? Math.min(100, Math.trunc((goal.currentAmount * 100) / goal.targetAmount))
      : 0;

  return (
    <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-3">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-sm font-semibold text-[var(--text-primary)] truncate">{goal.name}</p>
          <p className="text-xs text-[var(--text-muted)]">
            {goal.isVirtualAllocation ? 'Alokasi Virtual' : 'Transfer Akun'} · {pct}% tercapai
          </p>
        </div>
        {onManage && (
          <button
            type="button"
            onClick={onManage}
            className="min-h-[36px] px-3 py-1 rounded-lg bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--accent-primary)] hover:opacity-90 whitespace-nowrap shrink-0 cursor-pointer"
          >
            Kelola
          </button>
        )}
      </div>

      <div className="h-2 w-full rounded-full bg-[var(--bg-surface-elevated)] overflow-hidden">
        <div
          className="h-full rounded-full transition-all"
          style={{ width: `${pct}%`, backgroundColor: goal.color }}
        />
      </div>

      <div className="flex items-center justify-between text-xs tabular-nums">
        <span className="font-semibold text-[var(--text-primary)]">
          {formatIDR(goal.currentAmount, hideAmounts)}
        </span>
        <span className="text-[var(--text-muted)]">
          Target {formatIDR(goal.targetAmount, hideAmounts)}
        </span>
      </div>
    </div>
  );
}

export function DebtSummaryCard({
  debt,
  hideAmounts,
  onPay,
}: {
  debt: Debt;
  hideAmounts: boolean;
  onPay?: () => void;
}) {
  const remaining = Math.max(0, debt.principalAmount - debt.paidPrincipalAmount);
  const pct =
    debt.principalAmount > 0
      ? Math.min(100, Math.trunc((debt.paidPrincipalAmount * 100) / debt.principalAmount))
      : 0;

  return (
    <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-3">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-sm font-semibold text-[var(--text-primary)] truncate">
            {debt.counterpartyName}
          </p>
          <p className="text-xs text-[var(--text-muted)]">
            {debt.direction === 'BORROWED' ? 'Utang' : 'Piutang'} ·{' '}
            {debt.isSettled ? 'Lunas' : `Sisa ${formatIDR(remaining, hideAmounts)}`}
          </p>
        </div>
        {!debt.isSettled && onPay && (
          <button
            type="button"
            onClick={onPay}
            className="min-h-[36px] px-3 py-1 rounded-lg bg-[var(--accent-primary)] text-white text-xs font-medium whitespace-nowrap shrink-0 cursor-pointer"
          >
            {debt.direction === 'BORROWED' ? 'Bayar' : 'Terima'}
          </button>
        )}
      </div>

      <div className="h-2 w-full rounded-full bg-[var(--bg-surface-elevated)] overflow-hidden">
        <div
          className="h-full rounded-full"
          style={{
            width: `${pct}%`,
            backgroundColor:
              debt.direction === 'BORROWED' ? 'var(--expense-color)' : 'var(--income-color)',
          }}
        />
      </div>

      <div className="flex items-center justify-between text-xs text-[var(--text-muted)] tabular-nums">
        <span>Pokok {formatIDR(debt.principalAmount, hideAmounts)}</span>
        <span>
          Bunga: {formatIDR(debt.interestPaidOrReceived, hideAmounts)}
        </span>
      </div>
    </div>
  );
}

export function FinancialInsightCard({ insight }: { insight: FinancialInsight }) {
  const accentText =
    insight.tone === 'positive'
      ? 'text-[var(--income-color)]'
      : insight.tone === 'warning'
        ? 'text-[var(--warning-color)]'
        : 'text-[var(--accent-primary)]';

  return (
    <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-1">
      <p className={`text-xs font-semibold ${accentText}`}>{insight.title}</p>
      <p className="text-xs text-[var(--text-secondary)] leading-relaxed">{insight.detail}</p>
    </div>
  );
}

export function QuickActionButton({
  onClick,
  compact = false,
}: {
  onClick: () => void;
  compact?: boolean;
}) {
  if (compact) {
    return (
      <button
        type="button"
        onClick={onClick}
        aria-label="Catat Transaksi Cepat"
        className="w-12 h-12 rounded-2xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] text-white flex items-center justify-center shadow-lg shadow-[#7C5CFF]/30 transition-transform active:scale-95 cursor-pointer"
      >
        <Plus className="w-6 h-6" />
      </button>
    );
  }
  return (
    <button
      type="button"
      onClick={onClick}
      className="min-h-[44px] px-4 py-2 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] text-white text-sm font-semibold flex items-center justify-center gap-2 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
    >
      <Plus className="w-4 h-4" />
      <span>Catat Cepat</span>
    </button>
  );
}

/**
 * Floating 5-destination mobile bottom navigation bar (<= 15% viewport height).
 */
export function FloatingBottomNavigation({
  activeTab,
  onNavigate,
  onQuickAction,
}: {
  activeTab: NavTab;
  onNavigate: (tab: NavTab) => void;
  onQuickAction: () => void;
}) {
  const isActive = (tab: NavTab) =>
    activeTab === tab ||
    (tab === 'home' &&
      (activeTab === 'accounts' ||
        activeTab === 'savings' ||
        activeTab === 'debts' ||
        activeTab === 'subscriptions' ||
        activeTab === 'calendar' ||
        activeTab === 'planning' ||
        activeTab === 'widgets'));

  const itemClass = (active: boolean) =>
    `min-h-[44px] flex flex-col items-center justify-center gap-0.5 text-[10px] font-medium transition-colors cursor-pointer ${
      active ? 'text-[var(--accent-primary)]' : 'text-[var(--text-muted)] hover:text-[var(--text-primary)]'
    }`;

  return (
    <nav
      aria-label="Navigasi Utama Mobile"
      className="lg:hidden fixed bottom-3 inset-x-3 z-40 rounded-2xl bg-[var(--bg-surface-nav)] backdrop-blur-md border border-[var(--border-subtle)] shadow-2xl px-2 py-1.5"
    >
      <div className="grid grid-cols-6 items-center">
        <button type="button" onClick={() => onNavigate('home')} className={itemClass(isActive('home'))}>
          <Home className="w-5 h-5" />
          <span>Beranda</span>
        </button>
        <button
          type="button"
          onClick={() => onNavigate('transactions')}
          className={itemClass(activeTab === 'transactions')}
        >
          <Receipt className="w-5 h-5" />
          <span>Transaksi</span>
        </button>
        <div className="flex justify-center">
          <QuickActionButton onClick={onQuickAction} compact />
        </div>
        <button
          type="button"
          onClick={() => onNavigate('budget')}
          className={itemClass(activeTab === 'budget')}
        >
          <PieChart className="w-5 h-5" />
          <span>Anggaran</span>
        </button>
        <button
          type="button"
          onClick={() => onNavigate('reports')}
          className={itemClass(activeTab === 'reports')}
        >
          <BarChart3 className="w-5 h-5" />
          <span>Laporan</span>
        </button>
        <button
          type="button"
          onClick={() => onNavigate('profile')}
          className={itemClass(activeTab === 'profile')}
        >
          <User className="w-5 h-5" />
          <span>Profil</span>
        </button>
      </div>
    </nav>
  );
}
