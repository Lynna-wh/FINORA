import React, { useMemo, useState } from 'react';
import {
  AlertTriangle,
  Camera,
  Shield,
  TrendingUp,
  Waves,
} from 'lucide-react';
import type { EmergencyFundConfig, FinoraSnapshot } from '../domain/types';
import { formatDateID, formatIDR, parseRupiahInput } from '../domain/formatters';
import {
  computeCashFlowForecast,
  computeEmergencyFundStatus,
  computeNetWorthHistorySeries,
} from '../domain/planningEngine';
import { FinanceSummaryCard } from '../components/DesignSystem';

export function PlanningScreen({
  snapshot,
  onUpdateEmergencyConfig,
  onCaptureNetWorthSnapshot,
}: {
  snapshot: FinoraSnapshot;
  onUpdateEmergencyConfig: (patch: Partial<Omit<EmergencyFundConfig, 'updatedAt'>>) => Promise<void>;
  onCaptureNetWorthSnapshot: () => Promise<void>;
}) {
  const [subTab, setSubTab] = useState<'EMERGENCY' | 'FORECAST' | 'NET_WORTH'>('EMERGENCY');

  // M18 local edit helper
  const [customTargetMonths, setCustomTargetMonths] = useState(
    String(snapshot.emergencyFundConfig.targetMonths),
  );
  const [monthlyTargetRaw, setMonthlyTargetRaw] = useState(
    snapshot.emergencyFundConfig.monthlyTargetContribution
      ? String(snapshot.emergencyFundConfig.monthlyTargetContribution)
      : '',
  );

  // M19 Forecast parameters (read-only simulation)
  const [horizonDays, setHorizonDays] = useState<number>(30);
  const [includeEstimated, setIncludeEstimated] = useState(true);
  const [lowThresholdRaw, setLowThresholdRaw] = useState('500000');
  const [extraIncomeRaw, setExtraIncomeRaw] = useState('0');
  const [extraDailyExpRaw, setExtraDailyExpRaw] = useState('0');

  // M20 Net Worth History granularity
  const [nwGranularity, setNwGranularity] = useState<'MONTHLY' | 'QUARTERLY' | 'YEARLY'>('MONTHLY');
  const [nwFeedback, setNwFeedback] = useState<string | null>(null);

  const hideAmounts = snapshot.settings.hideAmounts;

  const emergencyStatus = useMemo(() => computeEmergencyFundStatus(snapshot), [snapshot]);

  const forecast = useMemo(
    () =>
      computeCashFlowForecast(snapshot, {
        horizonDays,
        includeEstimatedVariableExpense: includeEstimated,
        lowBalanceThreshold: parseRupiahInput(lowThresholdRaw) ?? 500_000,
        hypotheticalMonthlyExtraIncome: parseRupiahInput(extraIncomeRaw) ?? 0,
        hypotheticalDailyExtraExpense: parseRupiahInput(extraDailyExpRaw) ?? 0,
      }),
    [snapshot, horizonDays, includeEstimated, lowThresholdRaw, extraIncomeRaw, extraDailyExpRaw],
  );

  const nwSeries = useMemo(
    () => computeNetWorthHistorySeries(snapshot, nwGranularity),
    [snapshot, nwGranularity],
  );

  const expenseCategories = useMemo(
    () => snapshot.categories.filter((c) => c.kind === 'EXPENSE' && !c.isArchived && c.parentId === null),
    [snapshot.categories],
  );

  const toggleEssentialCat = async (catId: string) => {
    const cur = snapshot.emergencyFundConfig.essentialCategoryIds;
    const nextIds = cur.includes(catId) ? cur.filter((id) => id !== catId) : [...cur, catId];
    await onUpdateEmergencyConfig({ essentialCategoryIds: nextIds });
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Perencanaan & Proyeksi Finansial
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Dana Darurat (M18) · Proyeksi Arus Kas (M19) · Riwayat Kekayaan Bersih (M20)
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] overflow-x-auto">
          {(
            [
              ['EMERGENCY', 'Dana Darurat', Shield],
              ['FORECAST', 'Arus Kas Forecast', Waves],
              ['NET_WORTH', 'Kekayaan Bersih', TrendingUp],
            ] as const
          ).map(([key, label, Icon]) => (
            <button
              key={key}
              type="button"
              onClick={() => setSubTab(key)}
              className={`min-h-[36px] px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer ${
                subTab === key
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'text-[var(--text-secondary)]'
              }`}
            >
              <Icon className="w-3.5 h-3.5" />
              <span>{label}</span>
            </button>
          ))}
        </div>
      </div>

      {/* M18: EMERGENCY FUND PLANNER */}
      {subTab === 'EMERGENCY' && (
        <div className="space-y-5">
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <FinanceSummaryCard
              label="Pengeluaran Esensial / Bln"
              value={formatIDR(emergencyStatus.monthlyEssentialExpense, hideAmounts)}
              sublabel={
                emergencyStatus.hasSufficientExpenseData
                  ? `Rata-rata ${emergencyStatus.essentialMonthsSampled} bulan aktif`
                  : 'Catat pengeluaran kategori pokok untuk rata-rata akurat'
              }
            />
            <FinanceSummaryCard
              label={`Target (${emergencyStatus.targetMonths} Bulan)`}
              value={formatIDR(emergencyStatus.targetFundAmount, hideAmounts)}
              sublabel="Kebutuhan esensial x target bulan"
              tone="accent"
            />
            <FinanceSummaryCard
              label="Dana Darurat Terkumpul"
              value={formatIDR(emergencyStatus.currentFundAmount, hideAmounts)}
              sublabel={`${emergencyStatus.monthsCovered.toFixed(1)} bulan tercakup`}
              tone="income"
            />
            <FinanceSummaryCard
              label="Kekurangan & Estimasi"
              value={formatIDR(emergencyStatus.deficitAmount, hideAmounts)}
              sublabel={
                emergencyStatus.deficitAmount === 0
                  ? 'Target dana darurat tercapai'
                  : `Saran ${formatIDR(emergencyStatus.suggestedMonthlyContribution, hideAmounts)}/bln (${emergencyStatus.estimatedMonthsToTarget ?? '-'} bln)`
              }
              tone={emergencyStatus.deficitAmount === 0 ? 'income' : 'expense'}
            />
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
            <div className="lg:col-span-6 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
              <h2 className="text-sm font-bold text-[var(--text-primary)]">
                Konfigurasi Target & Target Tabungan Tertaut
              </h2>

              <div className="space-y-2">
                <label className="block text-xs text-[var(--text-muted)]">Durasi Cakupan Target</label>
                <div className="flex flex-wrap gap-2">
                  {[3, 6, 9, 12].map((m) => (
                    <button
                      key={m}
                      type="button"
                      onClick={() => {
                        setCustomTargetMonths(String(m));
                        onUpdateEmergencyConfig({ targetMonths: m });
                      }}
                      className={`min-h-[38px] px-3.5 rounded-xl text-xs font-semibold cursor-pointer ${
                        snapshot.emergencyFundConfig.targetMonths === m
                          ? 'bg-[var(--accent-primary)] text-white'
                          : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
                      }`}
                    >
                      {m} Bulan
                    </button>
                  ))}
                  <div className="flex items-center gap-1.5">
                    <input
                      type="number"
                      min={1}
                      max={36}
                      value={customTargetMonths}
                      onChange={(e) => setCustomTargetMonths(e.target.value)}
                      className="w-20 min-h-[38px] px-2.5 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
                    />
                    <button
                      type="button"
                      onClick={() =>
                        onUpdateEmergencyConfig({
                          targetMonths: Math.max(1, Number(customTargetMonths) || 6),
                        })
                      }
                      className="min-h-[38px] px-3 rounded-xl border border-[var(--border-subtle)] text-xs font-medium cursor-pointer"
                    >
                      Terapkan
                    </button>
                  </div>
                </div>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <div>
                  <label className="block text-xs text-[var(--text-muted)] mb-1">
                    Tautkan ke Target Tabungan
                  </label>
                  <select
                    value={snapshot.emergencyFundConfig.linkedGoalId ?? ''}
                    onChange={(e) =>
                      onUpdateEmergencyConfig({ linkedGoalId: e.target.value || null })
                    }
                    className="w-full min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                  >
                    <option value="">Otomatis (Semua goal Darurat)</option>
                    {snapshot.savingsGoals.map((g) => (
                      <option key={g.id} value={g.id}>
                        {g.name} ({formatIDR(g.currentAmount, hideAmounts)})
                      </option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="block text-xs text-[var(--text-muted)] mb-1">
                    Setoran Bulanan yang Diinginkan (Opsional)
                  </label>
                  <div className="flex gap-1.5">
                    <input
                      type="text"
                      inputMode="numeric"
                      value={monthlyTargetRaw}
                      onChange={(e) => setMonthlyTargetRaw(e.target.value)}
                      placeholder="Otomatis"
                      className="flex-1 min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
                    />
                    <button
                      type="button"
                      onClick={() =>
                        onUpdateEmergencyConfig({
                          monthlyTargetContribution: monthlyTargetRaw
                            ? parseRupiahInput(monthlyTargetRaw)
                            : null,
                        })
                      }
                      className="min-h-[42px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs font-medium cursor-pointer"
                    >
                      Simpan
                    </button>
                  </div>
                </div>
              </div>

              <div className="space-y-1.5 pt-2">
                <div className="flex justify-between text-xs">
                  <span className="text-[var(--text-muted)]">Progres Kecukupan Dana Darurat</span>
                  <span className="font-semibold tabular-nums text-[var(--text-primary)]">
                    {(emergencyStatus.progressBps / 100).toFixed(1)}%
                  </span>
                </div>
                <div className="h-3 rounded-full bg-[var(--bg-surface-elevated)] overflow-hidden">
                  <div
                    className="h-full rounded-full bg-[var(--income-color)] transition-all"
                    style={{ width: `${Math.min(100, emergencyStatus.progressBps / 100)}%` }}
                  />
                </div>
              </div>
            </div>

            <div className="lg:col-span-6 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
              <h2 className="text-sm font-bold text-[var(--text-primary)]">
                Kategori Pengeluaran Esensial
              </h2>
              <p className="text-xs text-[var(--text-muted)]">
                Pilih kategori kebutuhan pokok (makan, rumah/utilitas, transportasi, kesehatan) sebagai dasar perhitungan dana darurat.
              </p>
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                {expenseCategories.map((cat) => {
                  const checked = snapshot.emergencyFundConfig.essentialCategoryIds.includes(cat.id);
                  return (
                    <label
                      key={cat.id}
                      className={`min-h-[42px] px-3 rounded-xl border flex items-center gap-2.5 text-xs cursor-pointer ${
                        checked
                          ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)] text-[var(--text-primary)]'
                          : 'border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)]/40 text-[var(--text-secondary)]'
                      }`}
                    >
                      <input
                        type="checkbox"
                        checked={checked}
                        onChange={() => toggleEssentialCat(cat.id)}
                      />
                      <span
                        className="w-2.5 h-2.5 rounded-sm shrink-0"
                        style={{ backgroundColor: cat.color }}
                      />
                      <span className="truncate">{cat.name}</span>
                    </label>
                  );
                })}
              </div>
            </div>
          </div>
        </div>
      )}

      {/* M19: CASH FLOW FORECAST */}
      {subTab === 'FORECAST' && (
        <div className="space-y-5">
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-sm font-bold text-[var(--text-primary)]">
                  Parameter Proyeksi & Simulasi Read-Only
                </h2>
                <p className="text-xs text-[var(--text-muted)]">
                  Menggabungkan jadwal terkonfirmasi (tagihan, rutin, utang) + estimasi pengeluaran harian · Transfer internal dikecualikan
                </p>
              </div>
              <div className="flex items-center gap-1.5">
                {[7, 30, 60, 90].map((d) => (
                  <button
                    key={d}
                    type="button"
                    onClick={() => setHorizonDays(d)}
                    className={`min-h-[36px] px-3 rounded-xl text-xs font-semibold cursor-pointer ${
                      horizonDays === d
                        ? 'bg-[var(--accent-primary)] text-white'
                        : 'bg-[var(--bg-surface-elevated)] text-[var(--text-secondary)]'
                    }`}
                  >
                    {d} Hari
                  </button>
                ))}
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 text-xs">
              <div>
                <label className="block text-[11px] text-[var(--text-muted)] mb-1">
                  Ambang Peringatan Saldo Rendah (IDR)
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={lowThresholdRaw}
                  onChange={(e) => setLowThresholdRaw(e.target.value)}
                  className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] tabular-nums"
                />
              </div>
              <div>
                <label className="block text-[11px] text-[var(--text-muted)] mb-1">
                  Simulasi Pemasukan Tambahan / Bln
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={extraIncomeRaw}
                  onChange={(e) => setExtraIncomeRaw(e.target.value)}
                  className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] tabular-nums"
                />
              </div>
              <div>
                <label className="block text-[11px] text-[var(--text-muted)] mb-1">
                  Simulasi Pengeluaran Ekstra / Hari
                </label>
                <input
                  type="text"
                  inputMode="numeric"
                  value={extraDailyExpRaw}
                  onChange={(e) => setExtraDailyExpRaw(e.target.value)}
                  className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] tabular-nums"
                />
              </div>
              <label className="flex items-center gap-2 min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] cursor-pointer self-end">
                <input
                  type="checkbox"
                  checked={includeEstimated}
                  onChange={(e) => setIncludeEstimated(e.target.checked)}
                />
                <span>Sertakan rata-rata variabel 30 hari</span>
              </label>
            </div>
          </div>

          {(forecast.deficitDayCount > 0 || forecast.lowBalanceAlertCount > 0) && (
            <div className="rounded-2xl border border-[var(--warning-color)]/40 bg-[var(--warning-color)]/10 p-4 flex items-start gap-3 text-xs">
              <AlertTriangle className="w-4 h-4 text-[var(--warning-color)] shrink-0 mt-0.5" />
              <div>
                <p className="font-bold text-[var(--text-primary)]">
                  Peringatan Arus Kas Proyeksi ({forecast.lowBalanceAlertCount} hari di bawah ambang batas)
                </p>
                <p className="text-[var(--text-secondary)]">
                  Saldo minimum terproyeksi {formatIDR(forecast.minimumProjectedBalance, hideAmounts)} pada{' '}
                  {forecast.minimumBalanceDateLabel}. {forecast.deficitDayCount > 0 ? `${forecast.deficitDayCount} hari terproyeksi negatif.` : ''}
                </p>
              </div>
            </div>
          )}

          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <FinanceSummaryCard
              label="Saldo Awal Kas Aktif"
              value={formatIDR(forecast.startingCashBalance, hideAmounts)}
              sublabel="Dari akun non-arsip"
            />
            <FinanceSummaryCard
              label={`Saldo Akhir (${horizonDays} Hr)`}
              value={formatIDR(forecast.endingProjectedBalance, hideAmounts)}
              sublabel="Saldo proyeksi"
              tone={forecast.endingProjectedBalance >= 0 ? 'income' : 'expense'}
            />
            <FinanceSummaryCard
              label="Arus Masuk Terproyeksi"
              value={formatIDR(forecast.totalProjectedInflow, hideAmounts, true)}
              sublabel="Jadwal + simulasi hipotetis"
              tone="income"
            />
            <FinanceSummaryCard
              label="Arus Keluar Terproyeksi"
              value={formatIDR(-forecast.totalProjectedOutflow, hideAmounts)}
              sublabel={`Saldo terendah: ${formatIDR(forecast.minimumProjectedBalance, hideAmounts)}`}
              tone="expense"
            />
          </div>

          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">
              Linimasa Saldo Harian ({horizonDays} Hari Ke Depan)
            </h2>
            <div className="divide-y divide-[var(--border-subtle)] max-h-80 overflow-y-auto">
              {forecast.points.map((pt) => (
                <div key={pt.dayKey} className="py-2.5 flex items-center justify-between gap-3 text-xs">
                  <div className="min-w-0">
                    <p className="font-medium text-[var(--text-primary)]">
                      Hari +{pt.dayIndex} · {pt.dateLabel}
                    </p>
                    <p className="text-[var(--text-muted)] truncate">
                      {pt.sourceNotes.length > 0
                        ? pt.sourceNotes.join(' · ')
                        : includeEstimated
                          ? 'Estimasi pengeluaran harian rata-rata'
                          : 'Tidak ada item terjadwal'}
                    </p>
                  </div>
                  <div className="text-right tabular-nums shrink-0">
                    <p
                      className={`font-bold ${
                        pt.projectedBalance < 0
                          ? 'text-[var(--expense-color)]'
                          : pt.hasDeficitWarning
                            ? 'text-[var(--warning-color)]'
                            : 'text-[var(--income-color)]'
                      }`}
                    >
                      {formatIDR(pt.projectedBalance, hideAmounts)}
                    </p>
                  </div>
                </div>
              ))}
            </div>
          </div>
        </div>
      )}

      {/* M20: NET WORTH HISTORY */}
      {subTab === 'NET_WORTH' && (
        <div className="space-y-5">
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 flex flex-wrap items-center justify-between gap-3">
            <div>
              <h2 className="text-sm font-bold text-[var(--text-primary)]">
                Riwayat Kekayaan Bersih (Aset - Liabilitas)
              </h2>
              <p className="text-xs text-[var(--text-muted)]">
                Memisahkan snapshot tersimpan aktual (ACTUAL), rekonstruksi buku besar historis (ESTIMATE), dan posisi langsung saat ini
              </p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface-elevated)]">
                {(['MONTHLY', 'QUARTERLY', 'YEARLY'] as const).map((g) => (
                  <button
                    key={g}
                    type="button"
                    onClick={() => setNwGranularity(g)}
                    className={`min-h-[34px] px-2.5 rounded-lg text-xs font-medium cursor-pointer ${
                      nwGranularity === g
                        ? 'bg-[var(--accent-primary)] text-white'
                        : 'text-[var(--text-secondary)]'
                    }`}
                  >
                    {g === 'MONTHLY' ? 'Bulanan' : g === 'QUARTERLY' ? 'Kuartalan' : 'Tahunan'}
                  </button>
                ))}
              </div>
              <button
                type="button"
                onClick={async () => {
                  await onCaptureNetWorthSnapshot();
                  setNwFeedback('Snapshot kekayaan bersih bulan berjalan berhasil disimpan sebagai ACTUAL.');
                }}
                className="min-h-[38px] px-3.5 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
              >
                <Camera className="w-3.5 h-3.5" />
                <span>Simpan Snapshot Aktual</span>
              </button>
            </div>
          </div>

          {nwFeedback && <p className="text-xs font-medium text-[var(--income-color)]">{nwFeedback}</p>}

          {nwSeries.some((p) => p.isStale) && (
            <div className="rounded-2xl border border-[var(--warning-color)]/40 bg-[var(--warning-color)]/10 p-4 text-xs text-[var(--text-secondary)]">
              Sebagian snapshot tersimpan ditandai usang karena ada transaksi mundur (backdated) yang dicatat setelah tanggal snapshot.
            </div>
          )}

          {/* Chart */}
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
            <h3 className="text-sm font-semibold text-[var(--text-primary)]">Grafik Tren Kekayaan Bersih</h3>
            <div className="grid grid-cols-3 sm:grid-cols-6 gap-3 items-end h-44 pt-4">
              {(() => {
                const maxAbs = Math.max(1, ...nwSeries.map((p) => Math.abs(p.netWorth)));
                return nwSeries.map((pt) => {
                  const pct = Math.max(8, Math.round((Math.abs(pt.netWorth) / maxAbs) * 100));
                  return (
                    <div key={pt.periodKey} className="h-full flex flex-col justify-end items-center gap-2">
                      <div className="w-full flex-1 flex items-end justify-center">
                        <div
                          className={`w-6 sm:w-8 rounded-t-lg ${
                            pt.netWorth >= 0 ? 'bg-[var(--income-color)]' : 'bg-[var(--expense-color)]'
                          }`}
                          style={{ height: `${pct}%` }}
                          title={`${pt.label}: ${formatIDR(pt.netWorth, hideAmounts)}`}
                        />
                      </div>
                      <span className="text-[11px] text-[var(--text-muted)] text-center">{pt.label}</span>
                    </div>
                  );
                });
              })()}
            </div>
          </div>

          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <h3 className="text-sm font-semibold text-[var(--text-primary)]">Rincian Aset vs Liabilitas</h3>
            <div className="divide-y divide-[var(--border-subtle)]">
              {nwSeries.map((pt) => (
                <div
                  key={pt.periodKey}
                  className="py-3 grid grid-cols-2 sm:grid-cols-5 gap-2 items-center text-xs"
                >
                  <div>
                    <p className="font-semibold text-[var(--text-primary)]">{pt.label}</p>
                    <p className="text-[11px] text-[var(--text-muted)]">
                      {pt.kind === 'ACTUAL'
                        ? 'Snapshot Aktual'
                        : pt.kind === 'CURRENT'
                          ? 'Posisi Live'
                          : 'Estimasi Rekonstruksi'}
                      {pt.isStale ? ' · Perlu Pembaruan' : ''}
                    </p>
                  </div>
                  <div className="tabular-nums text-[var(--text-secondary)]">
                    Kas: {formatIDR(pt.totalCash, hideAmounts)}
                  </div>
                  <div className="tabular-nums text-[var(--text-secondary)]">
                    Piutang: {formatIDR(pt.totalReceivables, hideAmounts)}
                  </div>
                  <div className="tabular-nums text-[var(--expense-color)]">
                    Utang: {formatIDR(pt.totalLiabilities, hideAmounts)}
                  </div>
                  <div
                    className={`tabular-nums font-bold sm:text-right ${
                      pt.netWorth >= 0 ? 'text-[var(--income-color)]' : 'text-[var(--expense-color)]'
                    }`}
                  >
                    {formatIDR(pt.netWorth, hideAmounts)}
                  </div>
                </div>
              ))}
            </div>
          </div>

          <p className="text-[11px] text-[var(--text-muted)]">
            Snapshot tersimpan terakhir: {snapshot.netWorthSnapshots[0] ? formatDateID(snapshot.netWorthSnapshots[0].timestamp) : 'Belum ada snapshot manual'}.
          </p>
        </div>
      )}
    </div>
  );
}
