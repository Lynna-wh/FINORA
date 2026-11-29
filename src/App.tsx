import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  BarChart3,
  Calendar,
  Home,
  Landmark,
  Lock,
  PieChart,
  PiggyBank,
  Receipt,
  Repeat,
  Scale,
  Search,
  Shield,
  Smartphone,
  User,
} from 'lucide-react';
import type { FinoraSnapshot, Transaction } from './domain/types';
import { FinoraRepository } from './data/database';
import { downloadAndroidSourceZip } from './io/androidZipExporter';
import {
  FloatingBottomNavigation,
  QuickActionButton,
  type NavTab,
} from './components/DesignSystem';
import { GlobalSearchModal } from './components/GlobalSearchModal';
import { OnboardingFlow } from './screens/OnboardingFlow';
import { PinLockScreen } from './screens/PinLockScreen';
import { QuickActionModal } from './screens/QuickActionModal';
import { HomeScreen } from './screens/HomeScreen';
import { TransactionsScreen } from './screens/TransactionsScreen';
import { BudgetScreen } from './screens/BudgetScreen';
import { ReportsScreen } from './screens/ReportsScreen';
import { AccountsScreen } from './screens/AccountsScreen';
import { SavingsScreen } from './screens/SavingsScreen';
import { DebtScreen } from './screens/DebtScreen';
import { ProfileSettingsScreen } from './screens/ProfileSettingsScreen';
import { SubscriptionsScreen } from './screens/SubscriptionsScreen';
import { CalendarScreen } from './screens/CalendarScreen';
import { PlanningScreen } from './screens/PlanningScreen';
import { WidgetsNotificationsSimulatorScreen } from './screens/WidgetsNotificationsSimulatorScreen';

