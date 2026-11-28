import { useState } from 'react';
import { useAdminTransfers, useAttention } from '../../adminHooks';
import type { AdminTransfer } from '../../api';
import { formatAgo, formatDate, formatINR } from '../../format';
import { Pager, StatusBadge } from './parts';

const REASON: Record<NonNullable<AdminTransfer['reason']>, { text: string; level: 'WARN' | 'CRIT' }> = {
  PAST_SLA: { text: 'Past 4h deadline', level: 'CRIT' },
  RETRYING: { text: 'Retrying', level: 'WARN' },
  OVERDUE: { text: 'Overdue', level: 'WARN' },
};

export default function AdminTransfers() {
  const attention = useAttention();
  const [status, setStatus] = useState('');
  const [mode, setMode] = useState('');
  const [page, setPage] = useState(0);
  const list = useAdminTransfers(status, mode, page);

  return (
    <div className="admin-stack">
      <section className="card">
        <div className="card-head">
          <h2>Needs attention</h2>
          <span className="muted small">pending NEFT that is past its deadline, retrying, or overdue</span>
        </div>
        {attention.isPending ? <p className="muted">Loading…</p> : attention.isError ? <p className="error">Could not load.</p>
          : attention.data.length === 0 ? <p className="alert success">Nothing needs attention. Every queued transfer is on schedule.</p> : (
            <div className="table-wrap"><table>
              <thead><tr><th>Why</th><th>From → To</th><th className="num">Amount</th><th className="num">Attempts</th><th>Next try</th><th>Deadline</th><th>Last error (technical)</th></tr></thead>
              <tbody>{attention.data.map((t) => (
                <tr key={t.id}>
                  <td>{t.reason && <><StatusBadge level={REASON[t.reason].level} /> <span className="small">{REASON[t.reason].text}</span></>}</td>
                  <td className="mono">{t.fromAccount} → {t.toAccount}</td>
                  <td className="num">{formatINR(t.amount)}</td>
                  <td className="num">{t.attempts}</td>
                  <td>{t.nextAttemptAt ? formatAgo(t.nextAttemptAt).replace(' ago', '') + (new Date(t.nextAttemptAt) > new Date() ? ' from now' : ' ago') : '—'}</td>
                  <td>{t.slaDeadline ? formatDate(t.slaDeadline) : '—'}</td>
                  <td className="small err-cell" title={t.lastError ?? ''}>{t.lastError ?? '—'}</td>
                </tr>
              ))}</tbody>
            </table></div>
          )}
      </section>

      <section className="card">
        <div className="card-head"><h2>All transfers</h2></div>
        <div className="filters">
          <label>Status
            <select value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }}>
              <option value="">Any</option><option>PENDING</option><option>COMPLETED</option><option>FAILED</option>
            </select>
          </label>
          <label>Type
            <select value={mode} onChange={(e) => { setMode(e.target.value); setPage(0); }}>
              <option value="">Any</option><option>IMPS</option><option>NEFT</option>
            </select>
          </label>
        </div>
        {list.isPending ? <p className="muted">Loading…</p> : list.isError ? <p className="error">Could not load transfers.</p> : (
          <>
            <div className="table-wrap"><table>
              <thead><tr><th>Created</th><th>Type</th><th>Status</th><th>From → To</th><th className="num">Amount</th><th>Settled / expected</th><th className="num">Attempts</th></tr></thead>
              <tbody>{list.data.items.length === 0 ? <tr><td colSpan={7} className="muted">No transfers match.</td></tr> : list.data.items.map((t) => (
                <tr key={t.id}>
                  <td>{formatDate(t.createdAt)}</td><td>{t.mode}</td>
                  <td><span className={`pill ${t.status.toLowerCase()}`}>{t.status}</span></td>
                  <td className="mono">{t.fromAccount} → {t.toAccount}</td>
                  <td className="num">{formatINR(t.amount)}</td>
                  <td>{t.status === 'PENDING' && t.settleAfter ? `due ${formatDate(t.settleAfter)}` : t.failureReason ?? '—'}</td>
                  <td className="num">{t.attempts || '—'}</td>
                </tr>
              ))}</tbody>
            </table></div>
            <Pager page={page} totalPages={list.data.totalPages} onPage={setPage} />
          </>
        )}
      </section>
    </div>
  );
}
