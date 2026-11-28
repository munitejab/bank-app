import { useAdminOverview } from '../../adminHooks';
import { formatAgo, formatDuration, formatINR, formatTime } from '../../format';
import HourlyChart from './HourlyChart';
import { StatusBadge, Tile } from './parts';

const BANNER = {
  OK: 'All systems normal',
  WARN: 'Needs attention',
  CRIT: 'Action required',
} as const;

export default function Overview() {
  const q = useAdminOverview();
  if (q.isPending) return <p className="muted">Loading…</p>;
  if (q.isError) return <p className="error">Could not load the overview. {q.error.message}</p>;
  const o = q.data;
  const t = o.technical;
  const worker = o.worker;

  return (
    <div className={`admin-stack ${q.isFetching ? 'refreshing' : ''}`}>
      <section className={`banner ${o.status.toLowerCase()}`}>
        <StatusBadge level={o.status} />
        <strong>{BANNER[o.status]}</strong>
        <span className="muted small spacer">Updated {formatTime(o.generatedAt)} · refreshes every 15 s</span>
      </section>

      <section className="card">
        <div className="card-head"><h2>Health checks</h2></div>
        <ul className="checks">
          {o.checks.map((c) => (
            <li key={c.name}><StatusBadge level={c.level} /><strong>{c.name}</strong><span className="muted">{c.message}</span></li>
          ))}
        </ul>
      </section>

      <section className="tiles" aria-label="NEFT queue">
        <Tile label="NEFT pending" value={o.queue.pending} sub={formatINR(o.queue.pendingAmount)} />
        <Tile label="Due now" value={o.queue.dueNow} sub={o.queue.oldestDueSince ? `oldest ${formatAgo(o.queue.oldestDueSince)}` : 'none waiting'} level={o.queue.dueNow > 0 ? 'WARN' : 'OK'} />
        <Tile label="Retrying" value={o.queue.retrying} sub="failed at least once" level={o.queue.retrying > 0 ? 'WARN' : 'OK'} />
        <Tile label="Past SLA" value={o.queue.pastSla} sub="should always be 0" level={o.queue.pastSla > 0 ? 'CRIT' : 'OK'} />
      </section>

      <section className="tiles" aria-label="Last 24 hours">
        <Tile label="Transfers (24 h)" value={o.activity.transfers24h} sub={`${o.activity.imps24h} IMPS · ${o.activity.neft24h} NEFT`} />
        <Tile label="Volume (24 h)" value={formatINR(o.activity.volume24h)} />
        <Tile label="NEFT settled / refunded" value={`${o.activity.neftSettled24h} / ${o.activity.neftRefunded24h}`} sub="last 24 h" level={o.activity.neftRefunded24h > 0 ? 'WARN' : 'OK'} />
        <Tile label="Failed logins" value={o.activity.failedLogins24h} sub={`${o.activity.rejected24h} refused money requests`} level={o.activity.failedLogins24h >= 10 ? 'WARN' : 'OK'} />
        <Tile label="Customers" value={o.activity.users} />
      </section>

      <section className="card"><HourlyChart data={o.hourly} /></section>

      <div className="two-col">
        <section className="card">
          <div className="card-head"><h2>Settlement worker</h2><StatusBadge level={!worker.enabled ? 'WARN' : worker.alive ? 'OK' : 'CRIT'} /></div>
          <dl className="kv">
            <dt>Enabled</dt><dd>{worker.enabled ? 'yes' : 'no'}</dd>
            <dt>Last run</dt><dd>{formatAgo(worker.lastRunAt)}{worker.lastRunMillis != null ? ` (took ${worker.lastRunMillis} ms)` : ''}</dd>
            <dt>Last run result</dt><dd>{worker.settled == null ? '—' : `${worker.settled} settled, ${worker.refunded} refunded, ${worker.failedAttempts} failed attempts`}</dd>
            <dt>Clearing balance</dt><dd>{formatINR(o.queue.clearingBalance)}</dd>
          </dl>
        </section>

        <section className="card">
          <div className="card-head"><h2>Service</h2></div>
          <dl className="kv">
            <dt>Uptime</dt><dd>{formatDuration(t.uptimeSeconds)}</dd>
            <dt>Memory</dt><dd>{t.heapUsedMb} / {t.heapMaxMb} MB</dd>
            <dt>DB connections</dt><dd>{t.dbConnectionsActive ?? '—'} active of {t.dbConnectionsMax ?? '—'}{t.dbConnectionsPending ? ` · ${t.dbConnectionsPending} waiting` : ''}</dd>
            <dt>HTTP requests</dt><dd>{t.httpRequests.toLocaleString('en-IN')} ({t.http4xx} client errors, {t.http5xx} server errors)</dd>
            <dt>Latency</dt><dd>{t.httpMeanMs == null ? '—' : `${t.httpMeanMs.toFixed(0)} ms mean · ${t.httpMaxMs?.toFixed(0)} ms max`}</dd>
          </dl>
          <p className="muted small note">Since this instance started.</p>
        </section>
      </div>
    </div>
  );
}
