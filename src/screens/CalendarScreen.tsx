import React, { useMemo, useState } from 'react';
import { Calendar as CalendarIcon, CheckCircle2, ChevronLeft, ChevronRight, Plus } from 'lucide-react';
import type { CalendarCustomEvent, FinoraSnapshot } from '../domain/types';
import {
  formatDateID,
  formatIDR,
  getCurrentJakartaYearMonth,
  jakartaDateEndMillis,
  jakartaDateStartMillis,
  parseRupiahInput,
} from '../domain/formatters';
import {
  buildFinancialCalendarEvents,
  getJakartaDayKey,
  type CalendarEventSource,
} from '../domain/planningEngine';

const MONTH_NAMES_ID = [
  'Januari',
  'Februari',
  'Maret',
  'April',
  'Mei',
  'Juni',
  'Juli',
  'Agustus',
  'September',
  'Oktober',
  'November',
  'Desember',
];

const SOURCE_LABELS: Record<CalendarEventSource, string> = {
  TRANSACTION: 'Transaksi',
  SUBSCRIPTION: 'Tagihan',
  RECURRING: 'Berulang',
  DEBT_DUE: 'Utang/Piutang',
  REMINDER: 'Pengingat',
  CUSTOM_EVENT: 'Agenda Kustom',
};

