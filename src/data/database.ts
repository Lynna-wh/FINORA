import type {
  Account,
  AppSettings,
  Attachment,
  AuditLog,
  BackupMetadata,
  Budget,
  CalendarCustomEvent,
  Category,
  Debt,
  DebtPayment,
  EmergencyFundConfig,
  FinoraSnapshot,
  LedgerEntry,
  NetWorthSnapshot,
  RecurringTransaction,
  Reminder,
  SavingsContribution,
  SavingsGoal,
  SubscriptionBill,
  SubscriptionPaymentRecord,
  Transaction,
} from '../domain/types';
import {
  createDefaultCategories,
  createDefaultEmergencyFundConfig,
  createDefaultSettings,
  createDemoBundle,
  createEmptySnapshot,
} from '../domain/defaults';
import {
  buildLedgerEntriesForTransaction,
  computeAccountBalanceFromLedger,
  computeFinancialPosition,
  computeNextRecurringMillis,
  computeRecurringPeriodKey,
  isActiveTransaction,
} from '../domain/financialEngine';
import {
  computeNextSubscriptionDueMillis,
  computeSubscriptionCycleKey,
} from '../domain/planningEngine';
import { getMonthPeriodKey } from '../domain/formatters';

const DB_NAME = 'finora_offline_db';
const DB_VERSION = 3;
const STORE_SNAPSHOT = 'snapshot_state';
const SNAPSHOT_KEY = 'primary_snapshot';

function uid(prefix: string): string {
  const rand =
    typeof globalThis.crypto?.randomUUID === 'function'
      ? globalThis.crypto.randomUUID().slice(0, 8)
      : Math.random().toString(36).slice(2, 10);
  return `${prefix}-${Date.now().toString(36)}-${rand}`;
}

function cloneSnapshot(s: FinoraSnapshot): FinoraSnapshot {
  return JSON.parse(JSON.stringify(s)) as FinoraSnapshot;
}

async function openIndexedDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') return null;
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_SNAPSHOT)) {
        db.createObjectStore(STORE_SNAPSHOT);
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function readSnapshotFromIdb(): Promise<FinoraSnapshot | null> {
  const db = await openIndexedDb();
  if (!db) return null;
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_SNAPSHOT, 'readonly');
    const store = tx.objectStore(STORE_SNAPSHOT);
    const req = store.get(SNAPSHOT_KEY);
    req.onsuccess = () => resolve((req.result as FinoraSnapshot | undefined) ?? null);
    req.onerror = () => reject(req.error);
  });
}

async function writeSnapshotToIdb(snapshot: FinoraSnapshot): Promise<void> {
  const db = await openIndexedDb();
  if (!db) return;
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_SNAPSHOT, 'readwrite');
    const store = tx.objectStore(STORE_SNAPSHOT);
    store.put(snapshot, SNAPSHOT_KEY);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

/**
 * FinoraRepository manages atomic state mutations, double-entry ledger updates,
 * audit logs, demo-data isolation, and local IndexedDB persistence.
 */
export class FinoraRepository {
  private snapshot: FinoraSnapshot;
  private listeners = new Set<(snap: FinoraSnapshot) => void>();
  private initialized = false;

  constructor(initial?: FinoraSnapshot) {
    this.snapshot = initial ? cloneSnapshot(initial) : createEmptySnapshot();
  }

  async init(): Promise<FinoraSnapshot> {
    if (this.initialized) return this.getSnapshot();
    const persisted = await readSnapshotFromIdb().catch(() => null);
    if (persisted && persisted.settings) {
      this.snapshot = this.migrateSnapshotIfNeeded(persisted);
    } else {
      this.snapshot = createEmptySnapshot();
      await writeSnapshotToIdb(this.snapshot).catch(() => undefined);
    }
    this.initialized = true;
    await this.processDueRecurringTransactions();
    return this.getSnapshot();
  }

  private migrateSnapshotIfNeeded(raw: FinoraSnapshot): FinoraSnapshot {
    const migrated = cloneSnapshot(raw);
    if (!migrated.auditLogs) migrated.auditLogs = [];
    if (!migrated.backupMetadata) migrated.backupMetadata = [];
    if (!migrated.attachments) migrated.attachments = [];
    if (!migrated.budgetPeriods) migrated.budgetPeriods = [];
    if (!migrated.subscriptions) migrated.subscriptions = [];
    if (!migrated.subscriptionHistory) migrated.subscriptionHistory = [];
    if (!migrated.subscriptionPayments) migrated.subscriptionPayments = [];
    if (!migrated.calendarEvents) migrated.calendarEvents = [];
    if (!migrated.emergencyFundConfig) {
      migrated.emergencyFundConfig = createDefaultEmergencyFundConfig();
    }
    if (!migrated.netWorthSnapshots) migrated.netWorthSnapshots = [];
    if (migrated.categories.length === 0) {
      migrated.categories = createDefaultCategories();
    }
    migrated.settings = {
      ...createDefaultSettings(),
      ...migrated.settings,
      schemaVersion: 3,
    };
    return migrated;
  }

  private markBackdatedSnapshotsStale(draft: FinoraSnapshot, txDateMillis: number) {
    for (const snap of draft.netWorthSnapshots) {
      if (txDateMillis <= snap.timestamp) {
        snap.isStale = true;
      }
    }
  }

  getSnapshot(): FinoraSnapshot {
    return cloneSnapshot(this.snapshot);
  }

  subscribe(listener: (snap: FinoraSnapshot) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private async commit(next: FinoraSnapshot): Promise<FinoraSnapshot> {
    // Recompute cached account balances directly from ledger before persisting
    for (const acc of next.accounts) {
      acc.cachedBalance = computeAccountBalanceFromLedger(acc.id, next.ledgerEntries);
    }
    await writeSnapshotToIdb(next).catch(() => undefined);
    this.snapshot = next;
    const snapCopy = this.getSnapshot();
    for (const l of this.listeners) {
      l(snapCopy);
    }
    return snapCopy;
  }

  private pushAudit(
    draft: FinoraSnapshot,
    action: AuditLog['action'],
    entityId: string,
    summary: string,
  ) {
    draft.auditLogs.unshift({
      id: uid('aud'),
      action,
      entityId,
      summary,
      timestamp: Date.now(),
    });
    if (draft.auditLogs.length > 500) {
      draft.auditLogs = draft.auditLogs.slice(0, 500);
    }
  }

  async updateSettings(patch: Partial<AppSettings>): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    next.settings = { ...next.settings, ...patch };
    return this.commit(next);
  }

