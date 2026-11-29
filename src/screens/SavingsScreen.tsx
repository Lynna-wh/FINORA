import React, { useState } from 'react';
import { PiggyBank, Plus, X } from 'lucide-react';
import type { FinoraSnapshot, SavingsGoal } from '../domain/types';
import { formatDateID, formatIDR, parseRupiahInput } from '../domain/formatters';
import { SavingsGoalCard } from '../components/DesignSystem';

export function SavingsScreen({
  snapshot,
  onCreateGoal,
  onContributeOrWithdraw,
}: {
  snapshot: FinoraSnapshot;
  onCreateGoal: (input: {
    name: string;
    category: SavingsGoal['category'];
    targetAmount: number;
    linkedAccountId: string | null;
    isVirtualAllocation: boolean;
    notes: string;
    color: string;
  }) => Promise<void>;
  onContributeOrWithdraw: (input: {
    goalId: string;
    kind: 'CONTRIBUTION' | 'WITHDRAWAL';
    mode: 'VIRTUAL' | 'TRANSFER';
    amount: number;
    sourceAccountId: string | null;
    destinationAccountId: string | null;
    notes: string;
  }) => Promise<void>;
}) {
  const [name, setName] = useState('');
  const [cat, setCat] = useState<SavingsGoal['category']>('EMERGENCY');
  const [targetRaw, setTargetRaw] = useState('');
  const [linkedAcc, setLinkedAcc] = useState(snapshot.accounts[0]?.id ?? '');
  const [isVirtual, setIsVirtual] = useState(true);
  const [notes, setNotes] = useState('');

  // Modal for contribution / withdrawal
  const [activeGoal, setActiveGoal] = useState<SavingsGoal | null>(null);
  const [moveKind, setMoveKind] = useState<'CONTRIBUTION' | 'WITHDRAWAL'>('CONTRIBUTION');
  const [moveMode, setMoveMode] = useState<'VIRTUAL' | 'TRANSFER'>('VIRTUAL');
  const [moveAmountRaw, setMoveAmountRaw] = useState('');
  const [srcAcc, setSrcAcc] = useState(snapshot.accounts[0]?.id ?? '');
  const [destAcc, setDestAcc] = useState(snapshot.accounts[1]?.id ?? snapshot.accounts[0]?.id ?? '');
  const [moveNote, setMoveNote] = useState('');
  const [error, setError] = useState<string | null>(null);

  const handleCreateGoal = async (e: React.FormEvent) => {
    e.preventDefault();
    const target = parseRupiahInput(targetRaw);
    if (!name.trim() || !target || target <= 0) return;
    await onCreateGoal({
      name: name.trim(),
      category: cat,
      targetAmount: target,
      linkedAccountId: linkedAcc || null,
      isVirtualAllocation: isVirtual,
      notes,
      color: isVirtual ? '#7C5CFF' : '#10B981',
    });
    setName('');
    setTargetRaw('');
    setNotes('');
  };

  const handleMove = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeGoal) return;
    setError(null);
    const amt = parseRupiahInput(moveAmountRaw);
    if (!amt || amt <= 0) {
      setError('Masukkan nominal yang valid.');
      return;
    }
    try {
      await onContributeOrWithdraw({
        goalId: activeGoal.id,
        kind: moveKind,
        mode: moveMode,
        amount: amt,
        sourceAccountId: srcAcc || null,
        destinationAccountId: moveMode === 'TRANSFER' ? destAcc || null : null,
        notes: moveNote,
      });
      setActiveGoal(null);
      setMoveAmountRaw('');
      setMoveNote('');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Gagal memproses tabungan.');
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
          Tabungan & Target Keuangan
        </h1>
        <p className="text-xs text-[var(--text-muted)]">
          Alokasi virtual tidak menciptakan pengeluaran palsu dan tidak menggandakan total aset Anda
        </p>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <form
          onSubmit={handleCreateGoal}
          className="lg:col-span-4 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3 h-fit"
        >
          <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
            <Plus className="w-4 h-4 text-[var(--accent-primary)]" />
            <span>Target Tabungan Baru</span>
          </h2>
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Nama target (mis. Dana Darurat, Liburan)"
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          <select
            value={cat}
            onChange={(e) => setCat(e.target.value as SavingsGoal['category'])}
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="EMERGENCY">Dana Darurat</option>
            <option value="VACATION">Liburan</option>
            <option value="PURCHASE">Pembelian Barang</option>
            <option value="EDUCATION">Pendidikan</option>
            <option value="CUSTOM">Kustom</option>
          </select>
          <input
            type="text"
            inputMode="numeric"
            value={targetRaw}
            onChange={(e) => setTargetRaw(e.target.value)}
            placeholder="Target nominal IDR"
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
          />
          <select
            value={linkedAcc}
            onChange={(e) => setLinkedAcc(e.target.value)}
            className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            {snapshot.accounts.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </select>
          <label className="flex items-center gap-2 text-xs text-[var(--text-secondary)] cursor-pointer">
            <input
              type="checkbox"
              checked={isVirtual}
              onChange={(e) => setIsVirtual(e.target.checked)}
            />
            <span>Alokasi virtual dari saldo yang ada</span>
          </label>
          <input
            type="text"
            value={notes}
            onChange={(e) => setNotes(e.target.value)}
            placeholder="Catatan (opsional)"
            className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          />
          <button
            type="submit"
            className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
          >
            Buat Target
          </button>
        </form>

        <div className="lg:col-span-8 space-y-5">
          {snapshot.savingsGoals.length === 0 ? (
            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-8 text-center space-y-2">
              <PiggyBank className="w-8 h-8 text-[var(--accent-primary)] mx-auto" />
              <p className="text-sm font-semibold text-[var(--text-primary)]">
                Belum ada target tabungan
              </p>
              <p className="text-xs text-[var(--text-muted)]">
                Tambahkan target dana darurat, pendidikan, atau pembelian terencana di sebelah kiri.
              </p>
            </div>
          ) : (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              {snapshot.savingsGoals.map((goal) => (
                <SavingsGoalCard
                  key={goal.id}
                  goal={goal}
                  hideAmounts={snapshot.settings.hideAmounts}
                  onManage={() => {
                    setActiveGoal(goal);
                    setMoveMode(goal.isVirtualAllocation ? 'VIRTUAL' : 'TRANSFER');
                    setError(null);
                  }}
                />
              ))}
            </div>
          )}

          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">
              Riwayat Kontribusi & Penarikan Tabungan
            </h2>
            {snapshot.savingsContributions.length === 0 ? (
              <p className="text-xs text-[var(--text-muted)]">Belum ada mutasi tabungan.</p>
            ) : (
              <div className="divide-y divide-[var(--border-subtle)]">
                {snapshot.savingsContributions.slice(0, 12).map((sc) => {
                  const g = snapshot.savingsGoals.find((item) => item.id === sc.goalId);
                  return (
                    <div key={sc.id} className="py-2.5 flex items-center justify-between text-xs">
                      <div>
                        <p className="font-medium text-[var(--text-primary)]">
                          {sc.kind === 'CONTRIBUTION' ? 'Setoran' : 'Penarikan'} · {g?.name ?? 'Tabungan'}
                        </p>
                        <p className="text-[var(--text-muted)]">
                          {sc.mode === 'VIRTUAL' ? 'Alokasi Virtual' : 'Transfer Akun'} ·{' '}
                          {formatDateID(sc.dateMillis)}
                        </p>
                      </div>
                      <span
                        className={`font-semibold tabular-nums ${
                          sc.kind === 'CONTRIBUTION'
                            ? 'text-[var(--income-color)]'
                            : 'text-[var(--warning-color)]'
                        }`}
                      >
                        {sc.kind === 'CONTRIBUTION' ? '+' : '-'}
                        {formatIDR(sc.amount, snapshot.settings.hideAmounts)}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </div>

      {activeGoal && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <form
            onSubmit={handleMove}
            className="w-full max-w-md rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4"
          >
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold text-[var(--text-primary)]">{activeGoal.name}</h2>
              <button
                type="button"
                onClick={() => setActiveGoal(null)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => setMoveKind('CONTRIBUTION')}
                className={`min-h-[38px] rounded-xl text-xs font-medium cursor-pointer ${
                  moveKind === 'CONTRIBUTION'
                    ? 'bg-[var(--accent-primary)] text-white'
                    : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
                }`}
              >
                Tambah Dana
              </button>
              <button
                type="button"
                onClick={() => setMoveKind('WITHDRAWAL')}
                className={`min-h-[38px] rounded-xl text-xs font-medium cursor-pointer ${
                  moveKind === 'WITHDRAWAL'
                    ? 'bg-[var(--accent-primary)] text-white'
                    : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
                }`}
              >
                Tarik Dana
              </button>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => setMoveMode('VIRTUAL')}
                className={`min-h-[38px] rounded-xl border text-xs font-medium cursor-pointer ${
                  moveMode === 'VIRTUAL'
                    ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)]'
                    : 'border-[var(--border-subtle)]'
                }`}
              >
                Alokasi Virtual
              </button>
              <button
                type="button"
                onClick={() => setMoveMode('TRANSFER')}
                className={`min-h-[38px] rounded-xl border text-xs font-medium cursor-pointer ${
                  moveMode === 'TRANSFER'
                    ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)]'
                    : 'border-[var(--border-subtle)]'
                }`}
              >
                Transfer Nyata
              </button>
            </div>

            <input
              type="text"
              inputMode="numeric"
              value={moveAmountRaw}
              onChange={(e) => setMoveAmountRaw(e.target.value)}
              placeholder="Nominal IDR"
              className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums"
            />

            <select
              value={srcAcc}
              onChange={(e) => setSrcAcc(e.target.value)}
              className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            >
              {snapshot.accounts.map((a) => (
                <option key={a.id} value={a.id}>
                  Akun Sumber: {a.name}
                </option>
              ))}
            </select>

            {moveMode === 'TRANSFER' && (
              <select
                value={destAcc}
                onChange={(e) => setDestAcc(e.target.value)}
                className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              >
                {snapshot.accounts.map((a) => (
                  <option key={a.id} value={a.id}>
                    Akun Tujuan: {a.name}
                  </option>
                ))}
              </select>
            )}

            <input
              type="text"
              value={moveNote}
              onChange={(e) => setMoveNote(e.target.value)}
              placeholder="Catatan (opsional)"
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            />

            {error && <p className="text-xs text-[var(--expense-color)]">{error}</p>}

            <button
              type="submit"
              className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Konfirmasi
            </button>
          </form>
        </div>
      )}
    </div>
  );
}
