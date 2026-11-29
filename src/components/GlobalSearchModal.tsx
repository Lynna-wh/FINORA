import React, { useMemo, useState } from 'react';
import { ArrowRight, Search, X } from 'lucide-react';
import type { FinoraSnapshot } from '../domain/types';
import { globalSearchAllModules } from '../domain/planningEngine';
import { formatIDR } from '../domain/formatters';
import type { NavTab } from './DesignSystem';

export function GlobalSearchModal({
  snapshot,
  onClose,
  onNavigate,
}: {
  snapshot: FinoraSnapshot;
  onClose: () => void;
  onNavigate: (tab: NavTab) => void;
}) {
  const [query, setQuery] = useState('');

  const hits = useMemo(() => globalSearchAllModules(snapshot, query), [snapshot, query]);

  return (
    <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-start justify-center pt-16 sm:pt-24 p-4">
      <div className="w-full max-w-2xl rounded-3xl bg-[var(--bg-surface)] border border-[var(--border-subtle)] shadow-2xl overflow-hidden">
        <div className="flex items-center gap-3 px-4 py-3 border-b border-[var(--border-subtle)]">
          <Search className="w-4 h-4 text-[var(--accent-primary)] shrink-0" />
          <input
            type="search"
            autoFocus
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Cari transaksi, dompet, kategori, anggaran, tabungan, utang, atau tagihan..."
            className="flex-1 bg-transparent text-sm text-[var(--text-primary)] placeholder:text-[var(--text-muted)] focus:outline-none"
          />
          <button
            type="button"
            onClick={onClose}
            aria-label="Tutup pencarian global"
            className="w-8 h-8 rounded-xl bg-[var(--bg-surface-elevated)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="max-h-[60vh] overflow-y-auto p-3 space-y-1">
          {!query.trim() ? (
            <div className="p-6 text-center space-y-1">
              <p className="text-xs font-medium text-[var(--text-secondary)]">
                Pencarian Global Lintas 23 Modul FINORA
              </p>
              <p className="text-xs text-[var(--text-muted)]">
                Ketik nama merchant, nominal Rupiah, rekening, tagihan langganan, atau nama pihak utang.
              </p>
            </div>
          ) : hits.length === 0 ? (
            <p className="p-6 text-center text-xs text-[var(--text-muted)]">
              Tidak ada hasil yang cocok untuk "{query}".
            </p>
          ) : (
            hits.map((hit) => (
              <button
                key={hit.id}
                type="button"
                onClick={() => {
                  onNavigate(hit.targetTab);
                  onClose();
                }}
                className="w-full min-h-[52px] px-3 py-2.5 rounded-xl hover:bg-[var(--bg-surface-elevated)] flex items-center justify-between gap-3 text-left cursor-pointer transition-colors"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <span className="text-[11px] font-semibold text-[var(--accent-primary)]">
                      {hit.moduleLabel}
                    </span>
                    <span className="text-sm font-medium text-[var(--text-primary)] truncate">
                      {hit.title}
                    </span>
                  </div>
                  <p className="text-xs text-[var(--text-muted)] truncate">{hit.subtitle}</p>
                </div>
                <div className="flex items-center gap-2 shrink-0">
                  {hit.amount !== null && (
                    <span className="text-xs font-semibold tabular-nums text-[var(--text-primary)]">
                      {formatIDR(hit.amount, snapshot.settings.hideAmounts)}
                    </span>
                  )}
                  <ArrowRight className="w-3.5 h-3.5 text-[var(--text-muted)]" />
                </div>
              </button>
            ))
          )}
        </div>
      </div>
    </div>
  );
}