  async createAccount(input: {
    name: string;
    type: Account['type'];
    openingBalance: number;
    description?: string;
    icon?: string;
    color?: string;
    allowOverdraft?: boolean;
  }): Promise<{ snapshot: FinoraSnapshot; account: Account }> {
    const trimmed = input.name.trim();
    if (!trimmed) throw new Error('Nama akun tidak boleh kosong.');
    const opening = Math.trunc(input.openingBalance);
    if (!Number.isSafeInteger(opening) || (!input.allowOverdraft && opening < 0)) {
      throw new Error('Saldo awal tidak valid.');
    }

    const now = Date.now();
    const next = this.getSnapshot();
    const account: Account = {
      id: uid('acc'),
      name: trimmed,
      type: input.type,
      openingBalance: opening,
      cachedBalance: opening,
      currency: 'IDR',
      description: (input.description ?? '').trim(),
      icon: input.icon ?? 'Wallet',
      color: input.color ?? '#7C5CFF',
      isActive: true,
      isArchived: false,
      allowOverdraft: Boolean(input.allowOverdraft),
      createdAt: now,
      updatedAt: now,
    };
    next.accounts.push(account);

    if (opening !== 0) {
      const openTx: Transaction = {
        id: uid('tx'),
        type: opening >= 0 ? 'OPENING_BALANCE' : 'RECONCILIATION_ADJUSTMENT',
        adjustmentSign: opening >= 0 ? 1 : -1,
        status: 'POSTED',
        amount: Math.abs(opening),
        accountId: account.id,
        destinationAccountId: null,
        categoryId: null,
        subcategoryId: null,
        debtId: null,
        savingsGoalId: null,
        sourceName: 'Saldo Awal',
        description: `Saldo awal ${account.name}`,
        notes: 'Entri pembukaan akun',
        dateMillis: now,
        attachmentId: null,
        recurringId: null,
        postingKey: `open:${account.id}`,
        reconciledAt: null,
        createdAt: now,
        updatedAt: now,
      };
      next.transactions.push(openTx);
      next.ledgerEntries.push(...buildLedgerEntriesForTransaction(openTx));
    }

    if (!next.settings.defaultAccountId) {
      next.settings.defaultAccountId = account.id;
    }

    const committed = await this.commit(next);
    return { snapshot: committed, account };
  }

  async updateAccount(
    accountId: string,
    patch: Partial<Pick<Account, 'name' | 'type' | 'description' | 'icon' | 'color' | 'isActive' | 'isArchived' | 'allowOverdraft'>>,
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const idx = next.accounts.findIndex((a) => a.id === accountId);
    if (idx === -1) throw new Error('Akun tidak ditemukan.');
    next.accounts[idx] = {
      ...next.accounts[idx],
      ...patch,
      updatedAt: Date.now(),
    };
    return this.commit(next);
  }

  async reconcileAccountBalance(
    accountId: string,
    actualBalance: number,
    note = 'Penyesuaian rekonsiliasi saldo',
  ): Promise<FinoraSnapshot> {
    const target = Math.trunc(actualBalance);
    if (!Number.isSafeInteger(target)) throw new Error('Saldo target tidak valid.');
    const next = this.getSnapshot();
    const acc = next.accounts.find((a) => a.id === accountId);
    if (!acc) throw new Error('Akun tidak ditemukan.');
    const current = computeAccountBalanceFromLedger(accountId, next.ledgerEntries);
    const delta = target - current;
    if (delta === 0) return next;

    const now = Date.now();
    const tx: Transaction = {
      id: uid('tx'),
      type: 'RECONCILIATION_ADJUSTMENT',
      adjustmentSign: delta >= 0 ? 1 : -1,
      status: 'RECONCILED',
      amount: Math.abs(delta),
      accountId,
      destinationAccountId: null,
      categoryId: null,
      subcategoryId: null,
      debtId: null,
      savingsGoalId: null,
      sourceName: 'Rekonsiliasi',
      description: `Penyesuaian saldo ${acc.name}`,
      notes: note,
      dateMillis: now,
      attachmentId: null,
      recurringId: null,
      postingKey: `recon:${accountId}:${now}`,
      reconciledAt: now,
      createdAt: now,
      updatedAt: now,
    };
    next.transactions.push(tx);
    next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
    this.pushAudit(next, 'RECONCILIATION_ADJUST', accountId, `Rekonsiliasi ${acc.name} selisih ${delta}`);
    return this.commit(next);
  }

  async recordTransaction(input: {
    type: Transaction['type'];
    amount: number;
    accountId: string;
    destinationAccountId?: string | null;
    categoryId?: string | null;
    subcategoryId?: string | null;
    debtId?: string | null;
    savingsGoalId?: string | null;
    sourceName?: string;
    description: string;
    notes?: string;
    dateMillis?: number;
    postingKey?: string;
    recurringId?: string | null;
    attachment?: { fileName: string; mimeType: string; sizeBytes: number; dataUrl: string } | null;
  }): Promise<{ snapshot: FinoraSnapshot; transaction: Transaction }> {
    const amt = Math.trunc(input.amount);
    if (!Number.isSafeInteger(amt) || amt <= 0) {
      throw new Error('Nominal transaksi harus lebih besar dari Rp0.');
    }

    const next = this.getSnapshot();
    const acc = next.accounts.find((a) => a.id === input.accountId);
    if (!acc) throw new Error('Akun sumber tidak ditemukan.');

    if (input.type === 'TRANSFER' || input.type === 'SAVINGS_TRANSFER') {
      if (!input.destinationAccountId) throw new Error('Pilih akun tujuan transfer.');
      if (input.destinationAccountId === input.accountId) {
        throw new Error('Akun sumber dan akun tujuan tidak boleh sama.');
      }
      const dest = next.accounts.find((a) => a.id === input.destinationAccountId);
      if (!dest) throw new Error('Akun tujuan tidak ditemukan.');
    }

    // Overdraft check for cash outflows
    const isOutflow =
      input.type === 'EXPENSE' ||
      input.type === 'TRANSFER' ||
      input.type === 'SAVINGS_TRANSFER' ||
      input.type === 'DEBT_REPAY_PRINCIPAL' ||
      input.type === 'DEBT_INTEREST_PAID' ||
      input.type === 'DEBT_LEND';
    if (isOutflow && !acc.allowOverdraft) {
      const currentBal = computeAccountBalanceFromLedger(acc.id, next.ledgerEntries);
      if (currentBal - amt < 0) {
        throw new Error(
          `Saldo akun "${acc.name}" tidak mencukupi (tersedia Rp${currentBal.toLocaleString('id-ID')}) dan overdraft dinonaktifkan.`,
        );
      }
    }

    const postingKey = input.postingKey ?? uid('pk');
    if (next.transactions.some((t) => isActiveTransaction(t) && t.postingKey === postingKey)) {
      throw new Error('Transaksi dengan kunci posting ini sudah tercatat.');
    }

    const now = Date.now();
    const txId = uid('tx');
    let attachmentId: string | null = null;
    if (input.attachment) {
      const att: Attachment = {
        id: uid('att'),
        transactionId: txId,
        fileName: input.attachment.fileName,
        mimeType: input.attachment.mimeType,
        sizeBytes: input.attachment.sizeBytes,
        dataUrl: input.attachment.dataUrl,
        createdAt: now,
      };
      next.attachments.push(att);
      attachmentId = att.id;
    }

    const tx: Transaction = {
      id: txId,
      type: input.type,
      status: 'POSTED',
      amount: amt,
      accountId: input.accountId,
      destinationAccountId: input.destinationAccountId ?? null,
      categoryId: input.categoryId ?? null,
      subcategoryId: input.subcategoryId ?? null,
      debtId: input.debtId ?? null,
      savingsGoalId: input.savingsGoalId ?? null,
      sourceName: (input.sourceName ?? '').trim(),
      description: input.description.trim() || 'Transaksi FINORA',
      notes: (input.notes ?? '').trim(),
      dateMillis: input.dateMillis ?? now,
      attachmentId,
      recurringId: input.recurringId ?? null,
      postingKey,
      reconciledAt: null,
      createdAt: now,
      updatedAt: now,
    };

    const entries = buildLedgerEntriesForTransaction(tx);
    next.transactions.push(tx);
    next.ledgerEntries.push(...entries);
    this.markBackdatedSnapshotsStale(next, tx.dateMillis);
    this.pushAudit(next, 'TX_CREATE', tx.id, `${tx.type}: ${tx.description} (${tx.amount})`);
    const committed = await this.commit(next);
    return { snapshot: committed, transaction: tx };
  }