export function CalendarScreen({
  snapshot,
  onCreateCustomEvent,
  onToggleCustomEvent,
}: {
  snapshot: FinoraSnapshot;
  onCreateCustomEvent: (input: {
    title: string;
    dateMillis: number;
    amount?: number | null;
    kind: CalendarCustomEvent['kind'];
    notes?: string;
  }) => Promise<void>;
  onToggleCustomEvent: (id: string) => Promise<void>;
}) {
  const initialYm = getCurrentJakartaYearMonth();
  const [year, setYear] = useState(initialYm.year);
  const [month, setMonth] = useState(initialYm.month);
  const [viewMode, setViewMode] = useState<'MONTH' | 'WEEK' | 'DAY'>('MONTH');
  const [selectedDayKey, setSelectedDayKey] = useState(getJakartaDayKey(Date.now()));
  const [sourceFilter, setSourceFilter] = useState<CalendarEventSource | 'ALL'>('ALL');

  // Add custom agenda state
  const [title, setTitle] = useState('');
  const [kind, setKind] = useState<CalendarCustomEvent['kind']>('BILL_PLAN');
  const [amountRaw, setAmountRaw] = useState('');
  const [notes, setNotes] = useState('');

  const hideAmounts = snapshot.settings.hideAmounts;

  const daysInMonth = new Date(Date.UTC(year, month, 0)).getUTCDate();
  const monthStartMillis = jakartaDateStartMillis(year, month, 1);
  const monthEndMillis = jakartaDateEndMillis(year, month, daysInMonth);
  const firstWeekdayMon0 = (new Date(Date.UTC(year, month - 1, 1)).getUTCDay() + 6) % 7;

  const allMonthEvents = useMemo(
    () => buildFinancialCalendarEvents(snapshot, monthStartMillis, monthEndMillis),
    [snapshot, monthStartMillis, monthEndMillis],
  );

  const filteredEvents = useMemo(
    () =>
      sourceFilter === 'ALL'
        ? allMonthEvents
        : allMonthEvents.filter((e) => e.source === sourceFilter),
    [allMonthEvents, sourceFilter],
  );

  const eventsByDay = useMemo(() => {
    const map = new Map<string, typeof filteredEvents>();
    for (const ev of filteredEvents) {
      const list = map.get(ev.dayKey) ?? [];
      list.push(ev);
      map.set(ev.dayKey, list);
    }
    return map;
  }, [filteredEvents]);

  const selectedDayEvents = useMemo(
    () => eventsByDay.get(selectedDayKey) ?? [],
    [eventsByDay, selectedDayKey],
  );

  const dayNumbers = Array.from({ length: daysInMonth }, (_, i) => i + 1);
  const selectedDayNum = Number(selectedDayKey.split('-')[2] || '1');
  const weekSliceStart = Math.max(0, Math.floor((selectedDayNum - 1) / 7) * 7);
  const visibleWeekDays = dayNumbers.slice(weekSliceStart, weekSliceStart + 7);

  const goPrevMonth = () => {
    if (month === 1) {
      setYear((y) => y - 1);
      setMonth(12);
    } else {
      setMonth((m) => m - 1);
    }
  };

  const goNextMonth = () => {
    if (month === 12) {
      setYear((y) => y + 1);
      setMonth(1);
    } else {
      setMonth((m) => m + 1);
    }
  };

  const handleAddAgenda = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!title.trim()) return;
    const [y, m, d] = selectedDayKey.split('-').map(Number);
    const dateMillis = jakartaDateStartMillis(y, m, d) + 9 * 3600 * 1000;
    const amt = amountRaw ? parseRupiahInput(amountRaw) : null;
    await onCreateCustomEvent({
      title: title.trim(),
      dateMillis,
      amount: amt,
      kind,
      notes: notes.trim(),
    });
    setTitle('');
    setAmountRaw('');
    setNotes('');
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[var(--text-primary)]">
            Kalender Finansial
          </h1>
          <p className="text-xs text-[var(--text-muted)]">
            Agregasi transaksi aktual, tagihan langganan, jadwal berulang, jatuh tempo utang, dan agenda kustom tanpa duplikasi buku besar
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 rounded-xl bg-[var(--bg-surface)] border border-[var(--border-subtle)]">
          {(
            [
              ['MONTH', 'Bulanan'],
              ['WEEK', 'Mingguan'],
              ['DAY', 'Harian'],
            ] as const
          ).map(([mode, label]) => (
            <button
              key={mode}
              type="button"
              onClick={() => setViewMode(mode)}
              className={`min-h-[36px] px-3 rounded-lg text-xs font-medium cursor-pointer ${
                viewMode === mode
                  ? 'bg-[var(--accent-primary)] text-white'
                  : 'text-[var(--text-secondary)]'
              }`}
            >
              {label}
            </button>
          ))}
        </div>
      </div>

      {/* Month & source filter bar */}
      <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={goPrevMonth}
            aria-label="Bulan sebelumnya"
            className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
          >
            <ChevronLeft className="w-4 h-4" />
          </button>
          <span className="text-sm font-bold text-[var(--text-primary)] min-w-[140px] text-center">
            {MONTH_NAMES_ID[month - 1]} {year}
          </span>
          <button
            type="button"
            onClick={goNextMonth}
            aria-label="Bulan berikutnya"
            className="w-9 h-9 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
          >
            <ChevronRight className="w-4 h-4" />
          </button>
        </div>

        <select
          value={sourceFilter}
          onChange={(e) => setSourceFilter(e.target.value as typeof sourceFilter)}
          className="min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
        >
          <option value="ALL">Semua Sumber ({allMonthEvents.length})</option>
          {(Object.keys(SOURCE_LABELS) as CalendarEventSource[]).map((src) => (
            <option key={src} value={src}>
              {SOURCE_LABELS[src]}
            </option>
          ))}
        </select>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <div className="lg:col-span-7 rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
          {viewMode === 'MONTH' && (
            <>
              <div className="grid grid-cols-7 gap-1 text-center text-[11px] font-semibold text-[var(--text-muted)] pb-1">
                {['Sen', 'Sel', 'Rab', 'Kam', 'Jum', 'Sab', 'Min'].map((d) => (
                  <div key={d}>{d}</div>
                ))}
              </div>
              <div className="grid grid-cols-7 gap-1.5">
                {Array.from({ length: firstWeekdayMon0 }).map((_, idx) => (
                  <div key={`empty-${idx}`} className="min-h-[60px]" />
                ))}
                {dayNumbers.map((dayNum) => {
                  const key = `${year}-${String(month).padStart(2, '0')}-${String(dayNum).padStart(2, '0')}`;
                  const dayEvents = eventsByDay.get(key) ?? [];
                  const isSelected = selectedDayKey === key;
                  const hasIn = dayEvents.some((e) => e.direction === 'IN');
                  const hasOut = dayEvents.some((e) => e.direction === 'OUT');

                  return (
                    <button
                      key={key}
                      type="button"
                      onClick={() => setSelectedDayKey(key)}
                      className={`min-h-[64px] p-1.5 rounded-xl border text-left flex flex-col justify-between transition-colors cursor-pointer ${
                        isSelected
                          ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)]'
                          : 'border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)]/40 hover:border-[var(--border-strong)]'
                      }`}
                    >
                      <span className="text-xs font-semibold tabular-nums text-[var(--text-primary)]">
                        {dayNum}
                      </span>
                      <div className="flex items-center gap-1">
                        {hasIn && <span className="w-2 h-2 rounded-full bg-[var(--income-color)]" />}
                        {hasOut && <span className="w-2 h-2 rounded-full bg-[var(--expense-color)]" />}
                        {dayEvents.length > 0 && (
                          <span className="text-[10px] tabular-nums text-[var(--text-muted)]">
                            {dayEvents.length}
                          </span>
                        )}
                      </div>
                    </button>
                  );
                })}
              </div>
            </>
          )}

          {viewMode === 'WEEK' && (
            <div className="space-y-2">
              <p className="text-xs font-semibold text-[var(--text-muted)]">
                Minggu Pilihan ({selectedDayKey})
              </p>
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                {visibleWeekDays.map((dayNum) => {
                  const key = `${year}-${String(month).padStart(2, '0')}-${String(dayNum).padStart(2, '0')}`;
                  const evs = eventsByDay.get(key) ?? [];
                  return (
                    <button
                      key={key}
                      type="button"
                      onClick={() => setSelectedDayKey(key)}
                      className={`p-3 rounded-2xl border text-left space-y-1 cursor-pointer ${
                        selectedDayKey === key
                          ? 'border-[var(--accent-primary)] bg-[var(--accent-soft)]'
                          : 'border-[var(--border-subtle)] bg-[var(--bg-surface-elevated)]/40'
                      }`}
                    >
                      <p className="text-xs font-bold text-[var(--text-primary)]">
                        {dayNum} {MONTH_NAMES_ID[month - 1]}
                      </p>
                      <p className="text-[11px] text-[var(--text-muted)]">
                        {evs.length === 0 ? 'Tidak ada aktivitas' : `${evs.length} agenda / transaksi`}
                      </p>
                    </button>
                  );
                })}
              </div>
            </div>
          )}

          {viewMode === 'DAY' && (
            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <p className="text-sm font-bold text-[var(--text-primary)]">
                  Ringkasan Hari {selectedDayKey}
                </p>
                <span className="text-xs text-[var(--text-muted)]">
                  {selectedDayEvents.length} item
                </span>
              </div>
              {selectedDayEvents.length === 0 ? (
                <p className="text-xs text-[var(--text-muted)] py-6 text-center">
                  Tidak ada catatan finansial pada tanggal ini.
                </p>
              ) : (
                <div className="divide-y divide-[var(--border-subtle)]">
                  {selectedDayEvents.map((ev) => (
                    <div key={ev.id} className="py-2.5 flex items-center justify-between gap-3 text-xs">
                      <div>
                        <p className="font-semibold text-[var(--text-primary)]">{ev.title}</p>
                        <p className="text-[var(--text-muted)]">
                          {SOURCE_LABELS[ev.source]} · {ev.statusLabel}
                        </p>
                      </div>
                      {ev.amount !== null && (
                        <span
                          className={`font-semibold tabular-nums ${
                            ev.direction === 'IN'
                              ? 'text-[var(--income-color)]'
                              : ev.direction === 'OUT'
                                ? 'text-[var(--expense-color)]'
                                : 'text-[var(--text-primary)]'
                          }`}
                        >
                          {formatIDR(ev.amount, hideAmounts)}
                        </span>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>

        {/* Daily agenda detail + Add custom event */}
        <div className="lg:col-span-5 space-y-5">
          <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3">
            <div className="flex items-center justify-between">
              <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
                <CalendarIcon className="w-4 h-4 text-[var(--accent-primary)]" />
                <span>Agenda {selectedDayKey}</span>
              </h2>
              <span className="text-xs text-[var(--text-muted)] tabular-nums">
                {selectedDayEvents.length} aktivitas
              </span>
            </div>

            {selectedDayEvents.length === 0 ? (
              <p className="text-xs text-[var(--text-muted)]">
                Pilih tanggal bertitik di kalender untuk melihat transaksi, tagihan, atau jadwal jatuh tempo.
              </p>
            ) : (
              <div className="divide-y divide-[var(--border-subtle)] max-h-72 overflow-y-auto">
                {selectedDayEvents.map((ev) => (
                  <div key={ev.id} className="py-2.5 flex items-center justify-between gap-2 text-xs">
                    <div className="min-w-0">
                      <p className="font-medium text-[var(--text-primary)] truncate">{ev.title}</p>
                      <p className="text-[var(--text-muted)]">
                        {SOURCE_LABELS[ev.source]} · {ev.statusLabel}
                      </p>
                    </div>
                    <div className="flex items-center gap-2 shrink-0">
                      {ev.amount !== null && (
                        <span
                          className={`font-semibold tabular-nums ${
                            ev.direction === 'IN'
                              ? 'text-[var(--income-color)]'
                              : ev.direction === 'OUT'
                                ? 'text-[var(--expense-color)]'
                                : 'text-[var(--text-primary)]'
                          }`}
                        >
                          {formatIDR(ev.amount, hideAmounts)}
                        </span>
                      )}
                      {ev.source === 'CUSTOM_EVENT' && (
                        <button
                          type="button"
                          onClick={() => onToggleCustomEvent(ev.sourceEntityId)}
                          aria-label="Tandai agenda selesai"
                          className="cursor-pointer"
                        >
                          <CheckCircle2 className="w-4 h-4 text-[var(--income-color)]" />
                        </button>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>

          <form
            onSubmit={handleAddAgenda}
            className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5 space-y-3"
          >
            <h2 className="text-sm font-bold text-[var(--text-primary)] flex items-center gap-2">
              <Plus className="w-4 h-4 text-[var(--accent-primary)]" />
              <span>Tambah Agenda pada {selectedDayKey}</span>
            </h2>
            <input
              type="text"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              placeholder="Contoh: Rencana bayar pajak / terima bonus"
              className="w-full min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            />
            <div className="grid grid-cols-2 gap-2">
              <select
                value={kind}
                onChange={(e) => setKind(e.target.value as CalendarCustomEvent['kind'])}
                className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
              >
                <option value="BILL_PLAN">Rencana Pengeluaran</option>
                <option value="INCOME_EXPECTED">Perkiraan Pemasukan</option>
                <option value="NOTE">Catatan Finansial</option>
              </select>
              <input
                type="text"
                inputMode="numeric"
                value={amountRaw}
                onChange={(e) => setAmountRaw(e.target.value)}
                placeholder="Nominal opsional"
                className="min-h-[40px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs tabular-nums"
              />
            </div>
            <input
              type="text"
              value={notes}
              onChange={(e) => setNotes(e.target.value)}
              placeholder="Catatan tambahan (opsional)"
              className="w-full min-h-[38px] px-3 rounded-xl bg-[var(--bg-surface-elevated)] border border-[var(--border-subtle)] text-xs"
            />
            <button
              type="submit"
              className="w-full min-h-[42px] rounded-xl bg-[var(--accent-primary)] text-white text-xs font-semibold cursor-pointer"
            >
              Simpan ke Kalender Finansial
            </button>
          </form>
        </div>
      </div>

      {/* Upcoming summary strip */}
      <div className="rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] p-5">
        <h2 className="text-sm font-semibold text-[var(--text-primary)] mb-2">
          Ringkasan Bulan {MONTH_NAMES_ID[month - 1]} ({formatDateID(monthStartMillis)} –{' '}
          {formatDateID(monthEndMillis)})
        </h2>
        <p className="text-xs text-[var(--text-muted)] tabular-nums">
          Total aktivitas teragregasi: {filteredEvents.length} · Item terjadwal/proyeksi:{' '}
          {filteredEvents.filter((e) => e.isProjected).length} · Transaksi buku besar aktual:{' '}
          {filteredEvents.filter((e) => e.source === 'TRANSACTION').length}
        </p>
      </div>
    </div>
  );
}
