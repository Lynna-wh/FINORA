import React, { useMemo, useState } from 'react';
import {
  Bell,
  CheckCircle2,
  Edit3,
  History,
  Plus,
  Repeat,
  X,
} from 'lucide-react';
import type {
  FinoraSnapshot,
  SubscriptionBill,
  SubscriptionCycle,
  SubscriptionKind,
} from '../domain/types';
import {
  formatDateID,
  formatIDR,
  jakartaDateStartMillis,
  parseRupiahInput,
} from '../domain/formatters';
import {
  computeSubscriptionCycleKey,
  computeSubscriptionSummary,
  normalizeMonthlyCostIDR,
} from '../domain/planningEngine';
import { FinanceSummaryCard } from '../components/DesignSystem';

const KIND_LABELS: Record<SubscriptionKind, string> = {
  SUBSCRIPTION: 'Langganan Digital',
  UTILITY: 'Tagihan Utilitas',
  RENT: 'Sewa & Kontrakan',
  INSTALLMENT: 'Cicilan Rutin',
  INSURANCE: 'Asuransi / BPJS',
  OTHER: 'Tagihan Lainnya',
};

const CYCLE_LABELS: Record<SubscriptionCycle, string> = {
  WEEKLY: 'Mingguan',
  MONTHLY: 'Bulanan',
  QUARTERLY: 'Kuartalan',
  YEARLY: 'Tahunan',
  CUSTOM: 'Kustom',
};

