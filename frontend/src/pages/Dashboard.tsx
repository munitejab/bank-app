import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useAccount, useTransactions } from '../hooks';
import { formatINR } from '../format';
import TxnTable from '../components/TxnTable';
import PendingTransfers from '../components/PendingTransfers';

export default function Dashboard() {
  const account = useAccount();
  const recent = useTransactions(account.data?.id, 0, 5);
  const [copied, setCopied] = useState(false);

  if (account.isPending) return <p className="muted">Loading…</p>;
  if (account.isError) return <p className="error">Could not load your account.</p>;

  const copy = () => {
    void navigator.clipboard?.writeText(account.data.accountNumber);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };

  return (
    <>
      <section className="hero">
        <p className="hero-label">Available balance</p>
        <p className="hero-balance">{formatINR(account.data.balance)}</p>
        <div className="hero-foot">
          <span>Savings · {account.data.currency}</span>
          <button className="chip" onClick={copy} title="Copy account number">
            A/C {account.data.accountNumber} {copied ? '✓ copied' : '⧉'}
          </button>
        </div>
      </section>

      <div className="actions">
        <Link className="action" to="/transact?tab=deposit"><span className="ticon in">↓</span>Deposit</Link>
        <Link className="action" to="/transact?tab=withdraw"><span className="ticon out">↑</span>Withdraw</Link>
        <Link className="action" to="/transact?tab=transfer"><span className="ticon xfer">⇄</span>Transfer</Link>
      </div>

      <PendingTransfers />

      <section className="card">
        <div className="card-head">
          <h2>Recent activity</h2>
          <Link to="/history">View all →</Link>
        </div>
        {recent.isPending ? <p className="muted">Loading…</p> : recent.isError ? <p className="error">Could not load transactions.</p>
          : <TxnTable items={recent.data.items} />}
      </section>
    </>
  );
}
