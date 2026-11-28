import { usePendingTransfers } from '../hooks';
import { formatDate, formatINR } from '../format';

/** NEFT transfers that have left the sender's balance but not yet reached the receiver. */
export default function PendingTransfers() {
  const pending = usePendingTransfers();
  const items = pending.data?.items ?? [];
  if (pending.isPending || pending.isError || items.length === 0) return null;
  return (
    <section className="card">
      <div className="card-head"><h2>NEFT in progress</h2><span className="muted small">{items.length} queued</span></div>
      <ul className="txns">
        {items.map((t) => (
          <li key={t.id}>
            <span className="ticon xfer">⏱</span>
            <div className="tmain">
              <strong>To A/C {t.toAccountNumber}</strong>
              <span className="muted small">
                {t.expectedBy ? `Credited in the batch at ${formatDate(t.expectedBy)}` : 'Queued'}
                {t.description ? ` · ${t.description}` : ''}
              </span>
            </div>
            <div className="tamt">
              <strong className="debit">−{formatINR(t.amount)}</strong>
              <span className="badge pending">Pending</span>
            </div>
          </li>
        ))}
      </ul>
      <p className="muted small note">The amount is already held from your balance. If a transfer cannot be completed, it is refunded automatically and you are notified.</p>
    </section>
  );
}
