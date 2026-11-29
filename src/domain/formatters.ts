import type { DateFormatOption, PeriodPreset, PeriodRange } from './types';

export const JAKARTA_TZ = 'Asia/Jakarta';

/**
 * Formats an integer Rupiah amount strictly without decimals:
 * Positive: Rp1.500.000
 * Negative: -Rp250.000
 */
export function formatIDR(amount: number, hideAmounts = false, showPlusSign = false): string {
  if (hideAmounts) {
    return 'Rp••••••';
  }
  const safeInt = Math.trunc(Number.isFinite(amount) ? amount : 0);
  const abs = Math.abs(safeInt);
  const formatted = new Intl.NumberFormat('id-ID', {
    maximumFractionDigits: 0,
    minimumFractionDigits: 0,
  }).format(abs);
  if (safeInt < 0) {
    return `-Rp${formatted}`;
  }
  if (showPlusSign && safeInt > 0) {
    return `+Rp${formatted}`;
  }
  return `Rp${formatted}`;
}

/**
 * Compact IDR formatting for chart axes (e.g. Rp1,5 jt, Rp500 rb).
 */
export function formatCompactIDR(amount: number, hideAmounts = false): string {
  if (hideAmounts) return '••••';
  const safe = Math.trunc(amount);
  const sign = safe < 0 ? '-' : '';
  const abs = Math.abs(safe);
  if (abs >= 1_000_000_000) {
    return `${sign}Rp${(abs / 1_000_000_000).toFixed(1).replace('.', ',')} M`;
  }
  if (abs >= 1_000_000) {
    return `${sign}Rp${(abs / 1_000_000).toFixed(1).replace('.', ',')} jt`;
  }
  if (abs >= 1_000) {
    return `${sign}Rp${Math.round(abs / 1_000)} rb`;
  }
  return `${sign}Rp${abs}`;
}

/**
 * Parses Indonesian currency text safely into integer IDR.
 * Rejects invalid/ambiguous negative or non-numeric strings.
 */
export function parseRupiahInput(raw: string): number | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  const cleaned = trimmed
    .replace(/^Rp\s*/i, '')
    .replace(/\./g, '')
    .replace(/,\d+$/, '')
    .replace(/\s+/g, '');
  if (!/^-?\d+$/.test(cleaned)) {
    return null;
  }
  const parsed = Number(cleaned);
  if (!Number.isSafeInteger(parsed)) {
    return null;
  }
  return parsed;
}

export function formatBasisPointsPercent(bps: number): string {
  const clamped = Math.trunc(bps);
  const whole = Math.trunc(clamped / 100);
  const frac = Math.abs(clamped % 100);
  if (frac === 0) return `${whole}%`;
  return `${whole},${Math.round(frac / 10)}%`;
}

function getJakartaParts(dateMillis: number): {
  year: number;
  month: number;
  day: number;
  weekday: number;
} {
  const d = new Date(dateMillis);
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: JAKARTA_TZ,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    weekday: 'short',
  }).formatToParts(d);
  const map: Record<string, string> = {};
  for (const p of parts) {
    map[p.type] = p.value;
  }
  const wdMap: Record<string, number> = {
    Sun: 0,
    Mon: 1,
    Tue: 2,
    Wed: 3,
    Thu: 4,
    Fri: 5,
    Sat: 6,
  };
  return {
    year: Number(map.year),
    month: Number(map.month),
    day: Number(map.day),
    weekday: wdMap[map.weekday] ?? 0,
  };
}

/**
 * Converts a calendar date in Asia/Jakarta (UTC+7) to epoch millis at start of day.
 */
export function jakartaDateStartMillis(year: number, month1Based: number, day: number): number {
  return Date.UTC(year, month1Based - 1, day, 0, 0, 0, 0) - 7 * 3600 * 1000;
}

export function jakartaDateEndMillis(year: number, month1Based: number, day: number): number {
  return Date.UTC(year, month1Based - 1, day, 23, 59, 59, 999) - 7 * 3600 * 1000;
}

export function formatDateID(dateMillis: number, format: DateFormatOption = 'DD MMM YYYY'): string {
  const d = new Date(dateMillis);
  if (format === 'YYYY-MM-DD') {
    const p = getJakartaParts(dateMillis);
    return `${p.year}-${String(p.month).padStart(2, '0')}-${String(p.day).padStart(2, '0')}`;
  }
  if (format === 'DD/MM/YYYY') {
    const p = getJakartaParts(dateMillis);
    return `${String(p.day).padStart(2, '0')}/${String(p.month).padStart(2, '0')}/${p.year}`;
  }
  return new Intl.DateTimeFormat('id-ID', {
    timeZone: JAKARTA_TZ,
    day: '2-digit',
    month: 'short',
    year: 'numeric',
  }).format(d);
}

