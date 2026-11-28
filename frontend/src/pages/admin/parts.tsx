import type { Level } from '../../api';

const LABEL: Record<Level, string> = { OK: 'OK', WARN: 'Warning', CRIT: 'Critical' };
const ICON: Record<Level, string> = { OK: '✓', WARN: '!', CRIT: '✕' };

/** Status is never colour alone: every badge carries an icon and a word. */
export function StatusBadge({ level }: { level: Level }) {
  return <span className={`status ${level.toLowerCase()}`}><span aria-hidden>{ICON[level]}</span>{LABEL[level]}</span>;
}

export function Tile({ label, value, sub, level }: { label: string; value: string | number; sub?: string; level?: Level }) {
  return (
    <div className={`tile ${level && level !== 'OK' ? level.toLowerCase() : ''}`}>
      <span className="tile-label">{label}</span>
      <strong className="tile-value">{value}</strong>
      {sub && <span className="muted small">{sub}</span>}
    </div>
  );
}

export function Pager({ page, totalPages, onPage }: { page: number; totalPages: number; onPage: (p: number) => void }) {
  return (
    <div className="pager">
      <button className="secondary" disabled={page === 0} onClick={() => onPage(page - 1)}>← Previous</button>
      <span className="muted">Page {page + 1} of {Math.max(totalPages, 1)}</span>
      <button className="secondary" disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>Next →</button>
    </div>
  );
}
