import { useState } from 'react';
import { useAccount, useTransactions } from '../hooks';
import TxnTable from '../components/TxnTable';

export default function History() {
  const [page, setPage] = useState(0);
  const account = useAccount();
  const txns = useTransactions(account.data?.id, page, 20);

  return (
    <section className="card">
      <div className="card-head"><h2>Transaction history</h2></div>
      {txns.isPending ? <p className="muted">Loading…</p> : txns.isError ? <p className="error">Could not load transactions.</p> : (
        <>
          <TxnTable items={txns.data.items} />
          <div className="pager">
            <button className="secondary" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>← Previous</button>
            <span className="muted">Page {page + 1} of {Math.max(txns.data.totalPages, 1)}</span>
            <button className="secondary" disabled={page + 1 >= txns.data.totalPages} onClick={() => setPage((p) => p + 1)}>Next →</button>
          </div>
        </>
      )}
    </section>
  );
}
