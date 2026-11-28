import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useAuth } from '../auth';

export default function Signup() {
  const { signup } = useAuth();
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try { await signup(fullName, email, password); }
    catch (err) { setError(err instanceof Error ? err.message : 'Signup failed'); setBusy(false); }
  }

  return (
    <form className="card" onSubmit={(e) => void submit(e)}>
      <h1>Open an Imperial Bank account</h1>
      <label>Full name<input value={fullName} onChange={(e) => setFullName(e.target.value)} required maxLength={100} autoFocus /></label>
      <label>Email<input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required /></label>
      <label>Password<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required minLength={8} maxLength={72} /></label>
      <p className="muted small">At least 8 characters. A free INR account is created for you.</p>
      {error && <p className="error">{error}</p>}
      <button disabled={busy}>{busy ? 'Creating…' : 'Sign up'}</button>
      <p className="muted">Already registered? <Link to="/login">Log in</Link></p>
    </form>
  );
}
