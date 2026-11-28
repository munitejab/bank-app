import { NavLink, Navigate, Outlet, Route, Routes } from 'react-router-dom';
import { useAuth } from './auth';
import Logo from './components/Logo';
import NotificationBell from './components/NotificationBell';
import Login from './pages/Login';
import Signup from './pages/Signup';
import Dashboard from './pages/Dashboard';
import Transact from './pages/Transact';
import History from './pages/History';
import AdminLayout from './pages/admin/AdminLayout';
import AdminOverview from './pages/admin/Overview';
import AdminTransfers from './pages/admin/AdminTransfers';
import Reconciliation from './pages/admin/Reconciliation';
import AuditLog from './pages/admin/AuditLog';

function Protected() {
  const { user, loading, logout } = useAuth();
  if (loading) return <p className="center">Loading…</p>;
  if (!user) return <Navigate to="/login" replace />;
  const initials = user.fullName.split(/\s+/).map((w) => w[0]).slice(0, 2).join('').toUpperCase();
  return (
    <>
      <header className="nav">
        <div className="brand"><Logo /> <span>Imperial Bank</span></div>
        <nav>
          <NavLink to="/" end>Dashboard</NavLink>
          <NavLink to="/transact">Money</NavLink>
          <NavLink to="/history">History</NavLink>
          {user.role === 'ADMIN' && <NavLink to="/admin">Admin</NavLink>}
        </nav>
        <span className="spacer" />
        <NotificationBell />
        <span className="avatar" title={user.email}>{initials}</span>
        <span className="who">{user.fullName}</span>
        <button className="ghost" onClick={() => void logout()}>Log out</button>
      </header>
      <main className="container"><Outlet /></main>
    </>
  );
}

function PublicOnly() {
  const { user, loading } = useAuth();
  if (loading) return <p className="center">Loading…</p>;
  if (user) return <Navigate to="/" replace />;
  return (
    <div className="auth-shell">
      <aside className="auth-brand">
        <div className="brand big"><Logo size={44} /> <span>Imperial Bank</span></div>
        <h2>Banking, with the<br />weight of a crown.</h2>
        <ul>
          <li>Instant deposits, withdrawals and transfers</li>
          <li>Every request protected against duplicates</li>
          <li>Your balance is always exact, to the paisa</li>
        </ul>
      </aside>
      <main className="auth-form"><Outlet /></main>
    </div>
  );
}

export default function App() {
  return (
    <Routes>
      <Route element={<PublicOnly />}>
        <Route path="/login" element={<Login />} />
        <Route path="/signup" element={<Signup />} />
      </Route>
      <Route element={<Protected />}>
        <Route path="/" element={<Dashboard />} />
        <Route path="/transact" element={<Transact />} />
        <Route path="/history" element={<History />} />
        <Route path="/admin" element={<AdminLayout />}>
          <Route index element={<AdminOverview />} />
          <Route path="transfers" element={<AdminTransfers />} />
          <Route path="reconciliation" element={<Reconciliation />} />
          <Route path="audit" element={<AuditLog />} />
        </Route>
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}
