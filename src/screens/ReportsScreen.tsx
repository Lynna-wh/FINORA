import React, { useMemo, useState } from 'react';
import { Download, FileSpreadsheet, FileText, Upload, X } from 'lucide-react';
import type { FinoraSnapshot, PeriodPreset } from '../domain/types';
import {
  formatBasisPointsPercent,
  formatIDR,
  getPeriodRange,
} from '../domain/formatters';
import {
  computeCategoryBreakdown,
  computeFinancialPosition,
  computeMonthlyTrend,
  computePeriodSummary,
  generateHonestInsights,
} from '../domain/financialEngine';
import {
  generateFinancialPdf,
  generateFinancialXlsx,
  generateTransactionsCsv,
  parseCsvRows,
  parseXlsxWorkbook,
  previewTabularImport,
  type CsvColumnMapping,
  type XlsxSheetData,
} from '../io/exporters';
import {
  FinanceSummaryCard,
  FinancialChart,
  FinancialInsightCard,
  PeriodSelector,
} from '../components/DesignSystem';

function downloadBlob(data: BlobPart, filename: string, mime: string) {
  const blob = new Blob([data], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function ReportsScreen({
  snapshot,
  onImportTransactions,
}: {
  snapshot: FinoraSnapshot;
  onImportTransactions: (
    rows: Array<{
      dateMillis: number;
      type: 'INCOME' | 'EXPENSE';
      description: string;
      amount: number;
      categoryId: string | null;
      accountId: string;
      notes: string;
    }>,
  ) => Promise<void>;
}) {
  const [periodPreset, setPeriodPreset] = useState<PeriodPreset>('MONTH');
  const [exportStatus, setExportStatus] = useState<string | null>(null);
  const [showCsvImport, setShowCsvImport] = useState(false);

  // CSV & XLSX Import state
  const [xlsxSheets, setXlsxSheets] = useState<XlsxSheetData[]>([]);
  const [selectedSheetIdx, setSelectedSheetIdx] = useState(0);
  const [csvRows, setCsvRows] = useState<string[][]>([]);
  const [hasHeader, setHasHeader] = useState(true);
  const [skipDuplicates, setSkipDuplicates] = useState(true);
  const [mapping, setMapping] = useState<CsvColumnMapping>({
    dateCol: 0,
    typeCol: 1,
    descriptionCol: 2,
    categoryCol: 3,
    accountCol: 4,
    amountCol: 6,
    notesCol: 8,
  });
  const [importFeedback, setImportFeedback] = useState<string | null>(null);
  const [importError, setImportError] = useState<string | null>(null);

  const hideAmounts = snapshot.settings.hideAmounts;
  const range = useMemo(
    () => getPeriodRange(periodPreset, Date.now(), snapshot.settings.firstDayOfWeek),
    [periodPreset, snapshot.settings.firstDayOfWeek],
  );

  const summary = useMemo(() => computePeriodSummary(snapshot, range), [snapshot, range]);
  const position = useMemo(() => computeFinancialPosition(snapshot), [snapshot]);
  const incomeBreakdown = useMemo(
    () => computeCategoryBreakdown(snapshot, range, 'INCOME'),
    [snapshot, range],
  );
  const expenseBreakdown = useMemo(
    () => computeCategoryBreakdown(snapshot, range, 'EXPENSE'),
    [snapshot, range],
  );
  const trend = useMemo(() => computeMonthlyTrend(snapshot, 6), [snapshot]);
  const insights = useMemo(() => generateHonestInsights(snapshot), [snapshot]);

  const activeTrendMonths = trend.filter((m) => m.income > 0);
  const averageMonthlyIncome =
    activeTrendMonths.length > 0
      ? Math.trunc(
          activeTrendMonths.reduce((s, m) => s + m.income, 0) / activeTrendMonths.length,
        )
      : 0;

  const fallbackAccountId =
    snapshot.settings.defaultAccountId ?? snapshot.accounts[0]?.id ?? '';

  const csvPreview = useMemo(() => {
    if (csvRows.length === 0) return [];
    return previewTabularImport(csvRows, hasHeader, mapping, snapshot, fallbackAccountId);
  }, [csvRows, hasHeader, mapping, snapshot, fallbackAccountId]);

  const handleExportPdf = () => {
    const pdfBytes = generateFinancialPdf(snapshot, range);
    downloadBlob(pdfBytes.buffer as ArrayBuffer, `FINORA-Laporan-${periodPreset.toLowerCase()}.pdf`, 'application/pdf');
    setExportStatus('Laporan PDF berhasil dibuat dan diunduh secara offline.');
  };

  const handleExportCsv = () => {
    const csv = generateTransactionsCsv(snapshot, range);
    downloadBlob(csv, `FINORA-Transaksi-${periodPreset.toLowerCase()}.csv`, 'text/csv;charset=utf-8');
    setExportStatus('Berkas CSV berhasil diekspor secara offline.');
  };

  const handleExportXlsx = async () => {
    const bytes = await generateFinancialXlsx(snapshot, range);
    downloadBlob(
      bytes.buffer as ArrayBuffer,
      `FINORA-Laporan-${periodPreset.toLowerCase()}.xlsx`,
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    );
    setExportStatus('Workbook XLSX multi-lembar berhasil diekspor secara offline.');
  };

  const handleTabularFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setImportFeedback(null);
    setImportError(null);
    setXlsxSheets([]);
    setSelectedSheetIdx(0);

    if (file.name.toLowerCase().endsWith('.xlsx')) {
      try {
        const buffer = await file.arrayBuffer();
        const sheets = await parseXlsxWorkbook(buffer);
        const preferredIdx = sheets.findIndex((s) => s.name.toLowerCase().includes('transaksi'));
        const startIdx = preferredIdx >= 0 ? preferredIdx : 0;
        setXlsxSheets(sheets);
        setSelectedSheetIdx(startIdx);
        setCsvRows(sheets[startIdx]?.rows ?? []);
      } catch (err) {
        setCsvRows([]);
        setImportError(err instanceof Error ? err.message : 'Gagal membaca berkas XLSX.');
      }
      return;
    }

    const reader = new FileReader();
    reader.onload = () => {
      const parsed = parseCsvRows(String(reader.result ?? ''));
      setCsvRows(parsed);
    };
    reader.readAsText(file);
  };

  const handleConfirmImport = async () => {
    const validRows = csvPreview.filter(
      (r) => r.valid && (!skipDuplicates || !r.isDuplicate) && r.parsed,
    );
    if (validRows.length === 0) {
      setImportFeedback('Tidak ada baris valid untuk diimpor.');
      return;
    }
    await onImportTransactions(validRows.map((r) => r.parsed!));
    setImportFeedback(`${validRows.length} transaksi valid berhasil diimpor ke buku besar.`);
    setCsvRows([]);
    setXlsxSheets([]);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Laporan & Analitik Keuangan
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Dihitung langsung dari mesin akuntansi yang sama dengan dasbor · {range.label}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => setShowCsvImport(true)}
            className="min-h-[40px] px-3 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1.5 cursor-pointer"
          >
            <Upload className="w-3.5 h-3.5" />
            <span>Impor CSV / XLSX</span>
          </button>
          <button
            type="button"
            onClick={handleExportCsv}
            className="min-h-[40px] px-3 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1.5 cursor-pointer"
          >
            <Download className="w-3.5 h-3.5" />
            <span>CSV</span>
          </button>
          <button
            type="button"
            onClick={handleExportXlsx}
            className="min-h-[40px] px-3 rounded-xl border border-[var(--border-subtle)] bg-[var(--bg-surface)] text-xs font-medium text-[var(--text-primary)] flex items-center gap-1.5 cursor-pointer"
          >
            <FileSpreadsheet className="w-3.5 h-3.5 text-[var(--income-color)]" />
            <span>XLSX</span>
          </button>
          <button
            type="button"
            onClick={handleExportPdf}
            className="min-h-[40px] px-3.5 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
          >
            <FileText className="w-3.5 h-3.5" />
            <span>Unduh PDF</span>
          </button>
        </div>
      </div>

      {exportStatus && (
        <p className="text-xs font-medium text-[var(--income-color)]" role="status">
          {exportStatus}
        </p>
      )}

      <PeriodSelector
        value={periodPreset}
        onChange={setPeriodPreset}
        presets={['TODAY', 'WEEK', 'MONTH', 'QUARTER', 'HALF_YEAR', 'YEAR', 'LIFETIME']}
      />

      {/* Reference Screen C summary row */}
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
        <FinanceSummaryCard
          label="Total Pemasukan"
          value={formatIDR(summary.totalIncome, hideAmounts, true)}
          sublabel={`Rata-rata bulanan ${formatIDR(averageMonthlyIncome, hideAmounts)}`}
          tone="income"
        />
        <FinanceSummaryCard
          label="Total Pengeluaran"
          value={formatIDR(-summary.totalExpense, hideAmounts)}
          sublabel={`Rata-rata harian ${formatIDR(summary.averageDailyExpense, hideAmounts)}`}
          tone="expense"
        />
        <FinanceSummaryCard
          label="Transfer Antar Akun"
          value={formatIDR(summary.outgoingTransfers, hideAmounts)}
          sublabel={`Masuk & keluar seimbang (Rp0 arus kas)`}
          tone="accent"
        />
        <FinanceSummaryCard
          label="Kekayaan Bersih"
          value={formatIDR(position.netWorth, hideAmounts)}
          sublabel={`Aset ${formatIDR(position.totalAssets, hideAmounts)} - Utang ${formatIDR(position.totalLiabilities, hideAmounts)}`}
        />
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <div className="lg:col-span-7">
          <FinancialChart
            data={trend}
            hideAmounts={hideAmounts}
            title="Perbandingan Historis Pemasukan & Pengeluaran"
          />
        </div>

        {/* Income category distribution (Reference Screen C) */}
        <div className="lg:col-span-5 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-4">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">
            Distribusi Sumber Pemasukan
          </h2>
          {incomeBreakdown.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)] py-6 text-center">
              Belum ada pemasukan tercatat pada periode {range.label}.
            </p>
          ) : (
            <div className="space-y-3">
              {incomeBreakdown.map((item) => (
                <div key={item.categoryId} className="space-y-1">
                  <div className="flex items-center justify-between text-xs">
                    <span className="font-medium text-[var(--text-primary)]">
                      {item.categoryName} · {formatBasisPointsPercent(item.percentageBps)}
                    </span>
                    <span className="tabular-nums font-semibold text-[var(--income-color)]">
                      {formatIDR(item.amount, hideAmounts)}
                    </span>
                  </div>
                  <div className="h-2 rounded-full bg-[var(--bg-surface-elevated)] overflow-hidden">
                    <div
                      className="h-full rounded-full"
                      style={{
                        width: `${Math.max(4, Math.trunc(item.percentageBps / 100))}%`,
                        backgroundColor: item.color,
                      }}
                    />
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Expense breakdown & insights */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <div className="lg:col-span-7 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">
            Rincian Pengeluaran Kategori
          </h2>
          {expenseBreakdown.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)]">
              Belum ada pengeluaran tercatat pada periode ini.
            </p>
          ) : (
            <div className="divide-y divide-[var(--border-subtle)]">
              {expenseBreakdown.map((cat) => (
                <div key={cat.categoryId} className="py-2.5 flex items-center justify-between text-xs">
                  <div className="flex items-center gap-2.5">
                    <span
                      className="w-3 h-3 rounded-sm shrink-0"
                      style={{ backgroundColor: cat.color }}
                    />
                    <span className="font-medium text-[var(--text-primary)]">{cat.categoryName}</span>
                    <span className="text-[var(--text-muted)]">· {cat.transactionCount} transaksi</span>
                  </div>
                  <div className="text-right tabular-nums">
                    <span className="font-semibold text-[var(--text-primary)]">
                      {formatIDR(cat.amount, hideAmounts)}
                    </span>
                    <span className="ml-2 text-[var(--text-muted)]">
                      ({formatBasisPointsPercent(cat.percentageBps)})
                    </span>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="lg:col-span-5 space-y-3">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">Analitik Perilaku</h2>
          {insights.map((ins) => (
            <FinancialInsightCard key={ins.id} insight={ins} />
          ))}
        </div>
      </div>

      {/* CSV & XLSX Import Modal (M10) */}
      {showCsvImport && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-2xl rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] max-h-[90vh] overflow-y-auto p-6 space-y-4">
            <div className="flex items-center justify-between">
              <div>
                <h2 className="text-base font-bold text-[var(--text-primary)]">
                  Impor Transaksi CSV & XLSX dengan Validasi
                </h2>
                <p className="text-xs text-[var(--text-muted)]">
                  Diproses 100% offline di perangkat dengan sanitasi formula dan deteksi duplikat
                </p>
              </div>
              <button
                type="button"
                onClick={() => setShowCsvImport(false)}
                className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <input
              type="file"
              accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
              onChange={handleTabularFile}
              className="block w-full text-xs text-[var(--text-secondary)]"
            />

            {importError && <p className="text-xs text-[var(--expense-color)]">{importError}</p>}

            {xlsxSheets.length > 1 && (
              <div className="flex items-center gap-2 text-xs">
                <label className="text-[var(--text-muted)]">Lembar Kerja XLSX:</label>
                <select
                  value={selectedSheetIdx}
                  onChange={(e) => {
                    const idx = Number(e.target.value);
                    setSelectedSheetIdx(idx);
                    setCsvRows(xlsxSheets[idx]?.rows ?? []);
                  }}
                  className="min-h-[36px] px-3 rounded-lg bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                >
                  {xlsxSheets.map((s, idx) => (
                    <option key={s.name} value={idx}>
                      {s.name} ({s.rows.length} baris)
                    </option>
                  ))}
                </select>
              </div>
            )}

            {csvRows.length > 0 && (
              <>
                <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 text-xs">
                  {(
                    [
                      ['dateCol', 'Kolom Tanggal'],
                      ['typeCol', 'Kolom Tipe'],
                      ['descriptionCol', 'Kolom Deskripsi'],
                      ['amountCol', 'Kolom Nominal'],
                      ['categoryCol', 'Kolom Kategori'],
                      ['accountCol', 'Kolom Akun'],
                      ['notesCol', 'Kolom Catatan'],
                    ] as const
                  ).map(([field, label]) => (
                    <div key={field}>
                      <label className="block text-[11px] text-[var(--text-muted)] mb-1">{label}</label>
                      <select
                        value={mapping[field]}
                        onChange={(e) =>
                          setMapping((m) => ({ ...m, [field]: Number(e.target.value) }))
                        }
                        className="w-full min-h-[36px] px-2 rounded-lg bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
                      >
                        {csvRows[0].map((col, idx) => (
                          <option key={idx} value={idx}>
                            #{idx + 1} ({col.slice(0, 14)})
                          </option>
                        ))}
                      </select>
                    </div>
                  ))}
                </div>

                <div className="flex flex-wrap items-center gap-4 text-xs">
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={hasHeader}
                      onChange={(e) => setHasHeader(e.target.checked)}
                    />
                    <span>Baris pertama adalah header</span>
                  </label>
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={skipDuplicates}
                      onChange={(e) => setSkipDuplicates(e.target.checked)}
                    />
                    <span>Lewati potensi duplikat</span>
                  </label>
                </div>

                <div className="rounded-2xl bg-[var(--bg-surface-elevated)] p-3 max-h-52 overflow-y-auto space-y-1.5 text-xs">
                  {csvPreview.slice(0, 25).map((row) => (
                    <div
                      key={row.rowIndex}
                      className="flex items-center justify-between gap-2 py-1 border-b border-[var(--border-subtle)] last:border-0"
                    >
                      <span className="truncate">
                        Baris {row.rowIndex}:{' '}
                        {row.valid
                          ? `${row.parsed?.description} (${formatIDR(row.parsed?.amount ?? 0)})`
                          : row.error}
                      </span>
                      <span
                        className={
                          !row.valid
                            ? 'text-[var(--expense-color)] shrink-0'
                            : row.isDuplicate
                              ? 'text-[var(--warning-color)] shrink-0'
                              : 'text-[var(--income-color)] shrink-0'
                        }
                      >
                        {!row.valid ? 'Galat' : row.isDuplicate ? 'Duplikat' : 'Valid'}
                      </span>
                    </div>
                  ))}
                </div>

                <div className="flex items-center justify-between gap-3">
                  <p className="text-xs text-[var(--text-muted)]">
                    Valid: {csvPreview.filter((r) => r.valid && (!skipDuplicates || !r.isDuplicate)).length} · Galat:{' '}
                    {csvPreview.filter((r) => !r.valid).length}
                  </p>
                  <button
                    type="button"
                    onClick={handleConfirmImport}
                    className="min-h-[42px] px-4 rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
                  >
                    Konfirmasi Impor Baris Valid
                  </button>
                </div>
              </>
            )}

            {importFeedback && (
              <p className="text-xs font-medium text-[var(--income-color)]">{importFeedback}</p>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
