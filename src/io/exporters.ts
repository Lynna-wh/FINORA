import JSZip from 'jszip';
import { jsPDF } from 'jspdf';
import type { FinoraSnapshot, PeriodRange, Transaction } from '../domain/types';
import { formatDateID, formatIDR, jakartaDateStartMillis, parseRupiahInput } from '../domain/formatters';
import {
  computeAllAccountBalances,
  computeBudgetStatuses,
  computeCategoryBreakdown,
  computeFinancialPosition,
  computePeriodSummary,
  isActiveTransaction,
} from '../domain/financialEngine';

function escapeCsvCell(value: string | number): string {
  const str = String(value);
  if (/[",\n\r]/.test(str)) {
    return `"${str.replace(/"/g, '""')}"`;
  }
  return str;
}

/**
 * Exports transactions and summary metrics as RFC-4180 CSV.
 */
export function generateTransactionsCsv(
  snapshot: FinoraSnapshot,
  range?: PeriodRange,
): string {
  const accMap = new Map(snapshot.accounts.map((a) => [a.id, a.name]));
  const catMap = new Map(snapshot.categories.map((c) => [c.id, c.name]));

  const rows: string[][] = [
    ['Tanggal', 'Tipe', 'Deskripsi', 'Kategori', 'Akun', 'Akun Tujuan', 'Nominal IDR', 'Status', 'Catatan'],
  ];

  const txs = snapshot.transactions
    .filter((t) => isActiveTransaction(t))
    .filter((t) => (!range ? true : t.dateMillis >= range.startMillis && t.dateMillis <= range.endMillis))
    .sort((a, b) => b.dateMillis - a.dateMillis);

  for (const tx of txs) {
    rows.push([
      formatDateID(tx.dateMillis, 'YYYY-MM-DD'),
      tx.type,
      tx.description,
      tx.categoryId ? catMap.get(tx.categoryId) ?? 'Lainnya' : '-',
      accMap.get(tx.accountId) ?? tx.accountId,
      tx.destinationAccountId ? accMap.get(tx.destinationAccountId) ?? tx.destinationAccountId : '-',
      String(tx.amount),
      tx.status,
      tx.notes,
    ]);
  }

  return rows.map((r) => r.map(escapeCsvCell).join(',')).join('\r\n');
}

function xmlEscape(val: string): string {
  return val
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function buildWorksheetXml(rows: Array<Array<string | number>>): string {
  const rowXml = rows
    .map((cells, rIdx) => {
      const cellXml = cells
        .map((val, cIdx) => {
          const colLetter = String.fromCharCode(65 + (cIdx % 26));
          const ref = `${colLetter}${rIdx + 1}`;
          if (typeof val === 'number' && Number.isFinite(val)) {
            return `<c r="${ref}" t="n"><v>${Math.trunc(val)}</v></c>`;
          }
          return `<c r="${ref}" t="inlineStr"><is><t>${xmlEscape(String(val))}</t></is></c>`;
        })
        .join('');
      return `<row r="${rIdx + 1}">${cellXml}</row>`;
    })
    .join('');

  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetData>${rowXml}</sheetData>
</worksheet>`;
}

/**
 * Generates a valid multi-sheet OpenXML (.xlsx) workbook with numeric cell types.
 */
export async function generateFinancialXlsx(
  snapshot: FinoraSnapshot,
  range: PeriodRange,
): Promise<Uint8Array> {
  const summary = computePeriodSummary(snapshot, range);
  const position = computeFinancialPosition(snapshot);
  const balances = computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries);
  const budgets = computeBudgetStatuses(snapshot);
  const accMap = new Map(snapshot.accounts.map((a) => [a.id, a.name]));
  const catMap = new Map(snapshot.categories.map((c) => [c.id, c.name]));

  const sheetSummary: Array<Array<string | number>> = [
    ['Laporan Keuangan FINORA', range.label],
    ['Mata Uang', 'IDR'],
    ['Total Pemasukan', summary.totalIncome],
    ['Total Pengeluaran', summary.totalExpense],
    ['Arus Kas Bersih', summary.netCashFlow],
    ['Transfer Masuk', summary.incomingTransfers],
    ['Transfer Keluar', summary.outgoingTransfers],
    ['Total Kas Tersedia', position.totalAvailableCash],
    ['Total Aset', position.totalAssets],
    ['Total Liabilitas', position.totalLiabilities],
    ['Kekayaan Bersih', position.netWorth],
  ];

  const sheetTransactions: Array<Array<string | number>> = [
    ['Tanggal', 'Tipe', 'Deskripsi', 'Kategori', 'Akun', 'Tujuan', 'Nominal', 'Status', 'Catatan'],
    ...snapshot.transactions
      .filter((t) => isActiveTransaction(t) && t.dateMillis >= range.startMillis && t.dateMillis <= range.endMillis)
      .sort((a, b) => b.dateMillis - a.dateMillis)
      .map((t) => [
        formatDateID(t.dateMillis, 'YYYY-MM-DD'),
        t.type,
        t.description,
        t.categoryId ? catMap.get(t.categoryId) ?? '-' : '-',
        accMap.get(t.accountId) ?? t.accountId,
        t.destinationAccountId ? accMap.get(t.destinationAccountId) ?? '-' : '-',
        t.amount,
        t.status,
        t.notes,
      ]),
  ];

  const sheetAccounts: Array<Array<string | number>> = [
    ['Nama Akun', 'Tipe', 'Saldo Awal', 'Saldo Saat Ini', 'Status', 'Arsip'],
    ...snapshot.accounts.map((a) => [
      a.name,
      a.type,
      a.openingBalance,
      balances.get(a.id) ?? 0,
      a.isActive ? 'Aktif' : 'Nonaktif',
      a.isArchived ? 'Ya' : 'Tidak',
    ]),
  ];

  const sheetBudgets: Array<Array<string | number>> = [
    ['Nama Anggaran', 'Kategori', 'Periode', 'Batas', 'Terpakai', 'Sisa', 'Utilisasi %'],
    ...budgets.map((b) => [
      b.budget.name,
      b.categoryName,
      b.budget.periodType,
      b.budget.limitAmount,
      b.spentAmount,
      b.remainingAmount,
      Math.trunc(b.utilizationBps / 100),
    ]),
  ];

  const sheetDebts: Array<Array<string | number>> = [
    ['Pihak', 'Arah', 'Pokok', 'Sudah Dibayar', 'Sisa Pokok', 'Total Bunga', 'Status'],
    ...snapshot.debts.map((d) => [
      d.counterpartyName,
      d.direction === 'BORROWED' ? 'Utang' : 'Piutang',
      d.principalAmount,
      d.paidPrincipalAmount,
      Math.max(0, d.principalAmount - d.paidPrincipalAmount),
      d.interestPaidOrReceived,
      d.isSettled ? 'Lunas' : 'Aktif',
    ]),
  ];

  const sheets = [
    { name: 'Ringkasan', rows: sheetSummary },
    { name: 'Transaksi', rows: sheetTransactions },
    { name: 'Akun', rows: sheetAccounts },
    { name: 'Anggaran', rows: sheetBudgets },
    { name: 'Utang_Piutang', rows: sheetDebts },
  ];

  const zip = new JSZip();
  zip.file(
    '[Content_Types].xml',
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  ${sheets
    .map(
      (_, i) =>
        `<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>`,
    )
    .join('\n  ')}
</Types>`,
  );

  zip.file(
    '_rels/.rels',
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>`,
  );

  zip.file(
    'xl/workbook.xml',
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    ${sheets
      .map((s, i) => `<sheet name="${xmlEscape(s.name)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>`)
      .join('\n    ')}
  </sheets>
</workbook>`,
  );

  zip.file(
    'xl/_rels/workbook.xml.rels',
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  ${sheets
    .map(
      (_, i) =>
        `<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>`,
    )
    .join('\n  ')}
</Relationships>`,
  );

  sheets.forEach((s, i) => {
    zip.file(`xl/worksheets/sheet${i + 1}.xml`, buildWorksheetXml(s.rows));
  });

  return zip.generateAsync({ type: 'uint8array' });
}

