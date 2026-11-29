import React, { useMemo, useState } from 'react';
import { Archive, CheckCircle2, Plus, RefreshCw, Tag, Wallet } from 'lucide-react';
import type { Account, AccountType, CategoryKind, FinoraSnapshot } from '../domain/types';
import { formatIDR, parseRupiahInput } from '../domain/formatters';
import { computeAllAccountBalances, isActiveTransaction } from '../domain/financialEngine';
import { AccountCard, TransactionItem } from '../components/DesignSystem';

export function AccountsScreen({
  snapshot,
  onCreateAccount,
  onUpdateAccount,
  onReconcileAccount,
  onCreateCategory,
  onToggleArchiveCategory,
}: {
  snapshot: FinoraSnapshot;
  onCreateAccount: (input: {
    name: string;
    type: AccountType;
    openingBalance: number;
    description: string;
    color: string;
    allowOverdraft: boolean;
  }) => Promise<void>;
  onUpdateAccount: (
    id: string,
    patch: Partial<Pick<Account, 'isActive' | 'isArchived' | 'allowOverdraft' | 'name'>>,
  ) => Promise<void>;
  onReconcileAccount: (id: string, targetBalance: number, note: string) => Promise<void>;
  onCreateCategory: (input: { name: string; kind: CategoryKind; color: string }) => Promise<void>;
  onToggleArchiveCategory: (id: string, archived: boolean) => Promise<void>;
}) {
  const [section, setSection] = useState<'ACCOUNTS' | 'CATEGORIES'>('ACCOUNTS');
  const [selectedAccountId, setSelectedAccountId] = useState<string | null>(
    snapshot.accounts[0]?.id ?? null,
  );

  // New account state
  const [accName, setAccName] = useState('');
  const [accType, setAccType] = useState<AccountType>('BANK');
  const [accOpenRaw, setAccOpenRaw] = useState('0');
  const [accDesc, setAccDesc] = useState('');
  const [accColor, setAccColor] = useState('#7C5CFF');
  const [accOverdraft, setAccOverdraft] = useState(false);
  const [accError, setAccError] = useState<string | null>(null);

  // Reconcile state
  const [reconcileTargetRaw, setReconcileTargetRaw] = useState('');
  const [reconcileMsg, setReconcileMsg] = useState<string | null>(null);

  // New category state
  const [catName, setCatName] = useState('');
  const [catKind, setCatKind] = useState<CategoryKind>('EXPENSE');
  const [catColor, setCatColor] = useState('#7C5CFF');

  const balances = useMemo(
    () => computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries),
    [snapshot.accounts, snapshot.ledgerEntries],
  );

  const selectedAccount = snapshot.accounts.find((a) => a.id === selectedAccountId) ?? null;
  const accountTxs = useMemo(() => {
    if (!selectedAccountId) return [];
    return snapshot.transactions
      .filter(
        (t) =>
          isActiveTransaction(t) &&
          (t.accountId === selectedAccountId || t.destinationAccountId === selectedAccountId),
      )
      .sort((a, b) => b.dateMillis - a.dateMillis)
      .slice(0, 15);
  }, [snapshot.transactions, selectedAccountId]);

  const accMap = useMemo(() => new Map(snapshot.accounts.map((a) => [a.id, a])), [snapshot.accounts]);
  const catMap = useMemo(
    () => new Map(snapshot.categories.map((c) => [c.id, c])),
    [snapshot.categories],
  );

  const handleAddAccount = async (e: React.FormEvent) => {
    e.preventDefault();
    setAccError(null);
    const bal = parseRupiahInput(accOpenRaw);
    if (!accName.trim()) {
      setAccError('Nama akun wajib diisi.');
      return;
    }
    if (bal === null || (!accOverdraft && bal < 0)) {
      setAccError('Saldo awal tidak valid.');
      return;
    }
    try {
      await onCreateAccount({
        name: accName.trim(),
        type: accType,
        openingBalance: bal,
        description: accDesc,
        color: accColor,
        allowOverdraft: accOverdraft,
      });
      setAccName('');
      setAccOpenRaw('0');
      setAccDesc('');
    } catch (err) {
      setAccError(err instanceof Error ? err.message : 'Gagal menambah akun.');
    }
  };

  const handleReconcile = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedAccount) return;
    const target = parseRupiahInput(reconcileTargetRaw);
    if (target === null) return;
    await onReconcileAccount(
      selectedAccount.id,
      target,
      'Penyesuaian saldo manual oleh pengguna',
    );
    setReconcileTargetRaw('');
    setReconcileMsg(`Saldo ${selectedAccount.name} disesuaikan ke ${formatIDR(target)}.`);
  };

  const handleAddCategory = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!catName.trim()) return;
    await onCreateCategory({ name: catName.trim(), kind: catKind, color: catColor });
    setCatName('');
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Dompet, Akun & Kategori
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Kelola rekening kas/bank/e-wallet, aturan overdraft, dan kategori transaksi
          </p>
        </div>
        <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)]">
          <button
            type="button"
            onClick={() => setSection('ACCOUNTS')}
            className={`min-h-[36px] px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
              section === 'ACCOUNTS'
                ? 'bg-[var(--accent-primary)] text-white'
                : 'text-[var(--text-secondary)]'
            }`}
          >
            <Wallet className="w-3.5 h-3.5" />
            <span>Akun ({snapshot.accounts.length})</span>
          </button>
          <button
            type="button"
            onClick={() => setSection('CATEGORIES')}
            className={`min-h-[36px] px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
              section === 'CATEGORIES'
                ? 'bg-[var(--accent-primary)] text-white'
                : 'text-[var(--text-secondary)]'
            }`}
          >
            <Tag className="w-3.5 h-3.5" />
            <span>Kategori ({snapshot.categories.length})</span>
          </button>
        </div>
      </div>

      {section === 'ACCOUNTS' ? (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <div className="lg:col-span-5 space-y-5">
            <form
              onSubmit={handleAddAccount}
              className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3"
            >
              <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
                <Plus className="w-4 h-4 text-[var(--accent-primary)]" />
                <span>Tambah Akun Baru</span>
              </h2>
              <input
                type="text"
                value={accName}
                onChange={(e) => setAccName(e.target.value)}
                placeholder="Nama akun (mis. Bank Mandiri, OVO)"
                className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              />
              <div className="grid grid-cols-2 gap-2">
                <select
                  value={accType}
                  onChange={(e) => setAccType(e.target.value as AccountType)}
                  className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
                >
                  <option value="CASH">Tunai</option>
                  <option value="BANK">Bank</option>
                  <option value="EWALLET">E-Wallet</option>
                  <option value="SAVINGS">Tabungan</option>
                  <option value="CUSTOM">Kustom</option>
                </select>
                <input
                  type="text"
                  inputMode="numeric"
                  value={accOpenRaw}
                  onChange={(e) => setAccOpenRaw(e.target.value)}
                  placeholder="Saldo awal IDR"
                  className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
                />
              </div>
              <input
                type="text"
                value={accDesc}
                onChange={(e) => setAccDesc(e.target.value)}
                placeholder="Deskripsi singkat (opsional)"
                className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              />
              <div className="flex items-center justify-between text-xs">
                <label className="flex items-center gap-2 cursor-pointer text-[var(--text-secondary)]">
                  <input
                    type="checkbox"
                    checked={accOverdraft}
                    onChange={(e) => setAccOverdraft(e.target.checked)}
                  />
                  <span>Izinkan saldo negatif (overdraft)</span>
                </label>
                <input
                  type="color"
                  value={accColor}
                  onChange={(e) => setAccColor(e.target.value)}
                  aria-label="Warna akun"
                  className="w-8 h-8 rounded cursor-pointer bg-transparent"
                />
              </div>
              {accError && <p className="text-xs text-[var(--expense-color)]">{accError}</p>}
              <button
                type="submit"
                className="w-full min-h-[44px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
              >
                Simpan Akun
              </button>
            </form>

            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-1 gap-3">
              {snapshot.accounts.map((acc) => (
                <AccountCard
                  key={acc.id}
                  account={acc}
                  balance={balances.get(acc.id) ?? 0}
                  hideAmounts={snapshot.settings.hideAmounts}
                  onClick={() => {
                    setSelectedAccountId(acc.id);
                    setReconcileMsg(null);
                  }}
                />
              ))}
            </div>
          </div>

          <div className="lg:col-span-7 space-y-5">
            {selectedAccount ? (
              <>
                <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
                  <div className="flex flex-wrap items-start justify-between gap-3">
                    <div>
                      <p className="text-xs text-[var(--text-muted)]">{selectedAccount.type}</p>
                      <h2 className="text-lg font-bold text-[var(--text-primary)]">
                        {selectedAccount.name}
                      </h2>
                      <p className="text-xs text-[var(--text-secondary)]">
                        {selectedAccount.description || 'Tidak ada deskripsi'}
                      </p>
                    </div>
                    <p className="text-xl font-extrabold tabular-nums text-[var(--text-primary)]">
                      {formatIDR(balances.get(selectedAccount.id) ?? 0, snapshot.settings.hideAmounts)}
                    </p>
                  </div>

                  <div className="flex flex-wrap gap-2">
                    <button
                      type="button"
                      onClick={() =>
                        onUpdateAccount(selectedAccount.id, {
                          isActive: !selectedAccount.isActive,
                        })
                      }
                      className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1.5 cursor-pointer"
                    >
                      <CheckCircle2 className="w-3.5 h-3.5" />
                      <span>{selectedAccount.isActive ? 'Nonaktifkan' : 'Aktifkan'}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        onUpdateAccount(selectedAccount.id, {
                          isArchived: !selectedAccount.isArchived,
                        })
                      }
                      className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1.5 cursor-pointer"
                    >
                      <Archive className="w-3.5 h-3.5" />
                      <span>{selectedAccount.isArchived ? 'Pulihkan Arsip' : 'Arsipkan'}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        onUpdateAccount(selectedAccount.id, {
                          allowOverdraft: !selectedAccount.allowOverdraft,
                        })
                      }
                      className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-primary)] cursor-pointer"
                    >
                      Overdraft: {selectedAccount.allowOverdraft ? 'Diizinkan' : 'Diblokir'}
                    </button>
                  </div>

                  <form
                    onSubmit={handleReconcile}
                    className="pt-3 border-t border-[var(--border-subtle)] flex flex-wrap items-center gap-2"
                  >
                    <input
                      type="text"
                      inputMode="numeric"
                      value={reconcileTargetRaw}
                      onChange={(e) => setReconcileTargetRaw(e.target.value)}
                      placeholder="Saldo aktual untuk rekonsiliasi..."
                      className="flex-1 min-w-[180px] min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums text-[var(--text-primary)]"
                    />
                    <button
                      type="submit"
                      className="min-h-[40px] px-3.5 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
                    >
                      <RefreshCw className="w-3.5 h-3.5" />
                      <span>Rekonsiliasi Saldo</span>
                    </button>
                  </form>
                  {reconcileMsg && (
                    <p className="text-xs text-[var(--income-color)]">{reconcileMsg}</p>
                  )}
                </div>

                <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-2">
                  <h3 className="text-sm font-semibold text-[var(--text-primary)]">
                    Riwayat Akun Ini
                  </h3>
                  {accountTxs.length === 0 ? (
                    <p className="text-xs text-[var(--text-muted)] py-3">
                      Belum ada transaksi pada akun ini.
                    </p>
                  ) : (
                    <div className="divide-y divide-[var(--border-subtle)]">
                      {accountTxs.map((tx) => (
                        <TransactionItem
                          key={tx.id}
                          tx={tx}
                          account={accMap.get(tx.accountId)}
                          destinationAccount={
                            tx.destinationAccountId ? accMap.get(tx.destinationAccountId) : undefined
                          }
                          category={tx.categoryId ? catMap.get(tx.categoryId) : undefined}
                          hideAmounts={snapshot.settings.hideAmounts}
                        />
                      ))}
                    </div>
                  )}
                </div>
              </>
            ) : (
              <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-8 text-center">
                <p className="text-sm text-[var(--text-muted)]">
                  Pilih atau buat akun untuk melihat detail dan histori saldo.
                </p>
              </div>
            )}
          </div>
        </div>
      ) : (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <form
            onSubmit={handleAddCategory}
            className="lg:col-span-4 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3 h-fit"
          >
            <h2 className="text-sm font-bold text-[var(--text-primary)]">Buat Kategori Kustom</h2>
            <input
              type="text"
              value={catName}
              onChange={(e) => setCatName(e.target.value)}
              placeholder="Nama kategori"
              className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
            />
            <div className="flex items-center gap-2">
              <select
                value={catKind}
                onChange={(e) => setCatKind(e.target.value as CategoryKind)}
                className="flex-1 min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
              >
                <option value="EXPENSE">Pengeluaran</option>
                <option value="INCOME">Pemasukan</option>
              </select>
              <input
                type="color"
                value={catColor}
                onChange={(e) => setCatColor(e.target.value)}
                className="w-10 h-10 rounded cursor-pointer bg-transparent"
              />
            </div>
            <button
              type="submit"
              className="w-full min-h-[42px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Tambah Kategori
            </button>
          </form>

          <div className="lg:col-span-8 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-bold text-[var(--text-primary)]">
              Daftar Kategori (Referensi Historis Terjaga)
            </h2>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
              {snapshot.categories.map((cat) => (
                <div
                  key={cat.id}
                  className="rounded-xl bg-[var(--bg-surface-elevated)] p-3 flex items-center justify-between gap-2"
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    <span
                      className="w-3 h-3 rounded-sm shrink-0"
                      style={{ backgroundColor: cat.color }}
                    />
                    <div className="min-w-0">
                      <p className="text-xs font-semibold text-[var(--text-primary)] truncate">
                        {cat.name}
                      </p>
                      <p className="text-[11px] text-[var(--text-muted)]">
                        {cat.kind === 'INCOME' ? 'Pemasukan' : 'Pengeluaran'}
                        {cat.parentId ? ' · Subkategori' : ''}
                        {cat.isArchived ? ' · Diarsipkan' : ''}
                      </p>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => onToggleArchiveCategory(cat.id, !cat.isArchived)}
                    className="text-[11px] font-medium text-[var(--text-secondary)] hover:text-[var(--accent-primary)] cursor-pointer shrink-0"
                  >
                    {cat.isArchived ? 'Pulihkan' : 'Arsip'}
                  </button>
                </div>
              ))}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
