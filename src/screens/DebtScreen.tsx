import React, { useMemo, useState } from 'react';
import { ArrowDown, ArrowUp, Calculator, Plus, Scale, X } from 'lucide-react';
import type { Debt, DebtDirection, DebtPayoffStrategy, FinoraSnapshot } from '../domain/types';
import { formatDateID, formatIDR, jakartaDateStartMillis, parseRupiahInput } from '../domain/formatters';
import { simulateDebtPayoffPlan } from '../domain/planningEngine';
import { DebtSummaryCard, FinanceSummaryCard } from '../components/DesignSystem';

export function DebtScreen({
  snapshot,
  onCreateDebt,
  onRecordPayment,
  onUpdatePayoffMetadata,
}: {
  snapshot: FinoraSnapshot;
  onCreateDebt: (input: {
    direction: DebtDirection;
    counterpartyName: string;
    counterpartyContact: string;
    principalAmount: number;
    accountId: string;
    dueDateMillis: number | null;
    notes: string;
  }) => Promise<void>;
  onRecordPayment: (input: {
    debtId: string;
    principalAmount: number;
    interestAmount: number;
    accountId: string;
    notes: string;
  }) => Promise<void>;
  onUpdatePayoffMetadata: (
    debtId: string,
    patch: {
      annualInterestRateBps?: number;
      minimumMonthlyPayment?: number;
      payoffPriorityOrder?: number;
    },
  ) => Promise<void>;
}) {
  const [subTab, setSubTab] = useState<'LIST' | 'PAYOFF_PLANNER'>('LIST');
  const [strategy, setStrategy] = useState<DebtPayoffStrategy>('AVALANCHE');
  const [extraMonthlyRaw, setExtraMonthlyRaw] = useState('250000');
  const [customOrderIds, setCustomOrderIds] = useState<string[]>([]);
  const [direction, setDirection] = useState<DebtDirection>('BORROWED');
  const [counterparty, setCounterparty] = useState('');
  const [contact, setContact] = useState('');
  const [principalRaw, setPrincipalRaw] = useState('');
  const [accountId, setAccountId] = useState(snapshot.accounts[0]?.id ?? '');
  const [dueDateStr, setDueDateStr] = useState('');
  const [notes, setNotes] = useState('');
  const [formError, setFormError] = useState<string | null>(null);

  // Repayment modal
  const [payingDebt, setPayingDebt] = useState<Debt | null>(null);
  const [payPrincipalRaw, setPayPrincipalRaw] = useState('');
  const [payInterestRaw, setPayInterestRaw] = useState('0');
  const [payAccountId, setPayAccountId] = useState(snapshot.accounts[0]?.id ?? '');
  const [payNotes, setPayNotes] = useState('');
  const [payError, setPayError] = useState<string | null>(null);

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    const principal = parseRupiahInput(principalRaw);
    if (!counterparty.trim() || !principal || principal <= 0 || !accountId) {
      setFormError('Lengkapi nama pihak, nominal pokok, dan akun kas/bank.');
      return;
    }
    let dueMillis: number | null = null;
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dueDateStr);
    if (m) {
      dueMillis = jakartaDateStartMillis(Number(m[1]), Number(m[2]), Number(m[3])) + 9 * 3600 * 1000;
    }
    try {
      await onCreateDebt({
        direction,
        counterpartyName: counterparty.trim(),
        counterpartyContact: contact.trim(),
        principalAmount: principal,
        accountId,
        dueDateMillis: dueMillis,
        notes: notes.trim(),
      });
      setCounterparty('');
      setContact('');
      setPrincipalRaw('');
      setDueDateStr('');
      setNotes('');
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Gagal menyimpan utang/piutang.');
    }
  };

  const handlePay = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!payingDebt) return;
    setPayError(null);
    const p = parseRupiahInput(payPrincipalRaw) ?? 0;
    const i = parseRupiahInput(payInterestRaw) ?? 0;
    if (p < 0 || i < 0 || p + i <= 0) {
      setPayError('Masukkan nominal pokok atau bunga yang valid.');
      return;
    }
    try {
      await onRecordPayment({
        debtId: payingDebt.id,
        principalAmount: p,
        interestAmount: i,
        accountId: payAccountId,
        notes: payNotes,
      });
      setPayingDebt(null);
      setPayPrincipalRaw('');
      setPayInterestRaw('0');
      setPayNotes('');
    } catch (err) {
      setPayError(err instanceof Error ? err.message : 'Gagal mencatat pembayaran.');
    }
  };

  const activeBorrowedDebts = useMemo(
    () =>
      snapshot.debts
        .filter((d) => d.direction === 'BORROWED' && !d.isSettled)
        .sort((a, b) => (a.payoffPriorityOrder ?? 99) - (b.payoffPriorityOrder ?? 99)),
    [snapshot.debts],
  );

  const orderedCustomIds = useMemo(() => {
    const existingIds = activeBorrowedDebts.map((d) => d.id);
    const validPrev = customOrderIds.filter((id) => existingIds.includes(id));
    const missing = existingIds.filter((id) => !validPrev.includes(id));
    return [...validPrev, ...missing];
  }, [activeBorrowedDebts, customOrderIds]);

  const payoffPlan = useMemo(
    () =>
      simulateDebtPayoffPlan(snapshot, {
        strategy,
        extraMonthlyPayment: parseRupiahInput(extraMonthlyRaw) ?? 0,
        customOrderIds: orderedCustomIds,
      }),
    [snapshot, strategy, extraMonthlyRaw, orderedCustomIds],
  );

  const moveCustomPriority = (debtId: string, dir: -1 | 1) => {
    const idx = orderedCustomIds.indexOf(debtId);
    if (idx === -1) return;
    const swapIdx = idx + dir;
    if (swapIdx < 0 || swapIdx >= orderedCustomIds.length) return;
    const copy = [...orderedCustomIds];
    [copy[idx], copy[swapIdx]] = [copy[swapIdx], copy[idx]];
    setCustomOrderIds(copy);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Utang, Piutang & Strategi Pelunasan
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Pokok pinjaman memperbarui kas & neraca; Perencana Pelunasan (M21) berjalan sebagai simulasi read-only
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)]">
          <button
            type="button"
            onClick={() => setSubTab('LIST')}
            className={`min-h-[36px] px-3 rounded-lg text-xs font-medium cursor-pointer ${
              subTab === 'LIST'
                ? 'bg-[var(--accent-primary)] text-white'
                : 'text-[var(--text-secondary)]'
            }`}
          >
            Catatan Buku Besar
          </button>
          <button
            type="button"
            onClick={() => setSubTab('PAYOFF_PLANNER')}
            className={`min-h-[36px] px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
              subTab === 'PAYOFF_PLANNER'
                ? 'bg-[var(--accent-primary)] text-white'
                : 'text-[var(--text-secondary)]'
            }`}
          >
            <Calculator className="w-3.5 h-3.5" />
            <span>Perencana Pelunasan</span>
          </button>
        </div>
      </div>

      {subTab === 'PAYOFF_PLANNER' ? (
        <div className="space-y-5">
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-sm font-bold text-[var(--text-primary)]">
                  Simulasi Strategi Pelunasan Utang (Read-Only)
                </h2>
                <p className="text-xs text-[var(--text-muted)]">
                  Menggunakan saldo utang aktual · Perubahan simulasi tidak memodifikasi buku besar sebelum Anda mencatat cicilan nyata.
                </p>
              </div>
              <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface-elevated)]">
                {(
                  [
                    ['AVALANCHE', 'Avalanche (Bunga Tertinggi)'],
                    ['SNOWBALL', 'Snowball (Saldo Terkecil)'],
                    ['CUSTOM', 'Urutan Kustom'],
                  ] as const
                ).map(([key, label]) => (
                  <button
                    key={key}
                    type="button"
                    onClick={() => setStrategy(key)}
                    className={`min-h-[36px] px-3 rounded-lg text-xs font-medium cursor-pointer whitespace-nowrap ${
                      strategy === key
                        ? 'bg-[var(--accent-primary)] text-white'
                        : 'text-[var(--text-secondary)]'
                    }`}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-end">
              <div>
                <label className="block text-xs text-[var(--text-muted)] mb-1">
                  Tambahan Pembayaran Ekstra / Bulan (IDR)
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={extraMonthlyRaw}
                  onChange={(e) => setExtraMonthlyRaw(e.target.value)}
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
                />
              </div>
              <p className="text-xs text-[var(--text-secondary)] pb-2 tabular-nums">
                Total Anggaran Cicilan / Bulan:{' '}
                <strong className="text-[var(--text-primary)]">
                  {formatIDR(payoffPlan.monthlyBudgetUsed, snapshot.settings.hideAmounts)}
                </strong>
              </p>
            </div>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <FinanceSummaryCard
              label="Total Pokok Utang Aktif"
              value={formatIDR(payoffPlan.totalStartingPrincipal, snapshot.settings.hideAmounts)}
              sublabel={`${payoffPlan.activeDebtCount} utang aktif`}
              tone="expense"
            />
            <FinanceSummaryCard
              label="Estimasi Bebas Utang"
              value={`${payoffPlan.monthsToDebtFree} Bulan`}
              sublabel={`Hemat ${payoffPlan.monthsSaved} bulan vs minimum`}
              tone="accent"
            />
            <FinanceSummaryCard
              label="Total Bunga Terbayar"
              value={formatIDR(payoffPlan.totalInterestPaid, snapshot.settings.hideAmounts)}
              sublabel={`Hemat bunga ${formatIDR(payoffPlan.interestSaved, snapshot.settings.hideAmounts)}`}
              tone="income"
            />
            <FinanceSummaryCard
              label="Baseline Minimum Saja"
              value={`${payoffPlan.baselineMonthsMinimumOnly} Bulan`}
              sublabel={`Bunga baseline ${formatIDR(payoffPlan.baselineInterestMinimumOnly, snapshot.settings.hideAmounts)}`}
            />
          </div>

          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h3 className="text-sm font-bold text-[var(--text-primary)]">
              Urutan Prioritas & Pengaturan Bunga/Cicilan Minimum
            </h3>
            {payoffPlan.payoffOrder.length === 0 ? (
              <p className="text-xs text-[var(--text-muted)]">
                Belum ada utang aktif (arah BORROWED) untuk disimulasikan.
              </p>
            ) : (
              <div className="divide-y divide-[var(--border-subtle)]">
                {payoffPlan.payoffOrder.map((item, idx) => {
                  const debtObj = activeBorrowedDebts.find((d) => d.id === item.debtId);
                  return (
                    <div
                      key={item.debtId}
                      className="py-3 grid grid-cols-1 md:grid-cols-12 gap-3 items-center text-xs"
                    >
                      <div className="md:col-span-4">
                        <p className="font-bold text-[var(--text-primary)]">
                          #{idx + 1} · {item.counterpartyName}
                        </p>
                        <p className="text-[var(--text-muted)] tabular-nums">
                          Sisa {formatIDR(item.startingBalance, snapshot.settings.hideAmounts)} · Lunas bulan ke-{item.payoffMonthIndex}
                        </p>
                      </div>

                      <div className="md:col-span-3">
                        <label className="block text-[10px] text-[var(--text-muted)] mb-0.5">
                          Bunga Tahunan (%)
                        </label>
                        <input
                          type="number"
                          step="0.1"
                          min={0}
                          defaultValue={((debtObj?.annualInterestRateBps ?? 0) / 100).toFixed(1)}
                          onBlur={(e) => {
                            const bps = Math.round(Math.max(0, Number(e.target.value) || 0) * 100);
                            onUpdatePayoffMetadata(item.debtId, { annualInterestRateBps: bps });
                          }}
                          className="w-full min-h-[36px] px-2.5 rounded-lg bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] tabular-nums"
                        />
                      </div>

                      <div className="md:col-span-3">
                        <label className="block text-[10px] text-[var(--text-muted)] mb-0.5">
                          Cicilan Minimum / Bln (IDR)
                        </label>
                        <input
                          type="number"
                          min={0}
                          defaultValue={debtObj?.minimumMonthlyPayment ?? item.minimumMonthlyPayment}
                          onBlur={(e) => {
                            const val = Math.max(0, Math.trunc(Number(e.target.value) || 0));
                            onUpdatePayoffMetadata(item.debtId, { minimumMonthlyPayment: val });
                          }}
                          className="w-full min-h-[36px] px-2.5 rounded-lg bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] tabular-nums"
                        />
                      </div>

                      <div className="md:col-span-2 flex items-center justify-end gap-1.5">
                        {strategy === 'CUSTOM' && (
                          <>
                            <button
                              type="button"
                              onClick={() => moveCustomPriority(item.debtId, -1)}
                              aria-label="Naikkan prioritas"
                              className="w-8 h-8 rounded-lg bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
                            >
                              <ArrowUp className="w-3.5 h-3.5" />
                            </button>
                            <button
                              type="button"
                              onClick={() => moveCustomPriority(item.debtId, 1)}
                              aria-label="Turunkan prioritas"
                              className="w-8 h-8 rounded-lg bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
                            >
                              <ArrowDown className="w-3.5 h-3.5" />
                            </button>
                          </>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      ) : (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <form
          onSubmit={handleCreate}
          className="lg:col-span-4 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3 h-fit"
        >
          <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
            <Plus className="w-4 h-4 text-[var(--accent-primary)]" />
            <span>Catat Utang / Piutang</span>
          </h2>
          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              onClick={() => setDirection('BORROWED')}
              className={`min-h-[38px] rounded-xl text-xs font-medium cursor-pointer ${
                direction === 'BORROWED'
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
              }`}
            >
              Saya Berutang
            </button>
            <button
              type="button"
              onClick={() => setDirection('LENT')}
              className={`min-h-[38px] rounded-xl text-xs font-medium cursor-pointer ${
                direction === 'LENT'
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
              }`}
            >
              Saya Meminjamkan
            </button>
          </div>

          <input
            type="text"
            value={counterparty}
            onChange={(e) => setCounterparty(e.target.value)}
            placeholder={direction === 'BORROWED' ? 'Nama pemberi pinjaman' : 'Nama peminjam'}
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          <input
            type="text"
            value={contact}
            onChange={(e) => setContact(e.target.value)}
            placeholder="Kontak / catatan pihak (opsional)"
            className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          <input
            type="text"
            inputMode="numeric"
            value={principalRaw}
            onChange={(e) => setPrincipalRaw(e.target.value)}
            placeholder="Pokok pinjaman IDR"
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
          />
          <select
            value={accountId}
            onChange={(e) => setAccountId(e.target.value)}
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            {snapshot.accounts.map((a) => (
              <option key={a.id} value={a.id}>
                Akun Kas: {a.name}
              </option>
            ))}
          </select>
          <div>
            <label className="block text-[11px] text-[var(--text-muted)] mb-1">
              Jatuh Tempo (Opsional)
            </label>
            <input
              type="date"
              value={dueDateStr}
              onChange={(e) => setDueDateStr(e.target.value)}
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            />
          </div>
          <input
            type="text"
            value={notes}
            onChange={(e) => setNotes(e.target.value)}
            placeholder="Keterangan (opsional)"
            className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          {formError && <p className="text-xs text-[var(--expense-color)]">{formError}</p>}
          <button
            type="submit"
            className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
          >
            Simpan ke Buku Besar
          </button>
        </form>

        <div className="lg:col-span-8 space-y-5">
          {snapshot.debts.length === 0 ? (
            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-8 text-center space-y-2">
              <Scale className="w-8 h-8 text-[var(--warning-color)] mx-auto" />
              <p className="text-sm font-semibold text-[var(--text-primary)]">
                Belum ada catatan utang atau piutang
              </p>
              <p className="text-xs text-[var(--text-muted)]">
                Catat pinjaman diterima atau diberikan agar nilai Kekayaan Bersih Anda tetap akurat.
              </p>
            </div>
          ) : (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              {snapshot.debts.map((debt) => (
                <DebtSummaryCard
                  key={debt.id}
                  debt={debt}
                  hideAmounts={snapshot.settings.hideAmounts}
                  onPay={() => {
                    setPayingDebt(debt);
                    setPayPrincipalRaw(
                      String(Math.max(0, debt.principalAmount - debt.paidPrincipalAmount)),
                    );
                    setPayInterestRaw('0');
                    setPayError(null);
                  }}
                />
              ))}
            </div>
          )}

          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">
              Riwayat Pembayaran Utang & Piutang
            </h2>
            {snapshot.debtPayments.length === 0 ? (
              <p className="text-xs text-[var(--text-muted)]">Belum ada riwayat pelunasan.</p>
            ) : (
              <div className="divide-y divide-[var(--border-subtle)]">
                {snapshot.debtPayments.slice(0, 12).map((dp) => {
                  const d = snapshot.debts.find((item) => item.id === dp.debtId);
                  return (
                    <div key={dp.id} className="py-2.5 flex items-center justify-between text-xs">
                      <div>
                        <p className="font-medium text-[var(--text-primary)]">
                          {d?.direction === 'BORROWED' ? 'Bayar Utang' : 'Terima Piutang'} ·{' '}
                          {d?.counterpartyName ?? '-'}
                        </p>
                        <p className="text-[var(--text-muted)]">
                          {formatDateID(dp.dateMillis)} · Pokok{' '}
                          {formatIDR(dp.principalAmount, snapshot.settings.hideAmounts)} · Bunga{' '}
                          {formatIDR(dp.interestAmount, snapshot.settings.hideAmounts)}
                        </p>
                      </div>
                      <span className="font-semibold tabular-nums text-[var(--text-primary)]">
                        {formatIDR(
                          dp.principalAmount + dp.interestAmount,
                          snapshot.settings.hideAmounts,
                        )}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </div>
      )}

      {payingDebt && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <form
            onSubmit={handlePay}
            className="w-full max-w-md rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4"
          >
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold text-[var(--text-primary)]">
                {payingDebt.direction === 'BORROWED' ? 'Bayar Cicilan Utang' : 'Catat Pelunasan Piutang'}
              </h2>
              <button
                type="button"
                onClick={() => setPayingDebt(null)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="space-y-3">
              <div>
                <label className="block text-xs text-[var(--text-secondary)] mb-1">
                  Nominal Pokok (IDR)
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={payPrincipalRaw}
                  onChange={(e) => setPayPrincipalRaw(e.target.value)}
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums"
                />
              </div>
              <div>
                <label className="block text-xs text-[var(--text-secondary)] mb-1">
                  {payingDebt.direction === 'BORROWED'
                    ? 'Bunga Dibayar (Dicatat sebagai Beban)'
                    : 'Bunga Diterima (Dicatat sebagai Pemasukan)'}
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={payInterestRaw}
                  onChange={(e) => setPayInterestRaw(e.target.value)}
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums"
                />
              </div>
              <select
                value={payAccountId}
                onChange={(e) => setPayAccountId(e.target.value)}
                className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              >
                {snapshot.accounts.map((a) => (
                  <option key={a.id} value={a.id}>
                    Akun Kas: {a.name}
                  </option>
                ))}
              </select>
              <input
                type="text"
                value={payNotes}
                onChange={(e) => setPayNotes(e.target.value)}
                placeholder="Catatan pembayaran (opsional)"
                className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
            </div>

            {payError && <p className="text-xs text-[var(--expense-color)]">{payError}</p>}

            <button
              type="submit"
              className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Catat ke Buku Besar
            </button>
          </form>
        </div>
      )}
    </div>
  );
}