  /**
   * Records a full or partial REFUND linked to an expense (or standalone category refund).
   * Increases cash and reduces net category/budget expense without creating ordinary income.
   */
  async recordRefund(input: {
    parentTransactionId?: string | null;
    amount: number;
    accountId: string;
    categoryId?: string | null;
    description?: string;
    notes?: string;
    dateMillis?: number;
  }): Promise<{ snapshot: FinoraSnapshot; transaction: Transaction }> {
    const amt = Math.trunc(input.amount);
    if (!Number.isSafeInteger(amt) || amt <= 0) {
      throw new Error('Nominal refund harus lebih besar dari Rp0.');
    }
    const next = this.getSnapshot();
    const acc = next.accounts.find((a) => a.id === input.accountId);
    if (!acc) throw new Error('Akun penerima refund tidak ditemukan.');

    let resolvedCategoryId = input.categoryId ?? 'cat-exp-other';
    let resolvedDesc = (input.description ?? '').trim();

    if (input.parentTransactionId) {
      const parent = next.transactions.find((t) => t.id === input.parentTransactionId);
      if (!parent || !isActiveTransaction(parent)) {
        throw new Error('Transaksi pengeluaran asal tidak ditemukan atau sudah dibatalkan.');
      }
      if (parent.type !== 'EXPENSE' && parent.type !== 'DEBT_INTEREST_PAID') {
        throw new Error('Refund hanya dapat ditautkan ke transaksi pengeluaran.');
      }
      const alreadyRefunded = next.transactions
        .filter(
          (t) =>
            isActiveTransaction(t) &&
            t.type === 'REFUND' &&
            t.parentTransactionId === parent.id,
        )
        .reduce((sum, t) => sum + t.amount, 0);

      if (alreadyRefunded + amt > parent.amount) {
        throw new Error(
          `Total refund melebihi nominal pengeluaran asal (tersisa Rp${(parent.amount - alreadyRefunded).toLocaleString('id-ID')}).`,
        );
      }
      resolvedCategoryId = parent.categoryId ?? resolvedCategoryId;
      if (!resolvedDesc) {
        resolvedDesc = `Refund: ${parent.description}`;
      }
    }

    const now = Date.now();
    const txId = uid('tx');
    const tx: Transaction = {
      id: txId,
      type: 'REFUND',
      status: 'POSTED',
      amount: amt,
      accountId: input.accountId,
      destinationAccountId: null,
      categoryId: resolvedCategoryId,
      subcategoryId: null,
      debtId: null,
      savingsGoalId: null,
      parentTransactionId: input.parentTransactionId ?? null,
      sourceName: 'Refund',
      description: resolvedDesc || 'Pengembalian Dana (Refund)',
      notes: (input.notes ?? '').trim(),
      dateMillis: input.dateMillis ?? now,
      attachmentId: null,
      recurringId: null,
      postingKey: `ref:${txId}`,
      reconciledAt: null,
      createdAt: now,
      updatedAt: now,
    };

    next.transactions.push(tx);
    next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
    this.markBackdatedSnapshotsStale(next, tx.dateMillis);
    this.pushAudit(next, 'TX_REFUND', tx.id, `Refund Rp${amt.toLocaleString('id-ID')}: ${tx.description}`);
    const committed = await this.commit(next);
    return { snapshot: committed, transaction: tx };
  }

  /**
   * Editing a transaction atomically reverses prior ledger entries before applying updated entries.
   */
  async editTransaction(
    txId: string,
    patch: {
      type?: Transaction['type'];
      amount?: number;
      accountId?: string;
      destinationAccountId?: string | null;
      categoryId?: string | null;
      subcategoryId?: string | null;
      sourceName?: string;
      description?: string;
      notes?: string;
      dateMillis?: number;
    },
    allowUnlockReconciled = false,
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const idx = next.transactions.findIndex((t) => t.id === txId);
    if (idx === -1) throw new Error('Transaksi tidak ditemukan.');
    const oldTx = next.transactions[idx];
    if (oldTx.status === 'RECONCILED' && !allowUnlockReconciled) {
      throw new Error('Transaksi sudah direkonsiliasi. Konfirmasi pembukaan kunci untuk mengedit.');
    }

    const updatedTx: Transaction = {
      ...oldTx,
      ...patch,
      amount: patch.amount !== undefined ? Math.trunc(patch.amount) : oldTx.amount,
      status: 'EDITED',
      reconciledAt: null,
      updatedAt: Date.now(),
    };
    if (updatedTx.amount <= 0) throw new Error('Nominal transaksi harus lebih dari Rp0.');
    if (
      (updatedTx.type === 'TRANSFER' || updatedTx.type === 'SAVINGS_TRANSFER') &&
      (!updatedTx.destinationAccountId || updatedTx.destinationAccountId === updatedTx.accountId)
    ) {
      throw new Error('Transfer memerlukan akun tujuan yang berbeda.');
    }

    // Mark existing active ledger entries for this tx as reversed and append fresh entries
    const reversalId = uid('rev');
    for (const le of next.ledgerEntries) {
      if (le.transactionId === txId && !le.isReversed) {
        le.isReversed = true;
        le.reversedByTxId = reversalId;
      }
    }

    const newEntries = buildLedgerEntriesForTransaction(updatedTx).map((e) => ({
      ...e,
      id: `${e.id}-${Date.now().toString(36)}`,
    }));

    next.transactions[idx] = updatedTx;
    next.ledgerEntries.push(...newEntries);
    this.markBackdatedSnapshotsStale(next, Math.min(oldTx.dateMillis, updatedTx.dateMillis));
    this.pushAudit(
      next,
      'TX_EDIT_REVERSAL',
      txId,
      `Edit transaksi "${updatedTx.description}" (${oldTx.amount} -> ${updatedTx.amount})`,
    );
    return this.commit(next);
  }

  /**
   * Deleting a transaction atomically removes its ledger entries and attachments with zero orphans.
   */
  async deleteTransaction(txId: string, allowUnlockReconciled = false): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const tx = next.transactions.find((t) => t.id === txId);
    if (!tx) throw new Error('Transaksi tidak ditemukan.');
    if (tx.status === 'RECONCILED' && !allowUnlockReconciled) {
      throw new Error('Transaksi sudah direkonsiliasi. Buka kunci terlebih dahulu sebelum menghapus.');
    }

