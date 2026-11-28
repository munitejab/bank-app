import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import {
  authApi, getLastRefreshError, onSessionLost, refreshSession, setAccessToken, type AuthResponse, type User,
} from './api';

interface AuthCtx {
  user: User | null;
  loading: boolean;
  /** Why the user was signed out involuntarily (shown on the login screen). */
  notice: string | null;
  login: (email: string, password: string) => Promise<void>;
  signup: (fullName: string, email: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
}

const Ctx = createContext<AuthCtx | null>(null);

function noticeFor(code: string | null): string {
  return code === 'SESSION_REPLACED'
    ? 'You were signed out because your account was signed in on another device or tab.'
    : 'Your session has expired. Please log in again.';
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null);
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const qc = useQueryClient();

  // Restore the session from the refresh cookie on page load.
  useEffect(() => {
    refreshSession().then((r) => {
      setUser(r?.user ?? null);
      if (!r && getLastRefreshError() === 'SESSION_REPLACED') setNotice(noticeFor('SESSION_REPLACED'));
      setLoading(false);
    });
  }, []);

  // Any API call that discovers the session is gone returns the user to the login screen.
  useEffect(() => {
    onSessionLost((code) => {
      setAccessToken(null);
      qc.clear();
      setNotice(noticeFor(code));
      setUser(null);
    });
    return () => onSessionLost(null);
  }, [qc]);

  const accept = useCallback((r: AuthResponse) => {
    setAccessToken(r.accessToken);
    qc.clear();
    setNotice(null);
    setUser(r.user);
  }, [qc]);

  const value: AuthCtx = {
    user, loading, notice,
    login: async (e, p) => accept(await authApi.login(e, p)),
    signup: async (n, e, p) => accept(await authApi.signup(n, e, p)),
    logout: async () => {
      try { await authApi.logout(); } finally {
        setAccessToken(null);
        qc.clear();
        setNotice(null);
        setUser(null);
      }
    },
  };
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useAuth(): AuthCtx {
  const c = useContext(Ctx);
  if (!c) throw new Error('useAuth outside AuthProvider');
  return c;
}