export default function App() {
  const repoRef = useRef<FinoraRepository | null>(null);
  if (!repoRef.current) {
    repoRef.current = new FinoraRepository();
  }
  const repo = repoRef.current;

  const [snapshot, setSnapshot] = useState<FinoraSnapshot | null>(null);
  const [activeTab, setActiveTab] = useState<NavTab>('home');
  const [showQuickModal, setShowQuickModal] = useState(false);
  const [showGlobalSearch, setShowGlobalSearch] = useState(false);
  const [editingTx, setEditingTx] = useState<Transaction | null>(null);
  const [isLocked, setIsLocked] = useState(false);

  useEffect(() => {
    let mounted = true;
    const unsub = repo.subscribe((next) => {
      if (mounted) setSnapshot(next);
    });
    repo.init().then((initial) => {
      if (!mounted) return;
      setSnapshot(initial);
      if (initial.settings.pinEnabled && initial.settings.pinHash) {
        setIsLocked(true);
      }
    });
    return () => {
      mounted = false;
      unsub();
    };
  }, [repo]);

  // Apply Dark / Light / System theme class cleanly on <html>
  useEffect(() => {
    if (!snapshot) return;
    const mode = snapshot.settings.themeMode;
    const root = document.documentElement;
    const apply = (dark: boolean) => {
      if (dark) root.classList.add('dark');
      else root.classList.remove('dark');
    };

    if (mode === 'dark') {
      apply(true);
    } else if (mode === 'light') {
      apply(false);
    } else {
      const mq = window.matchMedia('(prefers-color-scheme: dark)');
      apply(mq.matches);
      const handler = (e: MediaQueryListEvent) => apply(e.matches);
      mq.addEventListener('change', handler);
      return () => mq.removeEventListener('change', handler);
    }
  }, [snapshot?.settings.themeMode]);

  // Idle auto-lock timer
  useEffect(() => {
    if (!snapshot?.settings.pinEnabled || !snapshot.settings.pinHash) return;
    const timeoutSec = snapshot.settings.autoLockTimeoutSec;
    if (timeoutSec < 0) return;

    let timer: ReturnType<typeof setTimeout> | null = null;
    const resetTimer = () => {
      if (timer) clearTimeout(timer);
      if (timeoutSec === 0) return;
      timer = setTimeout(() => setIsLocked(true), timeoutSec * 1000);
    };

    const handleVisibility = () => {
      if (document.hidden && timeoutSec === 0) {
        setIsLocked(true);
      }
    };

    resetTimer();
    const events = ['pointerdown', 'keydown', 'scroll'];
    events.forEach((ev) => window.addEventListener(ev, resetTimer, { passive: true }));
    document.addEventListener('visibilitychange', handleVisibility);
    return () => {
      if (timer) clearTimeout(timer);
      events.forEach((ev) => window.removeEventListener(ev, resetTimer));
      document.removeEventListener('visibilitychange', handleVisibility);
    };
  }, [
    snapshot?.settings.pinEnabled,
    snapshot?.settings.pinHash,
    snapshot?.settings.autoLockTimeoutSec,
  ]);

  const navItems: Array<{ id: NavTab; label: string; icon: React.ComponentType<{ className?: string }> }> =
    useMemo(
      () => [
        { id: 'home', label: 'Beranda', icon: Home },
        { id: 'transactions', label: 'Transaksi', icon: Receipt },
        { id: 'budget', label: 'Anggaran', icon: PieChart },
        { id: 'reports', label: 'Laporan', icon: BarChart3 },
        { id: 'accounts', label: 'Dompet & Akun', icon: Landmark },
        { id: 'savings', label: 'Tabungan', icon: PiggyBank },
        { id: 'debts', label: 'Utang & Pelunasan', icon: Scale },
        { id: 'subscriptions', label: 'Langganan & Tagihan', icon: Repeat },
        { id: 'calendar', label: 'Kalender Finansial', icon: Calendar },
        { id: 'planning', label: 'Dana Darurat & Forecast', icon: Shield },
        { id: 'widgets', label: 'Widget & Notifikasi', icon: Smartphone },
        { id: 'profile', label: 'Profil & Pengaturan', icon: User },
      ],
      [],
    );

  if (!snapshot) {
    return (
      <div className="min-h-screen bg-[var(--bg-canvas)] flex items-center justify-center p-6">
        <p className="text-sm font-medium text-[var(--text-muted)]">Memuat buku besar lokal FINORA...</p>
      </div>
    );
  }

  if (!snapshot.settings.hasCompletedOnboarding) {
    return (
      <OnboardingFlow
        onComplete={async (opts) => {
          if (opts.firstAccount) {
            await repo.createAccount({
              name: opts.firstAccount.name,
              type: opts.firstAccount.type,
              openingBalance: opts.firstAccount.openingBalance,
            });
          }
          if (opts.loadDemoData) {
            await repo.loadDemoData();
          }
          await repo.updateSettings({
            hasCompletedOnboarding: true,
            dateFormat: opts.dateFormat,
            pinEnabled: Boolean(opts.pinConfig),
            pinHash: opts.pinConfig?.pinHash ?? null,
            pinSalt: opts.pinConfig?.pinSalt ?? null,
          });
        }}
      />
    );
  }

  if (isLocked && snapshot.settings.pinEnabled && snapshot.settings.pinHash) {
    return (
      <PinLockScreen
        settings={snapshot.settings}
        onUnlockSuccess={async () => {
          await repo.updateSettings({ pinFailedAttempts: 0, pinLockedUntilMillis: null });
          setIsLocked(false);
        }}
        onFailedAttempt={async (attempts, lockedUntilMillis) => {
          await repo.updateSettings({
            pinFailedAttempts: attempts,
            pinLockedUntilMillis: lockedUntilMillis,
          });
        }}
        onResetAppForForgottenPin={async () => {
          await repo.resetAllLocalData();
          setIsLocked(false);
        }}
      />
    );
  }

  return (
    <div className="min-h-screen finora-ambient-bg bg-[var(--bg-canvas)] text-[var(--text-primary)] flex">
      {/* Desktop Sidebar */}
      <aside className="hidden lg:flex lg:flex-col lg:w-64 lg:shrink-0 border-r border-[var(--border-subtle)] bg-[var(--bg-surface)]/75 backdrop-blur-md p-5 justify-between sticky top-0 h-screen overflow-y-auto">
        <div className="space-y-5">
          <div className="px-2">
            <span className="font-display text-xl font-extrabold tracking-tight text-[var(--text-primary)]">
              FINORA
            </span>
          </div>

          <nav aria-label="Navigasi Utama Desktop" className="space-y-1">
            {navItems.map((item) => {
              const Icon = item.icon;
              const active = activeTab === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => setActiveTab(item.id)}
                  className={`w-full min-h-[42px] px-3 rounded-xl flex items-center gap-3 text-sm font-medium transition-colors cursor-pointer whitespace-nowrap ${
                    active
                      ? 'bg-[var(--accent-soft)] text-[var(--accent-primary)] font-semibold'
                      : 'text-[var(--text-secondary)] hover:bg-[var(--bg-surface-elevated)] hover:text-[var(--text-primary)]'
                  }`}
                >
                  <Icon className="w-4 h-4 shrink-0" />
                  <span className="truncate">{item.label}</span>
                </button>
              );
            })}
          </nav>
        </div>

        <div className="space-y-2 pt-4 border-t border-[var(--border-subtle)]">
          <QuickActionButton
            onClick={() => {
              setEditingTx(null);
              setShowQuickModal(true);
            }}
          />
          {snapshot.settings.pinEnabled && (
            <button
              type="button"
              onClick={() => setIsLocked(true)}
              className="w-full min-h-[40px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)] flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <Lock className="w-3.5 h-3.5" />
              <span>Kunci Aplikasi</span>
            </button>
          )}
        </div>
      </aside>

      {/* Main Content Area */}
      <div className="flex-1 min-w-0 flex flex-col">
        {/* Clean 3-zone Top Bar */}
        <header className="sticky top-0 z-30 h-14 px-4 sm:px-6 lg:px-8 border-b border-[var(--border-subtle)] bg-[var(--bg-surface-nav)] backdrop-blur-md flex items-center justify-between gap-4">
          <span className="font-display text-lg font-extrabold tracking-tight text-[var(--text-primary)] whitespace-nowrap shrink-0 lg:hidden">
            FINORA
          </span>

          <nav className="hidden md:flex lg:hidden items-center gap-5 text-xs font-medium text-[var(--text-secondary)]">
            {(['home', 'transactions', 'budget', 'reports', 'profile'] as const).map((tab) => (
              <button
                key={tab}
                type="button"
                onClick={() => setActiveTab(tab)}
                className={`whitespace-nowrap shrink-0 cursor-pointer ${
                  activeTab === tab ? 'text-[var(--accent-primary)] font-semibold' : ''
                }`}
              >
                {tab === 'home'
                  ? 'Beranda'
                  : tab === 'transactions'
                    ? 'Transaksi'
                    : tab === 'budget'
                      ? 'Anggaran'
                      : tab === 'reports'
                        ? 'Laporan'
                        : 'Profil'}
              </button>
            ))}
          </nav>

          <div className="hidden lg:flex items-center gap-6 text-xs font-medium text-[var(--text-secondary)]">
            <button
              type="button"
              onClick={() => setActiveTab('subscriptions')}
              className="hover:text-[var(--text-primary)] whitespace-nowrap shrink-0 cursor-pointer"
            >
              Langganan
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('calendar')}
              className="hover:text-[var(--text-primary)] whitespace-nowrap shrink-0 cursor-pointer"
            >
              Kalender
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('planning')}
              className="hover:text-[var(--text-primary)] whitespace-nowrap shrink-0 cursor-pointer"
            >
              Forecast & Darurat
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('widgets')}
              className="hover:text-[var(--text-primary)] whitespace-nowrap shrink-0 cursor-pointer"
            >
              Widget & Notifikasi
            </button>
          </div>

          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={() => setShowGlobalSearch(true)}
              aria-label="Pencarian Global"
              className="min-h-[36px] px-3 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)] text-xs font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)] flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Search className="w-3.5 h-3.5" />
              <span className="hidden sm:inline">Cari</span>
            </button>
            <button
              type="button"
              onClick={() => {
                setEditingTx(null);
                setShowQuickModal(true);
              }}
              className="min-h-[36px] px-3.5 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] text-white text-xs font-semibold whitespace-nowrap shrink-0 cursor-pointer"
            >
              + Transaksi
            </button>
          </div>
        </header>

        <main className="flex-1 w-full max-w-6xl mx-auto px-4 sm:px-6 lg:px-8 py-6 pb-28 lg:pb-10">
          {activeTab === 'home' && (
            <HomeScreen
              snapshot={snapshot}
              onNavigate={setActiveTab}
              onOpenQuickAction={() => {
                setEditingTx(null);
                setShowQuickModal(true);
              }}
              onToggleHideAmounts={() =>
                repo.updateSettings({ hideAmounts: !snapshot.settings.hideAmounts })
              }
              onLoadDemoData={async () => {
                await repo.loadDemoData();
              }}
            />
          )}

          {activeTab === 'transactions' && (
            <TransactionsScreen
              snapshot={snapshot}
              onOpenNew={() => {
                setEditingTx(null);
                setShowQuickModal(true);
              }}
              onEditTx={(tx) => {
                setEditingTx(tx);
                setShowQuickModal(true);
              }}
              onDeleteTx={async (txId, allowUnlock) => {
                await repo.deleteTransaction(txId, allowUnlock);
              }}
              onDuplicateTx={async (tx) => {
                await repo.recordTransaction({
                  type: tx.type,
                  amount: tx.amount,
                  accountId: tx.accountId,
                  destinationAccountId: tx.destinationAccountId,
                  categoryId: tx.categoryId,
                  subcategoryId: tx.subcategoryId,
                  sourceName: tx.sourceName,
                  description: `${tx.description} (Salinan)`,
                  notes: tx.notes,
                  dateMillis: Date.now(),
                });
              }}
              onToggleReconcileTx={async (txId) => {
                await repo.toggleReconciledTransaction(txId);
              }}
              onRecordRefund={async (input) => {
                await repo.recordRefund(input);
              }}
              onCreateRecurring={async (input) => {
                await repo.createRecurringTransaction(input);
              }}
              onToggleRecurring={async (id) => {
                await repo.toggleRecurringActive(id);
              }}
            />
          )}

          {activeTab === 'budget' && (
            <BudgetScreen
              snapshot={snapshot}
              onSaveBudget={async (input) => {
                await repo.saveBudget(input);
              }}
              onDeleteBudget={async (id) => {
                await repo.deleteBudget(id);
              }}
              onNavigateTransactions={() => setActiveTab('transactions')}
            />
          )}

          {activeTab === 'reports' && (
            <ReportsScreen
              snapshot={snapshot}
              onImportTransactions={async (rows) => {
                for (const row of rows) {
                  await repo.recordTransaction({
                    type: row.type,
                    amount: row.amount,
                    accountId: row.accountId,
                    categoryId: row.categoryId,
                    description: row.description,
                    notes: row.notes,
                    dateMillis: row.dateMillis,
                  });
                }
              }}
            />
          )}

          {activeTab === 'accounts' && (
            <AccountsScreen
              snapshot={snapshot}
              onCreateAccount={async (input) => {
                await repo.createAccount(input);
              }}
              onUpdateAccount={async (id, patch) => {
                await repo.updateAccount(id, patch);
              }}
              onReconcileAccount={async (id, target, note) => {
                await repo.reconcileAccountBalance(id, target, note);
              }}
              onCreateCategory={async (input) => {
                await repo.createCategory(input);
              }}
              onToggleArchiveCategory={async (id, archived) => {
                await repo.updateCategory(id, { isArchived: archived });
              }}
            />
          )}

          {activeTab === 'savings' && (
            <SavingsScreen
              snapshot={snapshot}
              onCreateGoal={async (input) => {
                await repo.createSavingsGoal(input);
              }}
              onContributeOrWithdraw={async (input) => {
                await repo.contributeOrWithdrawSavings(input);
              }}
            />
          )}

          {activeTab === 'debts' && (
            <DebtScreen
              snapshot={snapshot}
              onCreateDebt={async (input) => {
                await repo.createDebtOrReceivable(input);
              }}
              onRecordPayment={async (input) => {
                await repo.recordDebtPayment(input);
              }}
              onUpdatePayoffMetadata={async (debtId, patch) => {
                await repo.updateDebtPayoffMetadata(debtId, patch);
              }}
            />
          )}

          {activeTab === 'subscriptions' && (
            <SubscriptionsScreen
              snapshot={snapshot}
              onCreateSubscription={async (input) => {
                await repo.createSubscriptionBill(input);
              }}
              onUpdateSubscription={async (id, patch, reason) => {
                await repo.updateSubscriptionBill(id, patch, reason);
              }}
              onMarkPaid={async (id, accountId) => {
                await repo.markSubscriptionPaid(id, { accountId });
              }}
            />
          )}

          {activeTab === 'calendar' && (
            <CalendarScreen
              snapshot={snapshot}
              onCreateCustomEvent={async (input) => {
                await repo.createCalendarCustomEvent(input);
              }}
              onToggleCustomEvent={async (id) => {
                await repo.toggleCalendarCustomEvent(id);
              }}
            />
          )}

          {activeTab === 'planning' && (
            <PlanningScreen
              snapshot={snapshot}
              onUpdateEmergencyConfig={async (patch) => {
                await repo.updateEmergencyFundConfig(patch);
              }}
              onCaptureNetWorthSnapshot={async () => {
                await repo.captureNetWorthSnapshot();
              }}
            />
          )}

          {activeTab === 'widgets' && (
            <WidgetsNotificationsSimulatorScreen
              snapshot={snapshot}
              onToggleHideAmounts={() =>
                repo.updateSettings({ hideAmounts: !snapshot.settings.hideAmounts })
              }
              onOpenQuickAction={() => {
                setEditingTx(null);
                setShowQuickModal(true);
              }}
              onNavigate={setActiveTab}
              onMarkSubscriptionPaid={async (id) => {
                await repo.markSubscriptionPaid(id, { fromNotificationAction: true });
              }}
              onSnoozeNotification={async (kind, id) => {
                await repo.snoozeNotificationTarget(kind, id, 24);
              }}
            />
          )}

          {activeTab === 'profile' && (
            <ProfileSettingsScreen
              snapshot={snapshot}
              onUpdateSettings={async (patch) => {
                await repo.updateSettings(patch);
              }}
              onLoadDemoData={async () => {
                await repo.loadDemoData();
              }}
              onClearDemoData={async () => {
                await repo.clearDemoData();
              }}
              onResetAllData={async () => {
                await repo.resetAllLocalData();
              }}
              onCreateReminder={async (input) => {
                await repo.createReminder(input);
              }}
              onToggleReminder={async (id) => {
                await repo.toggleReminderCompleted(id);
              }}
              onAddBackupMetadata={async (meta) => {
                await repo.addBackupMetadata(meta);
              }}
              onRestoreSnapshot={async (snap, fileName, checksum) => {
                await repo.restoreValidatedSnapshot(snap, fileName, checksum);
              }}
              onDownloadAndroidZip={downloadAndroidSourceZip}
              onOpenWidgetsSimulator={() => setActiveTab('widgets')}
            />
          )}
        </main>
      </div>

      <FloatingBottomNavigation
        activeTab={activeTab}
        onNavigate={setActiveTab}
        onQuickAction={() => {
          setEditingTx(null);
          setShowQuickModal(true);
        }}
      />

      {showQuickModal && (
        <QuickActionModal
          snapshot={snapshot}
          editingTx={editingTx}
          onClose={() => {
            setShowQuickModal(false);
            setEditingTx(null);
          }}
          onSaveTransaction={async (input) => {
            await repo.recordTransaction(input);
          }}
          onEditTransaction={async (txId, patch, allowUnlock) => {
            await repo.editTransaction(txId, patch, allowUnlock);
          }}
          onSaveSavings={async (input) => {
            await repo.contributeOrWithdrawSavings(input);
          }}
        />
      )}

      {showGlobalSearch && (
        <GlobalSearchModal
          snapshot={snapshot}
          onClose={() => setShowGlobalSearch(false)}
          onNavigate={setActiveTab}
        />
      )}
    </div>
  );
}
