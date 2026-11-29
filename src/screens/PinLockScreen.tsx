import React, { useEffect, useState } from 'react';
import { Delete, Lock, ShieldAlert } from 'lucide-react';
import type { AppSettings } from '../domain/types';
import { verifyPinPBKDF2 } from '../security/crypto';

export function PinLockScreen({
  settings,
  onUnlockSuccess,
  onFailedAttempt,
  onResetAppForForgottenPin,
}: {
  settings: AppSettings;
  onUnlockSuccess: () => Promise<void>;
  onFailedAttempt: (attempts: number, lockedUntilMillis: number | null) => Promise<void>;
  onResetAppForForgottenPin: () => Promise<void>;
}) {
  const [pin, setPin] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [nowMillis, setNowMillis] = useState(Date.now());
  const [showForgotModal, setShowForgotModal] = useState(false);

  const lockedUntil = settings.pinLockedUntilMillis;
  const remainingLockSec =
    lockedUntil && lockedUntil > nowMillis ? Math.ceil((lockedUntil - nowMillis) / 1000) : 0;

  useEffect(() => {
    if (!lockedUntil || lockedUntil <= Date.now()) return;
    const timer = setInterval(() => setNowMillis(Date.now()), 500);
    return () => clearInterval(timer);
  }, [lockedUntil]);

  const tryVerify = async (candidate: string) => {
    if (remainingLockSec > 0) return;
    if (!settings.pinHash || !settings.pinSalt) {
      await onUnlockSuccess();
      return;
    }
    const ok = await verifyPinPBKDF2(candidate, settings.pinHash, settings.pinSalt);
    if (ok) {
      setPin('');
      setError(null);
      await onUnlockSuccess();
    } else {
      const nextAttempts = settings.pinFailedAttempts + 1;
      const lockSeconds = nextAttempts >= 5 ? Math.min(300, 30 * (nextAttempts - 4)) : 0;
      const nextLockUntil = lockSeconds > 0 ? Date.now() + lockSeconds * 1000 : null;
      await onFailedAttempt(nextAttempts, nextLockUntil);
      setPin('');
      setError(
        lockSeconds > 0
          ? `Terlalu banyak percobaan gagal. Coba lagi dalam ${lockSeconds} detik.`
          : `PIN salah (${nextAttempts}/5 percobaan).`,
      );
    }
  };

  const pushDigit = (d: string) => {
    if (remainingLockSec > 0 || pin.length >= 6) return;
    const next = pin + d;
    setPin(next);
    setError(null);
    if (next.length === 6) {
      void tryVerify(next);
    }
  };

  return (
    <div className="min-h-screen finora-ambient-bg bg-[var(--bg-canvas)] flex items-center justify-center p-4">
      <div className="w-full max-w-sm rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-6 text-center">
        <div className="mx-auto w-12 h-12 rounded-2xl bg-[var(--accent-soft)] flex items-center justify-center text-[var(--accent-primary)]">
          <Lock className="w-6 h-6" />
        </div>

        <div>
          <h1 className="text-lg font-bold text-[var(--text-primary)]">FINORA Terkunci</h1>
          <p className="mt-1 text-xs text-[var(--text-muted)]">
            Masukkan 6 digit PIN Anda untuk mengakses data keuangan lokal.
          </p>
        </div>

        <div className="flex items-center justify-center gap-3">
          {[0, 1, 2, 3, 4, 5].map((idx) => (
            <div
              key={idx}
              className={`w-3.5 h-3.5 rounded-full transition-colors ${
                idx < pin.length
                  ? 'bg-[var(--accent-primary)]'
                  : 'bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)]'
              }`}
            />
          ))}
        </div>

        {(error || remainingLockSec > 0) && (
          <p className="text-xs font-medium text-[var(--expense-color)]" role="alert">
            {remainingLockSec > 0
              ? `Terkunci sementara (${remainingLockSec} detik lagi).`
              : error}
          </p>
        )}

        <div className="grid grid-cols-3 gap-2.5">
          {['1', '2', '3', '4', '5', '6', '7', '8', '9'].map((digit) => (
            <button
              key={digit}
              type="button"
              disabled={remainingLockSec > 0}
              onClick={() => pushDigit(digit)}
              className="min-h-[52px] rounded-2xl bg-[var(--bg-surface-elevated)] hover:bg-[var(--accent-soft)] text-lg font-semibold tabular-nums text-[var(--text-primary)] transition-colors cursor-pointer"
            >
              {digit}
            </button>
          ))}
          <div />
          <button
            type="button"
            disabled={remainingLockSec > 0}
            onClick={() => pushDigit('0')}
            className="min-h-[52px] rounded-2xl bg-[var(--bg-surface-elevated)] hover:bg-[var(--accent-soft)] text-lg font-semibold tabular-nums text-[var(--text-primary)] transition-colors cursor-pointer"
          >
            0
          </button>
          <button
            type="button"
            aria-label="Hapus digit"
            onClick={() => setPin((p) => p.slice(0, -1))}
            className="min-h-[52px] rounded-2xl bg-[var(--bg-surface-elevated)] flex items-center justify-center text-[var(--text-secondary)] hover:text-[var(--text-primary)] cursor-pointer"
          >
            <Delete className="w-5 h-5" />
          </button>
        </div>

        <button
          type="button"
          onClick={() => setShowForgotModal(true)}
          className="text-xs font-medium text-[var(--text-muted)] hover:text-[var(--accent-primary)] cursor-pointer"
        >
          Lupa PIN?
        </button>
      </div>

      {showForgotModal && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-sm rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-6 space-y-4">
            <div className="flex items-center gap-2 text-[var(--warning-color)]">
              <ShieldAlert className="w-5 h-5" />
              <h2 className="text-base font-bold text-[var(--text-primary)]">Pemulihan Lupa PIN</h2>
            </div>
            <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
              Demi keamanan offline, FINORA tidak menyediakan jalan pintas tanpa PIN. Anda dapat menghapus seluruh data lokal lalu memulihkan dari berkas cadangan terenkripsi (.finora) jika memilikinya.
            </p>
            <div className="flex items-center justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={() => setShowForgotModal(false)}
                className="min-h-[40px] px-4 rounded-xl border border-[var(--border-subtle)] text-xs font-medium text-[var(--text-secondary)] cursor-pointer"
              >
                Batal
              </button>
              <button
                type="button"
                onClick={onResetAppForForgottenPin}
                className="min-h-[40px] px-4 rounded-xl bg-[var(--expense-color)] text-white text-xs font-semibold cursor-pointer"
              >
                Reset Data Lokal
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
