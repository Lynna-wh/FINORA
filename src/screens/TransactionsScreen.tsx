import React, { useMemo, useState } from 'react';
import {
  Copy,
  Edit3,
  Lock,
  Plus,
  Repeat,
  RotateCcw,
  Search,
  Trash2,
  Unlock,
  X,
} from 'lucide-react';
import type { FinoraSnapshot, RecurrenceFrequency, Transaction } from '../domain/types';
import { formatDateID, formatIDR, formatTimeID, parseRupiahInput } from '../domain/formatters';
import { isActiveTransaction } from '../domain/financialEngine';
import { TransactionItem } from '../components/DesignSystem';

export function TransactionsScreen({
  snapshot,
  onOpenNew,
  onEditTx,
  onDeleteTx,
  onDuplicateTx,
  onToggleReconcileTx,
  onRecordRefund,
  onCreateRecurring,
  onToggleRecurring,
}: {
  snapshot: FinoraSnapshot;
  onOpenNew: () => void;
  onEditTx: (tx: Transaction) => void;
  onDeleteTx: (txId: string, allowUnlockReconciled: boolean) => Promise<void>;
  onDuplicateTx: (tx: Transaction) => Promise<void>;
  onToggleReconcileTx: (txId: string) => Promise<void>;
  onRecordRefund: (input: {
    parentTransactionId?: string | null;
    amount: number;
    accountId: string;
    categoryId?: string | null;
    description?: string;
    notes?: string;
  }) => Promise<void>;
  onCreateRecurring: (input: {
    title: string;
    type: 'INCOME' | 'EXPENSE' | 'TRANSFER';
    amount: number;
    accountId: string;
    destinationAccountId: string | null;
    categoryId: string | null;
    frequency: RecurrenceFrequency;
    customIntervalDays: number | null;
    nextRunMillis: number;
    notes: string;
  }) => Promise<void>;
  onToggleRecurring: (id: string) => Promise<void>;
}) {
  const [tab, setTab] = useState<'LIST' | 'RECURRING'>('LIST');
  const [query, setQuery] = useState('');
  const [typeFilter, setTypeFilter] = useState<'ALL' | 'INCOME' | 'EXPENSE' | 'REFUND' | 'TRANSFER' | 'DEBT'>('ALL');
  const [accountFilter, setAccountFilter] = useState('ALL');
  const [sortOrder, setSortOrder] = useState<'NEWEST' | 'OLDEST' | 'HIGHEST' | 'LOWEST'>('NEWEST');
  const [pageSize, setPageSize] = useState(40);
  const [selectedTx, setSelectedTx] = useState<Transaction | null>(null);
  const [confirmDeleteUnlock, setConfirmDeleteUnlock] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [refundTargetTx, setRefundTargetTx] = useState<Transaction | null>(null);
  const [refundAmountRaw, setRefundAmountRaw] = useState('');
  const [refundAccountId, setRefundAccountId] = useState(snapshot.accounts[0]?.id ?? '');
  const [refundNotes, setRefundNotes] = useState('');
  const [refundError, setRefundError] = useState<string | null>(null);

  // Recurring form
  const [recTitle, setRecTitle] = useState('');
  const [recType, setRecType] = useState<'EXPENSE' | 'INCOME' | 'TRANSFER'>('EXPENSE');
  const [recAmountRaw, setRecAmountRaw] = useState('');
  const [recAccountId, setRecAccountId] = useState(snapshot.accounts[0]?.id ?? '');
  const [recCategoryId, setRecCategoryId] = useState('cat-exp-bills');
  const [recFreq, setRecFreq] = useState<RecurrenceFrequency>('MONTHLY');

  const accMap = useMemo(() => new Map(snapshot.accounts.map((a) => [a.id, a])), [snapshot.accounts]);
  const catMap = useMemo(
    () => new Map(snapshot.categories.map((c) => [c.id, c])),
    [snapshot.categories],
  );
  const attMap = useMemo(
    () => new Map(snapshot.attachments.map((a) => [a.id, a])),
    [snapshot.attachments],
  );

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = snapshot.transactions.filter((tx) => {
      if (!isActiveTransaction(tx)) return false;
      if (accountFilter !== 'ALL' && tx.accountId !== accountFilter && tx.destinationAccountId !== accountFilter) {
        return false;
      }
      if (typeFilter === 'INCOME' && tx.type !== 'INCOME' && tx.type !== 'RECEIVABLE_INTEREST_RECEIVED') {
        return false;
      }
      if (typeFilter === 'EXPENSE' && tx.type !== 'EXPENSE' && tx.type !== 'DEBT_INTEREST_PAID') {
        return false;
      }
      if (typeFilter === 'REFUND' && tx.type !== 'REFUND') {
        return false;
      }
      if (typeFilter === 'TRANSFER' && tx.type !== 'TRANSFER' && tx.type !== 'SAVINGS_TRANSFER') {
        return false;
      }
      if (
        typeFilter === 'DEBT' &&
        !['DEBT_BORROW', 'DEBT_REPAY_PRINCIPAL', 'DEBT_LEND', 'RECEIVABLE_REPAY_PRINCIPAL'].includes(tx.type)
      ) {
        return false;
      }

      if (!q) return true;
      const catName = tx.categoryId ? catMap.get(tx.categoryId)?.name.toLowerCase() ?? '' : '';
      const accName = accMap.get(tx.accountId)?.name.toLowerCase() ?? '';
      const dateStr = formatDateID(tx.dateMillis, snapshot.settings.dateFormat).toLowerCase();
      return (
        tx.description.toLowerCase().includes(q) ||
        tx.notes.toLowerCase().includes(q) ||
        tx.sourceName.toLowerCase().includes(q) ||
        catName.includes(q) ||
        accName.includes(q) ||
        dateStr.includes(q) ||
        String(tx.amount).includes(q)
      );
    });

    list.sort((a, b) => {
      if (sortOrder === 'OLDEST') return a.dateMillis - b.dateMillis;
      if (sortOrder === 'HIGHEST') return b.amount - a.amount;
      if (sortOrder === 'LOWEST') return a.amount - b.amount;
      return b.dateMillis - a.dateMillis;
    });
    return list;
  }, [
    snapshot.transactions,
    snapshot.settings.dateFormat,
    query,
    typeFilter,
    accountFilter,
    sortOrder,
    accMap,
    catMap,
  ]);

  const visibleRows = filtered.slice(0, pageSize);

  const groupedByDate = useMemo(() => {
    const groups: Array<{ dateLabel: string; items: Transaction[] }> = [];
    const map = new Map<string, Transaction[]>();
    for (const tx of visibleRows) {
      const label = formatDateID(tx.dateMillis, snapshot.settings.dateFormat);
      const bucket = map.get(label);
      if (bucket) bucket.push(tx);
      else {
        const arr = [tx];
        map.set(label, arr);
        groups.push({ dateLabel: label, items: arr });
      }
    }
    return groups;
  }, [visibleRows, snapshot.settings.dateFormat]);

  const handleAddRecurring = async (e: React.FormEvent) => {
    e.preventDefault();
    const amt = parseRupiahInput(recAmountRaw);
    if (!recTitle.trim() || !amt || amt <= 0 || !recAccountId) return;
    await onCreateRecurring({
      title: recTitle.trim(),
      type: recType,
      amount: amt,
      accountId: recAccountId,
      destinationAccountId: null,
      categoryId: recType === 'TRANSFER' ? null : recCategoryId,
      frequency: recFreq,
      customIntervalDays: recFreq === 'CUSTOM' ? 14 : null,
      nextRunMillis: Date.now() + 24 * 3600 * 1000,
      notes: 'Jadwal otomatis FINORA',
    });
    setRecTitle('');
    setRecAmountRaw('');
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">Transaksi & Pencarian</h1>
          <p className="text-xs text-[var(--text-muted)] tabular-nums">
            {filtered.length} transaksi tercatat · Riwayat buku besar teraudit
          </p>
        </div>

        <div className="flex items-center gap-2">
          <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)]">
            <button
              type="button"
              onClick={() => setTab('LIST')}
              className={`min-h-[36px] px-3 rounded-lg text-xs font-medium cursor-pointer ${
                tab === 'LIST'
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'text-[var(--text-secondary)]'
              }`}
            >
              Riwayat
            </button>
            <button
              type="button"
              onClick={() => setTab('RECURRING')}
              className={`min-h-[36px] px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
                tab === 'RECURRING'
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'text-[var(--text-secondary)]'
              }`}
            >
              <Repeat className="w-3.5 h-3.5" />
              <span>Berulang ({snapshot.recurringTransactions.length})</span>
            </button>
          </div>
          <button
            type="button"
            onClick={onOpenNew}
            className="min-h-[40px] px-3.5 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
          >
            <Plus className="w-4 h-4" />
            <span>Tambah</span>
          </button>
        </div>
      </div>

      {tab === 'LIST' ? (
        <>
          {/* Global search + filters (M14 + M02) */}
          <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <div className="relative sm:col-span-2 lg:col-span-1">
              <Search className="w-4 h-4 text-[var(--text-muted)] absolute left-3 top-1/2 -translate-y-1/2" />
              <input
                type="search"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Cari deskripsi, nominal, kategori, catatan..."
                className="w-full min-h-[42px] pl-9 pr-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)] focus:outline-none focus:border-[var(--accent-primary)]"
              />
            </div>

            <select
              value={typeFilter}
              onChange={(e) => setTypeFilter(e.target.value as typeof typeFilter)}
              className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            >
              <option value="ALL">Semua Tipe</option>
              <option value="EXPENSE">Pengeluaran</option>
              <option value="REFUND">Pengembalian (Refund)</option>
              <option value="INCOME">Pemasukan</option>
              <option value="TRANSFER">Transfer</option>
              <option value="DEBT">Utang & Piutang</option>
            </select>

            <select
              value={accountFilter}
              onChange={(e) => setAccountFilter(e.target.value)}
              className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            >
              <option value="ALL">Semua Akun</option>
              {snapshot.accounts.map((acc) => (
                <option key={acc.id} value={acc.id}>
                  {acc.name}
                </option>
              ))}
            </select>

            <select
              value={sortOrder}
              onChange={(e) => setSortOrder(e.target.value as typeof sortOrder)}
              className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            >
              <option value="NEWEST">Terbaru</option>
              <option value="OLDEST">Terlama</option>
              <option value="HIGHEST">Nominal Terbesar</option>
              <option value="LOWEST">Nominal Terkecil</option>
            </select>
          </div>

          {groupedByDate.length === 0 ? (
            <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-8 text-center space-y-2">
              <p className="text-sm font-semibold text-[var(--text-primary)]">
                Tidak ada transaksi yang cocok
              </p>
              <p className="text-xs text-[var(--text-muted)]">
                Ubah kata kunci pencarian atau catat transaksi baru untuk melihat riwayat di sini.
              </p>
            </div>
          ) : (
            <div className="space-y-4">
              {groupedByDate.map((grp) => (
                <div
                  key={grp.dateLabel}
                  className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 space-y-1"
                >
                  <p className="px-2 pb-2 text-xs font-semibold text-[var(--text-muted)] border-b border-[var(--border-subtle)]">
                    {grp.dateLabel}
                  </p>
                  <div className="divide-y divide-[var(--border-subtle)]">
                    {grp.items.map((tx) => (
                      <TransactionItem
                        key={tx.id}
                        tx={tx}
                        account={accMap.get(tx.accountId)}
                        destinationAccount={
                          tx.destinationAccountId ? accMap.get(tx.destinationAccountId) : undefined
                        }
                        category={tx.categoryId ? catMap.get(tx.categoryId) : undefined}
                        hideAmounts={snapshot.settings.hideAmounts}
                        onClick={() => {
                          setSelectedTx(tx);
                          setConfirmDeleteUnlock(false);
                          setActionError(null);
                        }}
                      />
                    ))}
                  </div>
                </div>
              ))}

              {filtered.length > pageSize && (
                <div className="flex justify-center">
                  <button
                    type="button"
                    onClick={() => setPageSize((p) => p + 40)}
                    className="min-h-[42px] px-5 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface)] text-xs font-medium text-[var(--text-primary)] cursor-pointer"
                  >
                    Muat Lebih Banyak ({filtered.length - pageSize} tersisa)
                  </button>
                </div>
              )}
            </div>
          )}
        </>
      ) : (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <form
            onSubmit={handleAddRecurring}
            className="lg:col-span-5 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3 h-fit"
          >
            <h2 className="text-sm font-bold text-[var(--text-primary)]">Tambah Jadwal Berulang</h2>
            <input
              type="text"
              value={recTitle}
              onChange={(e) => setRecTitle(e.target.value)}
              placeholder="Contoh: Tagihan Internet Bulanan"
              className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            />
            <div className="grid grid-cols-2 gap-2">
              <select
                value={recType}
                onChange={(e) => setRecType(e.target.value as typeof recType)}
                className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              >
                <option value="EXPENSE">Pengeluaran</option>
                <option value="INCOME">Pemasukan</option>
              </select>
              <select
                value={recFreq}
                onChange={(e) => setRecFreq(e.target.value as RecurrenceFrequency)}
                className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              >
                <option value="DAILY">Harian</option>
                <option value="WEEKLY">Mingguan</option>
                <option value="MONTHLY">Bulanan</option>
                <option value="QUARTERLY">Kuartalan</option>
                <option value="YEARLY">Tahunan</option>
                <option value="CUSTOM">Kustom (14 hari)</option>
              </select>
            </div>
            <input
              type="text"
              inputMode="numeric"
              value={recAmountRaw}
              onChange={(e) => setRecAmountRaw(e.target.value)}
              placeholder="Nominal IDR"
              className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
            />
            <div className="grid grid-cols-2 gap-2">
              <select
                value={recAccountId}
                onChange={(e) => setRecAccountId(e.target.value)}
                className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              >
                {snapshot.accounts.map((a) => (
                  <option key={a.id} value={a.id}>
                    {a.name}
                  </option>
                ))}
              </select>
              <select
                value={recCategoryId}
                onChange={(e) => setRecCategoryId(e.target.value)}
                className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              >
                {snapshot.categories
                  .filter((c) => c.kind === recType && c.parentId === null)
                  .map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
              </select>
            </div>
            <button
              type="submit"
              className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Simpan Jadwal Idempoten
            </button>
          </form>

          <div className="lg:col-span-7 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-bold text-[var(--text-primary)]">Daftar Transaksi Berulang</h2>
            {snapshot.recurringTransactions.length === 0 ? (
              <p className="text-xs text-[var(--text-muted)]">Belum ada jadwal berulang.</p>
            ) : (
              <div className="divide-y divide-[var(--border-subtle)]">
                {snapshot.recurringTransactions.map((rec) => (
                  <div key={rec.id} className="py-3 flex items-center justify-between gap-3">
                    <div>
                      <p className="text-sm font-semibold text-[var(--text-primary)]">{rec.title}</p>
                      <p className="text-xs text-[var(--text-muted)] tabular-nums">
                        {rec.frequency} · Berikutnya {formatDateID(rec.nextRunMillis)} ·{' '}
                        {formatIDR(rec.amount, snapshot.settings.hideAmounts)}
                      </p>
                    </div>
                    <button
                      type="button"
                      onClick={() => onToggleRecurring(rec.id)}
                      className="min-h-[36px] px-3 rounded-lg bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-primary)] cursor-pointer"
                    >
                      {rec.isActive ? 'Aktif' : 'Dijeda'}
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Transaction detail drawer */}
      {selectedTx && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-end sm:items-center justify-center sm:p-4">
          <div className="w-full sm:max-w-md rounded-t-3xl sm:rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4">
            <div className="flex items-start justify-between gap-3">
              <div>
                <p className="text-xs text-[var(--text-muted)]">
                  {selectedTx.type} · {selectedTx.status}
                </p>
                <h2 className="text-lg font-bold text-[var(--text-primary)]">
                  {selectedTx.description}
                </h2>
              </div>
              <button
                type="button"
                onClick={() => setSelectedTx(null)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <p className="text-2xl font-extrabold tabular-nums text-[var(--text-primary)]">
              {formatIDR(selectedTx.amount, snapshot.settings.hideAmounts)}
            </p>

            <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-3.5 space-y-2 text-xs">
              <div className="flex justify-between">
                <span className="text-[var(--text-muted)]">Akun</span>
                <span className="font-medium text-[var(--text-primary)]">
                  {accMap.get(selectedTx.accountId)?.name ?? selectedTx.accountId}
                  {selectedTx.destinationAccountId
                    ? ` -> ${accMap.get(selectedTx.destinationAccountId)?.name ?? ''}`
                    : ''}
                </span>
              </div>
              <div className="flex justify-between">
                <span className="text-[var(--text-muted)]">Waktu</span>
                <span className="tabular-nums text-[var(--text-primary)]">
                  {formatDateID(selectedTx.dateMillis)} {formatTimeID(selectedTx.dateMillis)} WIB
                </span>
              </div>
              <div className="flex justify-between">
                <span className="text-[var(--text-muted)]">Kunci Posting</span>
                <span className="tabular-nums text-[var(--text-muted)]">{selectedTx.postingKey}</span>
              </div>
              {selectedTx.notes && (
                <div className="pt-1 border-t border-[var(--border-subtle)]">
                  <span className="text-[var(--text-muted)]">Catatan: </span>
                  <span className="text-[var(--text-primary)]">{selectedTx.notes}</span>
                </div>
              )}
            </div>

            {selectedTx.attachmentId && attMap.get(selectedTx.attachmentId) && (
              <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-3 space-y-2">
                <p className="text-xs font-medium text-[var(--text-secondary)]">
                  Lampiran: {attMap.get(selectedTx.attachmentId)?.fileName}
                </p>
                {attMap.get(selectedTx.attachmentId)?.mimeType.startsWith('image/') && (
                  <img
                    src={attMap.get(selectedTx.attachmentId)?.dataUrl}
                    alt="Lampiran struk"
                    className="max-h-40 rounded-xl object-contain"
                  />
                )}
              </div>
            )}

            {selectedTx.status === 'RECONCILED' && (
              <label className="flex items-center gap-2 text-xs text-[var(--warning-color)] cursor-pointer">
                <input
                  type="checkbox"
                  checked={confirmDeleteUnlock}
                  onChange={(e) => setConfirmDeleteUnlock(e.target.checked)}
                  className="w-4 h-4 accent-[#F59E0B]"
                />
                <span>Buka kunci transaksi terkonsiliasi untuk menghapus</span>
              </label>
            )}

            {actionError && <p className="text-xs text-[var(--expense-color)]">{actionError}</p>}

            <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 pt-2">
              <button
                type="button"
                onClick={() => {
                  const tx = selectedTx;
                  setSelectedTx(null);
                  onEditTx(tx);
                }}
                className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <Edit3 className="w-3.5 h-3.5" />
                <span>Edit</span>
              </button>
              <button
                type="button"
                onClick={async () => {
                  await onDuplicateTx(selectedTx);
                  setSelectedTx(null);
                }}
                className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <Copy className="w-3.5 h-3.5" />
                <span>Duplikat</span>
              </button>
              <button
                type="button"
                onClick={async () => {
                  await onToggleReconcileTx(selectedTx.id);
                  setSelectedTx(null);
                }}
                className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium flex items-center justify-center gap-1.5 cursor-pointer"
              >
                {selectedTx.status === 'RECONCILED' ? (
                  <>
                    <Unlock className="w-3.5 h-3.5" />
                    <span>Buka</span>
                  </>
                ) : (
                  <>
                    <Lock className="w-3.5 h-3.5" />
                    <span>Kunci</span>
                  </>
                )}
              </button>
              <button
                type="button"
                onClick={async () => {
                  try {
                    await onDeleteTx(selectedTx.id, confirmDeleteUnlock);
                    setSelectedTx(null);
                  } catch (err) {
                    setActionError(err instanceof Error ? err.message : 'Gagal menghapus');
                  }
                }}
                className="min-h-[40px] px-3 rounded-xl bg-[var(--expense-color)]/15 text-[var(--expense-color)] text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <Trash2 className="w-3.5 h-3.5" />
                <span>Hapus</span>
              </button>
            </div>

            {(selectedTx.type === 'EXPENSE' || selectedTx.type === 'DEBT_INTEREST_PAID') && (
              <button
                type="button"
                onClick={() => {
                  const tx = selectedTx;
                  const refunded = snapshot.transactions
                    .filter(
                      (t) =>
                        isActiveTransaction(t) &&
                        t.type === 'REFUND' &&
                        t.parentTransactionId === tx.id,
                    )
                    .reduce((s, t) => s + t.amount, 0);
                  const remaining = Math.max(0, tx.amount - refunded);
                  setSelectedTx(null);
                  setRefundTargetTx(tx);
                  setRefundAmountRaw(String(remaining));
                  setRefundAccountId(tx.accountId);
                  setRefundNotes('');
                  setRefundError(null);
                }}
                className="w-full min-h-[42px] px-3 rounded-xl border border-[var(--income-color)]/40 bg-[var(--income-color)]/10 text-[var(--income-color)] text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <RotateCcw className="w-3.5 h-3.5" />
                <span>Catat Pengembalian Dana (Refund)</span>
              </button>
            )}
          </div>
        </div>
      )}

      {/* Refund modal */}
      {refundTargetTx && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <form
            onSubmit={async (e) => {
              e.preventDefault();
              setRefundError(null);
              const amt = parseRupiahInput(refundAmountRaw);
              if (!amt || amt <= 0) {
                setRefundError('Masukkan nominal refund yang valid (> Rp0).');
                return;
              }
              try {
                await onRecordRefund({
                  parentTransactionId: refundTargetTx.id,
                  amount: amt,
                  accountId: refundAccountId,
                  categoryId: refundTargetTx.categoryId,
                  description: `Refund: ${refundTargetTx.description}`,
                  notes: refundNotes,
                });
                setRefundTargetTx(null);
              } catch (err) {
                setRefundError(err instanceof Error ? err.message : 'Gagal mencatat refund.');
              }
            }}
            className="w-full max-w-md rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4"
          >
            <div className="flex items-center justify-between gap-2">
              <div>
                <h2 className="text-base font-bold text-[var(--text-primary)]">Catat Refund Pengeluaran</h2>
                <p className="text-xs text-[var(--text-muted)]">
                  Mengembalikan saldo kas & mengurangi pengeluaran kategori tanpa menambah pemasukan biasa
                </p>
              </div>
              <button
                type="button"
                onClick={() => setRefundTargetTx(null)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-3 text-xs space-y-1">
              <p className="font-semibold text-[var(--text-primary)]">{refundTargetTx.description}</p>
              <p className="text-[var(--text-muted)] tabular-nums">
                Nominal awal: {formatIDR(refundTargetTx.amount)}
              </p>
            </div>

            <div className="space-y-3">
              <div>
                <label className="block text-xs text-[var(--text-secondary)] mb-1">
                  Nominal Refund (Penuh atau Sebagian)
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={refundAmountRaw}
                  onChange={(e) => setRefundAmountRaw(e.target.value)}
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums"
                />
              </div>
              <div>
                <label className="block text-xs text-[var(--text-secondary)] mb-1">
                  Akun Penerima Refund
                </label>
                <select
                  value={refundAccountId}
                  onChange={(e) => setRefundAccountId(e.target.value)}
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                >
                  {snapshot.accounts.map((a) => (
                    <option key={a.id} value={a.id}>
                      {a.name}
                    </option>
                  ))}
                </select>
              </div>
              <input
                type="text"
                value={refundNotes}
                onChange={(e) => setRefundNotes(e.target.value)}
                placeholder="Catatan refund (opsional)"
                className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
            </div>

            {refundError && <p className="text-xs text-[var(--expense-color)]">{refundError}</p>}

            <button
              type="submit"
              className="w-full min-h-[44px] rounded-xl bg-[var(--income-color)] text-black text-xs font-bold cursor-pointer"
            >
              Simpan Refund ke Buku Besar
            </button>
          </form>
        </div>
      )}
    </div>
  );
}
