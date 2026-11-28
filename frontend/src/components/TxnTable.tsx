import type { Txn } from '../api';
import { formatDate, formatINR } from '../format';

const LABEL: Record<Txn['type'], string> = {
  DEPOSIT: 'Deposit', WITHDRAWAL: 'Withdrawal', TRANSFER_IN: 'Transfer received', TRANSFER_OUT: 'Transfer sent',
  TRANSFER_REFUND: 'NEFT refunded',
};
const ICON: Record<Txn['type'], string> = {
  DEPOSIT: '↓', WITHDRAWAL: '↑', TRANSFER_IN: '←', TRANSFER_OUT: '→', TRANSFER_REFUND: '↩',
};
const isCredit = (t: Txn) => t.type === 'DEPOSIT' || t.type === 'TRANSFER_IN' || t.type === 'TRANSFER_REFUND';

export default function TxnTable({ items }: { items: Txn[] }) {
  if (items.length === 0) return <p className="empty">No transactions yet. Make your first deposit to get started.</p>;
  return (
    <ul className="txns">
      {items.map((t) => (
        <li key={t.id}>
          <span className={`ticon ${isCredit(t) ? 'in' : 'out'}`}>{ICON[t.type]}</span>
          <div className="tmain">
            <strong>{LABEL[t.type]}</strong>
            <span className="muted small">{t.description ? `${t.description} · ` : ''}{formatDate(t.createdAt)}</span>
          </div>
          <div className="tamt">
            <strong className={isCredit(t) ? 'credit' : 'debit'}>{isCredit(t) ? '+' : '−'}{formatINR(t.amount)}</strong>
            <span className="muted small">Bal {formatINR(t.balanceAfter)}</span>
          </div>
        </li>
      ))}
    </ul>
  );
}