/**
 * Generates an offline PDF financial report with tables and visual category bars.
 */
export function generateFinancialPdf(
  snapshot: FinoraSnapshot,
  range: PeriodRange,
): Uint8Array {
  const doc = new jsPDF({ orientation: 'portrait', unit: 'mm', format: 'a4' });
  const summary = computePeriodSummary(snapshot, range);
  const position = computeFinancialPosition(snapshot);
  const expenseCats = computeCategoryBreakdown(snapshot, range, 'EXPENSE');
  const balances = computeAllAccountBalances(snapshot.accounts, snapshot.ledgerEntries);

  doc.setFillColor(15, 18, 33);
  doc.rect(0, 0, 210, 34, 'F');
  doc.setTextColor(248, 250, 252);
  doc.setFontSize(18);
  doc.text('FINORA — Laporan Keuangan Pribadi', 14, 15);
  doc.setFontSize(10);
  doc.setTextColor(180, 190, 215);
  doc.text(`Periode: ${range.label}  |  Mata Uang: IDR  |  Dicetak: ${formatDateID(Date.now())}`, 14, 24);

  let y = 44;
  doc.setTextColor(15, 23, 42);
  doc.setFontSize(12);
  doc.text('Ringkasan Posisi & Arus Kas', 14, y);
  y += 6;

  const summaryRows: Array<[string, string]> = [
    ['Total Pemasukan', formatIDR(summary.totalIncome)],
    ['Total Pengeluaran', formatIDR(summary.totalExpense)],
    ['Arus Kas Bersih', formatIDR(summary.netCashFlow, false, true)],
    ['Total Kas Tersedia (Akun Aktif)', formatIDR(position.totalAvailableCash)],
    ['Total Aset (Termasuk Piutang)', formatIDR(position.totalAssets)],
    ['Total Liabilitas (Utang Aktif)', formatIDR(position.totalLiabilities)],
    ['Kekayaan Bersih (Net Worth)', formatIDR(position.netWorth)],
  ];

  doc.setFontSize(9.5);
  for (const [label, value] of summaryRows) {
    doc.setDrawColor(226, 232, 240);
    doc.line(14, y + 2, 196, y + 2);
    doc.text(label, 14, y);
    doc.text(value, 196, y, { align: 'right' });
    y += 7;
  }

  y += 4;
  doc.setFontSize(12);
  doc.text('Distribusi Pengeluaran per Kategori', 14, y);
  y += 6;
  doc.setFontSize(9);

  if (expenseCats.length === 0) {
    doc.text('Belum ada pengeluaran pada periode ini.', 14, y);
    y += 8;
  } else {
    for (const cat of expenseCats.slice(0, 8)) {
      const pct = Math.min(100, Math.trunc(cat.percentageBps / 100));
      doc.text(`${cat.categoryName} (${pct}%)`, 14, y);
      doc.text(formatIDR(cat.amount), 196, y, { align: 'right' });
      doc.setFillColor(226, 232, 240);
      doc.rect(14, y + 1.5, 130, 2.5, 'F');
      doc.setFillColor(124, 92, 255);
      doc.rect(14, y + 1.5, Math.max(2, (130 * pct) / 100), 2.5, 'F');
      y += 9;
    }
  }

  y += 4;
  if (y > 240) {
    doc.addPage();
    y = 20;
  }
  doc.setFontSize(12);
  doc.text('Saldo Akun & Dompet', 14, y);
  y += 6;
  doc.setFontSize(9.5);
  for (const acc of snapshot.accounts) {
    doc.text(`${acc.name} (${acc.type})`, 14, y);
    doc.text(formatIDR(balances.get(acc.id) ?? 0), 196, y, { align: 'right' });
    y += 6;
  }

  const arr = doc.output('arraybuffer');
  return new Uint8Array(arr);
}

