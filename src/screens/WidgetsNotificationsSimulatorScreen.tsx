import React, { useMemo, useState } from 'react';
import {
  Bell,
  Clock,
  Eye,
  EyeOff,
  Lock,
  Plus,
  Smartphone,
  Wallet,
} from 'lucide-react';
import type { FinoraSnapshot } from '../domain/types';
import { formatDateID, formatIDR, getCurrentJakartaYearMonth } from '../domain/formatters';
import {
  computeBudgetStatuses,
  computeFinancialPosition,
  computePeriodSummary,
} from '../domain/financialEngine';
import {
  computeSubscriptionCycleKey,
  computeSubscriptionSummary,
} from '../domain/planningEngine';
import type { NavTab } from '../components/DesignSystem';

export function WidgetsNotificationsSimulatorScreen({
  snapshot,
  onToggleHideAmounts,
  onOpenQuickAction,
  onNavigate,
  onMarkSubscriptionPaid,
  onSnoozeNotification,
}: {
  snapshot: FinoraSnapshot;
  onToggleHideAmounts: () => void;
  onOpenQuickAction: () => void;
  onNavigate: (tab: NavTab) => void;
  onMarkSubscriptionPaid: (subscriptionId: string) => Promise<void>;
  onSnoozeNotification: (targetKind: 'SUBSCRIPTION' | 'REMINDER', targetId: string) => Promise<void>;
}) {
  const [simulateLockedPin, setSimulateLockedPin] = useState(snapshot.settings.pinEnabled);
  const [actionFeedback, setActionFeedback] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const hideAmounts = snapshot.settings.hideAmounts || simulateLockedPin;

  const position = useMemo(() => computeFinancialPosition(snapshot), [snapshot]);
  const monthSummary = useMemo(
    () =>
      computePeriodSummary(snapshot, {
        startMillis: Date.now() - 30 * 86400000,
        endMillis: Date.now() + 86400000,
        label: '30 Hari Terakhir',
      }),
    [snapshot],
  );
  const budgets = useMemo(
    () => computeBudgetStatuses(snapshot, getCurrentJakartaYearMonth()),
    [snapshot],
  );
  const overallBudget = budgets.find((b) => b.budget.categoryId === null) ?? budgets[0] ?? null;
  const subSummary = useMemo(
    () => computeSubscriptionSummary(snapshot.subscriptions),
    [snapshot.subscriptions],
  );

  const upcomingSubs = useMemo(
    () =>
      snapshot.subscriptions
        .filter((s) => s.isActive)
        .sort((a, b) => a.nextDueMillis - b.nextDueMillis)
        .slice(0, 4),
    [snapshot.subscriptions],
  );

  const activeReminders = useMemo(
    () =>
      snapshot.reminders
        .filter((r) => r.isEnabled && !r.isCompleted)
        .sort((a, b) => a.dueDateMillis - b.dueDateMillis)
        .slice(0, 3),
    [snapshot.reminders],
  );

  return (
    <div className="space-y-6">
      {/* Explicit separation notice: Web simulator vs Native Android */}
      <div className="rounded-2xl border border-[var(--accent-primary)]/40 bg-[var(--accent-soft)] p-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-start gap-3">
          <Smartphone className="w-5 h-5 text-[var(--accent-primary)] shrink-0 mt-0.5" />
          <div className="space-y-0.5 text-xs">
            <p className="font-bold text-[var(--text-primary)]">
              Simulasi Web Pratinjau · Widget Layar Utama (M22) & Aksi Notifikasi (M23)
            </p>
            <p className="text-[var(--text-secondary)]">
              Pratinjau ini menyimulasikan tampilan & alur data nyata menggunakan snapshot lokal web. Implementasi native Android sebenarnya memakai{' '}
              <code>Jetpack Glance (FinoraGlanceWidgets.kt)</code> dan{' '}
              <code>PendingIntent BroadcastReceiver (NotificationActionReceiver.kt)</code> di proyek Kotlin.
            </p>
          </div>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <button
            type="button"
            onClick={() => setSimulateLockedPin((v) => !v)}
            className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] text-xs font-medium flex items-center gap-1.5 cursor-pointer"
          >
            <Lock className="w-3.5 h-3.5" />
            <span>{simulateLockedPin ? 'Mode PIN Terkunci: Aktif' : 'Simulasi PIN Terkunci'}</span>
          </button>
          <button
            type="button"
            onClick={onToggleHideAmounts}
            className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] text-xs font-medium flex items-center gap-1.5 cursor-pointer"
          >
            {snapshot.settings.hideAmounts ? <Eye className="w-3.5 h-3.5" /> : <EyeOff className="w-3.5 h-3.5" />}
            <span>{snapshot.settings.hideAmounts ? 'Tampilkan Nominal' : 'Samarkan Nominal'}</span>
          </button>
        </div>
      </div>

      {actionFeedback && (
        <p className="text-xs font-medium text-[var(--income-color)]" role="status">
          {actionFeedback}
        </p>
      )}
      {actionError && (
        <p className="text-xs font-medium text-[var(--expense-color)]" role="alert">
          {actionError}
        </p>
      )}

      {/* M22: 5 Jetpack Glance Widget Previews */}
      <section className="space-y-3">
        <h2 className="text-sm font-bold text-[var(--text-primary)]">
          Pratinjau 5 Widget Layar Utama Android (Widgets A–E)
        </h2>

        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
          {/* Widget A: Balance Overview */}
          <div className="rounded-3xl bg-[#0F172A] text-white border border-white/10 p-5 space-y-3">
            <div className="flex items-center justify-between text-[11px] text-white/60">
              <span>Widget A · Ringkasan Saldo</span>
              <Wallet className="w-4 h-4 text-[#7C5CFF]" />
            </div>
            <div>
              <p className="text-[11px] text-white/60">Saldo Tersedia</p>
              <p className="text-xl font-extrabold tabular-nums">
                {formatIDR(position.totalAvailableCash, hideAmounts)}
              </p>
            </div>
            <div className="pt-2 border-t border-white/10 flex justify-between text-xs tabular-nums">
              <span className="text-white/70">Kekayaan Bersih</span>
              <span className="font-semibold text-[#10B981]">
                {formatIDR(position.netWorth, hideAmounts)}
              </span>
            </div>
          </div>

          {/* Widget B: Monthly Budget */}
          <div className="rounded-3xl bg-[#0F172A] text-white border border-white/10 p-5 space-y-3">
            <div className="flex items-center justify-between text-[11px] text-white/60">
              <span>Widget B · Anggaran Bulanan</span>
              <span>
                {overallBudget ? `${Math.trunc(overallBudget.utilizationBps / 100)}%` : 'Belum diatur'}
              </span>
            </div>
            <p className="text-lg font-bold tabular-nums">
              {overallBudget
                ? `Sisa ${formatIDR(overallBudget.remainingAmount, hideAmounts)}`
                : formatIDR(-monthSummary.totalExpense, hideAmounts)}
            </p>
            <div className="h-2 rounded-full bg-white/10 overflow-hidden">
              <div
                className="h-full rounded-full bg-[#7C5CFF]"
                style={{
                  width: `${Math.min(100, overallBudget ? Math.trunc(overallBudget.utilizationBps / 100) : 0)}%`,
                }}
              />
            </div>
            <button
              type="button"
              onClick={() => onNavigate('budget')}
              className="text-xs text-[#A78BFA] hover:underline cursor-pointer"
            >
              Buka Anggaran →
            </button>
          </div>

          {/* Widget C: Quick Actions */}
          <div className="rounded-3xl bg-[#0F172A] text-white border border-white/10 p-5 space-y-3">
            <p className="text-[11px] text-white/60">Widget C · Aksi Cepat</p>
            <p className="text-xs text-white/80">
              Pintasan satu ketukan dari layar utama Android ke modal pencatatan.
            </p>
            <div className="grid grid-cols-3 gap-2">
              <button
                type="button"
                onClick={onOpenQuickAction}
                className="min-h-[40px] rounded-xl bg-[#F43F5E]/20 text-[#FB7185] text-[11px] font-semibold flex items-center justify-center gap-1 cursor-pointer"
              >
                <Plus className="w-3.5 h-3.5" />
                <span>Keluar</span>
              </button>
              <button
                type="button"
                onClick={onOpenQuickAction}
                className="min-h-[40px] rounded-xl bg-[#10B981]/20 text-[#34D399] text-[11px] font-semibold flex items-center justify-center gap-1 cursor-pointer"
              >
                <Plus className="w-3.5 h-3.5" />
                <span>Masuk</span>
              </button>
              <button
                type="button"
                onClick={onOpenQuickAction}
                className="min-h-[40px] rounded-xl bg-[#7C5CFF]/25 text-[#C4B5FD] text-[11px] font-semibold flex items-center justify-center gap-1 cursor-pointer"
              >
                <span>Transfer</span>
              </button>
            </div>
          </div>

          {/* Widget D: Upcoming Bills */}
          <div className="rounded-3xl bg-[#0F172A] text-white border border-white/10 p-5 space-y-2.5 md:col-span-2 lg:col-span-2">
            <div className="flex items-center justify-between text-[11px] text-white/60">
              <span>Widget D · Tagihan Mendatang</span>
              <span>{subSummary.dueSoonCount + subSummary.overdueCount} perlu perhatian</span>
            </div>
            {upcomingSubs.length === 0 ? (
              <p className="text-xs text-white/60">Tidak ada tagihan aktif.</p>
            ) : (
              <div className="divide-y divide-white/10">
                {upcomingSubs.map((s) => (
                  <div key={s.id} className="py-2 flex items-center justify-between text-xs">
                    <div>
                      <p className="font-semibold text-white">{s.name}</p>
                      <p className="text-[11px] text-white/60">
                        Jatuh tempo {formatDateID(s.nextDueMillis)}
                      </p>
                    </div>
                    <span className="font-bold tabular-nums text-white">
                      {formatIDR(s.amount, hideAmounts)}
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>

          {/* Widget E: Financial Snapshot */}
          <div className="rounded-3xl bg-[#0F172A] text-white border border-white/10 p-5 space-y-2.5">
            <p className="text-[11px] text-white/60">Widget E · Ringkasan Finansial</p>
            <div className="space-y-1.5 text-xs tabular-nums">
              <div className="flex justify-between">
                <span className="text-white/70">Kas Tersedia</span>
                <span className="font-semibold">{formatIDR(position.totalAvailableCash, hideAmounts)}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-white/70">Masuk 30 Hr</span>
                <span className="font-semibold text-[#10B981]">
                  {formatIDR(monthSummary.totalIncome, hideAmounts, true)}
                </span>
              </div>
              <div className="flex justify-between">
                <span className="text-white/70">Keluar 30 Hr</span>
                <span className="font-semibold text-[#F43F5E]">
                  {formatIDR(-monthSummary.totalExpense, hideAmounts)}
                </span>
              </div>
              <div className="flex justify-between">
                <span className="text-white/70">Total Utang</span>
                <span className="font-semibold text-[#F59E0B]">
                  {formatIDR(position.totalLiabilities, hideAmounts)}
                </span>
              </div>
            </div>
          </div>
        </div>
      </section>

      {/* M23: Notification Actions Simulator */}
      <section className="space-y-3">
        <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
          <Bell className="w-4 h-4 text-[var(--accent-primary)]" />
          <span>Simulasi Aksi Notifikasi Android (PendingIntent Simulator)</span>
        </h2>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          {upcomingSubs.map((sub) => {
            const cycleKey = computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle);
            const alreadyPaid = sub.lastPaidCycleKey === cycleKey;
            return (
              <div
                key={sub.id}
                className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-3"
              >
                <div className="flex items-start justify-between gap-2">
                  <div>
                    <p className="text-[11px] font-semibold text-[var(--accent-primary)]">
                      Notifikasi Tagihan · Siklus {cycleKey}
                    </p>
                    <p className="text-sm font-bold text-[var(--text-primary)]">{sub.name}</p>
                    <p className="text-xs text-[var(--text-muted)] tabular-nums">
                      {formatIDR(sub.amount, hideAmounts)} · Jatuh tempo {formatDateID(sub.nextDueMillis)}
                    </p>
                  </div>
                </div>

                <div className="flex flex-wrap gap-2">
                  <button
                    type="button"
                    onClick={async () => {
                      setActionFeedback(null);
                      setActionError(null);
                      try {
                        await onMarkSubscriptionPaid(sub.id);
                        setActionFeedback(
                          `Aksi Notifikasi "Tandai Lunas" berhasil untuk ${sub.name} (${cycleKey}).`,
                        );
                      } catch (err) {
                        setActionError(err instanceof Error ? err.message : 'Aksi gagal.');
                      }
                    }}
                    className="min-h-[36px] px-3 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
                  >
                    {alreadyPaid ? 'Uji Duplikat (Sudah Lunas)' : 'Tandai Lunas'}
                  </button>
                  <button
                    type="button"
                    onClick={async () => {
                      setActionFeedback(null);
                      setActionError(null);
                      await onSnoozeNotification('SUBSCRIPTION', sub.id);
                      setActionFeedback(`Pengingat ${sub.name} ditunda 24 jam.`);
                    }}
                    className="min-h-[36px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium flex items-center gap-1 cursor-pointer"
                  >
                    <Clock className="w-3.5 h-3.5" />
                    <span>Tunda 24 Jam</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => onNavigate('subscriptions')}
                    className="min-h-[36px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs text-[var(--text-secondary)] cursor-pointer"
                  >
                    Lihat Detail
                  </button>
                </div>
              </div>
            );
          })}

          {activeReminders.map((rem) => (
            <div
              key={rem.id}
              className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-3"
            >
              <div>
                <p className="text-[11px] font-semibold text-[var(--warning-color)]">
                  Pengingat Finansial · {rem.kind}
                </p>
                <p className="text-sm font-bold text-[var(--text-primary)]">{rem.title}</p>
                <p className="text-xs text-[var(--text-muted)] tabular-nums">
                  {formatDateID(rem.dueDateMillis)}
                  {rem.amount ? ` · ${formatIDR(rem.amount, hideAmounts)}` : ''}
                </p>
              </div>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  onClick={onOpenQuickAction}
                  className="min-h-[36px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-semibold cursor-pointer"
                >
                  Catat Pembayaran
                </button>
                <button
                  type="button"
                  onClick={async () => {
                    await onSnoozeNotification('REMINDER', rem.id);
                    setActionFeedback(`Pengingat "${rem.title}" ditunda 24 jam.`);
                  }}
                  className="min-h-[36px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs text-[var(--text-secondary)] cursor-pointer"
                >
                  Tunda 24 Jam
                </button>
              </div>
            </div>
          ))}
        </div>
      </section>
    </div>
  );
}
