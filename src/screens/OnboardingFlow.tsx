import React, { useState } from 'react';
import { Check, Lock, ShieldCheck, Sparkles, Wallet } from 'lucide-react';
import type { AccountType, DateFormatOption } from '../domain/types';
import { formatIDR, parseRupiahInput } from '../domain/formatters';
import { hashPinPBKDF2 } from '../security/crypto';

export function OnboardingFlow({
  onComplete,
}: {
  onComplete: (opts: {
    dateFormat: DateFormatOption;
    firstAccount: { name: string; type: AccountType; openingBalance: number } | null;
    pinConfig: { pinHash: string; pinSalt: string } | null;
    loadDemoData: boolean;
  }) => Promise<void>;
}) {
  const [step, setStep] = useState<1 | 2 | 3 | 4>(1);
  const [dateFormat, setDateFormat] = useState<DateFormatOption>('DD MMM YYYY');
  const [accountName, setAccountName] = useState('Dompet Utama');
  const [accountType, setAccountType] = useState<AccountType>('BANK');
  const [openingRaw, setOpeningRaw] = useState('0');
  const [enablePin, setEnablePin] = useState(false);
  const [pin, setPin] = useState('');
  const [loadDemoData, setLoadDemoData] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleFinish = async () => {
    setError(null);
    const parsedBal = parseRupiahInput(openingRaw);
    if (accountName.trim() && (parsedBal === null || parsedBal < 0)) {
      setError('Saldo awal harus berupa bilangan Rupiah non-negatif.');
      return;
    }
    if (enablePin && !/^\d{6}$/.test(pin)) {
      setError('PIN harus terdiri dari 6 digit angka.');
      return;
    }

    setSubmitting(true);
    try {
      const pinConfig = enablePin ? await hashPinPBKDF2(pin) : null;
      await onComplete({
        dateFormat,
        firstAccount: accountName.trim()
          ? {
              name: accountName.trim(),
              type: accountType,
              openingBalance: parsedBal ?? 0,
            }
          : null,
        pinConfig: pinConfig ? { pinHash: pinConfig.hashBase64, pinSalt: pinConfig.saltBase64 } : null,
        loadDemoData,
      });
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Gagal menyelesaikan persiapan awal.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="min-h-screen finora-ambient-bg bg-[var(--bg-canvas)] flex items-center justify-center p-4 sm:p-8">
      <div className="w-full max-w-2xl rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 sm:p-8 space-y-6">
        <div className="flex items-center justify-between gap-4">
          <div>
            <p className="text-xs font-semibold text-[var(--accent-primary)]">FINORA · Langkah {step} dari 4</p>
            <h1 className="mt-1 text-2xl font-bold text-[var(--text-primary)]">
              {step === 1 && 'Selamat Datang di FINORA'}
              {step === 2 && 'Mata Uang & Format Tanggal'}
              {step === 3 && 'Buat Akun Pertama Anda'}
              {step === 4 && 'Keamanan PIN & Data Awal'}
            </h1>
          </div>
          <div className="flex items-center gap-1.5">
            {[1, 2, 3, 4].map((n) => (
              <span
                key={n}
                className={`h-1.5 rounded-full transition-all ${
                  n <= step ? 'w-6 bg-[var(--accent-primary)]' : 'w-2 bg-[var(--bg-surface-elevated)]'
                }`}
              />
            ))}
          </div>
        </div>

        {step === 1 && (
          <div className="space-y-4">
            <p className="text-sm text-[var(--text-secondary)] leading-relaxed">
              Pahami uang Anda, kendalikan pengeluaran, dan bangun masa depan finansial dengan mesin akuntansi buku besar ganda yang berjalan 100% di perangkat Anda.
            </p>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4 space-y-1.5">
                <ShieldCheck className="w-5 h-5 text-[var(--income-color)]" />
                <p className="text-sm font-semibold text-[var(--text-primary)]">100% Offline & Privat</p>
                <p className="text-xs text-[var(--text-muted)]">
                  Tidak ada akun cloud, server eksternal, iklan, atau pelacakan. Semua catatan tersimpan lokal.
                </p>
              </div>
              <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4 space-y-1.5">
                <Wallet className="w-5 h-5 text-[var(--accent-primary)]" />
                <p className="text-sm font-semibold text-[var(--text-primary)]">Kategori Indonesia Siap Pakai</p>
                <p className="text-xs text-[var(--text-muted)]">
                  6 kategori pemasukan & 12 kategori pengeluaran Indonesia otomatis disiapkan sejak awal.
                </p>
              </div>
            </div>
          </div>
        )}

        {step === 2 && (
          <div className="space-y-4">
            <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4 flex items-center justify-between">
              <div>
                <p className="text-sm font-semibold text-[var(--text-primary)]">Mata Uang Utama</p>
                <p className="text-xs text-[var(--text-muted)]">Presisi integer Rupiah · Zona waktu Asia/Jakarta</p>
              </div>
              <span className="text-sm font-bold tabular-nums text-[var(--accent-primary)]">
                IDR (Rp1.500.000)
              </span>
            </div>

            <div className="space-y-2">
              <label className="text-xs font-medium text-[var(--text-secondary)]">Format Tanggal</label>
              <div className="grid grid-cols-3 gap-2">
                {(['DD MMM YYYY', 'DD/MM/YYYY', 'YYYY-MM-DD'] as const).map((fmt) => (
                  <button
                    key={fmt}
                    type="button"
                    onClick={() => setDateFormat(fmt)}
                    className={`min-h-[44px] px-3 py-2 rounded-xl border text-xs font-medium transition-colors cursor-pointer ${
                      dateFormat === fmt
                        ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)] text-[var(--text-primary)]'
                        : 'border-[var(--border-subtle)] text-[var(--text-secondary)]'
                    }`}
                  >
                    {fmt}
                  </button>
                ))}
              </div>
            </div>
          </div>
        )}

        {step === 3 && (
          <div className="space-y-4">
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1.5">
                  Nama Akun / Dompet
                </label>
                <input
                  type="text"
                  value={accountName}
                  onChange={(e) => setAccountName(e.target.value)}
                  placeholder="Contoh: Bank BCA / Tunai"
                  className="w-full min-h-[44px] px-3.5 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)] focus:outline-none focus:border-[var(--accent-primary)]"
                />
              </div>
              <div>
                <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1.5">
                  Tipe Akun
                </label>
                <select
                  value={accountType}
                  onChange={(e) => setAccountType(e.target.value as AccountType)}
                  className="w-full min-h-[44px] px-3.5 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm text-[var(--text-primary)] focus:outline-none focus:border-[var(--accent-primary)]"
                >
                  <option value="BANK">Rekening Bank</option>
                  <option value="CASH">Uang Tunai</option>
                  <option value="EWALLET">E-Wallet</option>
                  <option value="SAVINGS">Tabungan</option>
                  <option value="CUSTOM">Kustom</option>
                </select>
              </div>
            </div>

            <div>
              <label className="block text-xs font-medium text-[var(--text-secondary)] mb-1.5">
                Saldo Awal (IDR)
              </label>
              <input
                type="text"
                inputMode="numeric"
                value={openingRaw}
                onChange={(e) => setOpeningRaw(e.target.value)}
                placeholder="0"
                className="w-full min-h-[44px] px-3.5 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-sm tabular-nums text-[var(--text-primary)] focus:outline-none focus:border-[var(--accent-primary)]"
              />
              <p className="mt-1 text-xs text-[var(--text-muted)] tabular-nums">
                Pratinjau: {formatIDR(parseRupiahInput(openingRaw) ?? 0)} (dicatat sebagai saldo awal, bukan pemasukan).
              </p>
            </div>
          </div>
        )}

        {step === 4 && (
          <div className="space-y-4">
            <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4 space-y-3">
              <label className="flex items-center justify-between gap-3 cursor-pointer">
                <div className="flex items-center gap-2.5">
                  <Lock className="w-4 h-4 text-[var(--accent-primary)]" />
                  <div>
                    <p className="text-sm font-semibold text-[var(--text-primary)]">Aktifkan PIN Keamanan (Opsional)</p>
                    <p className="text-xs text-[var(--text-muted)]">Dilindungi PBKDF2-SHA256 & jeda otomatis jika salah 5x</p>
                  </div>
                </div>
                <input
                  type="checkbox"
                  checked={enablePin}
                  onChange={(e) => setEnablePin(e.target.checked)}
                  className="w-5 h-5 accent-[#7C5CFF]"
                />
              </label>
              {enablePin && (
                <input
                  type="password"
                  inputMode="numeric"
                  maxLength={6}
                  value={pin}
                  onChange={(e) => setPin(e.target.value.replace(/\D/g, ''))}
                  placeholder="Masukkan 6 digit PIN"
                  className="w-full min-h-[44px] px-3.5 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] text-sm tabular-nums tracking-widest text-[var(--text-primary)]"
                />
              )}
            </div>

            <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-4">
              <label className="flex items-center justify-between gap-3 cursor-pointer">
                <div className="flex items-center gap-2.5">
                  <Sparkles className="w-4 h-4 text-[var(--income-color)]" />
                  <div>
                    <p className="text-sm font-semibold text-[var(--text-primary)]">Muat Data Demo Indonesia (Opsional)</p>
                    <p className="text-xs text-[var(--text-muted)]">
                      Berisi contoh transaksi, anggaran, tabungan & utang berlabel demo yang bisa dihapus kapan saja tanpa menyentuh data asli Anda.
                    </p>
                  </div>
                </div>
                <input
                  type="checkbox"
                  checked={loadDemoData}
                  onChange={(e) => setLoadDemoData(e.target.checked)}
                  className="w-5 h-5 accent-[#7C5CFF]"
                />
              </label>
            </div>
          </div>
        )}

        {error && (
          <p className="text-xs font-medium text-[var(--expense-color)]" role="alert">
            {error}
          </p>
        )}

        <div className="flex items-center justify-between gap-3 pt-2 border-t border-[var(--border-subtle)]">
          {step > 1 ? (
            <button
              type="button"
              onClick={() => setStep((s) => (s - 1) as 1 | 2 | 3 | 4)}
              className="min-h-[44px] px-4 py-2 rounded-xl border border-[var(--border-subtle)] text-sm font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)] cursor-pointer"
            >
              Kembali
            </button>
          ) : (
            <div />
          )}

          {step < 4 ? (
            <button
              type="button"
              onClick={() => setStep((s) => (s + 1) as 1 | 2 | 3 | 4)}
              className="min-h-[44px] px-5 py-2 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] text-white text-sm font-semibold cursor-pointer"
            >
              Lanjut
            </button>
          ) : (
            <button
              type="button"
              disabled={submitting}
              onClick={handleFinish}
              className="min-h-[44px] px-5 py-2 rounded-xl bg-[var(--accent-primary)] hover:bg-[var(--accent-primary-hover)] disabled:opacity-60 text-white text-sm font-semibold flex items-center gap-2 cursor-pointer"
            >
              <Check className="w-4 h-4" />
              <span>{submitting ? 'Menyiapkan...' : 'Mulai Gunakan FINORA'}</span>
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
