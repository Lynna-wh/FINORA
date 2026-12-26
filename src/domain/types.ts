export type AccountType = 'CASH' | 'BANK' | 'EWALLET' | 'SAVINGS' | 'CUSTOM';

export type TransactionType =
  | 'OPENING_BALANCE'
  | 'INCOME'
  | 'EXPENSE'
  | 'REFUND'
  | 'TRANSFER'
  | 'DEBT_BORROW'
  | 'DEBT_REPAY_PRINCIPAL'
  | 'DEBT_INTEREST_PAID'
  | 'DEBT_LEND'
  | 'RECEIVABLE_REPAY_PRINCIPAL'
  | 'RECEIVABLE_INTEREST_RECEIVED'
  | 'SAVINGS_ALLOCATION'
  | 'SAVINGS_TRANSFER'
  | 'RECONCILIATION_ADJUSTMENT';

export type TransactionStatus = 'POSTED' | 'EDITED' | 'REVERSED' | 'VOIDED' | 'RECONCILED';

export type LedgerSide = 'DEBIT' | 'CREDIT';

export type LedgerAccountKind =
  | 'ASSET_CASH'
  | 'ASSET_RECEIVABLE'
  | 'LIABILITY_DEBT'
  | 'EQUITY_OPENING'
  | 'EQUITY_RECONCILIATION'
  | 'REVENUE_INCOME'
  | 'EXPENSE_OUTFLOW'
  | 'VIRTUAL_SAVINGS_MEMO';

export type CategoryKind = 'INCOME' | 'EXPENSE';

export type BudgetPeriodType = 'WEEKLY' | 'MONTHLY' | 'CUSTOM';

export type DebtDirection = 'BORROWED' | 'LENT';

export type RecurrenceFrequency = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'QUARTERLY' | 'YEARLY' | 'CUSTOM';

export type SubscriptionCycle = 'WEEKLY' | 'MONTHLY' | 'QUARTERLY' | 'YEARLY' | 'CUSTOM';

export type SubscriptionKind =
  | 'SUBSCRIPTION'
  | 'UTILITY'
  | 'RENT'
  | 'INSTALLMENT'
  | 'INSURANCE'
  | 'OTHER';

export type DebtPayoffStrategy = 'SNOWBALL' | 'AVALANCHE' | 'CUSTOM';

export type ThemeMode = 'dark' | 'light' | 'system';

export type DateFormatOption = 'DD MMM YYYY' | 'DD/MM/YYYY' | 'YYYY-MM-DD';

export type PeriodPreset =
  | 'TODAY'
  | 'WEEK'
  | 'MONTH'
  | 'QUARTER'
  | 'HALF_YEAR'
  | 'YEAR'
  | 'LIFETIME'
  | 'CUSTOM';

export type ModuleStatus =
  | 'Implemented and verified'
  | 'Implemented but not fully verified'
  | 'Partially implemented'
  | 'Not implemented'
  | 'Blocked by a documented technical limitation';

