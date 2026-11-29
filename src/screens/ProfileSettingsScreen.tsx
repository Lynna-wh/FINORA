import React, { useMemo, useState } from 'react';
import {
  Bell,
  CheckCircle2,
  Download,
  Lock,
  Moon,
  RefreshCw,
  ShieldCheck,
  Smartphone,
  Sun,
  Trash2,
  Upload,
} from 'lucide-react';
import type { AppSettings, DateFormatOption, FinoraSnapshot, ThemeMode } from '../domain/types';
import { formatDateID, formatIDR, parseRupiahInput } from '../domain/formatters';
import { runReconciliationAudit } from '../domain/financialEngine';
import {
  createBackupEnvelope,
  hashPinPBKDF2,
  validateAndParseBackupEnvelope,
  type BackupValidationResult,
} from '../security/crypto';

export function ProfileSettingsScreen({
  snapshot,
  onUpdateSettings,
  onLoadDemoData,
  onClearDemoData,
  onResetAllData,
  onCreateReminder,
  onToggleReminder,
  onAddBackupMetadata,
  onRestoreSnapshot,
  onDownloadAndroidZip,
  onOpenWidgetsSimulator,
}: {
  snapshot: FinoraSnapshot;
  onUpdateSettings: (patch: Partial<AppSettings>) => Promise<void>;
  onLoadDemoData: () => Promise<void>;
  onClearDemoData: () => Promise<void>;
  onResetAllData: () => Promise<void>;
  onCreateReminder: (input: {
    title: string;
    kind: 'BILL' | 'DEBT' | 'BUDGET' | 'RECURRING' | 'SAVINGS' | 'CUSTOM';
    dueDateMillis: number;
    amount: number | null;
  }) => Promise<void>;
  onToggleReminder: (id: string) => Promise<void>;
  onAddBackupMetadata: (meta: FinoraSnapshot['backupMetadata'][number]) => Promise<void>;
  onRestoreSnapshot: (snap: FinoraSnapshot, fileName: string, checksum: string) => Promise<void>;
  onDownloadAndroidZip: () => Promise<void>;
  onOpenWidgetsSimulator?: () => void;
}) {
  const settings = snapshot.settings;

  // PIN form
  const [newPin, setNewPin] = useState('');
  const [pinMsg, setPinMsg] = useState<string | null>(null);

  // Backup & Restore state
  const [backupPassphrase, setBackupPassphrase] = useState('');
  const [restorePassphrase, setRestorePassphrase] = useState('');
  const [restoreRawJson, setRestoreRawJson] = useState<string | null>(null);
  const [restoreFileName, setRestoreFileName] = useState('');
  const [validationResult, setValidationResult] = useState<BackupValidationResult | null>(null);
  const [backupMsg, setBackupMsg] = useState<string | null>(null);

  // Reminders state
  const [remTitle, setRemTitle] = useState('');
  const [remAmountRaw, setRemAmountRaw] = useState('');
  const [remDate, setRemDate] = useState('');

  // Android ZIP download state
  const [zipLoading, setZipLoading] = useState(false);

  const reconReport = useMemo(() => runReconciliationAudit(snapshot), [snapshot]);

  const handleSavePin = async (e: React.FormEvent) => {
    e.preventDefault();
    setPinMsg(null);
    if (!/^\d{6}$/.test(newPin)) {
      setPinMsg('PIN harus terdiri dari 6 digit angka.');
      return;
    }
    const { hashBase64, saltBase64 } = await hashPinPBKDF2(newPin);
    await onUpdateSettings({
      pinEnabled: true,
      pinHash: hashBase64,
      pinSalt: saltBase64,
      pinFailedAttempts: 0,
      pinLockedUntilMillis: null,
    });
    setNewPin('');
    setPinMsg('PIN PBKDF2-SHA256 berhasil diaktifkan.');
  };

  const handleDisablePin = async () => {
    await onUpdateSettings({
      pinEnabled: false,
      pinHash: null,
      pinSalt: null,
      pinFailedAttempts: 0,
      pinLockedUntilMillis: null,
    });
    setPinMsg('Kunci PIN dinonaktifkan.');
  };

  const handleExportBackup = async () => {
    setBackupMsg(null);
    try {
      const envelope = await createBackupEnvelope(snapshot, backupPassphrase || undefined);
      const json = JSON.stringify(envelope, null, 2);
      const fileName = `finora-backup-${formatDateID(Date.now(), 'YYYY-MM-DD')}${envelope.encrypted ? '.enc' : ''}.finora.json`;
      const blob = new Blob([json], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = fileName;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);

      await onAddBackupMetadata({
        id: `bkp-${Date.now()}`,
        fileName,
        createdAt: envelope.exportedAt,
        encrypted: envelope.encrypted,
        checksumSha256: envelope.checksumSha256,
        schemaVersion: envelope.schemaVersion,
        recordCount: snapshot.transactions.length + snapshot.accounts.length,
        status: 'SUCCESS',
        notes: envelope.encrypted ? 'Terenkripsi AES-256-GCM' : 'Cadangan JSON terverifikasi SHA-256',
      });
      setBackupMsg(`Cadangan ${fileName} berhasil dibuat.`);
      setBackupPassphrase('');
    } catch (err) {
      setBackupMsg(err instanceof Error ? err.message : 'Gagal membuat cadangan.');
    }
  };

  const handleSelectRestoreFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setRestoreFileName(file.name);
    setValidationResult(null);
    const reader = new FileReader();
    reader.onload = async () => {
      const raw = String(reader.result ?? '');
      setRestoreRawJson(raw);
      const res = await validateAndParseBackupEnvelope(raw, restorePassphrase || undefined);
      setValidationResult(res);
    };
    reader.readAsText(file);
  };

  const handleRevalidateRestore = async () => {
    if (!restoreRawJson) return;
    const res = await validateAndParseBackupEnvelope(restoreRawJson, restorePassphrase || undefined);
    setValidationResult(res);
  };

  const handleConfirmRestore = async () => {
    if (!validationResult?.valid || !validationResult.snapshot || !validationResult.envelope) return;
    await onRestoreSnapshot(
      validationResult.snapshot,
      restoreFileName,
      validationResult.envelope.checksumSha256,
    );
    setRestoreRawJson(null);
    setValidationResult(null);
    setRestorePassphrase('');
    setBackupMsg('Basis data berhasil dipulihkan setelah validasi penuh.');
  };

  const handleAddReminder = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!remTitle.trim()) return;
    const dueMillis = remDate ? new Date(`${remDate}T09:00:00+07:00`).getTime() : Date.now() + 86400000;
    const amt = remAmountRaw ? parseRupiahInput(remAmountRaw) : null;
    await onCreateReminder({
      title: remTitle.trim(),
      kind: 'CUSTOM',
      dueDateMillis: dueMillis,
      amount: amt,
    });
    setRemTitle('');
    setRemAmountRaw('');
    setRemDate('');
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
          Profil, Keamanan & Pengaturan
        </h1>
        <p className="text-xs text-[var(--text-muted)]">
          Preferensi lokal, PIN keamanan, cadangan terenkripsi, rekonsiliasi buku besar, dan proyek Android native
        </p>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        {/* Column 1: Theme, Preferences & Native Android Export */}
        <div className="lg:col-span-6 space-y-5">
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <h2 className="text-sm font-bold text-[var(--text-primary)]">Tampilan & Preferensi</h2>

            <div>
              <label className="block text-xs text-[var(--text-muted)] mb-2">Tema Aplikasi</label>
              <div className="grid grid-cols-3 gap-2">
                {(
                  [
                    ['dark', 'Gelap', Moon],
                    ['light', 'Terang', Sun],
                    ['system', 'Sistem', Smartphone],
                  ] as const
                ).map(([mode, label, Icon]) => (
                  <button
                    key={mode}
                    type="button"
                    onClick={() => onUpdateSettings({ themeMode: mode as ThemeMode })}
                    className={`min-h-[42px] px-3 rounded-xl border text-xs font-medium flex items-center justify-center gap-1.5 cursor-pointer ${
                      settings.themeMode === mode
                        ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)] text-[var(--text-primary)]'
                        : 'border-[var(--border-subtle)] text-[var(--text-secondary)]'
                    }`}
                  >
                    <Icon className="w-3.5 h-3.5" />
                    <span>{label}</span>
                  </button>
                ))}
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div>
                <label className="block text-xs text-[var(--text-muted)] mb-1">Format Tanggal</label>
                <select
                  value={settings.dateFormat}
                  onChange={(e) =>
                    onUpdateSettings({ dateFormat: e.target.value as DateFormatOption })
                  }
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                >
                  <option value="DD MMM YYYY">29 Nov 2026</option>
                  <option value="DD/MM/YYYY">29/11/2026</option>
                  <option value="YYYY-MM-DD">2026-11-29</option>
                </select>
              </div>
              <div>
                <label className="block text-xs text-[var(--text-muted)] mb-1">Akun Bawaan</label>
                <select
                  value={settings.defaultAccountId ?? ''}
                  onChange={(e) =>
                    onUpdateSettings({ defaultAccountId: e.target.value || null })
                  }
                  className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                >
                  <option value="">Otomatis</option>
                  {snapshot.accounts.map((a) => (
                    <option key={a.id} value={a.id}>
                      {a.name}
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <label className="flex items-center justify-between text-xs cursor-pointer pt-1">
              <span className="text-[var(--text-secondary)]">Sembunyikan nominal Rupiah</span>
              <input
                type="checkbox"
                checked={settings.hideAmounts}
                onChange={(e) => onUpdateSettings({ hideAmounts: e.target.checked })}
              />
            </label>
          </div>

          {/* Security & PIN (M12) */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <div className="flex items-center gap-2">
              <Lock className="w-4 h-4 text-[var(--accent-primary)]" />
              <h2 className="text-sm font-bold text-[var(--text-primary)]">Keamanan & Kunci PIN</h2>
            </div>

            <form onSubmit={handleSavePin} className="flex flex-wrap gap-2">
              <input
                type="password"
                inputMode="numeric"
                maxLength={6}
                value={newPin}
                onChange={(e) => setNewPin(e.target.value.replace(/\D/g, ''))}
                placeholder={settings.pinEnabled ? 'Ganti PIN 6 digit' : 'Atur PIN 6 digit'}
                className="flex-1 min-w-[160px] min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
              />
              <button
                type="submit"
                className="min-h-[42px] px-4 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
              >
                {settings.pinEnabled ? 'Perbarui PIN' : 'Aktifkan PIN'}
              </button>
              {settings.pinEnabled && (
                <button
                  type="button"
                  onClick={handleDisablePin}
                  className="min-h-[42px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs text-[var(--expense-color)] cursor-pointer"
                >
                  Nonaktifkan
                </button>
              )}
            </form>

            {pinMsg && <p className="text-xs text-[var(--income-color)]">{pinMsg}</p>}

            <div>
              <label className="block text-xs text-[var(--text-muted)] mb-1">
                Kunci Otomatis Setelah Idle
              </label>
              <select
                value={settings.autoLockTimeoutSec}
                onChange={(e) =>
                  onUpdateSettings({ autoLockTimeoutSec: Number(e.target.value) })
                }
                className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              >
                <option value={0}>Segera saat berpindah tab</option>
                <option value={30}>30 detik</option>
                <option value={60}>1 menit</option>
                <option value={300}>5 menit</option>
                <option value={-1}>Jangan kunci otomatis</option>
              </select>
            </div>
          </div>

          {/* Native Android Project Source ZIP Delivery */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <div className="flex items-center gap-2">
              <Smartphone className="w-4 h-4 text-[var(--income-color)]" />
              <h2 className="text-sm font-bold text-[var(--text-primary)]">
                Proyek Native Android (Kotlin & Jetpack Compose)
              </h2>
            </div>
            <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
              Package ID: <span className="tabular-nums font-semibold">com.finora.finance</span> ·
              Versi 1.1.0 (23 Modul + Jetpack Glance Widgets + PendingIntent Actions) · minSdk 26 / targetSdk 35. Karena pratinjau berjalan di kontainer web tanpa JDK/Android SDK, APK tidak dikompilasi di server ini. Unduh arsip sumber lengkap untuk membangun APK secara lokal lewat{' '}
              <code className="text-[var(--accent-primary)]">./gradlew assembleDebug</code>.
            </p>
            <div className="flex flex-col sm:flex-row gap-2">
              <button
                type="button"
                disabled={zipLoading}
                onClick={async () => {
                  setZipLoading(true);
                  try {
                    await onDownloadAndroidZip();
                  } finally {
                    setZipLoading(false);
                  }
                }}
                className="flex-1 min-h-[44px] px-4 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center justify-center gap-2 cursor-pointer"
              >
                <Download className="w-4 h-4" />
                <span>
                  {zipLoading
                    ? 'Mengemas Proyek Android...'
                    : 'Unduh Proyek Native Android (.zip)'}
                </span>
              </button>
              {onOpenWidgetsSimulator && (
                <button
                  type="button"
                  onClick={onOpenWidgetsSimulator}
                  className="min-h-[44px] px-4 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)] text-xs font-semibold text-[var(--text-primary)] cursor-pointer whitespace-nowrap"
                >
                  Simulasi Widget & Notifikasi
                </button>
              )}
            </div>
          </div>
        </div>

        {/* Column 2: Encrypted Backup/Restore, Reconciliation Audit, Reminders, Demo Manager */}
        <div className="lg:col-span-6 space-y-5">
          {/* Backup & Restore (M11) */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <div className="flex items-center gap-2">
              <ShieldCheck className="w-4 h-4 text-[var(--income-color)]" />
              <h2 className="text-sm font-bold text-[var(--text-primary)]">
                Cadangan Lokal Terenkripsi & Pulihkan
              </h2>
            </div>

            <div className="space-y-2">
              <input
                type="password"
                value={backupPassphrase}
                onChange={(e) => setBackupPassphrase(e.target.value)}
                placeholder="Kata sandi enkripsi AES-256-GCM (opsional, min 6 karakter)"
                className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
              <button
                type="button"
                onClick={handleExportBackup}
                className="w-full min-h-[42px] rounded-xl bg-[var(--bg-surface-elevated)] hover:border-[var(--accent-primary)] border border-[var(--border-subtle)] text-xs font-semibold text-[var(--text-primary)] flex items-center justify-center gap-2 cursor-pointer"
              >
                <Download className="w-4 h-4" />
                <span>Ekspor Berkas Cadangan (.finora.json)</span>
              </button>
            </div>

            <div className="pt-3 border-t border-[var(--border-subtle)] space-y-2.5">
              <p className="text-xs font-semibold text-[var(--text-primary)]">
                Pulihkan dari Berkas Cadangan (Validasi Pra-Timpa)
              </p>
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                <input
                  type="password"
                  value={restorePassphrase}
                  onChange={(e) => setRestorePassphrase(e.target.value)}
                  placeholder="Kata sandi cadangan (jika terenkripsi)"
                  className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                />
                <label className="min-h-[40px] px-3 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)] text-xs font-medium flex items-center justify-center gap-1.5 cursor-pointer">
                  <Upload className="w-3.5 h-3.5" />
                  <span>{restoreFileName || 'Pilih Berkas Cadangan'}</span>
                  <input
                    type="file"
                    accept=".json,.finora"
                    onChange={handleSelectRestoreFile}
                    className="hidden"
                  />
                </label>
              </div>

              {validationResult && (
                <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-3 space-y-2 text-xs">
                  {validationResult.valid ? (
                    <>
                      <p className="font-semibold text-[var(--income-color)]">
                        Integritas SHA-256 & Buku Besar Tervalidasi ({validationResult.recordCount}{' '}
                        entitas).
                      </p>
                      <button
                        type="button"
                        onClick={handleConfirmRestore}
                        className="w-full min-h-[40px] rounded-xl bg-[var(--accent-primary)] text-white font-semibold cursor-pointer"
                      >
                        Konfirmasi Pulihkan Database
                      </button>
                    </>
                  ) : (
                    <div className="space-y-2">
                      <p className="text-[var(--expense-color)]">{validationResult.error}</p>
                      {validationResult.envelope?.encrypted && (
                        <button
                          type="button"
                          onClick={handleRevalidateRestore}
                          className="min-h-[36px] px-3 rounded-lg bg-[var(--bg-surface)] text-xs font-medium cursor-pointer"
                        >
                          Coba Dekripsi Ulang
                        </button>
                      )}
                    </div>
                  )}
                </div>
              )}

              {backupMsg && <p className="text-xs text-[var(--income-color)]">{backupMsg}</p>}
            </div>
          </div>

          {/* Financial Reconciliation Audit */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <RefreshCw className="w-4 h-4 text-[var(--accent-primary)]" />
                <h2 className="text-sm font-bold text-[var(--text-primary)]">
                  Audit Konsistensi Buku Besar
                </h2>
              </div>
              <span
                className={`text-xs font-semibold ${
                  reconReport.isHealthy ? 'text-[var(--income-color)]' : 'text-[var(--expense-color)]'
                }`}
              >
                {reconReport.isHealthy ? 'Sehat (0 Masalah)' : `${reconReport.issues.length} Temuan`}
              </span>
            </div>
            <p className="text-xs text-[var(--text-muted)] tabular-nums">
              Diperiksa: {reconReport.totalAccountsChecked} akun · {reconReport.totalTransactionsChecked}{' '}
              transaksi · {reconReport.totalLedgerEntriesChecked} entri ledger
            </p>
            {reconReport.issues.length > 0 && (
              <ul className="space-y-1 text-xs text-[var(--expense-color)]">
                {reconReport.issues.map((issue) => (
                  <li key={issue.id}>• {issue.description}</li>
                ))}
              </ul>
            )}
          </div>

          {/* Reminders (M13) */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <div className="flex items-center gap-2">
              <Bell className="w-4 h-4 text-[var(--warning-color)]" />
              <h2 className="text-sm font-bold text-[var(--text-primary)]">Pengingat Lokal</h2>
            </div>
            <form onSubmit={handleAddReminder} className="grid grid-cols-1 sm:grid-cols-3 gap-2">
              <input
                type="text"
                value={remTitle}
                onChange={(e) => setRemTitle(e.target.value)}
                placeholder="Judul pengingat"
                className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
              <input
                type="date"
                value={remDate}
                onChange={(e) => setRemDate(e.target.value)}
                className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              />
              <button
                type="submit"
                className="min-h-[38px] px-3 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
              >
                Tambah
              </button>
            </form>
            <div className="divide-y divide-[var(--border-subtle)]">
              {snapshot.reminders.slice(0, 5).map((r) => (
                <button
                  key={r.id}
                  type="button"
                  onClick={() => onToggleReminder(r.id)}
                  className="w-full py-2 flex items-center justify-between text-xs text-left cursor-pointer"
                >
                  <span
                    className={
                      r.isCompleted
                        ? 'line-through text-[var(--text-muted)]'
                        : 'text-[var(--text-primary)]'
                    }
                  >
                    {r.title} · {formatDateID(r.dueDateMillis)}
                    {r.amount ? ` (${formatIDR(r.amount, settings.hideAmounts)})` : ''}
                  </span>
                  <CheckCircle2
                    className={`w-4 h-4 ${
                      r.isCompleted ? 'text-[var(--income-color)]' : 'text-[var(--text-muted)]'
                    }`}
                  />
                </button>
              ))}
            </div>
          </div>

          {/* Demo Data & Local Data Reset */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-bold text-[var(--text-primary)]">Manajemen Data Lokal</h2>
            <div className="flex flex-wrap gap-2">
              {settings.demoDataActive ? (
                <button
                  type="button"
                  onClick={onClearDemoData}
                  className="min-h-[40px] px-4 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs font-medium text-[var(--text-primary)] cursor-pointer"
                >
                  Hapus Data Demo (Simpan Data Asli)
                </button>
              ) : (
                <button
                  type="button"
                  onClick={onLoadDemoData}
                  className="min-h-[40px] px-4 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs font-medium text-[var(--text-primary)] cursor-pointer"
                >
                  Muat Data Demo Indonesia
                </button>
              )}
              <button
                type="button"
                onClick={onResetAllData}
                className="min-h-[40px] px-4 rounded-xl bg-[var(--expense-color)]/15 text-[var(--expense-color)] text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
              >
                <Trash2 className="w-3.5 h-3.5" />
                <span>Reset Semua Data Lokal</span>
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