/**
 * Parses RFC-4180 CSV text into string rows safely.
 */
export function parseCsvRows(csvText: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let inQuotes = false;

  for (let i = 0; i < csvText.length; i++) {
    const ch = csvText[i];
    const next = csvText[i + 1];

    if (inQuotes) {
      if (ch === '"' && next === '"') {
        cell += '"';
        i += 1;
      } else if (ch === '"') {
        inQuotes = false;
      } else {
        cell += ch;
      }
    } else {
      if (ch === '"') {
        inQuotes = true;
      } else if (ch === ',') {
        row.push(cell.trim());
        cell = '';
      } else if (ch === '\r' && next === '\n') {
        row.push(cell.trim());
        if (row.some((c) => c.length > 0)) rows.push(row);
        row = [];
        cell = '';
        i += 1;
      } else if (ch === '\n' || ch === '\r') {
        row.push(cell.trim());
        if (row.some((c) => c.length > 0)) rows.push(row);
        row = [];
        cell = '';
      } else {
        cell += ch;
      }
    }
  }

  if (cell.length > 0 || row.length > 0) {
    row.push(cell.trim());
    if (row.some((c) => c.length > 0)) rows.push(row);
  }
  return rows;
}

export interface CsvColumnMapping {
  dateCol: number;
  typeCol: number;
  descriptionCol: number;
  amountCol: number;
  categoryCol: number;
  accountCol: number;
  notesCol: number;
}

export interface CsvPreviewRow {
  rowIndex: number;
  valid: boolean;
  isDuplicate: boolean;
  error?: string;
  parsed?: {
    dateMillis: number;
    type: 'INCOME' | 'EXPENSE';
    description: string;
    amount: number;
    categoryId: string | null;
    accountId: string;
    notes: string;
  };
}