export interface Account {
  id: string;
  name: string;
  type: AccountType;
  openingBalance: number; // integer IDR
  cachedBalance: number; // integer IDR verified against ledger
  currency: string;
  description: string;
  icon: string;
  color: string;
  isActive: boolean;
  isArchived: boolean;
  allowOverdraft: boolean;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface Category {
  id: string;
  name: string;
  kind: CategoryKind;
  parentId: string | null;
  icon: string;
  color: string;
  isDefault: boolean;
  isArchived: boolean;
  createdAt: number;
}

export interface Transaction {
  id: string;
  type: TransactionType;
  status: TransactionStatus;
  amount: number; // positive integer IDR (for RECONCILIATION_ADJUSTMENT, direction uses adjustmentSign)
  adjustmentSign?: 1 | -1;
  accountId: string;
  destinationAccountId: string | null;
  categoryId: string | null;
  subcategoryId: string | null;
  debtId: string | null;
  savingsGoalId: string | null;
  parentTransactionId?: string | null; // For REFUND linked to original expense
  subscriptionBillId?: string | null; // For M16 linked bill payments
  sourceName: string;
  description: string;
  notes: string;
  dateMillis: number;
  attachmentId: string | null;
  recurringId: string | null;
  postingKey: string;
  reconciledAt: number | null;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface LedgerEntry {
  id: string;
  transactionId: string;
  postingKey: string;
  side: LedgerSide;
  kind: LedgerAccountKind;
  accountId: string | null;
  debtId: string | null;
  savingsGoalId: string | null;
  categoryId: string | null;
  amount: number; // positive integer IDR
  dateMillis: number;
  isReversed: boolean;
  reversedByTxId: string | null;
  createdAt: number;
}

export interface Budget {
  id: string;
  name: string;
  categoryId: string | null; // null = overall budget
  periodType: BudgetPeriodType;
  limitAmount: number; // integer IDR
  startDateMillis: number | null;
  endDateMillis: number | null;
  warningThresholds: number[]; // e.g., [75, 90, 100]
  isActive: boolean;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface BudgetPeriod {
  id: string;
  budgetId: string;
  periodKey: string; // e.g., "2026-11"
  limitAmount: number;
  spentAmount: number;
  updatedAt: number;
}

export interface SavingsGoal {
  id: string;
  name: string;
  category: 'EMERGENCY' | 'VACATION' | 'PURCHASE' | 'EDUCATION' | 'CUSTOM';
  targetAmount: number;
  currentAmount: number;
  linkedAccountId: string | null;
  targetDateMillis: number | null;
  isVirtualAllocation: boolean;
  notes: string;
  color: string;
  isCompleted: boolean;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface SavingsContribution {
  id: string;
  goalId: string;
  transactionId: string | null;
  kind: 'CONTRIBUTION' | 'WITHDRAWAL';
  mode: 'VIRTUAL' | 'TRANSFER';
  amount: number;
  sourceAccountId: string | null;
  destinationAccountId: string | null;
  notes: string;
  dateMillis: number;
  isDemo?: boolean;
  createdAt: number;
}

export interface Debt {
  id: string;
  direction: DebtDirection;
  counterpartyName: string;
  counterpartyContact: string;
  principalAmount: number;
  paidPrincipalAmount: number;
  interestPaidOrReceived: number;
  annualInterestRateBps?: number; // e.g. 1200 = 12% per annum (integer basis points)
  minimumMonthlyPayment?: number; // optional scheduled monthly payment for payoff planner
  payoffPriorityOrder?: number; // custom priority order for M21
  accountId: string;
  dueDateMillis: number | null;
  installmentCount: number | null;
  notes: string;
  isSettled: boolean;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface DebtPayment {
  id: string;
  debtId: string;
  principalAmount: number;
  interestAmount: number;
  accountId: string;
  principalTransactionId: string | null;
  interestTransactionId: string | null;
  notes: string;
  dateMillis: number;
  isDemo?: boolean;
  createdAt: number;
}

export interface RecurringTransaction {
  id: string;
  title: string;
  type: 'INCOME' | 'EXPENSE' | 'TRANSFER';
  amount: number;
  accountId: string;
  destinationAccountId: string | null;
  categoryId: string | null;
  frequency: RecurrenceFrequency;
  customIntervalDays: number | null;
  nextRunMillis: number;
  lastRunPeriodKey: string | null;
  isActive: boolean;
  notes: string;
  isDemo?: boolean;
  createdAt: number;
}

export interface Reminder {
  id: string;
  title: string;
  kind: 'BILL' | 'DEBT' | 'BUDGET' | 'RECURRING' | 'SAVINGS' | 'CUSTOM';
  dueDateMillis: number;
  amount: number | null;
  relatedId: string | null;
  isCompleted: boolean;
  isEnabled: boolean;
  isDemo?: boolean;
  createdAt: number;
}

export interface Attachment {
  id: string;
  transactionId: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  dataUrl: string; // local Data URL stored offline
  createdAt: number;
}

export interface AppSettings {
  id: 'singleton';
  hasCompletedOnboarding: boolean;
  language: 'id';
  currency: 'IDR';
  timezone: 'Asia/Jakarta';
  themeMode: ThemeMode;
  dateFormat: DateFormatOption;
  firstDayOfWeek: 1 | 0; // 1 = Senin, 0 = Minggu
  defaultAccountId: string | null;
  hideAmounts: boolean;
  /** Legacy persisted fields retained for old IndexedDB snapshots; ignored — no in-app PIN exists. */
  pinEnabled: boolean;
  pinHash: string | null;
  pinSalt: string | null;
  pinFailedAttempts: number;
  pinLockedUntilMillis: number | null;
  biometricEnabled: boolean;
  autoLockTimeoutSec: number;
  screenshotPrivacyEnabled: boolean;
  notificationsEnabled: boolean;
  budgetWarningThresholds: number[];
  scheduledBackupEnabled: boolean;
  scheduledBackupFrequencyDays: number;
  lastScheduledBackupAt: number | null;
  demoDataActive: boolean;
  schemaVersion: number;
}

export interface BackupMetadata {
  id: string;
  fileName: string;
  createdAt: number;
  encrypted: boolean;
  checksumSha256: string;
  schemaVersion: number;
  recordCount: number;
  status: 'SUCCESS' | 'RESTORED' | 'FAILED' | 'PERMISSION_REVOKED';
  notes: string;
}

export interface SubscriptionBill {
  id: string;
  name: string;
  kind: SubscriptionKind;
  amount: number; // integer IDR
  cycle: SubscriptionCycle;
  customIntervalDays: number | null;
  accountId: string;
  categoryId: string | null;
  nextDueMillis: number;
  reminderDaysBefore: number;
  lastPaidCycleKey: string | null;
  isAutoReminderEnabled: boolean;
  isActive: boolean;
  notes: string;
  isDemo?: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface SubscriptionPriceHistory {
  id: string;
  subscriptionId: string;
  oldAmount: number;
  newAmount: number;
  effectiveAt: number;
  reason: string;
}

export interface SubscriptionPaymentRecord {
  id: string;
  subscriptionId: string;
  cycleKey: string;
  amount: number;
  transactionId: string;
  accountId: string;
  paidAt: number;
  isDemo?: boolean;
}

export interface CalendarCustomEvent {
  id: string;
  title: string;
  dateMillis: number;
  amount: number | null;
  kind: 'INCOME_EXPECTED' | 'BILL_PLAN' | 'NOTE';
  notes: string;
  isCompleted: boolean;
  isDemo?: boolean;
  createdAt: number;
}

export interface EmergencyFundConfig {
  targetMonths: number; // 3, 6, 9, 12, or custom
  essentialCategoryIds: string[];
  linkedGoalId: string | null;
  monthlyTargetContribution: number | null;
  updatedAt: number;
}

export interface NetWorthSnapshot {
  id: string;
  periodKey: string; // e.g., "2026-11"
  timestamp: number;
  totalCash: number;
  totalReceivables: number;
  totalAssets: number;
  totalLiabilities: number;
  netWorth: number;
  kind: 'ACTUAL' | 'RECONSTRUCTED_ESTIMATE';
  isStale: boolean;
  isDemo?: boolean;
}

export interface AuditLog {
  id: string;
  action:
    | 'TX_CREATE'
    | 'TX_EDIT_REVERSAL'
    | 'TX_DELETE'
    | 'TX_RECONCILE'
    | 'TX_REFUND'
    | 'SUBSCRIPTION_PAY'
    | 'NET_WORTH_SNAPSHOT'
    | 'NOTIFICATION_ACTION'
    | 'RECONCILIATION_RUN'
    | 'RECONCILIATION_ADJUST'
    | 'BACKUP_EXPORT'
    | 'BACKUP_RESTORE'
    | 'PIN_CHANGE'
    | 'PIN_LOCKOUT'
    | 'DEMO_LOAD'
    | 'DEMO_CLEAR';
  entityId: string;
  summary: string;
  timestamp: number;
}

export interface FinoraSnapshot {
  accounts: Account[];
  categories: Category[];
  transactions: Transaction[];
  ledgerEntries: LedgerEntry[];
  budgets: Budget[];
  budgetPeriods: BudgetPeriod[];
  savingsGoals: SavingsGoal[];
  savingsContributions: SavingsContribution[];
  debts: Debt[];
  debtPayments: DebtPayment[];
  recurringTransactions: RecurringTransaction[];
  reminders: Reminder[];
  attachments: Attachment[];
  subscriptions: SubscriptionBill[];
  subscriptionHistory: SubscriptionPriceHistory[];
  subscriptionPayments: SubscriptionPaymentRecord[];
  calendarEvents: CalendarCustomEvent[];
  emergencyFundConfig: EmergencyFundConfig;
  netWorthSnapshots: NetWorthSnapshot[];
  settings: AppSettings;
  backupMetadata: BackupMetadata[];
  auditLogs: AuditLog[];
}

export interface PeriodRange {
  startMillis: number;
  endMillis: number;
  label: string;
}

export interface ReconciliationIssue {
  id: string;
  severity: 'HIGH' | 'MEDIUM' | 'LOW';
  code:
    | 'ACCOUNT_BALANCE_MISMATCH'
    | 'ORPHANED_LEDGER_ENTRY'
    | 'UNBALANCED_TRANSACTION_LEDGER'
    | 'DUPLICATE_POSTING_KEY'
    | 'INVALID_ACCOUNT_LINK'
    | 'MISSING_LEDGER_ENTRIES';
  entityId: string;
  description: string;
  expectedValue?: number;
  actualValue?: number;
}

export interface ReconciliationReport {
  checkedAt: number;
  isHealthy: boolean;
  totalAccountsChecked: number;
  totalTransactionsChecked: number;
  totalLedgerEntriesChecked: number;
  issues: ReconciliationIssue[];
}