export function formatTimeID(dateMillis: number): string {
  return new Intl.DateTimeFormat('id-ID', {
    timeZone: JAKARTA_TZ,
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(new Date(dateMillis));
}

export function formatMonthYearID(year: number, month1Based: number): string {
  const mid = Date.UTC(year, month1Based - 1, 15, 12, 0, 0);
  return new Intl.DateTimeFormat('id-ID', {
    timeZone: JAKARTA_TZ,
    month: 'long',
    year: 'numeric',
  }).format(new Date(mid));
}

export function getMonthPeriodKey(dateMillis: number): string {
  const p = getJakartaParts(dateMillis);
  return `${p.year}-${String(p.month).padStart(2, '0')}`;
}

export function getPeriodRange(
  preset: PeriodPreset,
  nowMillis: number = Date.now(),
  firstDayOfWeek: 1 | 0 = 1,
  customStartMillis?: number,
  customEndMillis?: number,
  selectedYearMonth?: { year: number; month: number },
): PeriodRange {
  const p = getJakartaParts(nowMillis);

  if (selectedYearMonth && preset === 'MONTH') {
    const { year, month } = selectedYearMonth;
    const lastDay = new Date(Date.UTC(year, month, 0)).getUTCDate();
    return {
      startMillis: jakartaDateStartMillis(year, month, 1),
      endMillis: jakartaDateEndMillis(year, month, lastDay),
      label: formatMonthYearID(year, month),
    };
  }

  switch (preset) {
    case 'TODAY':
      return {
        startMillis: jakartaDateStartMillis(p.year, p.month, p.day),
        endMillis: jakartaDateEndMillis(p.year, p.month, p.day),
        label: 'Hari Ini',
      };
    case 'WEEK': {
      const diff = (p.weekday - firstDayOfWeek + 7) % 7;
      const startDayUtc = Date.UTC(p.year, p.month - 1, p.day - diff, 0, 0, 0, 0) - 7 * 3600 * 1000;
      const endDayUtc = startDayUtc + 7 * 24 * 3600 * 1000 - 1;
      return {
        startMillis: startDayUtc,
        endMillis: endDayUtc,
        label: 'Minggu Ini',
      };
    }
    case 'MONTH': {
      const lastDay = new Date(Date.UTC(p.year, p.month, 0)).getUTCDate();
      return {
        startMillis: jakartaDateStartMillis(p.year, p.month, 1),
        endMillis: jakartaDateEndMillis(p.year, p.month, lastDay),
        label: formatMonthYearID(p.year, p.month),
      };
    }
    case 'QUARTER': {
      const qStartMonth = Math.floor((p.month - 1) / 3) * 3 + 1;
      const qEndMonth = qStartMonth + 2;
      const lastDay = new Date(Date.UTC(p.year, qEndMonth, 0)).getUTCDate();
      const qNum = Math.floor((p.month - 1) / 3) + 1;
      return {
        startMillis: jakartaDateStartMillis(p.year, qStartMonth, 1),
        endMillis: jakartaDateEndMillis(p.year, qEndMonth, lastDay),
        label: `Kuartal ${qNum} ${p.year}`,
      };
    }
    case 'HALF_YEAR': {
      const hStart = p.month <= 6 ? 1 : 7;
      const hEnd = p.month <= 6 ? 6 : 12;
      const lastDay = new Date(Date.UTC(p.year, hEnd, 0)).getUTCDate();
      return {
        startMillis: jakartaDateStartMillis(p.year, hStart, 1),
        endMillis: jakartaDateEndMillis(p.year, hEnd, lastDay),
        label: `Semester ${p.month <= 6 ? 1 : 2} ${p.year}`,
      };
    }
    case 'YEAR':
      return {
        startMillis: jakartaDateStartMillis(p.year, 1, 1),
        endMillis: jakartaDateEndMillis(p.year, 12, 31),
        label: `Tahun ${p.year}`,
      };
    case 'LIFETIME':
      return {
        startMillis: 0,
        endMillis: 4102444800000, // 2100-01-01
        label: 'Sepanjang Waktu',
      };
    case 'CUSTOM': {
      const s = customStartMillis ?? jakartaDateStartMillis(p.year, p.month, 1);
      const e = customEndMillis ?? nowMillis;
      return {
        startMillis: Math.min(s, e),
        endMillis: Math.max(s, e),
        label: `${formatDateID(Math.min(s, e), 'DD/MM/YYYY')} – ${formatDateID(Math.max(s, e), 'DD/MM/YYYY')}`,
      };
    }
  }
}

export function getPreviousMonthYear(year: number, month1Based: number): { year: number; month: number } {
  if (month1Based === 1) {
    return { year: year - 1, month: 12 };
  }
  return { year, month: month1Based - 1 };
}

export function getCurrentJakartaYearMonth(nowMillis: number = Date.now()): { year: number; month: number } {
  const p = getJakartaParts(nowMillis);
  return { year: p.year, month: p.month };
}
