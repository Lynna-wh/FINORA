import React, { useMemo, useState } from 'react';
import { AlertTriangle, Paperclip, X } from 'lucide-react';
import type { FinoraSnapshot, Transaction } from '../domain/types';
import { formatDateID, formatIDR, jakartaDateStartMillis, parseRupiahInput } from '../domain/formatters';
import { findPotentialDuplicateTransactions } from '../domain/financialEngine';

type QuickMode = 'EXPENSE' | 'INCOME' | 'TRANSFER' | 'SAVINGS';

export function QuickActionModal({
  snapshot,
  editingTx,
  initialMode = 'EXPENSE',
  onClose,
  onSaveTransaction,
  onEditTransaction,
  onSaveSavings,
}: {
  snapshot: FinoraSnapshot;
  editingTx?: Transaction | null;
  initialMode?: QuickMode;
  onClose: () => void;
  onSaveTransaction: (input: {
    type: 'INCOME' | 'EXPENSE' | 'TRANSFER';
    amount: number;
    accountId: string;
    destinationAccountId: string | null;
    categoryId: string | null;
    subcategoryId: string | null;
    sourceName: string;
    description: string;
    notes: string;
    dateMillis: number;
    attachment: { fileName: string; mimeType: string; sizeBytes: number; dataUrl: string } | null;
  }) => Promise<void>;
  onEditTransaction: (
    txId: string,
    patch: {
      amount: number;
      accountId: string;
      destinationAccountId: string | null;
      categoryId: string | null;
      subcategoryId: string | null;
      sourceName: string;
      description: string;
      notes: string;
      dateMillis: number;
    },
    allowUnlockReconciled: boolean,
  ) => Promise<void>;
  onSaveSavings: (input: {
    goalId: string;
    kind: 'CONTRIBUTION' | 'WITHDRAWAL';
    mode: 'VIRTUAL' | 'TRANSFER';
    amount: number;
    sourceAccountId: string | null;
    destinationAccountId: string | null;
    notes: string;
  }) => Promise<void>;
}) {
  const activeAccounts = snapshot.accounts.filter((a) => a.isActive && !a.isArchived);
  const defaultAccId =
    editingTx?.accountId ??
    snapshot.settings.defaultAccountId ??
    activeAccounts[0]?.id ??
    '';

  const [mode, setMode] = useState<QuickMode>(() => {
    if (!editingTx) return initialMode;
    if (editingTx.type === 'INCOME') return 'INCOME';
    if (editingTx.type === 'TRANSFER') return 'TRANSFER';
    return 'EXPENSE';
  });

  const [amountRaw, setAmountRaw] = useState(editingTx ? String(editingTx.amount) : '');
  const [accountId, setAccountId] = useState(defaultAccId);
  const [destAccountId, setDestAccountId] = useState(
    editingTx?.destinationAccountId ?? activeAccounts[1]?.id ?? '',
  );
  const [categoryId, setCategoryId] = useState(
    editingTx?.categoryId ??
      (mode === 'INCOME' ? 'cat-inc-salary' : 'cat-exp-food'),
  );
  const [subcategoryId, setSubcategoryId] = useState<string>(editingTx?.subcategoryId ?? '');
  const [sourceName, setSourceName] = useState(editingTx?.sourceName ?? '');
  const [description, setDescription] = useState(editingTx?.description ?? '');
  const [notes, setNotes] = useState(editingTx?.notes ?? '');
  const [dateStr, setDateStr] = useState(() =>
    formatDateID(editingTx?.dateMillis ?? Date.now(), 'YYYY-MM-DD'),
  );
  const [goalId, setGoalId] = useState(snapshot.savingsGoals[0]?.id ?? '');
  const [savingsMode, setSavingsMode] = useState<'VIRTUAL' | 'TRANSFER'>('VIRTUAL');
  const [attachment, setAttachment] = useState<{
    fileName: string;
    mimeType: string;
    sizeBytes: number;
    dataUrl: string;
  } | null>(null);
  const [unlockReconciled, setUnlockReconciled] = useState(false);
  const [confirmDuplicate, setConfirmDuplicate] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const visibleCategories = useMemo(() => {
    const targetKind = mode === 'INCOME' ? 'INCOME' : 'EXPENSE';
    return snapshot.categories.filter(
      (c) => !c.isArchived && c.parentId === null && c.kind === targetKind,
    );
  }, [snapshot.categories, mode]);

  const subcategories = useMemo(() => {
    return snapshot.categories.filter(
      (c) => !c.isArchived && c.parentId === categoryId,
    );
  }, [snapshot.categories, categoryId]);

  const parsedAmount = parseRupiahInput(amountRaw) ?? 0;
  const parsedDateMillis = useMemo(() => {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dateStr);
    if (!m) return Date.now();
    return jakartaDateStartMillis(Number(m[1]), Number(m[2]), Number(m[3])) + 12 * 3600 * 1000;
  }, [dateStr]);

  const duplicateMatches = useMemo(() => {
    if (mode === 'SAVINGS' || parsedAmount <= 0 || !accountId) return [];
    return findPotentialDuplicateTransactions(snapshot.transactions, {
      type: mode,
      amount: parsedAmount,
      accountId,
      dateMillis: parsedDateMillis,
      excludeId: editingTx?.id,
    });
  }, [snapshot.transactions, mode, parsedAmount, accountId, parsedDateMillis, editingTx]);

  const handleModeSwitch = (nextMode: QuickMode) => {
    setMode(nextMode);
    setError(null);
    if (nextMode === 'INCOME') {
      setCategoryId('cat-inc-salary');
      setSubcategoryId('');
    } else if (nextMode === 'EXPENSE') {
      setCategoryId('cat-exp-food');
      setSubcategoryId('');
    }
  };

  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    if (file.size > 1_500_000) {
      setError('Ukuran lampiran struk maksimal 1,5 MB agar penyimpanan offline tetap ringan.');
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      setAttachment({
        fileName: file.name,
        mimeType: file.type || 'application/octet-stream',
        sizeBytes: file.size,
        dataUrl: String(reader.result ?? ''),
      });
    };
    reader.readAsDataURL(file);
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    if (parsedAmount <= 0) {
      setError('Masukkan nominal Rupiah yang valid (> Rp0).');
      return;
    }

    if (duplicateMatches.length > 0 && !confirmDuplicate && !editingTx) {
      setConfirmDuplicate(true);
      return;
    }

    setSaving(true);
    try {
      if (editingTx) {
        await onEditTransaction(
          editingTx.id,
          {
            amount: parsedAmount,
            accountId,
            destinationAccountId: mode === 'TRANSFER' ? destAccountId : null,
            categoryId: mode === 'TRANSFER' ? null : categoryId,
            subcategoryId: subcategoryId || null,
            sourceName,
            description: description || editingTx.description,
            notes,
            dateMillis: parsedDateMillis,
          },
          unlockReconciled,
        );
      } else if (mode === 'SAVINGS') {
        if (!goalId) {
          throw new Error('Buat target tabungan terlebih dahulu di menu Tabungan.');
        }
        await onSaveSavings({
          goalId,
          kind: 'CONTRIBUTION',
          mode: savingsMode,
          amount: parsedAmount,
          sourceAccountId: accountId || null,
          destinationAccountId: savingsMode === 'TRANSFER' ? destAccountId : null,
          notes,
        });
      } else {
        await onSaveTransaction({
          type: mode,
          amount: parsedAmount,
          accountId,
          destinationAccountId: mode === 'TRANSFER' ? destAccountId : null,
          categoryId: mode === 'TRANSFER' ? null : categoryId,
          subcategoryId: subcategoryId || null,
          sourceName,
          description:
            description.trim() ||
            (mode === 'TRANSFER'
              ? 'Transfer antar akun'
              : snapshot.categories.find((c) => c.id === categoryId)?.name ?? 'Transaksi'),
          notes,
          dateMillis: parsedDateMillis,
          attachment,
        });
      }
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Gagal menyimpan transaksi.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-end sm:items-center justify-center sm:p-4">
      <div className="w-full sm:max-w-lg rounded-t-3xl sm:rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] max-h-[92vh] overflow-y-auto p-5 sm:p-6 space-y-5">
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-lg font-bold text-[var(--text-primary)]">
            {editingTx ? 'Edit Transaksi' : 'Catat Cepat'}
          </h2>
          <button
            type="button"
            onClick={onClose}
            aria-label="Tutup"
            className="w-10 h-10 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center text-[var(--text-secondary)] cursor-pointer"
          >
            <X className="w-5 h-5" />
          </button>
        </div>

        {!editingTx && (
          <div className="grid grid-cols-4 gap-1 p-1 rounded-xl bg-[var(--bg-surface-elevated)]">
            {(
              [
                ['EXPENSE', 'Pengeluaran'],
                ['INCOME', 'Pemasukan'],
                ['TRANSFER', 'Transfer'],
                ['SAVINGS', 'Tabungan'],
              ] as const
            ).map(([k, label]) => (
              <button
                key={k}
                type="button"
                onClick={() => handleModeSwitch(k)}
                className={`min-h-[38px] px-2 rounded-lg text-xs font-medium transition-colors whitespace-nowrap cursor-pointer ${
                  mode === k
                    ? 'bg-[var(--accent-primary)] text-white'
                    : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)]'
                }`}
              >
                {label}
              </button>
            ))}
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
              Nominal (IDR)
            </label>
            <input
              type="text"
              inputMode="numeric"
              autoFocus
              value={amountRaw}
              onChange={(e) => {
                setAmountRaw(e.target.value);
                setConfirmDuplicate(false);
              }}
              placeholder="Contoh: 150000"
              className="w-full min-h-[48px] px-4 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xl font-bold tabular-nums text-[var(--text-primary)] focus:outline-none focus:border-[var(--accent-primary)]"
            />
            {parsedAmount > 0 && (
              <p className="mt-1 text-xs text-[var(--text-muted)] tabular-nums">
                {formatIDR(parsedAmount)}
              </p>
            )}
          </div>

          {activeAccounts.length === 0 ? (
            <p className="text-xs text-[var(--warning-color)]">
              Belum ada akun aktif. Buat akun terlebih dahulu di menu Dompet & Akun.
            </p>
          ) : (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                  {mode === 'INCOME' ? 'Akun Tujuan' : mode === 'TRANSFER' ? 'Akun Sumber' : 'Akun Pembayaran'}
                </label>
                <select
                  value={accountId}
                  onChange={(e) => setAccountId(e.target.value)}
                  className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                >
                  {activeAccounts.map((acc) => (
                    <option key={acc.id} value={acc.id}>
                      {acc.name}
                    </option>
                  ))}
                </select>
              </div>

              {(mode === 'TRANSFER' || (mode === 'SAVINGS' && savingsMode === 'TRANSFER')) && (
                <div>
                  <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                    Akun Tujuan
                  </label>
                  <select
                    value={destAccountId}
                    onChange={(e) => setDestAccountId(e.target.value)}
                    className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                  >
                    {activeAccounts.map((acc) => (
                      <option key={acc.id} value={acc.id}>
                        {acc.name}
                      </option>
                    ))}
                  </select>
                </div>
              )}

              {(mode === 'INCOME' || mode === 'EXPENSE') && (
                <div>
                  <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                    Kategori
                  </label>
                  <select
                    value={categoryId}
                    onChange={(e) => {
                      setCategoryId(e.target.value);
                      setSubcategoryId('');
                    }}
                    className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                  >
                    {visibleCategories.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                  </select>
                </div>
              )}
            </div>
          )}

          {mode === 'EXPENSE' && subcategories.length > 0 && (
            <div>
              <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                Subkategori (Opsional)
              </label>
              <select
                value={subcategoryId}
                onChange={(e) => setSubcategoryId(e.target.value)}
                className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
              >
                <option value="">Tanpa subkategori</option>
                {subcategories.map((sc) => (
                  <option key={sc.id} value={sc.id}>
                    {sc.name}
                  </option>
                ))}
              </select>
            </div>
          )}

          {mode === 'SAVINGS' && (
            <div className="space-y-3">
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                  Target Tabungan
                </label>
                <select
                  value={goalId}
                  onChange={(e) => setGoalId(e.target.value)}
                  className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                >
                  {snapshot.savingsGoals.map((g) => (
                    <option key={g.id} value={g.id}>
                      {g.name}
                    </option>
                  ))}
                </select>
              </div>
              <div className="grid grid-cols-2 gap-2">
                <button
                  type="button"
                  onClick={() => setSavingsMode('VIRTUAL')}
                  className={`min-h-[40px] px-3 rounded-xl border text-xs font-medium cursor-pointer ${
                    savingsMode === 'VIRTUAL'
                      ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)] text-[var(--text-primary)]'
                      : 'border-[var(--border-subtle)] text-[var(--text-secondary)]'
                  }`}
                >
                  Alokasi Virtual (Tanpa Transfer)
                </button>
                <button
                  type="button"
                  onClick={() => setSavingsMode('TRANSFER')}
                  className={`min-h-[40px] px-3 rounded-xl border text-xs font-medium cursor-pointer ${
                    savingsMode === 'TRANSFER'
                      ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)] text-[var(--text-primary)]'
                      : 'border-[var(--border-subtle)] text-[var(--text-secondary)]'
                  }`}
                >
                  Transfer Antar Akun
                </button>
              </div>
            </div>
          )}

          {mode !== 'SAVINGS' && (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                  Deskripsi
                </label>
                <input
                  type="text"
                  value={description}
                  onChange={(e) => setDescription(e.target.value)}
                  placeholder="Contoh: Makan siang / Gaji"
                  className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                />
              </div>
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                  Tanggal
                </label>
                <input
                  type="date"
                  value={dateStr}
                  onChange={(e) => setDateStr(e.target.value)}
                  className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
                />
              </div>
            </div>
          )}

          {mode === 'INCOME' && (
            <div>
              <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
                Sumber Pemasukan (Opsional)
              </label>
              <input
                type="text"
                value={sourceName}
                onChange={(e) => setSourceName(e.target.value)}
                placeholder="Contoh: Perusahaan / Klien"
                className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
              />
            </div>
          )}

          <div>
            <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1">
              Catatan (Opsional)
            </label>
            <input
              type="text"
              value={notes}
              onChange={(e) => setNotes(e.target.value)}
              placeholder="Catatan tambahan..."
              className="w-full min-h-[44px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)]"
            />
          </div>

          {!editingTx && mode !== 'SAVINGS' && (
            <label className="flex items-center gap-2 text-xs text-[var(--text-secondary)] cursor-pointer">
              <Paperclip className="w-4 h-4 text-[var(--accent-primary)]" />
              <span>{attachment ? `Struk: ${attachment.fileName}` : 'Lampirkan foto/struk lokal (maks 1,5 MB)'}</span>
              <input type="file" accept="image/*,.pdf" onChange={handleFileChange} className="hidden" />
            </label>
          )}

          {editingTx?.status === 'RECONCILED' && (
            <label className="flex items-center gap-2 text-xs text-[var(--warning-color)] cursor-pointer">
              <input
                type="checkbox"
                checked={unlockReconciled}
                onChange={(e) => setUnlockReconciled(e.target.checked)}
                className="w-4 h-4 accent-[#F59E0B]"
              />
              <span>Transaksi ini sudah direkonsiliasi. Saya konfirmasi membuka kunci untuk mengedit.</span>
            </label>
          )}

          {duplicateMatches.length > 0 && !editingTx && (
            <div className="rounded-xl bg-[var(--bg-surface-elevated)] p-3 flex items-start gap-2.5 text-xs text-[var(--warning-color)]">
              <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
              <div>
                <p className="font-semibold">Potensi transaksi duplikat terdeteksi</p>
                <p className="text-[var(--text-muted)]">
                  Sudah ada transaksi serupa ({formatIDR(parsedAmount)}) pada tanggal ini. Tekan simpan sekali lagi jika memang disengaja.
                </p>
              </div>
            </div>
          )}

          {error && (
            <p className="text-xs font-medium text-[var(--expense-color)]" role="alert">
              {error}
            </p>
          )}

          <div className="flex items-center justify-end gap-2 pt-2">
            <button
              type="button"
              onClick={onClose}
              className="min-h-[44px] px-4 rounded-xl border border-[var(--border-subtle)] text-sm font-medium text-[var(--text-secondary)] cursor-pointer"
            >
              Batal
            </button>
            <button
              type="submit"
              disabled={saving || activeAccounts.length === 0}
              className="min-h-[44px] px-5 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] disabled:opacity-50 text-white text-sm font-semibold cursor-pointer"
            >
              {saving ? 'Menyimpan...' : confirmDuplicate ? 'Konfirmasi Simpan' : 'Simpan'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