    next.transactions = next.transactions.filter((t) => t.id !== txId);
    next.ledgerEntries = next.ledgerEntries.filter((le) => le.transactionId !== txId);
    next.attachments = next.attachments.filter((att) => att.transactionId !== txId);
    this.markBackdatedSnapshotsStale(next, tx.dateMillis);
    this.pushAudit(next, 'TX_DELETE', txId, `Hapus transaksi "${tx.description}" (${tx.amount})`);
    return this.commit(next);
  }

  async toggleReconciledTransaction(txId: string): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const idx = next.transactions.findIndex((t) => t.id === txId);
    if (idx === -1) throw new Error('Transaksi tidak ditemukan.');
    const cur = next.transactions[idx];
    const nowReconciled = cur.status !== 'RECONCILED';
    next.transactions[idx] = {
      ...cur,
      status: nowReconciled ? 'RECONCILED' : 'POSTED',
      reconciledAt: nowReconciled ? Date.now() : null,
      updatedAt: Date.now(),
    };
    this.pushAudit(
      next,
      'TX_RECONCILE',
      txId,
      `${nowReconciled ? 'Terkunci rekonsiliasi' : 'Dibuka kunci'}: ${cur.description}`,
    );
    return this.commit(next);
  }

  async createCategory(input: {
    name: string;
    kind: Category['kind'];
    parentId?: string | null;
    icon?: string;
    color?: string;
  }): Promise<FinoraSnapshot> {
    const name = input.name.trim();
    if (!name) throw new Error('Nama kategori wajib diisi.');
    const next = this.getSnapshot();
    next.categories.push({
      id: uid('cat'),
      name,
      kind: input.kind,
      parentId: input.parentId ?? null,
      icon: input.icon ?? 'Tag',
      color: input.color ?? '#7C5CFF',
      isDefault: false,
      isArchived: false,
      createdAt: Date.now(),
    });
    return this.commit(next);
  }

  async updateCategory(
    categoryId: string,
    patch: Partial<Pick<Category, 'name' | 'icon' | 'color' | 'isArchived'>>,
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const idx = next.categories.findIndex((c) => c.id === categoryId);
    if (idx === -1) throw new Error('Kategori tidak ditemukan.');
    next.categories[idx] = { ...next.categories[idx], ...patch };
    return this.commit(next);
  }

  async saveBudget(input: {
    id?: string;
    name: string;
    categoryId: string | null;
    periodType: Budget['periodType'];
    limitAmount: number;
    startDateMillis?: number | null;
    endDateMillis?: number | null;
    warningThresholds?: number[];
  }): Promise<FinoraSnapshot> {
    const limit = Math.trunc(input.limitAmount);
    if (!Number.isSafeInteger(limit) || limit <= 0) {
      throw new Error('Batas anggaran harus lebih besar dari Rp0.');
    }
    const next = this.getSnapshot();
    const now = Date.now();
    if (input.id) {
      const idx = next.budgets.findIndex((b) => b.id === input.id);
      if (idx !== -1) {
        next.budgets[idx] = {
          ...next.budgets[idx],
          name: input.name.trim() || next.budgets[idx].name,
          categoryId: input.categoryId,
          periodType: input.periodType,
          limitAmount: limit,
          startDateMillis: input.startDateMillis ?? null,
          endDateMillis: input.endDateMillis ?? null,
          warningThresholds: input.warningThresholds ?? next.budgets[idx].warningThresholds,
          updatedAt: now,
        };
        return this.commit(next);
      }
    }

    next.budgets.push({
      id: uid('bgt'),
      name: input.name.trim() || 'Anggaran Baru',
      categoryId: input.categoryId,
      periodType: input.periodType,
      limitAmount: limit,
      startDateMillis: input.startDateMillis ?? null,
      endDateMillis: input.endDateMillis ?? null,
      warningThresholds: input.warningThresholds ?? next.settings.budgetWarningThresholds,
      isActive: true,
      createdAt: now,
      updatedAt: now,
    });
    return this.commit(next);
  }

  async deleteBudget(budgetId: string): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    next.budgets = next.budgets.filter((b) => b.id !== budgetId);
    return this.commit(next);
  }

  async createSavingsGoal(input: {
    name: string;
    category: SavingsGoal['category'];
    targetAmount: number;
    linkedAccountId: string | null;
    targetDateMillis?: number | null;
    isVirtualAllocation: boolean;
    notes?: string;
    color?: string;
  }): Promise<FinoraSnapshot> {
    const target = Math.trunc(input.targetAmount);
    if (target <= 0) throw new Error('Target tabungan harus lebih dari Rp0.');
    const next = this.getSnapshot();
    const now = Date.now();
    next.savingsGoals.push({
      id: uid('goal'),
      name: input.name.trim(),
      category: input.category,
      targetAmount: target,
      currentAmount: 0,
      linkedAccountId: input.linkedAccountId,
      targetDateMillis: input.targetDateMillis ?? null,
      isVirtualAllocation: input.isVirtualAllocation,
      notes: (input.notes ?? '').trim(),
      color: input.color ?? '#10B981',
      isCompleted: false,
      createdAt: now,
      updatedAt: now,
    });
    return this.commit(next);
  }

  async contributeOrWithdrawSavings(input: {
    goalId: string;
    kind: 'CONTRIBUTION' | 'WITHDRAWAL';
    mode: 'VIRTUAL' | 'TRANSFER';
    amount: number;
    sourceAccountId: string | null;
    destinationAccountId: string | null;
    notes?: string;
  }): Promise<FinoraSnapshot> {
    const amt = Math.trunc(input.amount);
    if (amt <= 0) throw new Error('Nominal tabungan harus lebih dari Rp0.');
    const next = this.getSnapshot();
    const goalIdx = next.savingsGoals.findIndex((g) => g.id === input.goalId);
    if (goalIdx === -1) throw new Error('Target tabungan tidak ditemukan.');
    const goal = next.savingsGoals[goalIdx];

    if (input.kind === 'WITHDRAWAL' && amt > goal.currentAmount) {
      throw new Error('Nominal penarikan melebihi dana terkumpul pada target tabungan.');
    }

    const now = Date.now();
    let txId: string | null = null;

    if (input.mode === 'TRANSFER') {
      if (!input.sourceAccountId || !input.destinationAccountId) {
        throw new Error('Pemindahan dana tabungan memerlukan akun sumber dan akun tujuan.');
      }
      if (input.sourceAccountId === input.destinationAccountId) {
        throw new Error('Akun sumber dan tujuan tidak boleh sama.');
      }
      const srcAcc = next.accounts.find((a) => a.id === input.sourceAccountId);
      if (!srcAcc) throw new Error('Akun sumber tidak ditemukan.');
      if (!srcAcc.allowOverdraft) {
        const bal = computeAccountBalanceFromLedger(srcAcc.id, next.ledgerEntries);
        if (bal - amt < 0) {
          throw new Error(`Saldo akun "${srcAcc.name}" tidak mencukupi.`);
        }
      }
      txId = uid('tx');
      const tx: Transaction = {
        id: txId,
        type: 'SAVINGS_TRANSFER',
        status: 'POSTED',
        amount: amt,
        accountId: input.sourceAccountId,
        destinationAccountId: input.destinationAccountId,
        categoryId: null,
        subcategoryId: null,
        debtId: null,
        savingsGoalId: goal.id,
        sourceName: goal.name,
        description:
          input.kind === 'CONTRIBUTION'
            ? `Setoran tabungan: ${goal.name}`
            : `Penarikan tabungan: ${goal.name}`,
        notes: (input.notes ?? '').trim(),
        dateMillis: now,
        attachmentId: null,
        recurringId: null,
        postingKey: `sav:${txId}`,
        reconciledAt: null,
        createdAt: now,
        updatedAt: now,
      };
      next.transactions.push(tx);
      next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
    } else if (input.sourceAccountId) {
      // Virtual allocation memo (zero asset double-counting, zero expense)
      txId = uid('tx');
      const tx: Transaction = {
        id: txId,
        type: 'SAVINGS_ALLOCATION',
        status: 'POSTED',
        amount: amt,
        accountId: input.sourceAccountId,
        destinationAccountId: null,
        categoryId: null,
        subcategoryId: null,
        debtId: null,
        savingsGoalId: goal.id,
        sourceName: goal.name,
        description:
          input.kind === 'CONTRIBUTION'
            ? `Alokasi virtual tabungan: ${goal.name}`
            : `Pelepasan alokasi virtual: ${goal.name}`,
        notes: (input.notes ?? '').trim(),
        dateMillis: now,
        attachmentId: null,
        recurringId: null,
        postingKey: `savv:${txId}`,
        reconciledAt: null,
        createdAt: now,
        updatedAt: now,
      };
      next.transactions.push(tx);
      next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
    }

    const updatedCurrent =
      input.kind === 'CONTRIBUTION' ? goal.currentAmount + amt : goal.currentAmount - amt;

    next.savingsGoals[goalIdx] = {
      ...goal,
      currentAmount: updatedCurrent,
      isCompleted: updatedCurrent >= goal.targetAmount,
      updatedAt: now,
    };

    const contribution: SavingsContribution = {
      id: uid('sc'),
      goalId: goal.id,
      transactionId: txId,
      kind: input.kind,
      mode: input.mode,
      amount: amt,
      sourceAccountId: input.sourceAccountId,
      destinationAccountId: input.destinationAccountId,
      notes: (input.notes ?? '').trim(),
      dateMillis: now,
      createdAt: now,
    };
    next.savingsContributions.unshift(contribution);
    return this.commit(next);
  }

  async createDebtOrReceivable(input: {
    direction: Debt['direction'];
    counterpartyName: string;
    counterpartyContact?: string;
    principalAmount: number;
    annualInterestRateBps?: number;
    minimumMonthlyPayment?: number;
    payoffPriorityOrder?: number;
    accountId: string;
    dueDateMillis?: number | null;
    installmentCount?: number | null;
    notes?: string;
  }): Promise<FinoraSnapshot> {
    const principal = Math.trunc(input.principalAmount);
    if (principal <= 0) throw new Error('Pokok utang/piutang harus lebih dari Rp0.');
    const next = this.getSnapshot();
    const acc = next.accounts.find((a) => a.id === input.accountId);
    if (!acc) throw new Error('Akun kas/bank tidak ditemukan.');

    if (input.direction === 'LENT' && !acc.allowOverdraft) {
      const bal = computeAccountBalanceFromLedger(acc.id, next.ledgerEntries);
      if (bal - principal < 0) {
        throw new Error(`Saldo akun "${acc.name}" tidak mencukupi untuk memberikan pinjaman.`);
      }
    }

    const now = Date.now();
    const debtId = uid('debt');
    const debt: Debt = {
      id: debtId,
      direction: input.direction,
      counterpartyName: input.counterpartyName.trim(),
      counterpartyContact: (input.counterpartyContact ?? '').trim(),
      principalAmount: principal,
      paidPrincipalAmount: 0,
      interestPaidOrReceived: 0,
      annualInterestRateBps: Math.max(0, Math.trunc(input.annualInterestRateBps ?? 0)),
      minimumMonthlyPayment: input.minimumMonthlyPayment
        ? Math.max(1, Math.trunc(input.minimumMonthlyPayment))
        : undefined,
      payoffPriorityOrder: input.payoffPriorityOrder ?? next.debts.length + 1,
      accountId: input.accountId,
      dueDateMillis: input.dueDateMillis ?? null,
      installmentCount: input.installmentCount ?? null,
      notes: (input.notes ?? '').trim(),
      isSettled: false,
      createdAt: now,
      updatedAt: now,
    };

    const tx: Transaction = {
      id: uid('tx'),
      type: input.direction === 'BORROWED' ? 'DEBT_BORROW' : 'DEBT_LEND',
      status: 'POSTED',
      amount: principal,
      accountId: input.accountId,
      destinationAccountId: null,
      categoryId: null,
      subcategoryId: null,
      debtId,
      savingsGoalId: null,
      sourceName: debt.counterpartyName,
      description:
        input.direction === 'BORROWED'
          ? `Pinjaman diterima dari ${debt.counterpartyName}`
          : `Piutang diberikan ke ${debt.counterpartyName}`,
      notes: debt.notes,
      dateMillis: now,
      attachmentId: null,
      recurringId: null,
      postingKey: `debt-init:${debtId}`,
      reconciledAt: null,
      createdAt: now,
      updatedAt: now,
    };

    next.debts.unshift(debt);
    next.transactions.push(tx);
    next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));

    if (input.dueDateMillis) {
      next.reminders.push({
        id: uid('rem'),
        title:
          input.direction === 'BORROWED'
            ? `Jatuh Tempo Utang: ${debt.counterpartyName}`
            : `Tagih Piutang: ${debt.counterpartyName}`,
        kind: 'DEBT',
        dueDateMillis: input.dueDateMillis,
        amount: principal,
        relatedId: debtId,
        isCompleted: false,
        isEnabled: true,
        createdAt: now,
      });
    }

    return this.commit(next);
  }

  async recordDebtPayment(input: {
    debtId: string;
    principalAmount: number;
    interestAmount: number;
    accountId: string;
    notes?: string;
  }): Promise<FinoraSnapshot> {
    const principal = Math.trunc(input.principalAmount);
    const interest = Math.trunc(input.interestAmount);
    if (principal < 0 || interest < 0 || principal + interest <= 0) {
      throw new Error('Nominal pembayaran pokok atau bunga tidak valid.');
    }

    const next = this.getSnapshot();
    const debtIdx = next.debts.findIndex((d) => d.id === input.debtId);
    if (debtIdx === -1) throw new Error('Catatan utang/piutang tidak ditemukan.');
    const debt = next.debts[debtIdx];
    const remaining = debt.principalAmount - debt.paidPrincipalAmount;
    if (principal > remaining) {
      throw new Error(`Pembayaran pokok melebihi sisa pokok (Rp${remaining.toLocaleString('id-ID')}).`);
    }

    const acc = next.accounts.find((a) => a.id === input.accountId);
    if (!acc) throw new Error('Akun tidak ditemukan.');

    if (debt.direction === 'BORROWED' && !acc.allowOverdraft) {
      const bal = computeAccountBalanceFromLedger(acc.id, next.ledgerEntries);
      if (bal - (principal + interest) < 0) {
        throw new Error(`Saldo akun "${acc.name}" tidak mencukupi untuk cicilan ini.`);
      }
    }

    const now = Date.now();
    let principalTxId: string | null = null;
    let interestTxId: string | null = null;

    if (principal > 0) {
      principalTxId = uid('tx');
      const txP: Transaction = {
        id: principalTxId,
        type: debt.direction === 'BORROWED' ? 'DEBT_REPAY_PRINCIPAL' : 'RECEIVABLE_REPAY_PRINCIPAL',
        status: 'POSTED',
        amount: principal,
        accountId: input.accountId,
        destinationAccountId: null,
        categoryId: null,
        subcategoryId: null,
        debtId: debt.id,
        savingsGoalId: null,
        sourceName: debt.counterpartyName,
        description:
          debt.direction === 'BORROWED'
            ? `Pelunasan pokok utang: ${debt.counterpartyName}`
            : `Penerimaan pokok piutang: ${debt.counterpartyName}`,
        notes: (input.notes ?? '').trim(),
        dateMillis: now,
        attachmentId: null,
        recurringId: null,
        postingKey: `dp:${principalTxId}`,
        reconciledAt: null,
        createdAt: now,
        updatedAt: now,
      };
      next.transactions.push(txP);
      next.ledgerEntries.push(...buildLedgerEntriesForTransaction(txP));
    }

    if (interest > 0) {
      interestTxId = uid('tx');
      const txI: Transaction = {
        id: interestTxId,
        type:
          debt.direction === 'BORROWED' ? 'DEBT_INTEREST_PAID' : 'RECEIVABLE_INTEREST_RECEIVED',
        status: 'POSTED',
        amount: interest,
        accountId: input.accountId,
        destinationAccountId: null,
        categoryId: debt.direction === 'BORROWED' ? 'cat-exp-bills' : 'cat-inc-investment',
        subcategoryId: null,
        debtId: debt.id,
        savingsGoalId: null,
        sourceName: debt.counterpartyName,
        description:
          debt.direction === 'BORROWED'
            ? `Bunga utang: ${debt.counterpartyName}`
            : `Bunga piutang: ${debt.counterpartyName}`,
        notes: (input.notes ?? '').trim(),
        dateMillis: now,
        attachmentId: null,
        recurringId: null,
        postingKey: `di:${interestTxId}`,
        reconciledAt: null,
        createdAt: now,
        updatedAt: now,
      };
      next.transactions.push(txI);
      next.ledgerEntries.push(...buildLedgerEntriesForTransaction(txI));
    }

    const newPaid = debt.paidPrincipalAmount + principal;
    next.debts[debtIdx] = {
      ...debt,
      paidPrincipalAmount: newPaid,
      interestPaidOrReceived: debt.interestPaidOrReceived + interest,
      isSettled: newPaid >= debt.principalAmount,
      updatedAt: now,
    };

    const payment: DebtPayment = {
      id: uid('dp'),
      debtId: debt.id,
      principalAmount: principal,
      interestAmount: interest,
      accountId: input.accountId,
      principalTransactionId: principalTxId,
      interestTransactionId: interestTxId,
      notes: (input.notes ?? '').trim(),
      dateMillis: now,
      createdAt: now,
    };
    next.debtPayments.unshift(payment);
    return this.commit(next);
  }

  async createRecurringTransaction(input: {
    title: string;
    type: RecurringTransaction['type'];
    amount: number;
    accountId: string;
    destinationAccountId?: string | null;
    categoryId?: string | null;
    frequency: RecurringTransaction['frequency'];
    customIntervalDays?: number | null;
    nextRunMillis: number;
    notes?: string;
  }): Promise<FinoraSnapshot> {
    const amt = Math.trunc(input.amount);
    if (amt <= 0) throw new Error('Nominal jadwal berulang harus lebih dari Rp0.');
    const next = this.getSnapshot();
    next.recurringTransactions.unshift({
      id: uid('rec'),
      title: input.title.trim(),
      type: input.type,
      amount: amt,
      accountId: input.accountId,
      destinationAccountId: input.destinationAccountId ?? null,
      categoryId: input.categoryId ?? null,
      frequency: input.frequency,
      customIntervalDays: input.customIntervalDays ?? null,
      nextRunMillis: input.nextRunMillis,
      lastRunPeriodKey: null,
      isActive: true,
      notes: (input.notes ?? '').trim(),
      createdAt: Date.now(),
    });
    return this.commit(next);
  }

  async toggleRecurringActive(recurringId: string): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const rec = next.recurringTransactions.find((r) => r.id === recurringId);
    if (!rec) throw new Error('Jadwal berulang tidak ditemukan.');
    rec.isActive = !rec.isActive;
    return this.commit(next);
  }

  async processDueRecurringTransactions(nowMillis = Date.now()): Promise<number> {
    const next = this.getSnapshot();
    let postedCount = 0;

    for (const rec of next.recurringTransactions) {
      if (!rec.isActive) continue;
      let guard = 0;
      while (rec.nextRunMillis <= nowMillis && guard < 12) {
        guard += 1;
        const periodKey = computeRecurringPeriodKey(rec.nextRunMillis, rec.frequency);
        const postingKey = `rec:${rec.id}:${periodKey}`;
        const alreadyExists =
          rec.lastRunPeriodKey === periodKey ||
          next.transactions.some((t) => isActiveTransaction(t) && t.postingKey === postingKey);

        if (!alreadyExists) {
          const tx: Transaction = {
            id: uid('tx'),
            type: rec.type,
            status: 'POSTED',
            amount: rec.amount,
            accountId: rec.accountId,
            destinationAccountId: rec.destinationAccountId,
            categoryId: rec.categoryId,
            subcategoryId: null,
            debtId: null,
            savingsGoalId: null,
            sourceName: 'Jadwal Berulang',
            description: rec.title,
            notes: rec.notes,
            dateMillis: rec.nextRunMillis,
            attachmentId: null,
            recurringId: rec.id,
            postingKey,
            reconciledAt: null,
            createdAt: nowMillis,
            updatedAt: nowMillis,
          };
          next.transactions.push(tx);
          next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
          rec.lastRunPeriodKey = periodKey;
          postedCount += 1;
        }
        rec.nextRunMillis = computeNextRecurringMillis(
          rec.nextRunMillis,
          rec.frequency,
          rec.customIntervalDays,
        );
      }
    }

    if (postedCount > 0) {
      await this.commit(next);
    }
    return postedCount;
  }

  async createReminder(input: {
    title: string;
    kind: Reminder['kind'];
    dueDateMillis: number;
    amount?: number | null;
  }): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    next.reminders.unshift({
      id: uid('rem'),
      title: input.title.trim(),
      kind: input.kind,
      dueDateMillis: input.dueDateMillis,
      amount: input.amount ?? null,
      relatedId: null,
      isCompleted: false,
      isEnabled: true,
      createdAt: Date.now(),
    });
    return this.commit(next);
  }

  async toggleReminderCompleted(reminderId: string): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const r = next.reminders.find((item) => item.id === reminderId);
    if (!r) throw new Error('Pengingat tidak ditemukan.');
    r.isCompleted = !r.isCompleted;
    return this.commit(next);
  }

  // ========================================================================
  // M16: SUBSCRIPTION & BILL MANAGER
  // ========================================================================

  async createSubscriptionBill(input: {
    name: string;
    kind: SubscriptionBill['kind'];
    amount: number;
    cycle: SubscriptionBill['cycle'];
    customIntervalDays?: number | null;
    accountId: string;
    categoryId?: string | null;
    nextDueMillis: number;
    reminderDaysBefore?: number;
    isAutoReminderEnabled?: boolean;
    notes?: string;
  }): Promise<{ snapshot: FinoraSnapshot; subscription: SubscriptionBill }> {
    const amt = Math.trunc(input.amount);
    if (!Number.isSafeInteger(amt) || amt <= 0) {
      throw new Error('Nominal tagihan/langganan harus lebih dari Rp0.');
    }
    const name = input.name.trim();
    if (!name) throw new Error('Nama tagihan/langganan wajib diisi.');
    const next = this.getSnapshot();
    if (!next.accounts.some((a) => a.id === input.accountId)) {
      throw new Error('Akun pembayaran tidak ditemukan.');
    }

    const now = Date.now();
    const sub: SubscriptionBill = {
      id: uid('sub'),
      name,
      kind: input.kind,
      amount: amt,
      cycle: input.cycle,
      customIntervalDays: input.customIntervalDays ?? null,
      accountId: input.accountId,
      categoryId: input.categoryId ?? 'cat-exp-bills',
      nextDueMillis: input.nextDueMillis,
      reminderDaysBefore: Math.max(0, Math.trunc(input.reminderDaysBefore ?? 3)),
      lastPaidCycleKey: null,
      isAutoReminderEnabled: input.isAutoReminderEnabled ?? true,
      isActive: true,
      notes: (input.notes ?? '').trim(),
      createdAt: now,
      updatedAt: now,
    };
    next.subscriptions.unshift(sub);
    const committed = await this.commit(next);
    return { snapshot: committed, subscription: sub };
  }

  async updateSubscriptionBill(
    subscriptionId: string,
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
    priceChangeReason = 'Penyesuaian tarif langganan',
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const idx = next.subscriptions.findIndex((s) => s.id === subscriptionId);
    if (idx === -1) throw new Error('Tagihan/langganan tidak ditemukan.');
    const prev = next.subscriptions[idx];
    const now = Date.now();

    if (patch.amount !== undefined) {
      const nextAmt = Math.trunc(patch.amount);
      if (!Number.isSafeInteger(nextAmt) || nextAmt <= 0) {
        throw new Error('Nominal baru harus lebih besar dari Rp0.');
      }
      if (nextAmt !== prev.amount) {
        next.subscriptionHistory.unshift({
          id: uid('subh'),
          subscriptionId: prev.id,
          oldAmount: prev.amount,
          newAmount: nextAmt,
          effectiveAt: now,
          reason: priceChangeReason.trim() || 'Perubahan tarif',
        });
      }
      patch = { ...patch, amount: nextAmt };
    }

    next.subscriptions[idx] = {
      ...prev,
      ...patch,
      updatedAt: now,
    };
    return this.commit(next);
  }

  /**
   * Marks current billing cycle as paid atomically, creating a linked EXPENSE transaction
   * and preventing duplicate payment for the same cycleKey.
   */
  async markSubscriptionPaid(
    subscriptionId: string,
    options: {
      accountId?: string;
      paidAtMillis?: number;
      fromNotificationAction?: boolean;
    } = {},
  ): Promise<{ snapshot: FinoraSnapshot; transaction: Transaction }> {
    const next = this.getSnapshot();
    const idx = next.subscriptions.findIndex((s) => s.id === subscriptionId);
    if (idx === -1) throw new Error('Tagihan/langganan tidak ditemukan.');
    const sub = next.subscriptions[idx];
    const cycleKey = computeSubscriptionCycleKey(sub.nextDueMillis, sub.cycle);
    const postingKey = `sub:${sub.id}:${cycleKey}`;

    if (
      sub.lastPaidCycleKey === cycleKey ||
      next.transactions.some((t) => isActiveTransaction(t) && t.postingKey === postingKey)
    ) {
      throw new Error(`Tagihan "${sub.name}" untuk siklus ${cycleKey} sudah dibayar.`);
    }

    const accountId = options.accountId ?? sub.accountId;
    const acc = next.accounts.find((a) => a.id === accountId);
    if (!acc) throw new Error('Akun pembayaran tidak ditemukan.');

    if (!acc.allowOverdraft) {
      const bal = computeAccountBalanceFromLedger(acc.id, next.ledgerEntries);
      if (bal - sub.amount < 0) {
        throw new Error(
          `Saldo akun "${acc.name}" tidak mencukupi untuk membayar "${sub.name}".`,
        );
      }
    }

    const now = options.paidAtMillis ?? Date.now();
    const txId = uid('tx');
    const tx: Transaction = {
      id: txId,
      type: 'EXPENSE',
      status: 'POSTED',
      amount: sub.amount,
      accountId,
      destinationAccountId: null,
      categoryId: sub.categoryId ?? 'cat-exp-bills',
      subcategoryId: null,
      debtId: null,
      savingsGoalId: null,
      subscriptionBillId: sub.id,
      sourceName: sub.name,
      description: `Pembayaran ${sub.name} (${cycleKey})`,
      notes: sub.notes,
      dateMillis: now,
      attachmentId: null,
      recurringId: null,
      postingKey,
      reconciledAt: null,
      createdAt: now,
      updatedAt: now,
    };

    next.transactions.push(tx);
    next.ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));

    const payRec: SubscriptionPaymentRecord = {
      id: uid('subp'),
      subscriptionId: sub.id,
      cycleKey,
      amount: sub.amount,
      transactionId: txId,
      accountId,
      paidAt: now,
    };
    next.subscriptionPayments.unshift(payRec);

    next.subscriptions[idx] = {
      ...sub,
      lastPaidCycleKey: cycleKey,
      nextDueMillis: computeNextSubscriptionDueMillis(
        sub.nextDueMillis,
        sub.cycle,
        sub.customIntervalDays,
      ),
      updatedAt: now,
    };

    this.pushAudit(
      next,
      options.fromNotificationAction ? 'NOTIFICATION_ACTION' : 'SUBSCRIPTION_PAY',
      sub.id,
      `Bayar tagihan ${sub.name} siklus ${cycleKey} (${sub.amount})`,
    );

    const committed = await this.commit(next);
    return { snapshot: committed, transaction: tx };
  }

  async snoozeNotificationTarget(
    targetKind: 'SUBSCRIPTION' | 'REMINDER',
    targetId: string,
    snoozeHours = 24,
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const delta = Math.max(1, snoozeHours) * 3600 * 1000;
    if (targetKind === 'SUBSCRIPTION') {
      const sub = next.subscriptions.find((s) => s.id === targetId);
      if (!sub) throw new Error('Tagihan tidak ditemukan.');
      sub.nextDueMillis += delta;
      sub.updatedAt = Date.now();
      this.pushAudit(next, 'NOTIFICATION_ACTION', targetId, `Tunda pengingat ${sub.name} ${snoozeHours} jam`);
    } else {
      const rem = next.reminders.find((r) => r.id === targetId);
      if (!rem) throw new Error('Pengingat tidak ditemukan.');
      rem.dueDateMillis += delta;
      this.pushAudit(next, 'NOTIFICATION_ACTION', targetId, `Tunda pengingat ${rem.title} ${snoozeHours} jam`);
    }
    return this.commit(next);
  }

  // ========================================================================
  // M17: CALENDAR CUSTOM EVENTS
  // ========================================================================

  async createCalendarCustomEvent(input: {
    title: string;
    dateMillis: number;
    amount?: number | null;
    kind: CalendarCustomEvent['kind'];
    notes?: string;
  }): Promise<FinoraSnapshot> {
    const title = input.title.trim();
    if (!title) throw new Error('Judul agenda kalender wajib diisi.');
    const next = this.getSnapshot();
    next.calendarEvents.unshift({
      id: uid('cal'),
      title,
      dateMillis: input.dateMillis,
      amount: input.amount ? Math.trunc(input.amount) : null,
      kind: input.kind,
      notes: (input.notes ?? '').trim(),
      isCompleted: false,
      createdAt: Date.now(),
    });
    return this.commit(next);
  }

  async toggleCalendarCustomEvent(eventId: string): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const ev = next.calendarEvents.find((c) => c.id === eventId);
    if (!ev) throw new Error('Agenda kalender tidak ditemukan.');
    ev.isCompleted = !ev.isCompleted;
    return this.commit(next);
  }

  // ========================================================================
  // M18: EMERGENCY FUND CONFIGURATION
  // ========================================================================

  async updateEmergencyFundConfig(
    patch: Partial<Omit<EmergencyFundConfig, 'updatedAt'>>,
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    next.emergencyFundConfig = {
      ...next.emergencyFundConfig,
      ...patch,
      targetMonths:
        patch.targetMonths !== undefined
          ? Math.max(1, Math.min(36, Math.trunc(patch.targetMonths)))
          : next.emergencyFundConfig.targetMonths,
      updatedAt: Date.now(),
    };
    return this.commit(next);
  }

  // ========================================================================
  // M20: NET WORTH SNAPSHOTS
  // ========================================================================

  async captureNetWorthSnapshot(nowMillis = Date.now()): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const pos = computeFinancialPosition(next);
    const periodKey = getMonthPeriodKey(nowMillis);
    const snap: NetWorthSnapshot = {
      id: uid('nw'),
      periodKey,
      timestamp: nowMillis,
      totalCash: pos.totalOwnedAccountBalances,
      totalReceivables: pos.totalReceivables,
      totalAssets: pos.totalAssets,
      totalLiabilities: pos.totalLiabilities,
      netWorth: pos.netWorth,
      kind: 'ACTUAL',
      isStale: false,
    };

    const existingIdx = next.netWorthSnapshots.findIndex((s) => s.periodKey === periodKey);
    if (existingIdx !== -1) {
      next.netWorthSnapshots[existingIdx] = snap;
    } else {
      next.netWorthSnapshots.push(snap);
    }
    this.pushAudit(next, 'NET_WORTH_SNAPSHOT', snap.id, `Catat snapshot kekayaan bersih ${periodKey}`);
    return this.commit(next);
  }

  // ========================================================================
  // M21: DEBT PAYOFF METADATA
  // ========================================================================

  async updateDebtPayoffMetadata(
    debtId: string,
    patch: {
      annualInterestRateBps?: number;
      minimumMonthlyPayment?: number;
      payoffPriorityOrder?: number;
    },
  ): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    const debt = next.debts.find((d) => d.id === debtId);
    if (!debt) throw new Error('Catatan utang tidak ditemukan.');
    if (patch.annualInterestRateBps !== undefined) {
      debt.annualInterestRateBps = Math.max(0, Math.trunc(patch.annualInterestRateBps));
    }
    if (patch.minimumMonthlyPayment !== undefined) {
      debt.minimumMonthlyPayment = Math.max(0, Math.trunc(patch.minimumMonthlyPayment));
    }
    if (patch.payoffPriorityOrder !== undefined) {
      debt.payoffPriorityOrder = Math.max(1, Math.trunc(patch.payoffPriorityOrder));
    }
    debt.updatedAt = Date.now();
    return this.commit(next);
  }

  async loadDemoData(): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    // Clean any previous demo records first without touching real user records
    this.stripDemoRecords(next);
    const demo = createDemoBundle();
    next.accounts.push(...demo.accounts);
    next.transactions.push(...demo.transactions);
    next.ledgerEntries.push(...demo.ledgerEntries);
    next.budgets.push(...demo.budgets);
    next.savingsGoals.push(...demo.savingsGoals);
    next.savingsContributions.push(...demo.savingsContributions);
    next.debts.push(...demo.debts);
    next.debtPayments.push(...demo.debtPayments);
    next.recurringTransactions.push(...demo.recurringTransactions);
    next.reminders.push(...demo.reminders);
    next.subscriptions.push(...demo.subscriptions);
    next.calendarEvents.push(...demo.calendarEvents);
    next.netWorthSnapshots.push(...demo.netWorthSnapshots);
    if (!next.settings.defaultAccountId && demo.accounts[0]) {
      next.settings.defaultAccountId = demo.accounts[0].id;
    }
    next.settings.demoDataActive = true;
    this.pushAudit(next, 'DEMO_LOAD', 'demo', 'Data demo Indonesia dimuat secara terisolasi.');
    return this.commit(next);
  }

  async clearDemoData(): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    this.stripDemoRecords(next);
    next.settings.demoDataActive = false;
    if (
      next.settings.defaultAccountId &&
      !next.accounts.some((a) => a.id === next.settings.defaultAccountId)
    ) {
      next.settings.defaultAccountId = next.accounts[0]?.id ?? null;
    }
    this.pushAudit(next, 'DEMO_CLEAR', 'demo', 'Seluruh data demo dihapus tanpa memengaruhi data asli.');
    return this.commit(next);
  }

  private stripDemoRecords(draft: FinoraSnapshot) {
    draft.accounts = draft.accounts.filter((a) => !a.isDemo);
    const demoTxIds = new Set(draft.transactions.filter((t) => t.isDemo).map((t) => t.id));
    draft.transactions = draft.transactions.filter((t) => !t.isDemo);
    draft.ledgerEntries = draft.ledgerEntries.filter((le) => !demoTxIds.has(le.transactionId));
    draft.budgets = draft.budgets.filter((b) => !b.isDemo);
    draft.savingsGoals = draft.savingsGoals.filter((g) => !g.isDemo);
    draft.savingsContributions = draft.savingsContributions.filter((c) => !c.isDemo);
    draft.debts = draft.debts.filter((d) => !d.isDemo);
    draft.debtPayments = draft.debtPayments.filter((p) => !p.isDemo);
    draft.recurringTransactions = draft.recurringTransactions.filter((r) => !r.isDemo);
    draft.reminders = draft.reminders.filter((r) => !r.isDemo);
    draft.subscriptions = draft.subscriptions.filter((s) => !s.isDemo);
    draft.subscriptionPayments = draft.subscriptionPayments.filter((p) => !p.isDemo);
    draft.calendarEvents = draft.calendarEvents.filter((c) => !c.isDemo);
    draft.netWorthSnapshots = draft.netWorthSnapshots.filter((n) => !n.isDemo);
  }

  async addBackupMetadata(meta: BackupMetadata): Promise<FinoraSnapshot> {
    const next = this.getSnapshot();
    next.backupMetadata.unshift(meta);
    this.pushAudit(next, 'BACKUP_EXPORT', meta.id, `Cadangan ${meta.fileName} (${meta.status})`);
    return this.commit(next);
  }

  /**
   * Restores a pre-validated snapshot atomically, preserving backup log history.
   */
  async restoreValidatedSnapshot(
    validatedSnapshot: FinoraSnapshot,
    sourceFileName: string,
    checksumSha256: string,
  ): Promise<FinoraSnapshot> {
    const previousBackupHistory = this.snapshot.backupMetadata;
    const restored = this.migrateSnapshotIfNeeded(validatedSnapshot);
    restored.backupMetadata = [
      {
        id: uid('bkp'),
        fileName: sourceFileName,
        createdAt: Date.now(),
        encrypted: false,
        checksumSha256,
        schemaVersion: restored.settings.schemaVersion,
        recordCount: restored.transactions.length + restored.accounts.length,
        status: 'RESTORED',
        notes: 'Pemulihan tervalidasi berhasil',
      },
      ...previousBackupHistory,
    ];
    this.pushAudit(restored, 'BACKUP_RESTORE', sourceFileName, 'Basis data dipulihkan dari cadangan tervalidasi.');
    return this.commit(restored);
  }

  async resetAllLocalData(): Promise<FinoraSnapshot> {
    const empty = createEmptySnapshot();
    return this.commit(empty);
  }
}
