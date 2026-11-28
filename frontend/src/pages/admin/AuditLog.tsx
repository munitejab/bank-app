import { useState, type FormEvent } from 'react';
import { useAuditLog, type AuditFilters } from '../../adminHooks';
import { formatDate } from '../../format';
import { Pager } from './parts';

const ACTIONS = ['SIGNUP', 'LOGIN', 'LOGOUT', 'DEPOSIT', 'WITHDRAW', 'TRANSFER_IMPS', 'NEFT_QUEUED', 'NEFT_SETTLED',
  'NEFT_REFUNDED', 'NEFT_RETRY', 'MONEY_REJECTED', 'ADMIN_VIEW', 'ADMIN_BOOTSTRAP'];
const EMPTY: AuditFilters = { action: '', outcome: '', actor: '', since: '' };

export default function AuditLog() {
  const [draft, setDraft] = useState<AuditFilters>(EMPTY);
  const [applied, setApplied] = useState<AuditFilters>(EMPTY);
  const [page, setPage] = useState(0);
  const log = useAuditLog(applied, page);
  const set = (k: keyof AuditFilters) => (v: string) => setDraft((d) => ({ ...d, [k]: v }));

  const apply = (e: FormEvent) => { e.preventDefault(); setApplied({ ...draft, actor: draft.actor.trim() }); setPage(0); };
  const reset = () => { setDraft(EMPTY); setApplied(EMPTY); setPage(0); };

  return (
    <section className="card">
      <div className="card-head">
        <h2>Audit log</h2>
        <span className="muted small">Append-only. Entries cannot be edited or deleted, even by the database user.</span>
      </div>

      {/* One row of filters above the content they scope. */}
      <form className="filters" onSubmit={apply}>
        <label>Since
          <select value={draft.since} onChange={(e) => set('since')(e.target.value)}>
            <option value="">All time</option><option value="1">Last hour</option><option value="24">Last 24 hours</option><option value="168">Last 7 days</option>
          </select>
        </label>
        <label>Action
          <select value={draft.action} onChange={(e) => set('action')(e.target.value)}>
            <option value="">Any</option>{ACTIONS.map((a) => <option key={a}>{a}</option>)}
          </select>
        </label>
        <label>Outcome
          <select value={draft.outcome} onChange={(e) => set('outcome')(e.target.value)}>
            <option value="">Any</option><option>SUCCESS</option><option>FAILURE</option>
          </select>
        </label>
        <label>Who
          <input value={draft.actor} onChange={(e) => set('actor')(e.target.value)} placeholder="email or system:…" maxLength={100} />
        </label>
        <button className="primary">Apply</button>
        <button type="button" className="secondary" onClick={reset}>Reset</button>
      </form>

      {log.isPending ? <p className="muted">Loading…</p> : log.isError ? <p className="error">Could not load the audit log. {log.error.message}</p> : (
        <>
          <p className="muted small">{log.data.totalElements.toLocaleString('en-IN')} entries</p>
          <div className="table-wrap"><table>
            <thead><tr><th>When</th><th>Who</th><th>Action</th><th>Result</th><th>Detail</th><th>IP</th></tr></thead>
            <tbody>{log.data.items.length === 0 ? <tr><td colSpan={6} className="muted">No entries match.</td></tr> : log.data.items.map((r) => (
              <tr key={r.id}>
                <td className="nowrap">{formatDate(r.createdAt)}</td>
                <td>{r.actor ?? <span className="muted">—</span>}</td>
                <td className="mono small">{r.action}</td>
                <td><span className={`pill ${r.outcome === 'SUCCESS' ? 'completed' : 'failed'}`}>{r.outcome === 'SUCCESS' ? '✓ Success' : '✕ Failure'}</span></td>
                <td className="small" title={r.targetId ? `${r.targetType} ${r.targetId}` : ''}>{r.detail ?? '—'}</td>
                <td className="mono small">{r.ip ?? '—'}</td>
              </tr>
            ))}</tbody>
          </table></div>
          <Pager page={page} totalPages={log.data.totalPages} onPage={setPage} />
        </>
      )}
    </section>
  );
}
