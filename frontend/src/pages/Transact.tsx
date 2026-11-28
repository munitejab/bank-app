import { useRef, useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api, ApiError, type Txn, type TransferMode, type TransferResult } from '../api';
import { useAccount } from '../hooks';
import { AMOUNT_RE, formatDate, formatINR } from '../format';

type Kind = 'deposit' | 'withdraw' | 'transfer';
const TITLES: Record<Kind, string> = { deposit: 'Deposit', withdraw: 'Withdraw', transfer: 'Transfer' };
const QUICK = [500, 1000, 5000, 10000];

export default function Transact() {
  const [params, setParams] = useSearchParams();
  const tab = params.get('tab');
  const kind: Kind = tab === 'withdraw' || tab === 'transfer' ? tab : 'deposit';
  return (
    <section className="card narrow-card">
      <div className="segmented">
        {(Object.keys(TITLES) as Kind[]).map((k) => (
          <button key={k} className={k === kind ? 'active' : ''} onClick={() => setParams({ tab: k })}>{TITLES[k]}</button>
        ))}
      </div>
      {/* key => form state (and idempotency key) resets when switching tabs */}
      <MoneyForm key={kind} kind={kind} />
    </section>
  );
}

function MoneyForm({ kind }: { kind: Kind }) {
  const account = useAccount();
  const qc = useQueryClient();
  const [amount, setAmount] = useState('');
  const [toAccount, setToAccount] = useState('');
  const [note, setNote] = useState('');
  const [mode, setMode] = useState<TransferMode>('IMPS');
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);

  // One Idempotency-Key per user intent. It is reused if the user retries after a network
  // failure, and regenerated whenever the inputs change or the request succeeds.
  const keyRef = useRef(crypto.randomUUID());
  const edited = (set: (v: string) => void) => (v: string) => { keyRef.current = crypto.randomUUID(); set(v); };

  const mutation = useMutation({
    mutationFn: async () => {
      const acc = account.data!;
      const body = { amount, description: note.trim() || undefined };
      const idempotencyKey = keyRef.current;
      if (kind === 'transfer') {
        return api<TransferResult>('/api/transfers', {
          method: 'POST', idempotencyKey,
          body: { ...body, fromAccountId: acc.id, toAccountNumber: toAccount.trim(), mode },
        });
      }
      return api<Txn>(`/api/accounts/${acc.id}/${kind}`, { method: 'POST', idempotencyKey, body });
    },
    onSuccess: (data) => {
      const queued = kind === 'transfer' && 'status' in data && data.status === 'PENDING';
      setMessage({
        ok: true,
        text: queued && 'expectedBy' in data && data.expectedBy
          ? `NEFT transfer of ${formatINR(Number(amount))} queued. ${formatINR(Number(amount))} has been taken from your balance and will reach the receiver in the batch at ${formatDate(data.expectedBy)}. If it cannot be completed you will be refunded and notified.`
          : `${TITLES[kind]} of ${formatINR(Number(amount))} successful.`,
      });
      keyRef.current = crypto.randomUUID();
      setAmount(''); setNote(''); setToAccount('');
      void qc.invalidateQueries({ queryKey: ['account'] });
      void qc.invalidateQueries({ queryKey: ['transactions'] });
    },
    onError: (err) => {
      // Timeouts, 503s and dropped connections change nothing on the server; the same key is reused on retry.
      const retryable = !(err instanceof ApiError) || err.status === 503 || err.status === 409;
      const text = err instanceof ApiError && !retryable ? err.message
        : err instanceof ApiError ? `${err.message} You can safely press the button again.`
        : 'Network problem. You can safely press the button again.';
      setMessage({ ok: false, text });
    },
  });

  const amountValid = AMOUNT_RE.test(amount) && Number(amount) > 0;
  const canSubmit = !!account.data && amountValid && (kind !== 'transfer' || toAccount.trim().length > 0) && !mutation.isPending;

  function submit(e: FormEvent) {
    e.preventDefault();
    if (!canSubmit) return;
    setMessage(null);
    mutation.mutate();
  }

  return (
    <form onSubmit={submit} className="form">
      {account.data && (
        <div className="balance-strip">
          <span className="muted">Available balance</span>
          <strong>{formatINR(account.data.balance)}</strong>
        </div>
      )}
      {kind === 'transfer' && (
        <div className="mode-picker" role="radiogroup" aria-label="Transfer type">
          {(['IMPS', 'NEFT'] as TransferMode[]).map((m) => (
            <button type="button" key={m} role="radio" aria-checked={mode === m} className={mode === m ? 'active' : ''}
                    onClick={() => { keyRef.current = crypto.randomUUID(); setMode(m); }}>
              <strong>{m}</strong>
              <span className="muted small">{m === 'IMPS' ? 'Instant, 24x7' : 'Next half-hour batch'}</span>
            </button>
          ))}
        </div>
      )}
      {kind === 'transfer' && mode === 'NEFT' && (
        <p className="alert warn small">NEFT is processed in batches at :00 and :30. The amount leaves your balance now and reaches the receiver in the next batch. If it cannot be completed, it is refunded automatically.</p>
      )}
      {kind === 'transfer' && (
        <label>Recipient account number
          <input value={toAccount} onChange={(e) => edited(setToAccount)(e.target.value)} inputMode="numeric" placeholder="e.g. 100000000002" required />
        </label>
      )}
      <label>Amount
        <div className="money-input">
          <span>₹</span>
          <input value={amount} onChange={(e) => edited(setAmount)(e.target.value)} inputMode="decimal" placeholder="0.00" required />
        </div>
      </label>
      <div className="quick">
        {QUICK.map((q) => (
          <button type="button" key={q} className="chip" onClick={() => edited(setAmount)(String(q))}>+ {formatINR(q).replace(/\.00$/, '')}</button>
        ))}
      </div>
      {amount && !amountValid && <p className="error small">Enter a positive amount with at most 2 decimals.</p>}
      <label>Note <span className="muted">(optional)</span>
        <input value={note} onChange={(e) => edited(setNote)(e.target.value)} maxLength={200} />
      </label>
      {message && <p className={message.ok ? 'alert success' : 'alert error'}>{message.text}</p>}
      <button className="primary wide" disabled={!canSubmit}>
        {mutation.isPending ? 'Processing…' : `${kind === 'transfer' ? mode + ' transfer' : TITLES[kind]}${amountValid ? ' ' + formatINR(Number(amount)) : ''}`}
      </button>
    </form>
  );
}
