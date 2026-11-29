import type {
  Account,
  AppSettings,
  Budget,
  CalendarCustomEvent,
  Category,
  Debt,
  DebtPayment,
  EmergencyFundConfig,
  FinoraSnapshot,
  NetWorthSnapshot,
  RecurringTransaction,
  Reminder,
  SavingsGoal,
  SubscriptionBill,
} from './types';
import { getCurrentJakartaYearMonth, getMonthPeriodKey, getPreviousMonthYear, jakartaDateEndMillis, jakartaDateStartMillis } from './formatters';
import { buildLedgerEntriesForTransaction } from './financialEngine';

export function createDefaultSettings(): AppSettings {
  return {
    id: 'singleton',
    hasCompletedOnboarding: false,
    language: 'id',
    currency: 'IDR',
    timezone: 'Asia/Jakarta',
    themeMode: 'dark',
    dateFormat: 'DD MMM YYYY',
    firstDayOfWeek: 1,
    defaultAccountId: null,
    hideAmounts: false,
    pinEnabled: false,
    pinHash: null,
    pinSalt: null,
    pinFailedAttempts: 0,
    pinLockedUntilMillis: null,
    biometricEnabled: false,
    autoLockTimeoutSec: 60,
    screenshotPrivacyEnabled: true,
    notificationsEnabled: true,
    budgetWarningThresholds: [75, 90, 100],
    scheduledBackupEnabled: false,
    scheduledBackupFrequencyDays: 7,
    lastScheduledBackupAt: null,
    demoDataActive: false,
    schemaVersion: 3,
  };
}

export function createDefaultEmergencyFundConfig(now = Date.now()): EmergencyFundConfig {
  return {
    targetMonths: 6,
    essentialCategoryIds: [
      'cat-exp-food',
      'cat-exp-groceries',
      'cat-exp-transport',
      'cat-exp-housing',
      'cat-exp-health',
      'cat-exp-bills',
      'cat-exp-communication',
    ],
    linkedGoalId: null,
    monthlyTargetContribution: null,
    updatedAt: now,
  };
}

export function createDefaultCategories(now = Date.now()): Category[] {
  const income: Array<[string, string, string, string]> = [
    ['cat-inc-salary', 'Gaji', 'Briefcase', '#10B981'],
    ['cat-inc-business', 'Bisnis', 'Store', '#38BDF8'],
    ['cat-inc-freelance', 'Freelance', 'Laptop', '#8B5CF6'],
    ['cat-inc-investment', 'Investasi', 'TrendingUp', '#F59E0B'],
    ['cat-inc-gift', 'Hadiah', 'Gift', '#EC4899'],
    ['cat-inc-other', 'Pemasukan Lainnya', 'PlusCircle', '#64748B'],
  ];

  const expense: Array<[string, string, string, string]> = [
    ['cat-exp-food', 'Makanan', 'Utensils', '#F43F5E'],
    ['cat-exp-groceries', 'Belanja Harian', 'ShoppingBag', '#FB923C'],
    ['cat-exp-transport', 'Transportasi', 'Car', '#38BDF8'],
    ['cat-exp-housing', 'Perumahan', 'Home', '#7C5CFF'],
    ['cat-exp-shopping', 'Belanja', 'Tag', '#EC4899'],
    ['cat-exp-entertainment', 'Hiburan', 'Film', '#A855F7'],
    ['cat-exp-health', 'Kesehatan', 'HeartPulse', '#10B981'],
    ['cat-exp-education', 'Pendidikan', 'GraduationCap', '#0EA5E9'],
    ['cat-exp-communication', 'Komunikasi', 'Smartphone', '#6366F1'],
    ['cat-exp-bills', 'Tagihan & Utilitas', 'Zap', '#F59E0B'],
    ['cat-exp-personal', 'Perawatan Diri', 'Sparkles', '#14B8A6'],
    ['cat-exp-other', 'Pengeluaran Lainnya', 'MoreHorizontal', '#64748B'],
  ];

  const subcategories: Array<[string, string, string, string, string]> = [
    ['sub-exp-coffee', 'Kopi & Minuman', 'cat-exp-food', 'Coffee', '#F43F5E'],
    ['sub-exp-dining', 'Makan di Luar', 'cat-exp-food', 'UtensilsCrossed', '#F43F5E'],
    ['sub-exp-fuel', 'BBM & Parkir', 'cat-exp-transport', 'Fuel', '#38BDF8'],
    ['sub-exp-commute', 'Transportasi Umum', 'cat-exp-transport', 'Train', '#38BDF8'],
    ['sub-exp-electric', 'Listrik & Air', 'cat-exp-bills', 'Zap', '#F59E0B'],
    ['sub-exp-internet', 'Internet & Pulsa', 'cat-exp-communication', 'Wifi', '#6366F1'],
  ];

  return [
    ...income.map(([id, name, icon, color]) => ({
      id,
      name,
      kind: 'INCOME' as const,
      parentId: null,
      icon,
      color,
      isDefault: true,
      isArchived: false,
      createdAt: now,
    })),
    ...expense.map(([id, name, icon, color]) => ({
      id,
      name,
      kind: 'EXPENSE' as const,
      parentId: null,
      icon,
      color,
      isDefault: true,
      isArchived: false,
      createdAt: now,
    })),
    ...subcategories.map(([id, name, parentId, icon, color]) => ({
      id,
      name,
      kind: 'EXPENSE' as const,
      parentId,
      icon,
      color,
      isDefault: true,
      isArchived: false,
      createdAt: now,
    })),
  ];
}

