export interface User { id: string; email: string; fullName: string; role: 'USER' | 'ADMIN' }
export interface Account { id: string; accountNumber: string; balance: number; currency: string }
export interface AuthResponse { accessToken: string; user: User; account: Account }
export type TxnType = 'DEPOSIT' | 'WITHDRAWAL' | 'TRANSFER_IN' | 'TRANSFER_OUT' | 'TRANSFER_REFUND';
export type TransferMode = 'IMPS' | 'NEFT';
export interface Txn {
  id: string; type: TxnType; amount: number; balanceAfter: number;
  description: string | null; createdAt: string;
}
export interface Page<T> { items: T[]; page: number; size: number; totalPages: number; totalElements: number }
export interface TransferResult {
  transferId: string; status: 'PENDING' | 'COMPLETED' | 'FAILED'; amount: number; toAccountNumber: string;
  balanceAfter: number; createdAt: string; mode: TransferMode | null; expectedBy: string | null;
}
export interface TransferItem {
  id: string; mode: TransferMode; status: 'PENDING' | 'COMPLETED' | 'FAILED'; amount: number;
  toAccountNumber: string; description: string | null; createdAt: string; expectedBy: string | null;
  settledAt: string | null; failureReason: string | null;
}
export interface AppNotification {
  id: string; type: string; title: string; message: string; transferId: string | null;
  createdAt: string; readAt: string | null;
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string,
              public fieldErrors?: Record<string, string>) {
    super(message);
  }
}

// Access token lives only in memory; the refresh token is an httpOnly cookie.
let accessToken: string | null = null;
export const setAccessToken = (t: string | null) => { accessToken = t; };

let refreshing: Promise<AuthResponse | null> | null = null;

// Why the last refresh failed (e.g. 'SESSION_REPLACED' when the account was signed in elsewhere).
let lastRefreshError: string | null = null;
export const getLastRefreshError = () => lastRefreshError;

// Called when the session is gone for good, so the UI can return to the login screen.
let sessionLostHandler: ((code: string | null) => void) | null = null;
export const onSessionLost = (fn: ((code: string | null) => void) | null) => { sessionLostHandler = fn; };

async function send(path: string, method: string, body?: unknown, idempotencyKey?: string): Promise<Response> {
  const headers: Record<string, string> = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (accessToken) headers['Authorization'] = `Bearer ${accessToken}`;
  if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
  return fetch(path, {
    method, headers, credentials: 'include',
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

async function toError(res: Response): Promise<ApiError> {
  let p: { code?: string; detail?: string; errors?: Record<string, string> } = {};
  try { p = await res.json(); } catch { /* non-JSON error */ }
  const fields = p.errors && Object.entries(p.errors).map(([k, v]) => `${k}: ${v}`).join('; ');
  return new ApiError(res.status, p.code ?? 'ERROR', fields || p.detail || `Request failed (${res.status})`, p.errors);
}

/** Exchanges the refresh cookie for a new access token. Concurrent callers share one request. */
export function refreshSession(): Promise<AuthResponse | null> {
  if (!refreshing) {
    refreshing = (async () => {
      try {
        const res = await send('/api/auth/refresh', 'POST');
        if (!res.ok) {
          lastRefreshError = (await toError(res)).code;
          setAccessToken(null);
          return null;
        }
        const data: AuthResponse = await res.json();
        lastRefreshError = null;
        setAccessToken(data.accessToken);
        return data;
      } catch {
        return null;
      } finally {
        refreshing = null;
      }
    })();
  }
  return refreshing;
}

export async function api<T>(path: string, opts: { method?: string; body?: unknown; idempotencyKey?: string } = {}): Promise<T> {
  const method = opts.method ?? 'GET';
  let res = await send(path, method, opts.body, opts.idempotencyKey);
  if (res.status === 401 && !path.startsWith('/api/auth/')) {
    if (await refreshSession()) {
      res = await send(path, method, opts.body, opts.idempotencyKey);
    } else {
      sessionLostHandler?.(lastRefreshError); // signed out elsewhere or expired: back to login
    }
  }
  if (!res.ok) throw await toError(res);
  return res.status === 204 ? (undefined as T) : res.json();
}

export const authApi = {
  login: (email: string, password: string) =>
    api<AuthResponse>('/api/auth/login', { method: 'POST', body: { email, password } }),
  signup: (fullName: string, email: string, password: string) =>
    api<AuthResponse>('/api/auth/signup', { method: 'POST', body: { fullName, email, password } }),
  logout: () => api<void>('/api/auth/logout', { method: 'POST' }),
};

// ---- admin console (read-only API, ADMIN role only) ----
export type Level = 'OK' | 'WARN' | 'CRIT';
export interface AdminCheck { name: string; level: Level; message: string }
export interface AdminOverview {
  generatedAt: string; status: Level; checks: AdminCheck[];
  queue: { pending: number; pendingAmount: number; dueNow: number; retrying: number; pastSla: number; oldestDueSince: string | null; clearingBalance: number };
  activity: { users: number; transfers24h: number; imps24h: number; neft24h: number; volume24h: number; neftSettled24h: number; neftRefunded24h: number; failedLogins24h: number; rejected24h: number };
  worker: { enabled: boolean; alive: boolean; lastRunAt: string | null; lastRunMillis: number | null; settled: number | null; refunded: number | null; failedAttempts: number | null };
  technical: { uptimeSeconds: number; heapUsedMb: number; heapMaxMb: number; dbConnectionsActive: number | null; dbConnectionsMax: number | null; dbConnectionsPending: number | null; httpRequests: number; http4xx: number; http5xx: number; httpMeanMs: number | null; httpMaxMs: number | null };
  hourly: { hour: string; imps: number; neft: number }[];
}
export interface AdminReconciliation {
  generatedAt: string; allClear: boolean;
  clearing: { clearingBalance: number; pendingTotal: number; balanced: boolean };
  conservation: { totalBalances: number; depositsMinusWithdrawals: number; balanced: boolean };
  accountMismatchCount: number; accountMismatches: { accountId: string; accountNumber: string; balance: number; ledgerNet: number }[];
  legMismatchCount: number; legMismatches: { transferId: string; mode: string; status: string; legs: number; expectedLegs: number }[];
}
export interface AdminTransfer {
  id: string; mode: TransferMode; status: 'PENDING' | 'COMPLETED' | 'FAILED'; amount: number; fromAccount: string; toAccount: string;
  createdAt: string; settleAfter: string | null; slaDeadline: string | null; nextAttemptAt: string | null; attempts: number;
  lastError: string | null; failureReason: string | null; reason: 'PAST_SLA' | 'RETRYING' | 'OVERDUE' | null;
}
export interface AuditRow {
  id: string; createdAt: string; action: string; outcome: 'SUCCESS' | 'FAILURE'; actor: string | null;
  targetType: string | null; targetId: string | null; detail: string | null; ip: string | null;
}
