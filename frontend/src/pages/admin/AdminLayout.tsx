import { NavLink, Navigate, Outlet } from 'react-router-dom';
import { useAuth } from '../../auth';

/**
 * UI guard only: it hides the console from non-admins. The real enforcement is on the server, where
 * every /api/admin call is checked against the user's current role in the database.
 */
export default function AdminLayout() {
  const { user } = useAuth();
  if (user?.role !== 'ADMIN') return <Navigate to="/" replace />;
  return (
    <>
      <div className="admin-head">
        <h1>Admin console</h1>
        <span className="chip">read-only</span>
      </div>
      <nav className="admin-tabs" aria-label="Admin sections">
        <NavLink to="/admin" end>Overview</NavLink>
        <NavLink to="/admin/transfers">Transfers</NavLink>
        <NavLink to="/admin/reconciliation">Reconciliation</NavLink>
        <NavLink to="/admin/audit">Audit log</NavLink>
      </nav>
      <Outlet />
    </>
  );
}