export function createEmptySnapshot(now = Date.now()): FinoraSnapshot {
  return {
    accounts: [],
    categories: createDefaultCategories(now),
    transactions: [],
    ledgerEntries: [],
    budgets: [],
    budgetPeriods: [],
    savingsGoals: [],
    savingsContributions: [],
    debts: [],
    debtPayments: [],
    recurringTransactions: [],
    reminders: [],
    attachments: [],
    subscriptions: [],
    subscriptionHistory: [],
    subscriptionPayments: [],
    calendarEvents: [],
    emergencyFundConfig: createDefaultEmergencyFundConfig(now),
    netWorthSnapshots: [],
    settings: createDefaultSettings(),
    backupMetadata: [],
    auditLogs: [],
  };
}

/**
 * Generates an optional, clearly tagged (isDemo: true) Indonesian dataset
 * where every balance and transaction follows the double-entry ledger engine.
 */
export function createDemoBundle(now = Date.now()): {
  accounts: Account[];
  transactions: FinoraSnapshot['transactions'];
  ledgerEntries: FinoraSnapshot['ledgerEntries'];
  budgets: Budget[];
  savingsGoals: SavingsGoal[];
  savingsContributions: FinoraSnapshot['savingsContributions'];
  debts: Debt[];
  debtPayments: FinoraSnapshot['debtPayments'];
  recurringTransactions: RecurringTransaction[];
  reminders: Reminder[];
  subscriptions: SubscriptionBill[];
  calendarEvents: CalendarCustomEvent[];
  netWorthSnapshots: NetWorthSnapshot[];
} {
  const { year, month } = getCurrentJakartaYearMonth(now);
  const prevMonth = month === 1 ? 12 : month - 1;
  const prevYear = month === 1 ? year - 1 : year;

  const d = (y: number, m: number, day: number, hour = 10) =>
    jakartaDateStartMillis(y, m, day) + hour * 3600 * 1000;

  const accounts: Account[] = [
    {
      id: 'demo-acc-bca',
      name: 'Bank BCA Utama',
      type: 'BANK',
      openingBalance: 12_500_000,
      cachedBalance: 12_500_000,
      currency: 'IDR',
      description: 'Rekening gaji & operasional bulanan',
      icon: 'Landmark',
      color: '#7C5CFF',
      isActive: true,
      isArchived: false,
      allowOverdraft: false,
      isDemo: true,
      createdAt: d(prevYear, prevMonth, 1, 8),
      updatedAt: now,
    },
    {
      id: 'demo-acc-cash',
      name: 'Dompet Tunai',
      type: 'CASH',
      openingBalance: 850_000,
      cachedBalance: 850_000,
      currency: 'IDR',
      description: 'Uang tunai harian',
      icon: 'Wallet',
      color: '#10B981',
      isActive: true,
      isArchived: false,
      allowOverdraft: false,
      isDemo: true,
      createdAt: d(prevYear, prevMonth, 1, 8),
      updatedAt: now,
    },
    {
      id: 'demo-acc-gopay',
      name: 'GoPay',
      type: 'EWALLET',
      openingBalance: 650_000,
      cachedBalance: 650_000,
      currency: 'IDR',
      description: 'E-wallet transportasi & pesan antar',
      icon: 'Smartphone',
      color: '#38BDF8',
      isActive: true,
      isArchived: false,
      allowOverdraft: false,
      isDemo: true,
      createdAt: d(prevYear, prevMonth, 1, 8),
      updatedAt: now,
    },
    {
      id: 'demo-acc-savings',
      name: 'Tabungan Mandiri',
      type: 'SAVINGS',
      openingBalance: 18_000_000,
      cachedBalance: 18_000_000,
      currency: 'IDR',
      description: 'Simpanan jangka menengah',
      icon: 'PiggyBank',
      color: '#F59E0B',
      isActive: true,
      isArchived: false,
      allowOverdraft: false,
      isDemo: true,
      createdAt: d(prevYear, prevMonth, 1, 8),
      updatedAt: now,
    },
  ];

  const transactions: FinoraSnapshot['transactions'] = [];
  const ledgerEntries: FinoraSnapshot['ledgerEntries'] = [];

  const pushTx = (tx: FinoraSnapshot['transactions'][number]) => {
    transactions.push(tx);
    ledgerEntries.push(...buildLedgerEntriesForTransaction(tx));
  };

  for (const acc of accounts) {
    pushTx({
      id: `demo-tx-open-${acc.id}`,
      type: 'OPENING_BALANCE',
      status: 'POSTED',
      amount: acc.openingBalance,
      accountId: acc.id,
      destinationAccountId: null,
      categoryId: null,
      subcategoryId: null,
      debtId: null,
      savingsGoalId: null,
      sourceName: 'Saldo Awal',
      description: `Saldo awal ${acc.name}`,
      notes: 'Saldo pembukaan akun demo',
      dateMillis: acc.createdAt,
      attachmentId: null,
      recurringId: null,
      postingKey: `open:${acc.id}`,
      reconciledAt: null,
      isDemo: true,
      createdAt: acc.createdAt,
      updatedAt: acc.createdAt,
    });
  }

  const txSeeds: Array<{
    id: string;
    type: FinoraSnapshot['transactions'][number]['type'];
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
    dateMillis: number;
  }> = [
    // Previous month for realistic comparisons
    {
      id: 'demo-tx-prev-salary',
      type: 'INCOME',
      amount: 14_500_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-inc-salary',
      sourceName: 'PT Nusantara Digital',
      description: 'Gaji Bulanan',
      dateMillis: d(prevYear, prevMonth, 25, 9),
    },
    {
      id: 'demo-tx-prev-rent',
      type: 'EXPENSE',
      amount: 2_800_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-housing',
      description: 'Sewa Apartemen',
      dateMillis: d(prevYear, prevMonth, 2, 10),
    },
    {
      id: 'demo-tx-prev-groceries',
      type: 'EXPENSE',
      amount: 1_450_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-groceries',
      description: 'Belanja Bulanan Supermarket',
      dateMillis: d(prevYear, prevMonth, 8, 17),
    },
    {
      id: 'demo-tx-prev-food',
      type: 'EXPENSE',
      amount: 1_120_000,
      accountId: 'demo-acc-gopay',
      categoryId: 'cat-exp-food',
      description: 'Makan Siang & Kopi',
      dateMillis: d(prevYear, prevMonth, 14, 13),
    },
    {
      id: 'demo-tx-prev-transport',
      type: 'EXPENSE',
      amount: 640_000,
      accountId: 'demo-acc-gopay',
      categoryId: 'cat-exp-transport',
      description: 'KRL & Ojek Online',
      dateMillis: d(prevYear, prevMonth, 18, 8),
    },
    {
      id: 'demo-tx-prev-bills',
      type: 'EXPENSE',
      amount: 790_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-bills',
      description: 'Listrik, Air & Internet',
      dateMillis: d(prevYear, prevMonth, 20, 11),
    },

    // Current month
    {
      id: 'demo-tx-cur-salary',
      type: 'INCOME',
      amount: 15_000_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-inc-salary',
      sourceName: 'PT Nusantara Digital',
      description: 'Gaji Bulan Berjalan',
      dateMillis: d(year, month, 1, 9),
    },
    {
      id: 'demo-tx-cur-freelance',
      type: 'INCOME',
      amount: 3_250_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-inc-freelance',
      sourceName: 'Klien Desain UI',
      description: 'Proyek Audit Aplikasi',
      dateMillis: d(year, month, 6, 15),
    },
    {
      id: 'demo-tx-cur-invest',
      type: 'INCOME',
      amount: 420_000,
      accountId: 'demo-acc-savings',
      categoryId: 'cat-inc-investment',
      sourceName: 'Reksa Dana Pasar Uang',
      description: 'Imbal Hasil Bulanan',
      dateMillis: d(year, month, 10, 10),
    },
    {
      id: 'demo-tx-cur-transfer-gopay',
      type: 'TRANSFER',
      amount: 1_500_000,
      accountId: 'demo-acc-bca',
      destinationAccountId: 'demo-acc-gopay',
      description: 'Isi Saldo GoPay',
      notes: 'Anggaran transportasi & makan',
      dateMillis: d(year, month, 2, 11),
    },
    {
      id: 'demo-tx-cur-transfer-savings',
      type: 'SAVINGS_TRANSFER',
      amount: 3_000_000,
      accountId: 'demo-acc-bca',
      destinationAccountId: 'demo-acc-savings',
      savingsGoalId: 'demo-goal-emergency',
      description: 'Setoran Dana Darurat',
      dateMillis: d(year, month, 3, 9),
    },
    {
      id: 'demo-tx-cur-housing',
      type: 'EXPENSE',
      amount: 2_800_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-housing',
      description: 'Sewa Tempat Tinggal',
      dateMillis: d(year, month, 2, 10),
    },
    {
      id: 'demo-tx-cur-groceries',
      type: 'EXPENSE',
      amount: 1_350_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-groceries',
      description: 'Belanja Dapur & Kebutuhan Pokok',
      dateMillis: d(year, month, 5, 18),
    },
    {
      id: 'demo-tx-cur-food',
      type: 'EXPENSE',
      amount: 875_000,
      accountId: 'demo-acc-gopay',
      categoryId: 'cat-exp-food',
      subcategoryId: 'sub-exp-dining',
      description: 'Makan Siang & Kopi Mingguan',
      dateMillis: d(year, month, 9, 13),
    },
    {
      id: 'demo-tx-cur-health',
      type: 'EXPENSE',
      amount: 450_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-health',
      description: 'Pemeriksaan Gigi & Vitamin',
      dateMillis: d(year, month, 11, 16),
    },
    {
      id: 'demo-tx-cur-transport',
      type: 'EXPENSE',
      amount: 520_000,
      accountId: 'demo-acc-gopay',
      categoryId: 'cat-exp-transport',
      subcategoryId: 'sub-exp-commute',
      description: 'Transportasi Kerja',
      dateMillis: d(year, month, 12, 8),
    },
    {
      id: 'demo-tx-cur-bills',
      type: 'EXPENSE',
      amount: 760_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-bills',
      subcategoryId: 'sub-exp-electric',
      description: 'Token Listrik & Fiber Internet',
      dateMillis: d(year, month, 14, 11),
    },
    {
      id: 'demo-tx-cur-cash-food',
      type: 'EXPENSE',
      amount: 185_000,
      accountId: 'demo-acc-cash',
      categoryId: 'cat-exp-food',
      description: 'Makan Malam Pasar Tradisional',
      dateMillis: d(year, month, 15, 19),
    },
    // Debt & Receivable sample entries
    {
      id: 'demo-tx-debt-borrow',
      type: 'DEBT_BORROW',
      amount: 2_000_000,
      accountId: 'demo-acc-bca',
      debtId: 'demo-debt-1',
      description: 'Pinjaman Koperasi Kantor',
      notes: 'Pokok pinjaman tanpa memengaruhi pemasukan',
      dateMillis: d(prevYear, prevMonth, 12, 10),
    },
    {
      id: 'demo-tx-debt-repay-principal',
      type: 'DEBT_REPAY_PRINCIPAL',
      amount: 500_000,
      accountId: 'demo-acc-bca',
      debtId: 'demo-debt-1',
      description: 'Cicilan Pokok Koperasi #1',
      dateMillis: d(year, month, 7, 10),
    },
    {
      id: 'demo-tx-debt-repay-interest',
      type: 'DEBT_INTEREST_PAID',
      amount: 25_000,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-bills',
      debtId: 'demo-debt-1',
      description: 'Bunga Cicilan Koperasi #1',
      dateMillis: d(year, month, 7, 10),
    },
    {
      id: 'demo-tx-receivable-lend',
      type: 'DEBT_LEND',
      amount: 1_000_000,
      accountId: 'demo-acc-bca',
      debtId: 'demo-debt-2',
      description: 'Pinjaman Talangan ke Rekan (Rama)',
      dateMillis: d(year, month, 4, 14),
    },
  ];

  for (const seed of txSeeds) {
    pushTx({
      id: seed.id,
      type: seed.type,
      status: 'POSTED',
      amount: seed.amount,
      accountId: seed.accountId,
      destinationAccountId: seed.destinationAccountId ?? null,
      categoryId: seed.categoryId ?? null,
      subcategoryId: seed.subcategoryId ?? null,
      debtId: seed.debtId ?? null,
      savingsGoalId: seed.savingsGoalId ?? null,
      sourceName: seed.sourceName ?? '',
      description: seed.description,
      notes: seed.notes ?? '',
      dateMillis: seed.dateMillis,
      attachmentId: null,
      recurringId: null,
      postingKey: `demo:${seed.id}`,
      reconciledAt: null,
      isDemo: true,
      createdAt: seed.dateMillis,
      updatedAt: seed.dateMillis,
    });
  }

  // Recompute exact cached balances from ledger
  for (const acc of accounts) {
    let bal = 0;
    for (const le of ledgerEntries) {
      if (le.kind === 'ASSET_CASH' && le.accountId === acc.id && !le.isReversed) {
        bal += le.side === 'DEBIT' ? le.amount : -le.amount;
      }
    }
    acc.cachedBalance = bal;
  }

  const budgets: Budget[] = [
    {
      id: 'demo-bgt-overall',
      name: 'Batas Pengeluaran Bulanan',
      categoryId: null,
      periodType: 'MONTHLY',
      limitAmount: 9_000_000,
      startDateMillis: null,
      endDateMillis: null,
      warningThresholds: [75, 90, 100],
      isActive: true,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-bgt-food',
      name: 'Anggaran Makanan',
      categoryId: 'cat-exp-food',
      periodType: 'MONTHLY',
      limitAmount: 1_500_000,
      startDateMillis: null,
      endDateMillis: null,
      warningThresholds: [75, 90, 100],
      isActive: true,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-bgt-groceries',
      name: 'Anggaran Belanja Harian',
      categoryId: 'cat-exp-groceries',
      periodType: 'MONTHLY',
      limitAmount: 1_800_000,
      startDateMillis: null,
      endDateMillis: null,
      warningThresholds: [75, 90, 100],
      isActive: true,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-bgt-transport',
      name: 'Anggaran Transportasi',
      categoryId: 'cat-exp-transport',
      periodType: 'MONTHLY',
      limitAmount: 900_000,
      startDateMillis: null,
      endDateMillis: null,
      warningThresholds: [75, 90, 100],
      isActive: true,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
  ];

  const savingsGoals: SavingsGoal[] = [
    {
      id: 'demo-goal-emergency',
      name: 'Dana Darurat 6 Bulan',
      category: 'EMERGENCY',
      targetAmount: 30_000_000,
      currentAmount: 21_000_000,
      linkedAccountId: 'demo-acc-savings',
      targetDateMillis: d(year + 1, 6, 30),
      isVirtualAllocation: false,
      notes: 'Disimpan di rekening Tabungan Mandiri',
      color: '#10B981',
      isCompleted: false,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-goal-laptop',
      name: 'Upgrade Perangkat Kerja',
      category: 'PURCHASE',
      targetAmount: 15_000_000,
      currentAmount: 4_500_000,
      linkedAccountId: 'demo-acc-bca',
      targetDateMillis: d(year + 1, 3, 15),
      isVirtualAllocation: true,
      notes: 'Alokasi virtual dari saldo BCA (tidak dihitung ganda sebagai aset)',
      color: '#7C5CFF',
      isCompleted: false,
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
  ];

  const savingsContributions: FinoraSnapshot['savingsContributions'] = [
    {
      id: 'demo-sc-1',
      goalId: 'demo-goal-emergency',
      transactionId: 'demo-tx-cur-transfer-savings',
      kind: 'CONTRIBUTION',
      mode: 'TRANSFER',
      amount: 3_000_000,
      sourceAccountId: 'demo-acc-bca',
      destinationAccountId: 'demo-acc-savings',
      notes: 'Setoran bulanan dana darurat',
      dateMillis: d(year, month, 3, 9),
      isDemo: true,
      createdAt: d(year, month, 3, 9),
    },
    {
      id: 'demo-sc-2',
      goalId: 'demo-goal-laptop',
      transactionId: null,
      kind: 'CONTRIBUTION',
      mode: 'VIRTUAL',
      amount: 4_500_000,
      sourceAccountId: 'demo-acc-bca',
      destinationAccountId: null,
      notes: 'Alokasi virtual awal dari saldo BCA',
      dateMillis: d(year, month, 4, 9),
      isDemo: true,
      createdAt: d(year, month, 4, 9),
    },
  ];

  const debts: Debt[] = [
    {
      id: 'demo-debt-1',
      direction: 'BORROWED',
      counterpartyName: 'Koperasi Karyawan',
      counterpartyContact: 'Bagian Keuangan',
      principalAmount: 2_000_000,
      paidPrincipalAmount: 500_000,
      interestPaidOrReceived: 25_000,
      annualInterestRateBps: 900,
      minimumMonthlyPayment: 525_000,
      payoffPriorityOrder: 1,
      accountId: 'demo-acc-bca',
      dueDateMillis: d(year, month === 12 ? 12 : month + 1, 10),
      installmentCount: 4,
      notes: 'Cicilan 4x bulanan bunga ringan 9% p.a.',
      isSettled: false,
      isDemo: true,
      createdAt: d(prevYear, prevMonth, 12, 10),
      updatedAt: now,
    },
    {
      id: 'demo-debt-2',
      direction: 'LENT',
      counterpartyName: 'Rama Pratama',
      counterpartyContact: '0812-3456-7890',
      principalAmount: 1_000_000,
      paidPrincipalAmount: 0,
      interestPaidOrReceived: 0,
      annualInterestRateBps: 0,
      accountId: 'demo-acc-bca',
      dueDateMillis: d(year, month === 12 ? 12 : month + 1, 20),
      installmentCount: 1,
      notes: 'Dana talangan perjalanan dinas',
      isSettled: false,
      isDemo: true,
      createdAt: d(year, month, 4, 14),
      updatedAt: now,
    },
  ];

  const debtPayments: DebtPayment[] = [
    {
      id: 'demo-dp-1',
      debtId: 'demo-debt-1',
      principalAmount: 500_000,
      interestAmount: 25_000,
      accountId: 'demo-acc-bca',
      principalTransactionId: 'demo-tx-debt-repay-principal',
      interestTransactionId: 'demo-tx-debt-repay-interest',
      notes: 'Cicilan pertama',
      dateMillis: d(year, month, 7, 10),
      isDemo: true,
      createdAt: d(year, month, 7, 10),
    },
  ];

  const recurringTransactions: RecurringTransaction[] = [
    {
      id: 'demo-rec-rent',
      title: 'Sewa Tempat Tinggal',
      type: 'EXPENSE',
      amount: 2_800_000,
      accountId: 'demo-acc-bca',
      destinationAccountId: null,
      categoryId: 'cat-exp-housing',
      frequency: 'MONTHLY',
      customIntervalDays: null,
      nextRunMillis: d(year + (month === 12 ? 1 : 0), month === 12 ? 1 : month + 1, 2, 10),
      lastRunPeriodKey: `${year}-${String(month).padStart(2, '0')}`,
      isActive: true,
      notes: 'Tagihan rutin tiap tanggal 2',
      isDemo: true,
      createdAt: now,
    },
  ];

  const reminders: Reminder[] = [
    {
      id: 'demo-rem-1',
      title: 'Jatuh Tempo Cicilan Koperasi #2',
      kind: 'DEBT',
      dueDateMillis: d(year + (month === 12 ? 1 : 0), month === 12 ? 1 : month + 1, 10, 9),
      amount: 525_000,
      relatedId: 'demo-debt-1',
      isCompleted: false,
      isEnabled: true,
      isDemo: true,
      createdAt: now,
    },
    {
      id: 'demo-rem-2',
      title: 'Tagihan Listrik & Internet',
      kind: 'BILL',
      dueDateMillis: d(year + (month === 12 ? 1 : 0), month === 12 ? 1 : month + 1, 14, 9),
      amount: 760_000,
      relatedId: null,
      isCompleted: false,
      isEnabled: true,
      isDemo: true,
      createdAt: now,
    },
  ];

  const nextM = month === 12 ? 1 : month + 1;
  const nextY = month === 12 ? year + 1 : year;

  const subscriptions: SubscriptionBill[] = [
    {
      id: 'demo-sub-internet',
      name: 'Internet Fiber Rumah',
      kind: 'UTILITY',
      amount: 395_000,
      cycle: 'MONTHLY',
      customIntervalDays: null,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-communication',
      nextDueMillis: d(nextY, nextM, 14, 9),
      reminderDaysBefore: 3,
      lastPaidCycleKey: null,
      isAutoReminderEnabled: true,
      isActive: true,
      notes: 'Tagihan rutin internet rumah',
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-sub-electric',
      name: 'Listrik PLN Pascabayar',
      kind: 'UTILITY',
      amount: 465_000,
      cycle: 'MONTHLY',
      customIntervalDays: null,
      accountId: 'demo-acc-bca',
      categoryId: 'cat-exp-bills',
      nextDueMillis: d(year, month, 24, 9),
      reminderDaysBefore: 3,
      lastPaidCycleKey: null,
      isAutoReminderEnabled: true,
      isActive: true,
      notes: 'Tagihan listrik bulanan',
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: 'demo-sub-cloud',
      name: 'Penyimpanan Cloud & Musik',
      kind: 'SUBSCRIPTION',
      amount: 129_000,
      cycle: 'MONTHLY',
      customIntervalDays: null,
      accountId: 'demo-acc-gopay',
      categoryId: 'cat-exp-entertainment',
      nextDueMillis: d(nextY, nextM, 5, 9),
      reminderDaysBefore: 2,
      lastPaidCycleKey: null,
      isAutoReminderEnabled: true,
      isActive: true,
      notes: 'Langganan bulanan paket keluarga',
      isDemo: true,
      createdAt: now,
      updatedAt: now,
    },
  ];

  const calendarEvents: CalendarCustomEvent[] = [
    {
      id: 'demo-cal-bonus',
      title: 'Estimasi Pencairan Bonus Proyek',
      dateMillis: d(nextY, nextM, 18, 10),
      amount: 2_500_000,
      kind: 'INCOME_EXPECTED',
      notes: 'Rencana termin akhir klien',
      isCompleted: false,
      isDemo: true,
      createdAt: now,
    },
  ];

  const prevYm = getPreviousMonthYear(year, month);
  const prevEnd = jakartaDateEndMillis(
    prevYm.year,
    prevYm.month,
    new Date(Date.UTC(prevYm.year, prevYm.month, 0)).getUTCDate(),
  );
  const netWorthSnapshots: NetWorthSnapshot[] = [
    {
      id: 'demo-nw-prev',
      periodKey: getMonthPeriodKey(prevEnd),
      timestamp: prevEnd,
      totalCash: 39_700_000,
      totalReceivables: 0,
      totalAssets: 39_700_000,
      totalLiabilities: 2_000_000,
      netWorth: 37_700_000,
      kind: 'RECONSTRUCTED_ESTIMATE',
      isStale: false,
      isDemo: true,
    },
  ];

  return {
    accounts,
    transactions,
    ledgerEntries,
    budgets,
    savingsGoals,
    savingsContributions,
    debts,
    debtPayments,
    recurringTransactions,
    reminders,
    subscriptions,
    calendarEvents,
    netWorthSnapshots,
  };
}
