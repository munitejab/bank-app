import { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { api, type AdminReconciliation, type Level } from '../../api';
import { formatDate, formatINR } from '../../format';
import { StatusBadge } from './parts';

const lvl = (ok: boolean): Level => (ok ? 'OK' : 'CRIT');

/**
 * Runs on demand (not on a timer): it scans the whole ledger, and every run is itself written to the
 * audit log, so it should be a deliberate act.
 */
export default function Reconciliation() {
  const [report, setReport] = useState<AdminReconciliation | null>(null);
  const run = useMutation({ mutationFn: () => api<AdminReconciliation>('/api/admin/reconciliation'), onSuccess: setReport });

  return (
    <div className="admin-stack">
      <section className="card">
        <div className="card-head">
          <h2>Reconciliation</h2>
          <button className="primary" onClick={() => run.mutate()} disabled={run.isPending}>{run.isPending ? 'Checking…' : report ? 'Run again' : 'Run reconciliation'}</button>
        </div>
        <p className="muted">Proves the books balance from the ledger up. Each run is recorded in the audit log.</p>
        {run.isError && <p className="alert error">{run.error.message}</p>}
      </section>

      {report && (
        <>
          <section className={`banner ${report.allClear ? 'ok' : 'crit'}`}>
            <StatusBadge level={lvl(report.allClear)} />
            <strong>{report.allClear ? 'All checks clear' : 'Discrepancies found'}</strong>
            <span className="muted small spacer">Run {formatDate(report.generatedAt)}</span>
          </section>

          <section className="card">
            <ul className="checks">
              <li><StatusBadge level={lvl(report.clearing.balanced)} /><strong>Clearing account = pending NEFT</strong>
                <span className="muted">{formatINR(report.clearing.clearingBalance)} held, {formatINR(report.clearing.pendingTotal)} pending</span></li>
              <li><StatusBadge level={lvl(report.conservation.balanced)} /><strong>Money is conserved</strong>
                <span className="muted">All balances {formatINR(report.conservation.totalBalances)} = deposits − withdrawals {formatINR(report.conservation.depositsMinusWithdrawals)}</span></li>
              <li><StatusBadge level={lvl(report.accountMismatchCount === 0)} /><strong>Every balance matches its ledger</strong>
                <span className="muted">{report.accountMismatchCount === 0 ? 'No account differs from its ledger' : `${report.accountMismatchCount} account(s) differ`}</span></li>
              <li><StatusBadge level={lvl(report.legMismatchCount === 0)} /><strong>Every transfer has its ledger legs</strong>
                <span className="muted">{report.legMismatchCount === 0 ? 'All transfers complete' : `${report.legMismatchCount} transfer(s) have missing or extra legs`}</span></li>
            </ul>
          </section>

          {report.accountMismatches.length > 0 && (
            <section className="card">
              <div className="card-head"><h2>Accounts that do not match their ledger</h2><span className="muted small">showing {report.accountMismatches.length} of {report.accountMismatchCount}</span></div>
              <div className="table-wrap"><table>
                <thead><tr><th>Account</th><th className="num">Balance</th><th className="num">Ledger net</th><th className="num">Difference</th></tr></thead>
                <tbody>{report.accountMismatches.map((m) => (
                  <tr key={m.accountId}><td className="mono">{m.accountNumber}</td><td className="num">{formatINR(m.balance)}</td><td className="num">{formatINR(m.ledgerNet)}</td><td className="num debit">{formatINR(m.balance - m.ledgerNet)}</td></tr>
                ))}</tbody>
              </table></div>
            </section>
          )}

          {report.legMismatches.length > 0 && (
            <section className="card">
              <div className="card-head"><h2>Transfers with the wrong number of ledger legs</h2><span className="muted small">showing {report.legMismatches.length} of {report.legMismatchCount}</span></div>
              <div className="table-wrap"><table>
                <thead><tr><th>Transfer</th><th>Mode</th><th>Status</th><th className="num">Legs</th><th className="num">Expected</th></tr></thead>
                <tbody>{report.legMismatches.map((m) => (
                  <tr key={m.transferId}><td className="mono">{m.transferId}</td><td>{m.mode}</td><td>{m.status}</td><td className="num debit">{m.legs}</td><td className="num">{m.expectedLegs}</td></tr>
                ))}</tbody>
              </table></div>
            </section>
          )}
        </>
      )}
    </div>
  );
}