export function SubscriptionsScreen({
  snapshot,
  onCreateSubscription,
  onUpdateSubscription,
  onMarkPaid,
}: {
  snapshot: FinoraSnapshot;
  onCreateSubscription: (input: {
    name: string;
    kind: SubscriptionKind;
    amount: number;
    cycle: SubscriptionCycle;
    customIntervalDays?: number | null;
    accountId: string;
    categoryId?: string | null;
    nextDueMillis: number;
    reminderDaysBefore?: number;
    isAutoReminderEnabled?: boolean;
    notes?: string;
  }) => Promise<void>;
  onUpdateSubscription: (
    id: string,
    patch: Partial<
      Pick<
        SubscriptionBill,
        | 'name'
        | 'kind'
        | 'amount'
        | 'cycle'
        | 'customIntervalDays'
        | 'accountId'
        | 'categoryId'
        | 'nextDueMillis'
        | 'reminderDaysBefore'
        | 'isAutoReminderEnabled'
        | 'isActive'
        | 'notes'
      >
    >,
    reason?: string,
  ) => Promise<void>;
  onMarkPaid: (id: string, accountId?: string) => Promise<void>;
}) {
  const [name, setName] = useState('');
  const [kind, setKind] = useState<SubscriptionKind>('SUBSCRIPTION');
  const [amountRaw, setAmountRaw] = useState('');
  const [cycle, setCycle] = useState<SubscriptionCycle>('MONTHLY');
  const [customDays, setCustomDays] = useState('30');
  const [accountId, setAccountId] = useState(snapshot.accounts[0]?.id ?? '');
  const [categoryId, setCategoryId] = useState('cat-exp-bills');
  const [dueDateStr, setDueDateStr] = useState(formatDateID(Date.now() + 3 * 86400000, 'YYYY-MM-DD'));
  const [reminderDays, setReminderDays] = useState('3');
  const [notes, setNotes] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);

  // Price/edit modal
  const [editingSub, setEditingSub] = useState<SubscriptionBill | null>(null);
  const [editAmountRaw, setEditAmountRaw] = useState('');
  const [editReason, setEditReason] = useState('');
  const [editError, setEditError] = useState<string | null>(null);

  const hideAmounts = snapshot.settings.hideAmounts;
  const nowMillis = Date.now();
  const summary = useMemo(
    () => computeSubscriptionSummary(snapshot.subscriptions, nowMillis),
    [snapshot.subscriptions, nowMillis],
  );
  const accMap = useMemo(() => new Map(snapshot.accounts.map((a) => [a.id, a])), [snapshot.accounts]);
  const expenseCategories = useMemo(
    () => snapshot.categories.filter((c) => c.kind === 'EXPENSE' && !c.isArchived && c.parentId === null),
    [snapshot.categories],
  );

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    setStatusMsg(null);
    const amt = parseRupiahInput(amountRaw);
    if (!name.trim() || !amt || amt <= 0 || !accountId) {
      setFormError('Isi nama tagihan, nominal lebih dari Rp0, dan akun pembayaran.');
      return;
    }
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dueDateStr);
    const dueMillis = m
      ? jakartaDateStartMillis(Number(m[1]), Number(m[2]), Number(m[3])) + 9 * 3600 * 1000
      : Date.now() + 3 * 86400000;

    try {
      await onCreateSubscription({
        name: name.trim(),
        kind,
        amount: amt,
        cycle,
        customIntervalDays: cycle === 'CUSTOM' ? Math.max(1, Number(customDays) || 30) : null,
        accountId,
        categoryId,
        nextDueMillis: dueMillis,
        reminderDaysBefore: Math.max(0, Number(reminderDays) || 3),
        isAutoReminderEnabled: true,
        notes: notes.trim(),
      });
      setName('');
      setAmountRaw('');
      setNotes('');
      setStatusMsg('Langganan/tagihan baru berhasil ditambahkan.');
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Gagal menyimpan langganan.');
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
          Langganan & Tagihan Rutin
        </h1>
        <p className="text-xs text-[var(--text-muted)]">
          Pantau beban tetap bulanan, jatuh tempo listrik/internet/streaming, riwayat tarif, dan pelunasan idempoten
        </p>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
        <FinanceSummaryCard
          label="Estimasi Beban Bulanan"
          value={formatIDR(summary.monthlyNormalizedTotal, hideAmounts)}
          sublabel={`${summary.activeCount} langganan aktif`}
          tone="expense"
        />
        <FinanceSummaryCard
          label="Proyeksi Tahunan"
          value={formatIDR(summary.annualNormalizedTotal, hideAmounts)}
          sublabel="Ternormalisasi dari semua siklus"
        />
        <FinanceSummaryCard
          label="Belum Dibayar Siklus Ini"
          value={formatIDR(summary.unpaidCycleTotal, hideAmounts)}
          sublabel={`${summary.dueSoonCount} segera jatuh tempo · ${summary.overdueCount} lewat`}
          tone="accent"
        />
        <FinanceSummaryCard
          label="Riwayat Pembayaran"
          value={`${snapshot.subscriptionPayments.length} Lunas`}
          sublabel="Tertaut langsung ke buku besar"
          tone="income"
        />
      </div>

      {statusMsg && (
        <p className="text-xs font-medium text-[var(--income-color)]" role="status">
          {statusMsg}
        </p>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <form
          onSubmit={handleCreate}
          className="lg:col-span-4 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3 h-fit"
        >
          <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
            <Plus className="w-4 h-4 text-[var(--accent-primary)]" />
            <span>Tambah Langganan / Tagihan</span>
          </h2>
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Contoh: Listrik PLN, WiFi Biznet, Spotify"
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
          />
          <div className="grid grid-cols-2 gap-2">
            <select
              value={kind}
              onChange={(e) => setKind(e.target.value as SubscriptionKind)}
              className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            >
              {(Object.keys(KIND_LABELS) as SubscriptionKind[]).map((k) => (
                <option key={k} value={k}>
                  {KIND_LABELS[k]}
                </option>
              ))}
            </select>
            <select
              value={cycle}
              onChange={(e) => setCycle(e.target.value as SubscriptionCycle)}
              className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            >
              {(Object.keys(CYCLE_LABELS) as SubscriptionCycle[]).map((c) => (
                <option key={c} value={c}>
                  {CYCLE_LABELS[c]}
                </option>
              ))}
            </select>
          </div>
          {cycle === 'CUSTOM' && (
            <input
              type="number"
              min={1}
              value={customDays}
              onChange={(e) => setCustomDays(e.target.value)}
              placeholder="Interval hari (misal 14)"
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
            />
          )}
          <input
            type="text"
            inputMode="numeric"
            value={amountRaw}
            onChange={(e) => setAmountRaw(e.target.value)}
            placeholder="Nominal tagihan IDR"
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
          />
          <div className="grid grid-cols-2 gap-2">
            <select
              value={accountId}
              onChange={(e) => setAccountId(e.target.value)}
              className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            >
              {snapshot.accounts.map((a) => (
                <option key={a.id} value={a.id}>
                  {a.name}
                </option>
              ))}
            </select>
            <select
              value={categoryId}
              onChange={(e) => setCategoryId(e.target.value)}
              className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            >
              {expenseCategories.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
            </select>
          </div>
          <div className="grid grid-cols-2 gap-2">
            <div>
              <label className="block text-[11px] text-[var(--text-muted)] mb-1">Jatuh Tempo</label>
              <input
                type="date"
                value={dueDateStr}
                onChange={(e) => setDueDateStr(e.target.value)}
                className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
            </div>
            <div>
              <label className="block text-[11px] text-[var(--text-muted)] mb-1">Pengingat (H-hari)</label>
              <input
                type="number"
                min={0}
                max={30}
                value={reminderDays}
                onChange={(e) => setReminderDays(e.target.value)}
                className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
              />
            </div>
          </div>
          <input
            type="text"
            value={notes}
            onChange={(e) => setNotes(e.target.value)}
            placeholder="Nomor pelanggan / catatan (opsional)"
            className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
          />
          {formError && <p className="text-xs text-[var(--expense-color)]">{formError}</p>}
          <button
            type="submit"
            className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
          >
            Simpan Langganan & Tagihan
          </button>
        </form>

        <div className="lg:col-span-8 space-y-5">
          {snapshot.subscriptions.length === 0 ? (
            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-8 text-center space-y-2">
              <Repeat className="w-8 h-8 text-[var(--accent-primary)] mx-auto" />
              <p className="text-sm font-semibold text-[var(--text-primary)]">
                Belum ada langganan atau tagihan rutin
              </p>
              <p className="text-xs text-[var(--text-muted)]">
                Catat tagihan bulanan Anda agar arus kas forecast dan pengingat jatuh tempo bekerja akurat.
              </p>
            </div>
          ) : (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              {snapshot.subscriptions.map((sub) => {
                const cycleKey = computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle);
                const isPaid = sub.lastPaidCycleKey === cycleKey;
                const isOverdue = sub.isActive && !isPaid && sub.nextDueMillis < nowMillis;
                const monthlyNorm = normalizeMonthlyCostIDR(sub);

                return (
                  <div
                    key={sub.id}
                    className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-3 flex flex-col justify-between"
                  >
                    <div className="space-y-1.5">
                      <div className="flex items-start justify-between gap-2">
                        <div className="min-w-0">
                          <p className="text-sm font-bold text-[var(--text-primary)] truncate">
                            {sub.name}
                          </p>
                          <p className="text-xs text-[var(--text-muted)]">
                            {KIND_LABELS[sub.kind]} · {CYCLE_LABELS[sub.cycle]}
                          </p>
                        </div>
                        <span
                          className={`text-[11px] font-semibold shrink-0 ${
                            !sub.isActive
                              ? 'text-[var(--text-muted)]'
                              : isPaid
                                ? 'text-[var(--income-color)]'
                                : isOverdue
                                  ? 'text-[var(--expense-color)]'
                                  : 'text-[var(--warning-color)]'
                          }`}
                        >
                          {!sub.isActive
                            ? 'Dijeda'
                            : isPaid
                              ? 'Lunas Siklus Ini'
                              : isOverdue
                                ? 'Lewat Jatuh Tempo'
                                : 'Menunggu Pembayaran'}
                        </span>
                      </div>

                      <div className="flex items-baseline justify-between gap-2 pt-1">
                        <span className="text-lg font-extrabold tabular-nums text-[var(--text-primary)]">
                          {formatIDR(sub.amount, hideAmounts)}
                        </span>
                        <span className="text-[11px] text-[var(--text-muted)] tabular-nums">
                          ≈ {formatIDR(monthlyNorm, hideAmounts)}/bln
                        </span>
                      </div>

                      <p className="text-xs text-[var(--text-secondary)]">
                        Jatuh tempo: {formatDateID(sub.nextDueMillis)} ·{' '}
                        {accMap.get(sub.accountId)?.name ?? '-'}
                      </p>
                    </div>

                    <div className="flex flex-wrap items-center gap-2 pt-2 border-t border-[var(--border-subtle)]">
                      <button
                        type="button"
                        disabled={!sub.isActive || isPaid}
                        onClick={async () => {
                          try {
                            await onMarkPaid(sub.id, sub.accountId);
                            setStatusMsg(`Tagihan "${sub.name}" siklus ${cycleKey} berhasil ditandai lunas.`);
                          } catch (err) {
                            setStatusMsg(err instanceof Error ? err.message : 'Gagal membayar tagihan.');
                          }
                        }}
                        className="flex-1 min-h-[38px] px-3 rounded-xl bg-[var(--accent-primary)] disabled:opacity-45 text-white text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap"
                      >
                        <CheckCircle2 className="w-3.5 h-3.5" />
                        <span>{isPaid ? 'Sudah Lunas' : 'Tandai Lunas'}</span>
                      </button>

                      <button
                        type="button"
                        onClick={() => {
                          setEditingSub(sub);
                          setEditAmountRaw(String(sub.amount));
                          setEditReason('');
                          setEditError(null);
                        }}
                        className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1 cursor-pointer"
                      >
                        <Edit3 className="w-3.5 h-3.5" />
                        <span>Ubah Tarif</span>
                      </button>

                      <button
                        type="button"
                        onClick={() => onUpdateSubscription(sub.id, { isActive: !sub.isActive })}
                        className="min-h-[38px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs text-[var(--text-secondary)] cursor-pointer"
                      >
                        {sub.isActive ? 'Jeda' : 'Aktifkan'}
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {/* Price Change History + Payment History */}
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
              <h2 className="text-sm font-semibold text-[var(--text-primary)] flex items-center gap-2">
                <History className="w-4 h-4 text-[var(--accent-primary)]" />
                <span>Riwayat Perubahan Tarif</span>
              </h2>
              {snapshot.subscriptionHistory.length === 0 ? (
                <p className="text-xs text-[var(--text-muted)]">
                  Belum ada penyesuaian harga langganan tercatat.
                </p>
              ) : (
                <div className="divide-y divide-[var(--border-subtle)]">
                  {snapshot.subscriptionHistory.slice(0, 8).map((h) => {
                    const sub = snapshot.subscriptions.find((s) => s.id === h.subscriptionId);
                    return (
                      <div key={h.id} className="py-2 text-xs space-y-0.5">
                        <p className="font-medium text-[var(--text-primary)]">
                          {sub?.name ?? h.subscriptionId} · {h.reason}
                        </p>
                        <p className="text-[var(--text-muted)] tabular-nums">
                          {formatIDR(h.oldAmount, hideAmounts)} → {formatIDR(h.newAmount, hideAmounts)} ·{' '}
                          {formatDateID(h.effectiveAt)}
                        </p>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>

            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
              <h2 className="text-sm font-semibold text-[var(--text-primary)] flex items-center gap-2">
                <Bell className="w-4 h-4 text-[var(--income-color)]" />
                <span>Log Pelunasan Langganan</span>
              </h2>
              {snapshot.subscriptionPayments.length === 0 ? (
                <p className="text-xs text-[var(--text-muted)]">
                  Pembayaran tagihan akan tercatat otomatis di buku besar & daftar ini.
                </p>
              ) : (
                <div className="divide-y divide-[var(--border-subtle)]">
                  {snapshot.subscriptionPayments.slice(0, 8).map((p) => {
                    const sub = snapshot.subscriptions.find((s) => s.id === p.subscriptionId);
                    return (
                      <div key={p.id} className="py-2 flex items-center justify-between text-xs">
                        <div>
                          <p className="font-medium text-[var(--text-primary)]">
                            {sub?.name ?? p.subscriptionId} ({p.cycleKey})
                          </p>
                          <p className="text-[var(--text-muted)]">{formatDateID(p.paidAt)}</p>
                        </div>
                        <span className="font-semibold tabular-nums text-[var(--expense-color)]">
                          {formatIDR(p.amount, hideAmounts)}
                        </span>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          </div>
        </div>
      </div>

      {/* Update amount modal preserving price history */}
      {editingSub && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <form
            onSubmit={async (e) => {
              e.preventDefault();
              setEditError(null);
              const amt = parseRupiahInput(editAmountRaw);
              if (!amt || amt <= 0) {
                setEditError('Nominal tarif baru harus lebih besar dari Rp0.');
                return;
              }
              try {
                await onUpdateSubscription(
                  editingSub.id,
                  { amount: amt },
                  editReason.trim() || 'Penyesuaian tarif langganan',
                );
                setEditingSub(null);
              } catch (err) {
                setEditError(err instanceof Error ? err.message : 'Gagal memperbarui tarif.');
              }
            }}
            className="w-full max-w-md rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4"
          >
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold text-[var(--text-primary)]">
                Ubah Tarif · {editingSub.name}
              </h2>
              <button
                type="button"
                onClick={() => setEditingSub(null)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <p className="text-xs text-[var(--text-muted)]">
              Mengubah nominal menyimpan catatan historis harga lama & tidak mengubah transaksi historis yang telah dibayar.
            </p>
            <input
              type="text"
              inputMode="numeric"
              value={editAmountRaw}
              onChange={(e) => setEditAmountRaw(e.target.value)}
              placeholder="Nominal tarif baru (IDR)"
              className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums"
            />
            <input
              type="text"
              value={editReason}
              onChange={(e) => setEditReason(e.target.value)}
              placeholder="Alasan penyesuaian tarif (misal: Kenaikan PPN)"
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            />
            {editError && <p className="text-xs text-[var(--expense-color)]">{editError}</p>}
            <button
              type="submit"
              className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Simpan Tarif & Catat Riwayat
            </button>
          </form>
        </div>
      )}
    </div>
  );
}
