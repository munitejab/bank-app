import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api, type AdminOverview, type AdminTransfer, type AuditRow, type Page } from './api';

// keepPreviousData: while a refresh is in flight the old numbers stay on screen (no flash, no layout jump).
export const useAdminOverview = () =>
  useQuery({
    queryKey: ['admin', 'overview'],
    queryFn: () => api<AdminOverview>('/api/admin/overview'),
    refetchInterval: 15_000,
    placeholderData: keepPreviousData,
  });

export const useAttention = () =>
  useQuery({
    queryKey: ['admin', 'attention'],
    queryFn: () => api<AdminTransfer[]>('/api/admin/transfers/attention'),
    refetchInterval: 30_000,
    placeholderData: keepPreviousData,
  });

export const useAdminTransfers = (status: string, mode: string, page: number) =>
  useQuery({
    queryKey: ['admin', 'transfers', status, mode, page],
    queryFn: () => api<Page<AdminTransfer>>(`/api/admin/transfers?${new URLSearchParams({ status, mode, page: String(page), size: '20' })}`),
    placeholderData: keepPreviousData,
  });

export interface AuditFilters { action: string; outcome: string; actor: string; since: string }
export const useAuditLog = (f: AuditFilters, page: number) =>
  useQuery({
    queryKey: ['admin', 'audit', f, page],
    queryFn: () => {
      const q = new URLSearchParams({ action: f.action, outcome: f.outcome, actor: f.actor, page: String(page), size: '50' });
      if (f.since) q.set('since', new Date(Date.now() - Number(f.since) * 3600_000).toISOString());
      return api<Page<AuditRow>>(`/api/admin/audit?${q}`);
    },
    placeholderData: keepPreviousData,
  });