function sanitizeImportedText(raw: string): string {
  const trimmed = raw.trim();
  if (/^[=+\-@\t\r]/.test(trimmed)) {
    return trimmed.replace(/^[=+\-@\t\r]+/, '').trim();
  }
  return trimmed;
}

function parseFlexibleDateMillis(raw: string): number | null {
  const s = raw.trim();
  const iso = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(s);
  if (iso) {
    return jakartaDateStartMillis(Number(iso[1]), Number(iso[2]), Number(iso[3])) + 12 * 3600 * 1000;
  }
  const dmy = /^(\d{1,2})[/-](\d{1,2})[/-](\d{4})$/.exec(s);
  if (dmy) {
    return jakartaDateStartMillis(Number(dmy[3]), Number(dmy[2]), Number(dmy[1])) + 12 * 3600 * 1000;
  }
  // Support Excel serial date numbers (days since 1899-12-30)
  if (/^\d{5}(\.\d+)?$/.test(s)) {
    const serial = Math.floor(Number(s));
    if (serial >= 25569 && serial <= 73050) {
      const utcMs = (serial - 25569) * 86400 * 1000 + 12 * 3600 * 1000;
      return utcMs - 7 * 3600 * 1000;
    }
  }
  return null;
}

function decodeXmlEntities(str: string): string {
  return str
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');
}

function colRefToIndex(ref: string): number {
  const letters = /^[A-Z]+/.exec(ref.toUpperCase())?.[0] ?? 'A';
  let idx = 0;
  for (let i = 0; i < letters.length; i++) {
    idx = idx * 26 + (letters.charCodeAt(i) - 64);
  }
  return Math.max(0, idx - 1);
}

export interface XlsxSheetData {
  name: string;
  rows: string[][];
}

/**
 * Parses an OpenXML (.xlsx) file completely offline via JSZip with row limits and validation.
 */
export async function parseXlsxWorkbook(bytes: Uint8Array | ArrayBuffer): Promise<XlsxSheetData[]> {
  let zip: JSZip;
  try {
    zip = await JSZip.loadAsync(bytes);
  } catch {
    throw new Error('Berkas XLSX tidak valid atau rusak (gagal membaca arsip ZIP).');
  }

  const workbookFile = zip.file('xl/workbook.xml');
  const relsFile = zip.file('xl/_rels/workbook.xml.rels');
  if (!workbookFile) {
    throw new Error('Berkas XLSX tidak memiliki struktur xl/workbook.xml yang valid.');
  }

  const sharedStrings: string[] = [];
  const sstFile = zip.file('xl/sharedStrings.xml');
  if (sstFile) {
    const sstXml = await sstFile.async('string');
    const siMatches = sstXml.matchAll(/<si\b[^>]*>([\s\S]*?)<\/si>/g);
    for (const m of siMatches) {
      const texts = [...m[1].matchAll(/<t\b[^>]*>([\s\S]*?)<\/t>/g)].map((t) =>
        decodeXmlEntities(t[1]),
      );
      sharedStrings.push(texts.join(''));
    }
  }

  const relTargets = new Map<string, string>();
  if (relsFile) {
    const relsXml = await relsFile.async('string');
    for (const m of relsXml.matchAll(/<Relationship\b[^>]*Id="([^"]+)"[^>]*Target="([^"]+)"/g)) {
      const target = m[2].startsWith('/') ? m[2].slice(1) : `xl/${m[2].replace(/^\.\//, '')}`;
      relTargets.set(m[1], target);
    }
  }

  const wbXml = await workbookFile.async('string');
  const sheetDefs: Array<{ name: string; target: string }> = [];
  let sheetIdx = 1;
  for (const m of wbXml.matchAll(/<sheet\b([^>]*)\/?>/g)) {
    const attrs = m[1];
    const name = decodeXmlEntities(/name="([^"]+)"/.exec(attrs)?.[1] ?? `Sheet ${sheetIdx}`);
    const rId = /r:id="([^"]+)"/.exec(attrs)?.[1];
    const target = (rId && relTargets.get(rId)) || `xl/worksheets/sheet${sheetIdx}.xml`;
    sheetDefs.push({ name, target });
    sheetIdx += 1;
  }

  if (sheetDefs.length === 0) {
    throw new Error('Berkas XLSX tidak memiliki lembar kerja (worksheet).');
  }

  const result: XlsxSheetData[] = [];
  const MAX_ROWS = 25_000;

  for (const def of sheetDefs) {
    const wsFile = zip.file(def.target);
    if (!wsFile) continue;
    const wsXml = await wsFile.async('string');
    const rows: string[][] = [];

    for (const rMatch of wsXml.matchAll(/<row\b[^>]*>([\s\S]*?)<\/row>/g)) {
      if (rows.length >= MAX_ROWS) break;
      const rowCells: string[] = [];
      for (const cMatch of rMatch[1].matchAll(/<c\b([^>]*)>([\s\S]*?)<\/c>/g)) {
        const cAttrs = cMatch[1];
        const cBody = cMatch[2];
        const ref = /\br="([A-Z]+\d+)"/.exec(cAttrs)?.[1] ?? 'A1';
        const colIdx = colRefToIndex(ref);
        const typeAttr = /\bt="([^"]+)"/.exec(cAttrs)?.[1] ?? '';

        let val = '';
        if (typeAttr === 'inlineStr') {
          val = [...cBody.matchAll(/<t\b[^>]*>([\s\S]*?)<\/t>/g)]
            .map((t) => decodeXmlEntities(t[1]))
            .join('');
        } else {
          const vRaw = /<v\b[^>]*>([\s\S]*?)<\/v>/.exec(cBody)?.[1] ?? '';
          if (typeAttr === 's') {
            val = sharedStrings[Number(vRaw)] ?? '';
          } else {
            val = decodeXmlEntities(vRaw);
          }
        }
        while (rowCells.length <= colIdx) rowCells.push('');
        rowCells[colIdx] = val.trim();
      }
      if (rowCells.some((c) => c.length > 0)) {
        rows.push(rowCells);
      }
    }
    result.push({ name: def.name, rows });
  }

  return result;
}

export function previewCsvImport(
  rows: string[][],
  hasHeader: boolean,
  mapping: CsvColumnMapping,
  snapshot: FinoraSnapshot,
  fallbackAccountId: string,
): CsvPreviewRow[] {
  const dataRows = hasHeader ? rows.slice(1) : rows;
  const catByName = new Map(snapshot.categories.map((c) => [c.name.toLowerCase(), c]));
  const accByName = new Map(snapshot.accounts.map((a) => [a.name.toLowerCase(), a]));

  return dataRows.map((cols, idx) => {
    const rowIndex = hasHeader ? idx + 2 : idx + 1;
    const rawDate = cols[mapping.dateCol] ?? '';
    const rawAmount = cols[mapping.amountCol] ?? '';
    const rawType = (cols[mapping.typeCol] ?? '').toLowerCase();
    const rawDesc = sanitizeImportedText(cols[mapping.descriptionCol] ?? '');
    const rawCat = (cols[mapping.categoryCol] ?? '').trim().toLowerCase();
    const rawAcc = (cols[mapping.accountCol] ?? '').trim().toLowerCase();
    const rawNotes = mapping.notesCol >= 0 ? sanitizeImportedText(cols[mapping.notesCol] ?? '') : '';

    const dateMillis = parseFlexibleDateMillis(rawDate);
    if (!dateMillis) {
      return { rowIndex, valid: false, isDuplicate: false, error: `Tanggal tidak valid: "${rawDate}"` };
    }
    const amount = parseRupiahInput(rawAmount);
    if (amount === null || amount <= 0) {
      return { rowIndex, valid: false, isDuplicate: false, error: `Nominal tidak valid: "${rawAmount}"` };
    }

    const type: 'INCOME' | 'EXPENSE' =
      rawType.includes('income') || rawType.includes('pemasukan') || rawType.includes('masuk')
        ? 'INCOME'
        : 'EXPENSE';

    const matchedAcc = accByName.get(rawAcc)?.id ?? fallbackAccountId;
    if (!matchedAcc) {
      return { rowIndex, valid: false, isDuplicate: false, error: 'Akun tujuan/sumber tidak tersedia.' };
    }

    const matchedCat = catByName.get(rawCat);
    const categoryId =
      matchedCat && matchedCat.kind === type
        ? matchedCat.id
        : type === 'INCOME'
          ? 'cat-inc-other'
          : 'cat-exp-other';

    const dayKey = formatDateID(dateMillis, 'YYYY-MM-DD');
    const isDuplicate = snapshot.transactions.some(
      (t) =>
        isActiveTransaction(t) &&
        t.amount === amount &&
        t.type === type &&
        t.accountId === matchedAcc &&
        formatDateID(t.dateMillis, 'YYYY-MM-DD') === dayKey &&
        t.description.toLowerCase() === (rawDesc || 'Transaksi Impor').toLowerCase(),
    );

    return {
      rowIndex,
      valid: true,
      isDuplicate,
      parsed: {
        dateMillis,
        type,
        description: rawDesc || 'Transaksi Impor',
        amount,
        categoryId,
        accountId: matchedAcc,
        notes: rawNotes,
      },
    };
  });
}

export const previewTabularImport = previewCsvImport;

